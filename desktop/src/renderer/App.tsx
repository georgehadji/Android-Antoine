import {useEffect, useState} from 'react'
import {isProbablyUrl} from '../../../src/lib/platforms.js'
import {useDownloadFlow, type Phase} from '../../../src/lib/use-download-flow.js'
import type {Browser, SettingsReply, Theme} from '../main/settings.js'
import {ipcEngine} from './engine.js'
import {DoneScreen, DownloadingScreen, ErrorScreen, InputScreen, PickingScreen, ProbingScreen, SettingsSheet} from './screens.js'
import {readStatus} from './text.js'

const noop = () => {}

/** What a screen reader hears: phase changes, and download progress in 10 % steps rather than every tick. */
function announce(phase: Phase, title?: string): string {
  switch (phase.name) {
    case 'probing':
      return readStatus(phase.status).text
    case 'picking':
      return `${title ?? 'Video'}. Choose a format.`
    case 'downloading': {
      if (phase.refreshing) return 'Link expired, refreshing.'
      if (phase.processing) return 'Processing.'
      const {downloadedBytes = 0, totalBytes} = phase.progress ?? {}
      // capped: yt-dlp's size is often an estimate the download overshoots
      if (phase.total) return `Downloading, ${phase.saved ?? 0} of ${phase.total} saved.`
      return totalBytes ? `Downloading, ${Math.floor(Math.min(1, downloadedBytes / totalBytes) * 10) * 10} percent.` : 'Downloading.'
    }
    case 'done':
      return phase.files ? `Saved ${phase.files.length} files.` : 'Saved.'
    default:
      return '' // input needs nothing; the error screen is an alert of its own
  }
}

export function App({initialUrl, initialSettings, version}: {initialUrl?: string; initialSettings?: SettingsReply; version: string}) {
  // outDir is the main process's choice; the window never names a folder
  const flow = useDownloadFlow({engine: ipcEngine, initialUrl, outDir: '', onOutcome: noop})
  const {phase, url, urlInput, setUrlInput, history, platform, info, choices, submitUrl, pick, goBack, resetToInput} = flow
  const [settings, setSettings] = useState(initialSettings)
  const [settingsOpen, setSettingsOpen] = useState(false)
  const [clipboardLink, setClipboardLink] = useState<string>()
  const [updateVersion, setUpdateVersion] = useState<string>()
  useEffect(() => window.antoine.onUpdateReady(setUpdateVersion), [])
  const atInput = phase.name === 'input'
  const tryAgain = () => {
    resetToInput()
    setUrlInput(url) // keep the link, so trying again is one keypress
  }

  // Esc means back or cancel, the same as in the terminal app; after an error it keeps the link, like Try again
  useEffect(() => {
    const onKey = (event: KeyboardEvent) => {
      if (event.key !== 'Escape' || phase.name === 'input') return
      if (phase.name === 'error') tryAgain()
      else goBack()
    }
    window.addEventListener('keydown', onKey)
    return () => window.removeEventListener('keydown', onKey)
  })

  // a link handed to a second launch of the app lands in the box
  useEffect(() => window.antoine.onOpenUrl(link => atInput && setUrlInput(link)), [atInput, setUrlInput])

  // offer the clipboard's link each time the window comes forward
  useEffect(() => {
    if (!atInput) return
    const check = () => void window.antoine.clipboardLink().then(setClipboardLink, () => setClipboardLink(undefined))
    check()
    window.addEventListener('focus', check)
    return () => window.removeEventListener('focus', check)
  }, [atInput])

  // Ctrl+V anywhere, or a link dropped on the window, starts right away
  useEffect(() => {
    if (!atInput || settingsOpen) return
    const start = (text?: string) => {
      const link = text?.trim()
      if (!link || !isProbablyUrl(link)) return false
      setUrlInput(link)
      submitUrl(link)
      return true
    }
    const onPaste = (event: ClipboardEvent) => {
      // pasting into a link that is being edited is ordinary editing
      if (event.target instanceof HTMLInputElement && event.target.value !== '') return
      if (start(event.clipboardData?.getData('text'))) event.preventDefault()
    }
    const allowDrop = (event: DragEvent) => event.preventDefault()
    const onDrop = (event: DragEvent) => {
      event.preventDefault()
      // text/uri-list may carry # comment lines (RFC 2483); the first real line is the link
      const listed = event.dataTransfer?.getData('text/uri-list').split(/\r?\n/).find(line => line && !line.startsWith('#'))
      start(listed || event.dataTransfer?.getData('text'))
    }
    window.addEventListener('paste', onPaste)
    window.addEventListener('dragover', allowDrop)
    window.addEventListener('drop', onDrop)
    return () => {
      window.removeEventListener('paste', onPaste)
      window.removeEventListener('dragover', allowDrop)
      window.removeEventListener('drop', onDrop)
    }
  }, [atInput, settingsOpen, setUrlInput, submitUrl])

  const changeFolder = () => void window.antoine.pickFolder().then(setSettings, noop)
  const changeTheme = (theme: Theme) => void window.antoine.setTheme(theme).then(setSettings, noop)
  const changeCookiesFrom = (browser: Browser | null) => void window.antoine.setCookiesFrom(browser).then(setSettings, noop)
  const changeBetterTranscription = (on: boolean) => void window.antoine.setBetterTranscription(on).then(setSettings, noop)

  return (
    <>
      <div className="titlebar" aria-hidden="true">
        Antoine
      </div>
      {/* keyed by phase, so each screen enters fresh and its own control takes the focus */}
      <main className={`screen screen-${phase.name}`} key={phase.name}>
        {phase.name === 'input' && (
          <InputScreen
            value={urlInput}
            onChange={setUrlInput}
            onSubmit={submitUrl}
            warning={phase.warning}
            history={history}
            clipboardLink={clipboardLink}
            folderName={settings?.folderName}
            onChangeFolder={changeFolder}
            onOpenSettings={() => setSettingsOpen(true)}
            updateVersion={updateVersion}
          />
        )}
        {phase.name === 'probing' && <ProbingScreen url={url} status={phase.status} onCancel={goBack} />}
        {phase.name === 'picking' && <PickingScreen info={info} platform={platform} choices={choices} onPick={pick} onBack={goBack} />}
        {phase.name === 'downloading' && <DownloadingScreen info={info} phase={phase} onCancel={goBack} />}
        {phase.name === 'done' && <DoneScreen filepath={phase.filepath} files={phase.files} warning={phase.warning} onAnother={resetToInput} />}
        {phase.name === 'error' && <ErrorScreen message={phase.message} url={url} version={version} onRetry={tryAgain} />}
      </main>
      <div className="sr-only" aria-live="polite">
        {announce(phase, info?.title)}
      </div>
      <SettingsSheet
        open={settingsOpen}
        onClose={() => setSettingsOpen(false)}
        settings={settings}
        version={version}
        onPickFolder={changeFolder}
        onTheme={changeTheme}
        onCookiesFrom={changeCookiesFrom}
        onBetterTranscription={changeBetterTranscription}
        updateVersion={updateVersion}
      />
    </>
  )
}

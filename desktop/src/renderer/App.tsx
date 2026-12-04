import {useEffect} from 'react'
import {formatBytes, formatDuration, formatSpeed} from '../../../src/lib/format.js'
import {useDownloadFlow} from '../../../src/lib/use-download-flow.js'
import type {DownloadProgress} from '../../../src/lib/ytdlp.js'
import {ipcEngine} from './engine.js'

const PLAYLIST_MESSAGE = 'That link is a whole playlist. The app downloads one video at a time for now.'
const noop = () => {}

function progressText(progress: DownloadProgress | undefined): string {
  if (!progress) return 'starting…'
  const parts = [
    progress.totalBytes
      ? `${Math.floor((progress.downloadedBytes / progress.totalBytes) * 100)}% of ${formatBytes(progress.totalBytes)}`
      : formatBytes(progress.downloadedBytes),
    progress.speed ? formatSpeed(progress.speed) : '',
    progress.eta ? `${formatDuration(progress.eta)} left` : '',
    progress.totalParts > 1 ? `part ${progress.part} of ${progress.totalParts}` : '',
  ]
  return parts.filter(Boolean).join(' · ')
}

export function App({initialUrl}: {initialUrl?: string}) {
  // outDir is the main process's choice; the window never names a folder
  const flow = useDownloadFlow({engine: ipcEngine, initialUrl, outDir: '', onOutcome: noop, playlistMessage: PLAYLIST_MESSAGE})
  const {phase, url, urlInput, setUrlInput, info, choices, submitUrl, pick, goBack, resetToInput} = flow

  // Esc means back or cancel, the same as in the terminal app
  useEffect(() => {
    const onKey = (event: KeyboardEvent) => {
      if (event.key === 'Escape' && phase.name !== 'input') goBack()
    }
    window.addEventListener('keydown', onKey)
    return () => window.removeEventListener('keydown', onKey)
  }, [phase.name, goBack])

  // a link handed to a second launch of the app lands in the box
  useEffect(() => window.antoine.onOpenUrl(link => phase.name === 'input' && setUrlInput(link)), [phase.name, setUrlInput])

  const tryAgain = () => {
    resetToInput()
    setUrlInput(url) // keep the link, so trying again is one keypress
  }

  return (
    <>
      <div className="titlebar" />
      <main>
        <h1>Antoine</h1>

        {phase.name === 'input' && (
          <>
            <form
              onSubmit={event => {
                event.preventDefault()
                submitUrl(urlInput)
              }}
            >
              <input
                type="url"
                aria-label="Video link"
                placeholder="https://youtube.com/watch?v=…"
                value={urlInput}
                onChange={event => setUrlInput(event.target.value)}
                autoFocus
              />
              <button type="submit">Download</button>
            </form>
            {phase.warning && <p role="alert">{phase.warning}</p>}
          </>
        )}

        {phase.name === 'probing' && (
          <>
            <p aria-live="polite">{phase.status}</p>
            <button onClick={goBack}>Cancel</button>
          </>
        )}

        {phase.name === 'picking' && (
          <>
            {info?.thumbnail && <img src={info.thumbnail} alt="" width={240} />}
            <h2>{info?.title}</h2>
            {info?.uploader && <p>{info.uploader}</p>}
            <div className="choices" role="group" aria-label="Download as">
              {choices.map((choice, index) => (
                <button key={choice.label} onClick={() => pick(index)} autoFocus={index === 0}>
                  {choice.label}
                </button>
              ))}
            </div>
            <button onClick={goBack}>Back</button>
          </>
        )}

        {phase.name === 'downloading' && (
          <>
            <h2>{info?.title}</h2>
            <p>{phase.choice.label}</p>
            <progress
              max={1}
              value={phase.progress?.totalBytes && !phase.processing ? phase.progress.downloadedBytes / phase.progress.totalBytes : undefined}
            />
            <p aria-live="polite">
              {phase.refreshing ? 'link expired, refreshing…' : phase.processing ? 'processing…' : progressText(phase.progress)}
            </p>
            <button onClick={goBack}>Cancel</button>
          </>
        )}

        {phase.name === 'done' && (
          <>
            <p aria-live="polite">Saved {phase.filepath}</p>
            <button onClick={() => window.antoine.showInFolder(phase.filepath)}>Show in folder</button>
            <button onClick={resetToInput} autoFocus>
              Download another
            </button>
          </>
        )}

        {phase.name === 'error' && (
          <>
            <p role="alert">{phase.message}</p>
            <button onClick={tryAgain} autoFocus>
              Try again
            </button>
          </>
        )}
      </main>
    </>
  )
}

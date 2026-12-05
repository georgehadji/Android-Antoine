import {useCallback, useEffect, useRef, useState} from 'react'
import {detectPlatform, isProbablyUrl, type Platform} from './platforms.js'
import type {addToHistory, loadHistory} from './history.js'
import type {discardInfoJson} from './info-files.js'
import type {ensureYtDlp, findFfmpeg} from './provision.js'
import type {Clip} from './clip.js'
import type {buildChoices, downloadWithRefresh, probe, DownloadChoice, DownloadProgress, VideoInfo} from './ytdlp.js'

export type Outcome = {filepath?: string}

export type Phase =
  | {name: 'input'; warning?: string}
  | {name: 'probing'; status: string}
  | {name: 'picking'}
  | {
      name: 'downloading'
      choice: DownloadChoice
      progress?: DownloadProgress
      processing: boolean
      refreshing?: boolean
      /** A playlist: how many videos are saved so far, out of how many. */
      saved?: number
      total?: number
    }
  /** `files`: every video a playlist run saved; `warning`: why some of them failed. */
  | {name: 'done'; filepath: string; files?: string[]; warning?: string}
  | {name: 'error'; message: string}

/**
 * Everything the flow does that touches the machine, passed in so the flow
 * itself needs no Node: the terminal app hands in the real functions
 * (node-engine.ts), the desktop window hands in ones that call across IPC.
 * Must be a stable object — it is a dependency of the flow's callbacks.
 */
export type Engine = {
  ensureYtDlp: typeof ensureYtDlp
  probe: typeof probe
  buildChoices: typeof buildChoices
  downloadWithRefresh: typeof downloadWithRefresh
  findFfmpeg: typeof findFfmpeg
  discardInfoJson: typeof discardInfoJson
  loadHistory: typeof loadHistory
  addToHistory: typeof addToHistory
}

const RECHECK_YTDLP_MS = 24 * 60 * 60 * 1000

const errorMessage =(error: unknown) => (error instanceof Error ? error.message : String(error))

/**
 * The download workflow as a state machine: input → probing → picking →
 * downloading → done/error. The component only renders `phase` and calls the
 * actions, so none of this needs a terminal to reason about.
 */
export function useDownloadFlow({
  engine,
  initialUrl,
  outDir,
  onOutcome,
}: {
  engine: Engine
  initialUrl?: string
  outDir: string
  onOutcome: (outcome: Outcome) => void
}) {
  const [url, setUrl] = useState(initialUrl ?? '')
  const [urlInput, setUrlInput] = useState('')
  const [history, setHistory] = useState(engine.loadHistory)
  const [platform, setPlatform] = useState<Platform>()
  const [info, setInfo] = useState<VideoInfo>()
  const [choices, setChoices] = useState<DownloadChoice[]>([])
  const ytdlpRef = useRef('')
  const ensuredAtRef = useRef(0)
  const infoJsonRef = useRef<string | undefined>(undefined)
  const abortRef = useRef<AbortController | undefined>(undefined)
  const [phase, setPhase] = useState<Phase>(initialUrl ? {name: 'probing', status: 'warming up…'} : {name: 'input'})

  const startProbe = useCallback(async (targetUrl: string) => {
    const controller = new AbortController()
    abortRef.current = controller
    setPlatform(detectPlatform(targetUrl))
    setPhase({name: 'probing', status: 'warming up…'})
    try {
      // a cancelled setup can still report a step before it notices the abort; that must not reopen this screen
      const onStatus = (status: string) => {
        if (!controller.signal.aborted) setPhase({name: 'probing', status})
      }
      // the desktop app can stay open in the tray for weeks; checking again daily lets yt-dlp's fixes arrive
      if (!ytdlpRef.current || Date.now() - ensuredAtRef.current > RECHECK_YTDLP_MS) {
        ytdlpRef.current = await engine.ensureYtDlp(onStatus, controller.signal)
        ensuredAtRef.current = Date.now()
      }
      const ytdlp = ytdlpRef.current
      if (controller.signal.aborted) return
      setPhase({name: 'probing', status: 'fetching video info…'})
      const {info: videoInfo, infoJsonPath} = await engine.probe(ytdlp, targetUrl, controller.signal)
      if (controller.signal.aborted) {
        void engine.discardInfoJson(infoJsonPath)
        return
      }
      infoJsonRef.current = infoJsonPath
      setInfo(videoInfo)
      setChoices(engine.buildChoices(videoInfo))
      setPhase({name: 'picking'})
    } catch (error) {
      if (controller.signal.aborted) return
      setPhase({name: 'error', message: errorMessage(error)})
    }
  }, [engine])

  useEffect(() => {
    if (initialUrl) void startProbe(initialUrl)
  }, [initialUrl, startProbe])

  // quitting mid-run cancels it, so yt-dlp stops and its partials are removed instead of finishing after the UI is gone
  useEffect(() => () => abortRef.current?.abort(), [])

  // every way back to the input screen passes through here, so this is the
  // one place the probe's info file gets released
  const resetToInput = useCallback(() => {
    if (infoJsonRef.current) void engine.discardInfoJson(infoJsonRef.current)
    infoJsonRef.current = undefined
    setUrl('')
    setUrlInput('')
    setPlatform(undefined)
    setInfo(undefined)
    setChoices([])
    setPhase({name: 'input'})
  }, [engine])

  const cancelRun = useCallback(() => {
    abortRef.current?.abort()
    resetToInput()
    setUrlInput(url) // keep the link around so a cancel isn't destructive
  }, [resetToInput, url])

  // esc/logo/hint all mean "back": cancel the running work, or just clear the screen
  const goBack = phase.name === 'probing' || phase.name === 'downloading' ? cancelRun : resetToInput

  const submitUrl = (value: string) => {
    const trimmed = value.trim()
    if (!isProbablyUrl(trimmed)) {
      setPhase({name: 'input', warning: 'that doesn’t look like a link — paste a full url'})
      return
    }
    setUrl(trimmed)
    void startProbe(trimmed)
  }

  /** `clip`: save only that part of the video. `items`: of a playlist, only these videos (numbered from 1). */
  const pick = (index: number, clip?: Clip, items?: number[]) => {
    const choice = choices[index]
    if (!choice) return
    const playlist = info?._type === 'playlist'
    const controller = new AbortController()
    abortRef.current = controller
    const files: string[] = []
    let warning: string | undefined
    setPhase({name: 'downloading', choice, processing: false, ...(playlist ? {saved: 0, total: items?.length ?? info.entries?.length} : {})})
    void (async () => {
      const handlers = {
        onFile: (file: string) => {
          files.push(file)
          setPhase(prev => (prev.name === 'downloading' ? {...prev, saved: files.length} : prev))
        },
        onWarning: (message: string) => (warning = message),
        onProgress: (progress: DownloadProgress) =>
          setPhase(prev => (prev.name === 'downloading' ? {...prev, progress, processing: false} : prev)),
        onProcessing: () =>
          setPhase(prev => (prev.name === 'downloading' ? {...prev, processing: true} : prev)),
      }
      try {
        const ffmpegLocation = await engine.findFfmpeg()
        // reuse the probe's metadata — starts immediately instead of re-extracting
        const filepath = await engine.downloadWithRefresh(
          {
            ytdlp: ytdlpRef.current,
            ffmpegLocation,
            url,
            choice,
            outDir,
            infoJsonPath: infoJsonRef.current,
            ...(playlist ? {playlist, ...(items ? {items} : {})} : clip ? {clip} : {}),
          },
          {
            ...handlers,
            // media urls in the cached info can expire — the retry re-extracts
            onRefresh: () =>
              setPhase(prev => (prev.name === 'downloading' ? {...prev, progress: undefined, refreshing: true} : prev)),
          },
          controller.signal,
        )
        onOutcome({filepath})
        setHistory(engine.addToHistory(url))
        setPhase(playlist ? {name: 'done', filepath, files: files.length ? files : [filepath], ...(warning ? {warning} : {})} : {name: 'done', filepath})
      } catch (error) {
        if (controller.signal.aborted) return
        setPhase({name: 'error', message: errorMessage(error)})
      }
    })()
  }

  return {phase, url, urlInput, setUrlInput, history, platform, info, choices, submitUrl, pick, goBack, resetToInput}
}

import {ACTIONS, type FileAction} from '../plugins/index.js'
import type {Clip} from './clip.js'
import {formatSpeed} from './format.js'
import {ensureYtDlp, findFfmpeg} from './provision.js'
import {BEST_CHOICE, download, MP3_CHOICE, type DownloadProgress} from './ytdlp.js'

export type HeadlessOptions = {
  ytdlp: string
  ffmpegLocation?: string
  url: string
  /** mp3 instead of the best video. */
  audio: boolean
  /** every video of a playlist link, not just one. */
  playlist: boolean
  outDir: string
  /** Only this part of the video. */
  clip?: Clip
}

export type HeadlessReport = {
  files: string[]
  /** Set when a playlist finished with some videos failed. */
  warning?: string
}

/** One short line for a terminal's status row, e.g. `42%  1.3 MiB/s`. */
export function formatProgress(progress: DownloadProgress): string {
  const percent = progress.totalBytes ? `${Math.floor(Math.min(1, progress.downloadedBytes / progress.totalBytes) * 100)}%` : ''
  const speed = progress.speed ? formatSpeed(progress.speed) : ''
  return [percent, speed].filter(Boolean).join('  ')
}

/** The scriptable path: no picker, no UI — fetch the best video or the mp3 and report the files. */
export async function downloadHeadless(
  opts: HeadlessOptions,
  onProgress: (progress: DownloadProgress) => void = () => {},
  signal?: AbortSignal,
): Promise<HeadlessReport> {
  const files: string[] = []
  let warning: string | undefined
  const last = await download(
    {
      ytdlp: opts.ytdlp,
      ffmpegLocation: opts.ffmpegLocation,
      url: opts.url,
      choice: opts.audio ? MP3_CHOICE : BEST_CHOICE,
      outDir: opts.outDir,
      playlist: opts.playlist,
      ...(opts.clip ? {clip: opts.clip} : {}),
    },
    {
      onProgress,
      onProcessing: () => {},
      onFile: file => files.push(file),
      onWarning: message => (warning = message),
    },
    signal,
  )
  if (files.length === 0) files.push(last)
  return {files, warning}
}

export type HeadlessIo = {
  /** One saved file path per call — the only thing that goes to stdout. */
  out: (line: string) => void
  /** Raw text for stderr: status lines, progress, errors. */
  err: (text: string) => void
  /** Whether stderr is a terminal, which decides if progress is drawn. */
  isTTY: boolean
}

/** The whole scriptable run: provision, download, then each requested plugin action, report. Returns the exit code instead of exiting. */
export async function runHeadless(
  request: Omit<HeadlessOptions, 'ytdlp' | 'ffmpegLocation'> & {actions?: string[]; better?: boolean},
  io: HeadlessIo,
  signal: AbortSignal,
  actions: readonly FileAction[] = ACTIONS,
): Promise<number> {
  try {
    // a mistyped id fails before anything is downloaded
    const requested = (request.actions ?? []).map(id => {
      const action = actions.find(candidate => candidate.id === id)
      if (!action) throw new Error(`unknown action “${id}”`)
      return action
    })
    const status = (message: string) => io.err(`${message}\n`)
    const ytdlp = await ensureYtDlp(status, signal)
    const ffmpegLocation = await findFfmpeg()
    const report = await downloadHeadless(
      {...request, ytdlp, ffmpegLocation},
      progress => io.isTTY && io.err(`\r\x1b[K${formatProgress(progress)}`),
      signal,
    )
    if (io.isTTY) io.err('\r\x1b[K')
    for (const file of report.files) io.out(file)
    // each step stays on its own line; a terminal redraws only the percent, and a pipe or log skips it
    const actionStatus = (message: string) => {
      const percent = /\d%$/.test(message)
      if (io.isTTY) io.err(`\r\x1b[K${message}${percent ? '' : '\n'}`)
      else if (!percent) io.err(`${message}\n`)
    }
    let failed = false
    // a pipeline: each action also gets what earlier ones wrote (--transcribe --read-aloud), never its own output
    let pool = report.files
    for (const action of requested) {
      const inputs = pool.filter(file => action.appliesTo(file))
      if (inputs.length === 0 && pool.length > 0) {
        io.err(`antoine: --${action.id} doesn’t apply to ${pool.length > 1 ? 'these files' : 'this file'}\n`)
        failed = true
      }
      const written: string[] = []
      for (const file of inputs) {
        const outputs = await action.run(file, {ffmpeg: ffmpegLocation, better: request.better ?? false}, actionStatus, signal)
        if (io.isTTY) io.err('\r\x1b[K')
        for (const output of outputs) io.out(output)
        written.push(...outputs)
      }
      pool = [...pool, ...written]
    }
    if (report.warning) {
      io.err(`antoine: ${report.warning}\n`)
      return 1
    }
    return failed ? 1 : 0
  } catch (error) {
    if (io.isTTY) io.err('\r\x1b[K')
    io.err(`antoine: ${error instanceof Error ? error.message : String(error)}\n`)
    return 1
  }
}

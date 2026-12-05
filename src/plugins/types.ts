import type {DownloadChoice, VideoInfo} from '../lib/ytdlp.js'

/**
 * A feature, built as a plugin: a folder under src/plugins that exports one of these, and one
 * line in src/plugins/index.ts. The terminal app, the scriptable CLI and the desktop app all
 * read that registry, so nothing else changes when a plugin is added.
 *
 * Add an extension point here only when a real feature needs one.
 */
export type Plugin = {
  /** Rows for the format picker, from the probed video; none when it has nothing to offer. */
  choices?: (info: VideoInfo) => DownloadChoice[]
  /** Things to do with a file once it is saved. */
  actions?: FileAction[]
}

/**
 * A status line, worded like the core's so every screen reads it the same way:
 * "first <feature>: fetching <thing>… 42%" while a one-time download runs,
 * "<doing>… 42%" while the work runs. The percent is optional.
 */
export type Status = (message: string) => void

/** What the host has already found, so a plugin need not look again. */
export type Tools = {
  ffmpeg?: string
  /** The user chose slower, more accurate work where a plugin offers it (Settings → Better transcription, or --better). */
  better?: boolean
}

export type FileAction = {
  /** Unique, lower-case; also the CLI flag (--<id>) that runs it after a --best/--mp3 download. */
  id: string
  /** The button that starts it: "Transcribe". */
  label: string
  /** An icon the desktop app has (desktop/src/renderer/icons.tsx); an unknown name gets a generic one. */
  icon: string
  /** The --help text for the flag; a second line continues it. */
  help: string
  /** Whether it makes sense for `file`. Decided from the name alone, without touching the disk. */
  appliesTo: (file: string) => boolean
  /**
   * Do it, writing new files beside `file`, and resolve with them, the one to show first.
   * Rejects with a message a person can read, stops when `signal` aborts, and leaves no
   * temporary files either way. Files it writes are opened only if the desktop app treats
   * their type as media (isMediaFile in desktop/src/main/ipc.ts); others are shown in a folder.
   */
  run: (file: string, tools: Tools, onStatus: Status, signal: AbortSignal) => Promise<string[]>
}

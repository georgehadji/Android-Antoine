import fs from 'node:fs'
import os from 'node:os'
import path from 'node:path'

export const THEMES = ['system', 'light', 'dark'] as const
export type Theme = (typeof THEMES)[number]

/** Browsers yt-dlp can read cookies from on Windows; the name goes to yt-dlp as is. */
export const BROWSERS = ['firefox', 'chrome', 'edge', 'brave', 'opera', 'vivaldi'] as const
export type Browser = (typeof BROWSERS)[number]

/**
 * What is kept on disk. `outDir` unset means the system Downloads folder; `cookiesFrom` unset means no sign-in;
 * `betterTranscription`: Transcribe uses the larger speech model, fetched on its first use.
 */
export type Settings = {theme: Theme; outDir?: string; cookiesFrom?: Browser; betterTranscription?: true}

/** What the window sees: the folder for display, never a value it can write back. */
export type SettingsReply = {theme: Theme; folder: string; folderName: string; cookiesFrom?: Browser; betterTranscription: boolean}

/** What "Check for updates" found. `unavailable`: a development build, which never updates. */
export type UpdateCheck = 'unavailable' | 'up-to-date' | 'downloading' | 'ready'

export const isTheme =(value: unknown): value is Theme => THEMES.includes(value as Theme)
export const isBrowser = (value: unknown): value is Browser => BROWSERS.includes(value as Browser)

/** Settings read from disk, keeping only values that are still valid. */
export function parseSettings(raw: unknown): Settings {
  const value = typeof raw === 'object' && raw !== null ? (raw as Record<string, unknown>) : {}
  const outDir = typeof value.outDir === 'string' && path.isAbsolute(value.outDir) ? value.outDir : undefined
  const cookiesFrom = isBrowser(value.cookiesFrom) ? value.cookiesFrom : undefined
  return {
    theme: isTheme(value.theme) ? value.theme : 'system',
    ...(outDir ? {outDir} : {}),
    ...(cookiesFrom ? {cookiesFrom} : {}),
    ...(value.betterTranscription === true ? {betterTranscription: true as const} : {}),
  }
}

export function loadSettings(file: string): Settings {
  try {
    // a file saved by Notepad or PowerShell can start with a byte-order mark, which JSON.parse rejects
    return parseSettings(JSON.parse(fs.readFileSync(file, 'utf8').replace(/^\uFEFF/, '')))
  } catch {
    return parseSettings(undefined)
  }
}

/** Throws when the file can't be written. Written beside it and renamed over it, so a crash mid-write never leaves half a file. */
export function saveSettings(file: string, settings: Settings) {
  fs.mkdirSync(path.dirname(file), {recursive: true})
  const tmp = `${file}.tmp`
  fs.writeFileSync(tmp, `${JSON.stringify(settings, null, 2)}\n`)
  fs.renameSync(tmp, file)
}

/**
 * Windows' accent colour ("RRGGBBAA") as CSS, but only when white text on it
 * passes WCAG AA (4.5:1). A light accent (yellow, pale green) would make the
 * primary button unreadable, so the app keeps its own blue instead.
 */
export function usableAccent(rgba: string): string | undefined {
  if (!/^[0-9a-f]{6}([0-9a-f]{2})?$/i.test(rgba)) return undefined
  const [r, g, b] = [0, 2, 4]
    .map(i => parseInt(rgba.slice(i, i + 2), 16) / 255)
    .map(c => (c <= 0.04045 ? c / 12.92 : ((c + 0.055) / 1.055) ** 2.4))
  const luminance = 0.2126 * r! + 0.7152 * g! + 0.0722 * b!
  return 1.05 / (luminance + 0.05) >= 4.5 ? `#${rgba.slice(0, 6).toLowerCase()}` : undefined
}

/** Mica needs Windows 11 22H2 (build 22621). Elsewhere the window is plain, so the page paints its own background. */
export const hasMica = (platform: string = process.platform, release = os.release()) =>
  platform === 'win32' && Number(release.split('.')[2]) >= 22621

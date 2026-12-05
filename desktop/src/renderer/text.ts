import {truncate} from '../../../src/lib/format.js'

/** The shared flow writes lower-case messages for the terminal; a window starts them with a capital. */
export const sentence = (text: string) => text.charAt(0).toUpperCase() + text.slice(1)

/** "https://www.youtube.com/watch?v=x" → "youtube.com/watch?v=x", cut to fit one line. */
export const shortLink = (link: string, max = 44) => truncate(link.replace(/^https?:\/\/(www\.)?/i, ''), max)

/** The flow's status line, split into words and the percent it may end with ("first run: fetching yt-dlp… 42%"). */
export function readStatus(status: string): {text: string; percent?: number} {
  const match = /^(.*?)…(?: (\d{1,3})%)?$/.exec(status)
  if (!match) return {text: sentence(status)}
  // "first run: …" for yt-dlp and ffmpeg, "first transcription: …" (or a plugin's own) for a plugin's tools
  const setup = /^first [^:]+: fetching (.+)$/.exec(match[1]!)?.[1]
  const words = setup ? `One-time setup: getting ${setup}` : sentence(match[1]!)
  return {text: `${words}…`, ...(match[2] ? {percent: Number(match[2])} : {})}
}

/** "240p · mp4 · ~302 KB" → name "240p" and detail "mp4 · ~302 KB". */
export function splitLabel(label: string): {name: string; detail: string} {
  const [name = '', ...rest] = label.split(' · ')
  return {name: sentence(name), detail: rest.join(' · ')}
}

/** "240p · mp4 · ~302 KB" → "240p · mp4": what is being downloaded, without the estimate. */
export const shortChoice = (label: string) => sentence(label.split(' · ').slice(0, 2).join(' · '))

/** "part 1 of 2" while a video and then its audio download; yt-dlp's parse state counts parts from 0. */
export const partLabel = ({part, totalParts}: {part: number; totalParts: number}) => (totalParts > 1 ? `part ${part + 1} of ${totalParts}` : '')

const pathParts = (file: string) => file.split(/[\\/]/)
export const fileName = (file: string) => pathParts(file).at(-1) ?? file
export const folderOf = (file: string) => pathParts(file).at(-2) ?? ''

/** The folder an action's outputs share, when it isn't the source's own folder and there is more than one. */
export function outputFolder(source: string, files: readonly string[]): string | undefined {
  if (files.length < 2) return undefined
  const parent = (file: string) => pathParts(file).slice(0, -1).join('/')
  // Windows paths compare case-insensitively
  const key = (file: string) => (/^[a-z]:|\\/i.test(file) ? parent(file).toLowerCase() : parent(file))
  const shared = key(files[0]!)
  if (shared === key(source) || files.some(file => key(file) !== shared)) return undefined
  return files[0]!.slice(0, files[0]!.length - fileName(files[0]!).length - 1)
}

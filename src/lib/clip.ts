import {formatDuration} from './format.js'

/** A part of a video to save instead of all of it: seconds from the start; no end means to the end. */
export type Clip = {start: number; end?: number}

/** "80", "1:20", "1:02:03" or "1:20.5" as seconds; undefined when it isn't a time. */
export function parseTime(text: string): number | undefined {
  const parts = text.trim().split(':')
  if (parts.length > 3) return undefined
  if (!parts.every((part, i) => (i === parts.length - 1 ? /^\d+(\.\d+)?$/ : /^\d+$/).test(part))) return undefined
  const numbers = parts.map(Number)
  // after the first part, minutes and seconds stay under 60
  if (numbers.slice(1).some(n => n >= 60)) return undefined
  return numbers.reduce((total, n) => total * 60 + n, 0)
}

/**
 * The clip between two typed times, `undefined` when both are empty (all of it), or why there is none.
 * An empty start is the beginning, an empty end the end. `duration`, in seconds, when the site gives it.
 */
export function parseClip(from: string, to: string, duration?: number): Clip | {error: string} | undefined {
  if (!from.trim() && !to.trim()) return undefined
  // whole seconds, as the file name (clipLabel) shows them: two clips under a second apart would share a name,
  // and yt-dlp would hand back the first one instead of cutting the second
  const whole = (time: number | undefined) => (time === undefined ? undefined : Math.round(time))
  const start = from.trim() ? whole(parseTime(from)) : 0
  if (start === undefined) return {error: `“${from.trim()}” isn’t a time. Use minutes:seconds, like 1:20.`}
  const end = to.trim() ? whole(parseTime(to)) : undefined
  if (to.trim() && end === undefined) return {error: `“${to.trim()}” isn’t a time. Use minutes:seconds, like 2:05.`}
  if (end !== undefined && end <= start) return {error: 'The end must come after the start.'}
  if (duration && start >= duration) return {error: `The video is only ${formatDuration(duration)} long.`}
  // an end past the video's own end just means to the end
  return end === undefined || (duration && end >= duration) ? {start} : {start, end}
}

/** The clip as it goes into a file name: "clip 1m20s-2m05s", "clip 1m20s-end". Windows allows no colon. */
export function clipLabel(clip: Clip): string {
  const part = (seconds: number) => (formatDuration(seconds) || '0:00').replace(/^(\d+):(\d+):(\d+)$/, '$1h$2m$3s').replace(/^(\d+):(\d+)$/, '$1m$2s')
  return `clip ${part(clip.start)}-${clip.end === undefined ? 'end' : part(clip.end)}`
}

/** A clip from outside the program (a window, a file): kept only if its numbers make sense. */
export function isClip(value: unknown): value is Clip {
  if (typeof value !== 'object' || value === null) return false
  const {start, end} = value as {start?: unknown; end?: unknown}
  if (typeof start !== 'number' || !Number.isFinite(start) || start < 0) return false
  return end === undefined || (typeof end === 'number' && Number.isFinite(end) && end > start)
}

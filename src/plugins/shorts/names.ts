import path from 'node:path'

/** Long enough to read, short enough that the whole path stays well under Windows' 260 characters. */
const MAX_TITLE = 80

/** `Talk [id] 720p.mp4` → `Talk [id] 720p shorts`, beside it. */
export const shortsFolder = (video: string) => path.join(path.dirname(video), `${path.parse(video).name} shorts`)

/** `03 The best moment.mp4`: index from 1, two digits, the title made safe for Windows, macOS and Linux. */
export function clipPath(folder: string, index: number, title: string | undefined): string {
  const number = String(index).padStart(2, '0')
  const clean = (title ?? '')
    .replace(/[<>:"/\\|?*\u0000-\u001f\u007f]/g, ' ')
    .replace(/\s+/g, ' ')
    .trim()
  // cut by code point, so an emoji is never split, and at the last space when there is one
  const chars = [...clean]
  let name = clean
  if (chars.length > MAX_TITLE) {
    const head = chars.slice(0, MAX_TITLE + 1).join('')
    const space = head.lastIndexOf(' ')
    name = space > 0 ? head.slice(0, space) : chars.slice(0, MAX_TITLE).join('')
  }
  // Windows drops trailing dots and spaces silently, so the saved name would differ from the returned one
  name = name.replace(/[. ]+$/, '')
  return path.join(folder, name ? `${number} ${name}.mp4` : `${number}.mp4`)
}

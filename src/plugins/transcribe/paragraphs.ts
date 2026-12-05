/** A pause this long starts a new paragraph. */
export const PAUSE_MS = 1500
/** Past this many characters, a paragraph ends at the next sentence end even without a pause. */
const LONG = 600

type Cue = {start: number; end: number; text: string}

const ms = (time: string) => {
  const [h, m, s, milli] = time.split(/[:,.]/).map(Number)
  return ((h! * 60 + m!) * 60 + s!) * 1000 + milli!
}

/** The cues of an .srt file, in order, with their text on one line. */
export function parseSrt(srt: string): Cue[] {
  return srt
    .replace(/\r/g, '')
    .split(/\n{2,}/)
    .flatMap(block => {
      const lines = block.trim().split('\n')
      const at = lines.findIndex(line => line.includes('-->'))
      if (at < 0) return []
      const [start, end] = lines[at]!.split('-->').map(part => ms(part.trim()))
      const text = lines.slice(at + 1).join(' ').replace(/\s+/g, ' ').trim()
      return text ? [{start: start!, end: end!, text}] : []
    })
}

// Chinese, Japanese and Korean text is written without spaces between words
const NO_SPACE = /[　-ヿ㐀-鿿豈-﫿＀-￯]/
const SENTENCE_END = /[.!?…。！？]["'”’)\]]*$/

/** How far a silence's end may sit from a cue's start and still be the pause before it. */
const NEAR_MS = 1000

/** ffmpeg's silencedetect line ("silence_end: 16.46 | silence_duration: 3.9") as the end in ms. */
export function parseSilenceEnd(line: string): number | undefined {
  const match = /silence_end:\s*([\d.]+)/.exec(line)
  return match ? Math.round(Number(match[1]) * 1000) : undefined
}

/**
 * The transcript as running text: cues joined into sentences, a new paragraph at each long pause,
 * or at a sentence end once a paragraph runs long. whisper.cpp's cues run back to back, folding a
 * pause into the cue before it, so the pauses come from `pauseEnds`: where each long silence ends, in ms.
 */
export function toParagraphs(srt: string, pauseEnds: readonly number[] = []): string {
  const paragraphs: string[] = []
  let current = ''
  let lastEnd = -Infinity
  for (const cue of parseSrt(srt)) {
    const pause = cue.start - lastEnd >= PAUSE_MS || pauseEnds.some(end => Math.abs(cue.start - end) <= NEAR_MS)
    const long = current.length >= LONG && SENTENCE_END.test(current)
    if (current && (pause || long)) {
      paragraphs.push(current)
      current = ''
    }
    const joint = !current || (NO_SPACE.test(current.at(-1)!) && NO_SPACE.test(cue.text[0]!)) ? '' : ' '
    current += joint + cue.text
    lastEnd = cue.end
  }
  if (current) paragraphs.push(current)
  return paragraphs.length ? `${paragraphs.join('\n\n')}\n` : ''
}

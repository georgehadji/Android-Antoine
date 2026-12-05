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

/** The shortest silence ffmpeg reports; pauses (PAUSE_MS) and the song test both read from these. */
export const SILENCE_MS = 500
/** Fewer silences a minute than this is a song: songs gave 0.2–4 a minute in tests, speech 11–18. */
const SONG_SILENCES_PER_MIN = 6

type Silence = {end: number; duration: number}

/** ffmpeg's silencedetect line ("silence_end: 16.46 | silence_duration: 3.9") as its end and length in ms. */
export function parseSilence(line: string): Silence | undefined {
  const match = /silence_end:\s*([\d.]+)\s*\|\s*silence_duration:\s*([\d.]+)/.exec(line)
  return match ? {end: Math.round(Number(match[1]) * 1000), duration: Math.round(Number(match[2]) * 1000)} : undefined
}

/** ffmpeg's input line ("  Duration: 00:04:03.12, start: 0.000000") as the length in ms. */
export function parseDuration(line: string): number | undefined {
  const match = /Duration:\s*(\d+):(\d+):([\d.]+)/.exec(line)
  return match ? Math.round(((Number(match[1]) * 60 + Number(match[2])) * 60 + Number(match[3])) * 1000) : undefined
}

/** Whether audio with these silences (of at least SILENCE_MS) sounds like a song: music rarely goes quiet, speech does. */
export function isSong(silences: number, durationMs: number): boolean {
  // under a minute there is too little to tell; such clips get paragraphs
  return durationMs >= 60_000 && silences / (durationMs / 60_000) < SONG_SILENCES_PER_MIN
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

// whisper's notes on the sound, not words: [MUSIC], (Chanting). Words between ♪ marks are sung, so they stay.
const SOUND_TAG = /^[[(].*[\])]$|^[♪♫\s]+$/
/** A cue sung slower than this many characters a second ends on a held note or a break: a stanza end. */
const SLOW_CPS = 7
/** Stanzas are at least this many lines, so one slow cue does not split a verse. */
const MIN_STANZA = 4
/** Lines longer than this split at commas into parts of at least MIN_PART characters. */
const LONG_LINE = 40
const MIN_PART = 15

/** One cue's text as lyric lines: a line per sentence, long ones split at commas, capitalised, no closing comma or full stop. */
function lyricLines(text: string): string[] {
  return text
    .replace(/[♪♫]/g, '')
    .split(/(?<=[.!?…])\s+/)
    .flatMap(sentence => {
      if (sentence.length <= LONG_LINE) return [sentence]
      const parts: string[] = []
      for (const piece of sentence.split(/,\s+/)) {
        const last = parts.at(-1)
        if (last !== undefined && last.length < MIN_PART) parts[parts.length - 1] = `${last}, ${piece}`
        else parts.push(piece)
      }
      // a short tail joins the line before it
      if (parts.length > 1 && parts.at(-1)!.length < MIN_PART) {
        const tail = parts.pop()!
        parts[parts.length - 1] += `, ${tail}`
      }
      return parts
    })
    .map(line => line.trim().replace(/[.,;:]+$/, ''))
    .filter(Boolean)
    .map(line => line[0]!.toUpperCase() + line.slice(1))
}

/**
 * A song's transcript as lyrics: a line per sung phrase, a blank line between stanzas. A stanza ends at a
 * sound tag ([MUSIC]), at a long pause (`pauseEnds`, as in toParagraphs), or after a slowly sung cue.
 */
export function toLyrics(srt: string, pauseEnds: readonly number[] = []): string {
  const cues = parseSrt(srt)
  // shortcut: whisper often hears a lone "you" in the quiet after the music; drop it only as the last cue
  if (/^you\.?$/i.test(cues.at(-1)?.text ?? '')) cues.pop()
  const stanzas: string[][] = [[]]
  const breakStanza = () => {
    if (stanzas.at(-1)!.length) stanzas.push([])
  }
  for (const cue of cues) {
    if (SOUND_TAG.test(cue.text)) {
      breakStanza()
      continue
    }
    if (pauseEnds.some(end => Math.abs(cue.start - end) <= NEAR_MS)) breakStanza()
    const stanza = stanzas.at(-1)!
    stanza.push(...lyricLines(cue.text))
    const seconds = (cue.end - cue.start) / 1000
    if (stanza.length >= MIN_STANZA && seconds > 0 && cue.text.length / seconds < SLOW_CPS) breakStanza()
  }
  const text = stanzas.filter(stanza => stanza.length).map(stanza => stanza.join('\n')).join('\n\n')
  return text ? `${text}\n` : ''
}

import assert from 'node:assert/strict'
import test from 'node:test'
import {parseSilenceEnd, parseSrt, toParagraphs} from './paragraphs.js'

/** An .srt from [start s, end s, text] cues, the way whisper.cpp writes it. */
const srt = (cues: [number, number, string][], eol = '\n') => {
  const time = (s: number) => new Date(s * 1000).toISOString().slice(11, 23).replace('.', ',')
  return cues.map(([start, end, text], i) => [i + 1, `${time(start)} --> ${time(end)}`, ` ${text}`, ''].join(eol)).join(eol)
}

test('cues become running text; a long pause starts a new paragraph', () => {
  const text = toParagraphs(
    srt([
      [0, 2.5, 'So today we are'],
      [2.5, 5, 'going to look at elephants.'],
      [5.2, 8, 'They have long trunks.'],
      [10, 12, 'Now, a second point.'],
    ]),
  )
  assert.equal(text, 'So today we are going to look at elephants. They have long trunks.\n\nNow, a second point.\n')
})

test('a pause folded into the cue before it still breaks the paragraph, from where the silence ends', () => {
  // whisper.cpp's cues run back to back: the 3 s pause sits inside the second cue
  const cues: [number, number, string][] = [
    [0, 3.3, 'Today we talk about elephants.'],
    [3.3, 8.6, 'They eat for most of the day.'],
    [8.6, 11, 'Now, their trunks.'],
  ]
  assert.equal(toParagraphs(srt(cues)), 'Today we talk about elephants. They eat for most of the day. Now, their trunks.\n')
  assert.equal(
    toParagraphs(srt(cues), [8_520]),
    'Today we talk about elephants. They eat for most of the day.\n\nNow, their trunks.\n',
  )
  assert.equal(parseSilenceEnd('[Parsed_silencedetect_0 @ 0x1] silence_end: 16.460181 | silence_duration: 3.898639'), 16_460)
  assert.equal(parseSilenceEnd('[Parsed_silencedetect_0 @ 0x1] silence_start: 12.56'), undefined)
})

test('a long stretch without pauses breaks at a sentence end, never mid-sentence', () => {
  const cues: [number, number, string][] = []
  for (let i = 0; i < 40; i++) cues.push([i * 2, i * 2 + 2, i % 2 ? 'and it ends here.' : 'This sentence starts here'])
  const paragraphs = toParagraphs(srt(cues)).trimEnd().split('\n\n')
  assert.ok(paragraphs.length > 1)
  for (const paragraph of paragraphs) assert.match(paragraph, /^This sentence starts here .*ends here\.$/)
})

test('Windows line ends, multi-line cues and blank cues are handled', () => {
  const file = '1\r\n00:00:00,000 --> 00:00:01,000\r\n first line\r\n second line\r\n\r\n2\r\n00:00:01,000 --> 00:00:02,000\r\n   \r\n\r\n'
  assert.deepEqual(parseSrt(file), [{start: 0, end: 1000, text: 'first line second line'}])
  assert.equal(toParagraphs(file), 'first line second line\n')
})

test('Chinese and Japanese cues join without a space', () => {
  assert.equal(toParagraphs(srt([[0, 1, '今日は'], [1, 2, 'いい天気です。']])), '今日はいい天気です。\n')
})

test('an empty transcript gives an empty file', () => {
  assert.equal(toParagraphs(''), '')
})

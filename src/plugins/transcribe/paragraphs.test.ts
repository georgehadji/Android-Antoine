import assert from 'node:assert/strict'
import test from 'node:test'
import {isSong, parseDuration, parseSilence, parseSrt, toLyrics, toParagraphs} from './paragraphs.js'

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
  assert.deepEqual(parseSilence('[Parsed_silencedetect_0 @ 0x1] silence_end: 16.460181 | silence_duration: 3.898639'), {
    end: 16_460,
    duration: 3_899,
  })
  assert.equal(parseSilence('[Parsed_silencedetect_0 @ 0x1] silence_start: 12.56'), undefined)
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

test('a song is audio that rarely goes quiet, with words that repeat', () => {
  assert.equal(parseDuration('  Duration: 00:04:03.12, start: 0.000000, bitrate: 256 kb/s'), 243_120)
  assert.equal(parseDuration('Stream #0:0: Audio: pcm_s16le'), undefined)
  const sung = srt([
    [0, 5, 'Oh, it is what you do to me.'],
    [5, 10, 'Times Square can shine as bright as you.'],
    [10, 15, 'Oh, it is what you do to me.'],
  ])
  const talk = srt([
    [0, 5, 'The five-step process: first, make your requirements less dumb.'],
    [5, 10, 'Second, try very hard to delete the part or process.'],
  ])
  // songs gave 0.2-4 silences a minute, speech 11-18
  assert.equal(isSong(2, 243_000, sung), true)
  assert.equal(isSong(18, 269_000, sung), true)
  assert.equal(isSong(101, 555_000, sung), false)
  // talk over a music bed goes as rarely quiet as a song, but doesn't repeat itself
  assert.equal(isSong(0, 249_000, talk), false)
  // under a minute is too short to tell
  assert.equal(isSong(0, 45_000, sung), false)
})

test('stanzas follow the repeats: a chorus is its own stanza, and a verse starts where the song’s opening comes back', () => {
  const lyrics = toLyrics(
    srt([
      [0, 4, 'Hey there, Delilah, what is it like in New York City?'],
      [4, 8, 'I am a thousand miles away.'],
      [8, 12, 'Oh, it is what you do to me.'],
      [12, 16, 'Oh, it is what you do to me.'],
      [16, 20, 'Hey there, Delilah, I have got so much left to say.'],
      [20, 24, 'If every simple song I wrote to you.'],
      [24, 28, 'Oh, it is what you do to me.'],
      [28, 32, 'Oh, it is what you do to me.'],
    ]),
  )
  assert.equal(
    lyrics,
    [
      'Hey there, Delilah',
      'What is it like in New York City?',
      'I am a thousand miles away',
      '',
      'Oh, it is what you do to me',
      'Oh, it is what you do to me',
      '',
      'Hey there, Delilah',
      'I have got so much left to say',
      'If every simple song I wrote to you',
      '',
      'Oh, it is what you do to me',
      'Oh, it is what you do to me',
      '',
    ].join('\n'),
  )
})

test('a song becomes lyrics: a line per phrase, stanzas at sound tags and held notes', () => {
  const lyrics = toLyrics(
    srt([
      [0, 10, '[MUSIC]'],
      [10, 14, "Hey there, Delilah, what's it like in New York City?"],
      [14, 21, "I'm a thousand miles away, but girl, tonight you look so pretty as you do."],
      [21, 25, 'Times Square can shine as bright as you.'],
      [25, 28, "I swear it's true."],
      [28, 33, "Oh, it's what you do to me, oh, it's what you do to me."],
      [33, 35, '♪ la la ♪'],
      [35, 40, 'you'],
    ]),
  )
  assert.equal(
    lyrics,
    [
      'Hey there, Delilah',
      "What's it like in New York City?",
      "I'm a thousand miles away",
      'But girl, tonight you look so pretty as you do',
      'Times Square can shine as bright as you',
      "I swear it's true",
      '',
      "Oh, it's what you do to me",
      "Oh, it's what you do to me",
      'La la',
      '',
    ].join('\n'),
  )
  assert.equal(toLyrics(srt([[0, 5, '[MUSIC]']])), '')
})

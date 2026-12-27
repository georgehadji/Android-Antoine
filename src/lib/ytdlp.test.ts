import assert from 'node:assert/strict'
import os from 'node:os'
import path from 'node:path'
import test from 'node:test'
import {fixture} from './fixture-for-test.js'
import {
  BEST_CHOICE,
  BOT_CHECK_MESSAGE,
  buildChoices,
  cleanYtDlpError,
  downloadArgs,
  ffmpegBytes,
  isBotCheck,
  isExpiredLinkError,
  newParseState,
  parseDownloadLine,
  type DownloadChoice,
  type DownloadOptions,
  type VideoInfo,
} from './ytdlp.js'

for (const c of fixture<{cases: {name: string; info: VideoInfo; choices: DownloadChoice[]}[]}>('choices.json').cases) {
  test(`buildChoices: ${c.name}`, () => assert.deepEqual(buildChoices(c.info), c.choices))
}

type ArgsCase = {name: string; opts: Omit<DownloadOptions, 'ytdlp'>; has?: string[][]; hasNot?: string[]; output?: string}

/** Whether `run` appears in `args` as arguments next to each other. */
const hasRun = (args: string[], run: string[]) => args.some((_, i) => run.every((value, j) => args[i + j] === value))

for (const c of fixture<{cases: ArgsCase[]}>('download-args.json').cases) {
  test(`downloadArgs: ${c.name}`, () => {
    // the fixtures write folders the POSIX way; on Windows path.join answers with backslashes
    const args = downloadArgs({ytdlp: 'yt-dlp', ...c.opts}).map(arg => arg.replaceAll('\\', '/'))
    for (const run of c.has ?? []) assert.ok(hasRun(args, run), `missing: ${run.join(' ')}`)
    for (const flag of c.hasNot ?? []) assert.equal(args.includes(flag), false, flag)
    if (c.output) assert.equal(args[args.indexOf('-o') + 1], c.output)
  })
}

test('a subtitles-only run (prints no final path) reports the .srt', () => {
  const state = newParseState()
  parseDownloadLine(state, '[info] abc: Downloading 1 format(s): 401+251')
  assert.equal(parseDownloadLine(state, '[info] Writing video subtitles to: /out/t [abc].en.vtt'), undefined)
  assert.equal(state.filepath, '/out/t [abc].en.srt')
  assert.equal(state.totalParts, 1)
  assert.deepEqual(state.destinations, ['/out/t [abc].en.vtt', '/out/t [abc].en.srt'])
  const native = newParseState()
  parseDownloadLine(native, '[info] Writing video subtitles to: /out/t [abc].en.srt')
  assert.deepEqual(native.destinations, ['/out/t [abc].en.srt'])
})

test('parseDownloadLine: progress lines, with NA fields and the next file resetting the counter', () => {
  const state = newParseState()
  assert.equal(parseDownloadLine(state, '[info] abc: Downloading 1 format(s): 137+140'), undefined)
  assert.equal(state.totalParts, 2)

  const first = parseDownloadLine(state, 'ANTOINE|500|1000|NA|250.5|4')
  assert.deepEqual(first, {
    kind: 'progress',
    progress: {downloadedBytes: 500, totalBytes: 1000, speed: 250.5, eta: 4, part: 0, totalParts: 2},
  })
  // audio file starts: byte counter drops, estimate used when total is NA
  const next = parseDownloadLine(state, 'ANTOINE|10|NA|900|NA|NA')
  assert.equal(next?.kind === 'progress' && next.progress.part, 1)
  assert.equal(next?.kind === 'progress' && next.progress.totalBytes, 900)
})

test('parseDownloadLine: each video of a playlist counts its files from the first again', () => {
  const state = newParseState()
  const parts = ['one', 'two'].flatMap(id => {
    parseDownloadLine(state, `[info] ${id}: Downloading 1 format(s): 137+140`)
    return ['ANTOINE|10|1000|NA|1|1', 'ANTOINE|1000|1000|NA|1|1', 'ANTOINE|10|90|NA|1|1'].map(line => {
      const event = parseDownloadLine(state, line)
      return event?.kind === 'progress' && event.progress.part
    })
  })
  assert.deepEqual(parts, [0, 0, 1, 0, 0, 1])
})

test('parseDownloadLine: destinations, processing and the final path', () => {
  const state = newParseState()
  const abs = path.join(os.tmpdir(), 'v [id] 240p.mp4')
  assert.equal(parseDownloadLine(state, '[download] Destination: /tmp/a.f137.mp4'), undefined)
  assert.deepEqual(parseDownloadLine(state, '[Merger] Merging formats into "/tmp/a.mp4"'), {kind: 'processing'})
  assert.deepEqual(parseDownloadLine(state, '[ExtractAudio] Destination: /tmp/a.mp3'), {kind: 'processing'})
  assert.deepEqual(state.destinations, ['/tmp/a.f137.mp4', '/tmp/a.mp4', '/tmp/a.mp3'])
  assert.equal(parseDownloadLine(state, ''), undefined)
  assert.deepEqual(parseDownloadLine(state, abs), {kind: 'file', filepath: abs})
  assert.deepEqual(state.filepaths, [abs])
  assert.equal(state.filepath, abs)
})

test('parseDownloadLine tracks the run phase so silence limits fit what yt-dlp is doing', () => {
  const state = newParseState()
  assert.equal(state.phase, 'preparing')
  parseDownloadLine(state, '[download] Destination: /tmp/a.f137.mp4')
  assert.equal(state.phase, 'downloading')
  parseDownloadLine(state, '[FixupM3u8] Fixing MPEG-TS in MP4 container')
  assert.equal(state.phase, 'processing')
  parseDownloadLine(state, 'ANTOINE|1|2|NA|NA|NA')
  assert.equal(state.phase, 'downloading')
  assert.deepEqual(parseDownloadLine(state, '[Merger] Merging formats into "/tmp/a.mp4"'), {kind: 'processing'})
  assert.equal(state.phase, 'processing')
})

const errors = fixture<{
  botCheckMessage: string
  cases: {name: string; stderr: string; failure: 'BotCheck' | 'ExpiredLink' | 'Tool'; message: string}[]
}>('errors.json')

test('the bot check message is the one the fixtures name', () => {
  assert.equal(BOT_CHECK_MESSAGE, errors.botCheckMessage)
})

for (const c of errors.cases) {
  test(`a yt-dlp error: ${c.name}`, () => {
    const message = cleanYtDlpError(c.stderr)
    assert.equal(message, c.message)
    assert.doesNotMatch(message, /[\x1b\x07]/)
    assert.equal(isBotCheck(new Error(message)), c.failure === 'BotCheck')
    assert.equal(isExpiredLinkError(new Error(message)), c.failure === 'ExpiredLink')
  })
}

test('only an Error counts as an expired link', () => {
  assert.equal(isExpiredLinkError('HTTP Error 403'), false)
})

// the desktop signs in with a browser's cookies; the Android app has its own way, so this is no shared case
test('the sign-in browser goes to yt-dlp as --cookies-from-browser, and nothing is added without one', () => {
  const opts = {ytdlp: 'yt-dlp', url: 'https://youtu.be/abc', choice: BEST_CHOICE, outDir: os.tmpdir()}
  const args = downloadArgs({...opts, cookiesFromBrowser: 'firefox'})
  const at = args.indexOf('--cookies-from-browser')
  assert.deepEqual(args.slice(at, at + 2), ['--cookies-from-browser', 'firefox'])
  assert.equal(downloadArgs(opts).includes('--cookies-from-browser'), false)
})

test("ffmpegBytes reads the last size from ffmpeg's status lines", () => {
  assert.equal(ffmpegBytes('frame=  120 fps=60 size=     256KiB time=00:00:04.00\rframe=  240 fps=60 size=     768KiB time=00:00:08.00'), 768 * 1024)
  assert.equal(ffmpegBytes('size=    1536kB time=00:00:30.00 bitrate= 419.4kbits/s'), 1536 * 1024)
  assert.equal(ffmpegBytes('[youtube] abc: Downloading webpage'), undefined)
})

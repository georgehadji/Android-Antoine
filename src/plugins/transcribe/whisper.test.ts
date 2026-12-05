import assert from 'node:assert/strict'
import cp from 'node:child_process'
import fs from 'node:fs'
import {syncBuiltinESMExports} from 'node:module'
import os from 'node:os'
import path from 'node:path'
import test from 'node:test'

// stand-in for ffmpeg and whisper-cli: ffmpeg writes its last argument; whisper-cli reports
// progress on stderr and writes <-of>.txt/.srt, or fails the way FAKE_WHISPER says
const dir = fs.mkdtempSync(path.join(os.tmpdir(), 'antoine-whisper-test-'))
test.after(() => fs.rmSync(dir, {recursive: true, force: true}))
const fake = path.join(dir, 'fake-tool.cjs')
fs.writeFileSync(
  fake,
  `const fs = require('fs'), args = process.argv.slice(2), of = args.indexOf('-of')\n` +
    `if (args.includes('null')) { console.error('[silencedetect @ 0] silence_end: 1.05 | silence_duration: 2'); process.exit(0) }\n` +
    `if (of < 0 && process.env.FAKE_FFMPEG === 'silent') { console.error("Stream map '' matches no streams."); console.error('Error opening output files: Invalid argument'); process.exit(1) }\n` +
    `if (of < 0) { fs.writeFileSync(args.at(-1), 'wav'); process.exit(0) }\n` +
    `if (process.env.FAKE_WHISPER === 'fail') { console.error('whisper_init: failed to load model'); process.exit(3) }\n` +
    `console.error('whisper_print_progress_callback: progress =  50%')\n` +
    `console.error('whisper_print_progress_callback: progress = 100%')\n` +
    `fs.writeFileSync(args[of + 1] + '.srt', '1\\n00:00:00,000 --> 00:00:01,000\\n hello\\n\\n2\\n00:00:01,000 --> 00:00:02,000\\n world.\\n')\n`,
)

const calls: {cmd: string; args: string[]}[] = []
const realSpawn = cp.spawn
cp.spawn = ((cmd: string, args: string[], opts: never) => {
  calls.push({cmd, args})
  return realSpawn(process.execPath, [fake, ...args], opts)
}) as typeof cp.spawn
syncBuiltinESMExports()
const {parseProgress, transcribe, transcriptPaths} = await import('./whisper.js')

const whisper = {cli: 'whisper-cli', model: path.join(dir, 'ggml-base.bin')}
const workDirs = () => fs.readdirSync(os.tmpdir()).filter(name => name.startsWith('antoine-whisper-') && !name.includes('test'))

test('parseProgress reads whisper-cli’s -pp lines and nothing else', () => {
  assert.equal(parseProgress('whisper_print_progress_callback: progress =   5%'), 5)
  assert.equal(parseProgress('whisper_print_progress_callback: progress = 100%'), 100)
  assert.equal(parseProgress('[00:00:00.000 --> 00:00:02.000]  progress report'), undefined)
})

test('transcript files sit beside the media, named after it', () => {
  assert.deepEqual(transcriptPaths(path.join('out', 'Talk [id] 720p.mp4')), {
    txt: path.join('out', 'Talk [id] 720p.txt'),
    srt: path.join('out', 'Talk [id] 720p.srt'),
  })
})

test('transcribe converts with ffmpeg, runs whisper-cli on the WAV, and copies both files beside the media', async () => {
  const before = workDirs()
  const media = path.join(dir, 'clip.mp3')
  fs.writeFileSync(media, 'mp3')
  const progress: number[] = []
  const result = await transcribe({whisper, ffmpeg: 'ffmpeg-static', file: media}, percent => progress.push(percent))

  assert.deepEqual(result, transcriptPaths(media))
  // the silence ending at 1.05 s is the pause before the second cue
  assert.equal(fs.readFileSync(result.txt, 'utf8'), 'hello\n\nworld.\n')
  assert.deepEqual(progress, [50, 100])
  const [ffmpeg, cli, silence] = calls.slice(-3)
  assert.ok(silence!.args.some(arg => arg.startsWith('silencedetect=')))
  assert.equal(ffmpeg!.cmd, 'ffmpeg-static')
  assert.ok(ffmpeg!.args.includes(media) && ffmpeg!.args.includes('16000'))
  assert.equal(cli!.cmd, 'whisper-cli')
  assert.deepEqual(cli!.args.slice(0, 2), ['-m', whisper.model])
  assert.ok(cli!.args.includes('auto') && cli!.args.includes('-osrt'))
  assert.deepEqual(workDirs(), before, 'the temp folder is removed')
})

test('a whisper failure reports its last stderr line and leaves no temp folder', async () => {
  const before = workDirs()
  process.env.FAKE_WHISPER = 'fail'
  try {
    await assert.rejects(transcribe({whisper, file: path.join(dir, 'clip.mp3')}, () => {}), /failed to load model/)
  } finally {
    delete process.env.FAKE_WHISPER
  }
  assert.deepEqual(workDirs(), before)
})

test('a file with no sound says so, not ffmpeg’s option error', async () => {
  const before = workDirs()
  process.env.FAKE_FFMPEG = 'silent'
  try {
    await assert.rejects(transcribe({whisper, file: path.join(dir, 'silent.mp4')}, () => {}), {
      message: 'This file has no sound to transcribe.',
    })
  } finally {
    delete process.env.FAKE_FFMPEG
  }
  assert.deepEqual(workDirs(), before)
})

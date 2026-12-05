import assert from 'node:assert/strict'
import cp from 'node:child_process'
import fs from 'node:fs'
import http from 'node:http'
import type {AddressInfo} from 'node:net'
import {syncBuiltinESMExports} from 'node:module'
import os from 'node:os'
import path from 'node:path'
import test from 'node:test'

// stand-in for ffmpeg: copies the PCM (after -i) to the mp3 path (its last argument)
const dir = fs.mkdtempSync(path.join(os.tmpdir(), 'antoine-voice-test-'))
test.after(() => fs.rmSync(dir, {recursive: true, force: true}))
const fake = path.join(dir, 'fake-ffmpeg.cjs')
fs.writeFileSync(fake, `const fs = require('fs'), a = process.argv.slice(2)\nfs.copyFileSync(a[a.indexOf('-i') + 1], a.at(-1))\n`)

const calls: {cmd: string; args: string[]}[] = []
const realSpawn = cp.spawn
cp.spawn = ((cmd: string, args: string[], opts: never) => {
  calls.push({cmd, args})
  if (cmd === 'missing-ffmpeg') return realSpawn('antoine-no-such-tool', args, opts)
  return realSpawn(process.execPath, [fake, ...args], opts)
}) as typeof cp.spawn
syncBuiltinESMExports()
const {readAloud, voicePath} = await import('./speak.js')

// a fake Voicebox: speech is the input text's bytes, so the output shows the order of the pieces
let mode: 'ok' | 'error' | 'hang' = 'ok'
const inputs: string[] = []
const server = http.createServer((req, res) => {
  if (req.url === '/health') return void res.end('{"status":"healthy"}')
  let body = ''
  req.on('data', chunk => (body += chunk))
  req.on('end', () => {
    const {input} = JSON.parse(body) as {input: string}
    inputs.push(input)
    if (mode === 'error') {
      res.writeHead(400, {'Content-Type': 'application/json'})
      return void res.end(JSON.stringify({error: {message: 'No voice profile set'}}))
    }
    if (mode === 'hang') return
    res.end(Buffer.from(input))
  })
})
await new Promise<void>(resolve => server.listen(0, '127.0.0.1', resolve))
test.after(() => server.close())
const baseUrl = `http://127.0.0.1:${(server.address() as AddressInfo).port}`

const workDirs = () => fs.readdirSync(os.tmpdir()).filter(name => name.startsWith('antoine-voice-') && !name.includes('test'))
const transcript = (text: string) => {
  const file = path.join(dir, 'Talk.txt')
  fs.writeFileSync(file, text)
  return file
}

test('the voice file sits beside the text, never over the downloaded audio', () => {
  assert.equal(voicePath(path.join('out', 'Talk [id].txt')), path.join('out', 'Talk [id].voice.mp3'))
})

test('readAloud speaks every piece in order and encodes them into one mp3', async () => {
  const before = workDirs()
  inputs.length = 0
  const text = `${'a'.repeat(6000)}. ${'b'.repeat(6000)}. ${'c'.repeat(100)}.`
  const progress: number[] = []
  const mp3 = await readAloud({file: transcript(text), ffmpeg: 'ffmpeg-static', baseUrl}, percent => progress.push(percent), new AbortController().signal)

  assert.equal(mp3, voicePath(path.join(dir, 'Talk.txt')))
  assert.equal(inputs.length, 2)
  // the first piece is 6001 characters: its odd last byte is dropped, so later samples stay aligned
  assert.equal(fs.readFileSync(mp3, 'utf8'), inputs.map(input => (input.length % 2 ? input.slice(0, -1) : input)).join(''))
  assert.equal(progress.at(-1), 100)
  assert.ok(progress[0]! < 100)
  const ffmpeg = calls.at(-1)!
  assert.equal(ffmpeg.cmd, 'ffmpeg-static')
  assert.ok(ffmpeg.args.includes('s16le') && ffmpeg.args.includes('24000'))
  assert.deepEqual(workDirs(), before, 'the temp folder is removed')
})

test('Voicebox’s own error is passed on', async () => {
  mode = 'error'
  try {
    await assert.rejects(readAloud({file: transcript('Hi.'), baseUrl}, () => {}, new AbortController().signal), /^Error: Voicebox: No voice profile set$/)
  } finally {
    mode = 'ok'
  }
})

test('Voicebox not running says how to start it', async () => {
  await assert.rejects(readAloud({file: transcript('Hi.'), baseUrl: 'http://127.0.0.1:1'}, () => {}, new AbortController().signal), /needs the Voicebox app running/)
})

test('empty text and missing ffmpeg say so', async () => {
  await assert.rejects(readAloud({file: transcript('  \n '), baseUrl}, () => {}, new AbortController().signal), /no text to read aloud/)
  await assert.rejects(readAloud({file: transcript('Hi.'), ffmpeg: 'missing-ffmpeg', baseUrl}, () => {}, new AbortController().signal), /needs ffmpeg/)
})

test('cancelling stops the request and leaves no temp folder', async () => {
  const before = workDirs()
  const earlier = voicePath(path.join(dir, 'Talk.txt'))
  fs.writeFileSync(earlier, 'earlier reading')
  mode = 'hang'
  const abort = new AbortController()
  try {
    const run = readAloud({file: transcript('Hi.'), baseUrl}, () => {}, abort.signal)
    setTimeout(() => abort.abort(), 100)
    await assert.rejects(run, /Reading aloud cancelled/)
  } finally {
    mode = 'ok'
  }
  assert.deepEqual(workDirs(), before)
  assert.equal(fs.readFileSync(earlier, 'utf8'), 'earlier reading', 'an earlier file is left alone')
})

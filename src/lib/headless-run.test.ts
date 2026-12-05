import assert from 'node:assert/strict'
import cp from 'node:child_process'
import fs from 'node:fs'
import {syncBuiltinESMExports} from 'node:module'
import os from 'node:os'
import path from 'node:path'
import test from 'node:test'
import type {FileAction} from '../plugins/types.js'

// stand-in for yt-dlp (and for the ffmpeg probe): $MODE picks what the download does
//   ok       prints one saved file, exits 0
//   fail     prints an ERROR line, exits 1
//   partial  one video lands, the next fails: prints its path and an ERROR line, exits 1
//   hang     starts a file and never finishes, so a test can cancel it
const dir = fs.mkdtempSync(path.join(os.tmpdir(), 'antoine-headless-'))
const saved = path.join(dir, 'video.mp4')
const half = path.join(dir, 'half.mp4')
const fake = path.join(dir, 'fake-ytdlp.cjs')
fs.writeFileSync(
  fake,
  `const fs = require('fs')\n` +
    `const args = process.argv.slice(2)\n` +
    `if (args.includes('--version') || args.includes('-version')) { console.log(new Date().toISOString().slice(0, 10).replaceAll('-', '.')); process.exit(0) }\n` +
    `const mode = process.env.MODE\n` +
    `if (mode === 'hang') {\n` +
    `  console.log('[download] Destination: ' + ${JSON.stringify(half)})\n` +
    `  fs.writeFileSync(${JSON.stringify(half + '.part')}, 'half a video')\n` +
    `  setInterval(() => {}, 1000)\n` +
    `} else {\n` +
    `  if (mode !== 'fail') { fs.writeFileSync(${JSON.stringify(saved)}, 'video'); console.log(${JSON.stringify(saved)}) }\n` +
    `  if (mode !== 'ok') { console.error('ERROR: [site] id: boom'); process.exit(1) }\n` +
    `}\n`,
)

const realSpawn = cp.spawn
cp.spawn = ((cmd: string, args: string[], opts: never) =>
  cmd === 'taskkill' ? realSpawn(cmd, args, opts) : realSpawn(process.execPath, [fake, ...args], opts)) as typeof cp.spawn
syncBuiltinESMExports()
const {runHeadless} = await import('./headless.js')

async function run(
  mode: string,
  playlist = false,
  signal = new AbortController().signal,
  extra: {actions?: string[]; registry?: FileAction[]; isTTY?: boolean} = {},
) {
  process.env.MODE = mode
  fs.rmSync(saved, {force: true})
  const out: string[] = []
  let err = ''
  const code = await runHeadless(
    {url: 'https://example.test/v', audio: false, playlist, outDir: dir, actions: extra.actions},
    {out: line => out.push(line), err: text => (err += text), isTTY: extra.isTTY ?? false},
    signal,
    extra.registry,
  )
  return {code, out, err}
}

/** A plugin action that reports a setup step and two percents, and writes a .txt. */
const fakeAction = (appliesTo: (file: string) => boolean): FileAction => ({
  id: 'notes',
  label: 'Notes',
  icon: 'file',
  help: 'write notes',
  appliesTo,
  run: async (file, _tools, onStatus) => {
    onStatus('first notes: fetching the tool…')
    onStatus('noting… 50%')
    onStatus('noting… 100%')
    return [`${file}.txt`]
  },
})

test('a finished download exits 0 and prints exactly the saved path', async () => {
  const {code, out, err} = await run('ok')
  assert.equal(code, 0)
  assert.deepEqual(out, [saved])
  assert.equal(err, '')
})

test('a failed download exits 1 with a "antoine:" message and prints no path', async () => {
  const {code, out, err} = await run('fail')
  assert.equal(code, 1)
  assert.deepEqual(out, [])
  assert.match(err, /^antoine: id: boom\n$/)
})

test('a playlist where one video fails exits 1 but still prints the finished files', async () => {
  const {code, out, err} = await run('partial', true)
  assert.equal(code, 1)
  assert.deepEqual(out, [saved])
  assert.match(err, /^antoine: id: boom\n$/)
})

test('an unknown action fails before anything is downloaded', async () => {
  const {code, out, err} = await run('ok', false, undefined, {actions: ['nope'], registry: [fakeAction(() => true)]})
  assert.equal(code, 1)
  assert.deepEqual(out, [])
  assert.equal(fs.existsSync(saved), false)
  assert.match(err, /^antoine: unknown action “nope”\n$/)
})

test('an action prints what it wrote; a log gets each step once, never a percent', async () => {
  const {code, out, err} = await run('ok', false, undefined, {actions: ['notes'], registry: [fakeAction(() => true)]})
  assert.equal(code, 0)
  assert.deepEqual(out, [saved, `${saved}.txt`])
  assert.equal(err, 'first notes: fetching the tool…\n')
})

test('on a terminal each step keeps its line and only the percent is redrawn', async () => {
  const {err} = await run('ok', false, undefined, {actions: ['notes'], registry: [fakeAction(() => true)], isTTY: true})
  assert.equal(err, '\r\x1b[K\r\x1b[Kfirst notes: fetching the tool…\n\r\x1b[Knoting… 50%\r\x1b[Knoting… 100%\r\x1b[K')
})

test('an action that applies to no saved file says so and exits 1', async () => {
  const {code, out, err} = await run('ok', false, undefined, {actions: ['notes'], registry: [fakeAction(() => false)]})
  assert.equal(code, 1)
  assert.deepEqual(out, [saved])
  assert.match(err, /^antoine: --notes doesn’t apply to this file\n$/)
})

test('a later action takes what an earlier one wrote, in flag order', async () => {
  const speak: FileAction = {
    id: 'speak',
    label: 'Speak',
    icon: 'volume',
    help: 'speak',
    appliesTo: file => file.endsWith('.txt'),
    run: async file => [file.replace(/\.txt$/, '.voice.mp3')],
  }
  const registry = [fakeAction(file => file.endsWith('.mp4')), speak]
  const chained = await run('ok', false, undefined, {actions: ['notes', 'speak'], registry})
  assert.equal(chained.code, 0)
  assert.deepEqual(chained.out, [saved, `${saved}.txt`, `${saved}.voice.mp3`])
  // alone, or before what it needs, it has nothing to work on
  for (const actions of [['speak'], ['speak', 'notes']]) {
    const {code, err} = await run('ok', false, undefined, {actions, registry})
    assert.equal(code, 1, actions.join())
    assert.match(err, /--speak doesn’t apply/)
  }
})

test('cancelling exits 1 and leaves no partial file behind', async () => {
  const controller = new AbortController()
  const running = run('hang', false, controller.signal)
  while (!fs.existsSync(half + '.part')) await new Promise(r => setTimeout(r, 25))
  await new Promise(r => setTimeout(r, 200)) // let the parent read the child's Destination line first
  controller.abort()
  const {code, out, err} = await running
  assert.equal(code, 1)
  assert.deepEqual(out, [])
  assert.match(err, /^antoine: Download cancelled\.\n$/)
  // cleanup is fire-and-forget once the process is really gone
  for (let waited = 0; fs.existsSync(half + '.part') && waited < 3000; waited += 50) await new Promise(r => setTimeout(r, 50))
  assert.equal(fs.existsSync(half + '.part'), false)
  fs.rmSync(dir, {recursive: true, force: true})
})

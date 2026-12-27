import assert from 'node:assert/strict'
import cp from 'node:child_process'
import fs from 'node:fs'
import {syncBuiltinESMExports} from 'node:module'
import os from 'node:os'
import path from 'node:path'
import test from 'node:test'

// stand-in for yt-dlp. CANCEL_MODE=playlist: video 1 is finished and printed, video 2 is
// mid-download. CANCEL_MODE=single: one video, mid-download, nothing finished yet.
const dir = fs.mkdtempSync(path.join(os.tmpdir(), 'antoine-cancel-'))
const done = path.join(dir, 'one.mp4')
const partial = path.join(dir, 'two.mp4')
// what yt-dlp has open while it fetches a video in fragments, and what ffmpeg writes while it merges
const extras = [partial + '.part-Frag4.part', path.join(dir, 'two.temp.mp4')]
// another video's, whose name only starts the same
const other = path.join(dir, 'two.mp4 (1).mp4.part')
const fake = path.join(dir, 'fake-ytdlp.cjs')
fs.writeFileSync(
  fake,
  `const fs = require('fs')\n` +
    `if (process.env.CANCEL_MODE === 'playlist') {\n` +
    `  fs.writeFileSync(${JSON.stringify(done)}, 'finished video')\n` +
    `  console.log('[download] Destination: ' + ${JSON.stringify(done)})\n` +
    `  console.log(${JSON.stringify(done)})\n` +
    `}\n` +
    `console.log('[download] Destination: ' + ${JSON.stringify(partial)})\n` +
    `for (const file of ${JSON.stringify([...extras, other])}) fs.writeFileSync(file, 'half a video')\n` +
    `fs.writeFileSync(${JSON.stringify(partial + '.part')}, 'half a video')\n` +
    `setInterval(() => {}, 1000)\n`,
)

const realSpawn = cp.spawn
cp.spawn = ((cmd: string, args: string[], opts: never) =>
  cmd === 'taskkill' ? realSpawn(cmd, args, opts) : realSpawn(process.execPath, [fake], opts)) as typeof cp.spawn
syncBuiltinESMExports()
const {download, KeepPartials} = await import('./ytdlp.js')

async function cancelMidDownload(mode: 'playlist' | 'single', reason?: unknown) {
  process.env.CANCEL_MODE = mode
  for (const file of [done, partial, partial + '.part']) fs.rmSync(file, {force: true})
  const controller = new AbortController()
  const run = download(
    {ytdlp: 'unused', url: 'https://example.test/v', choice: {args: []} as never, outDir: dir, playlist: mode === 'playlist'},
    {onProgress() {}, onProcessing() {}},
    controller.signal,
  )
  const settled = assert.rejects(run, /Download cancelled/)
  while (!fs.existsSync(partial + '.part')) await new Promise(r => setTimeout(r, 25))
  await new Promise(r => setTimeout(r, 200)) // let the parent read the child's last stdout lines first
  controller.abort(reason)
  // the cancel settles only after cleanup, so an app that quits right away leaves no partials
  await settled
}

test('cancelling a playlist run removes the unfinished video but keeps the finished ones', async () => {
  await cancelMidDownload('playlist')
  assert.equal(fs.existsSync(done), true, 'the finished video must survive a cancel')
  assert.equal(fs.existsSync(partial + '.part'), false, 'the half-written video should be cleaned up')
})

test('a cancel that may be undone keeps the partial file until it is told to remove it', async () => {
  let remove: (() => Promise<unknown>) | undefined
  await cancelMidDownload('single', new KeepPartials(later => ((remove = later), undefined)))
  assert.equal(fs.existsSync(partial + '.part'), true)
  await remove!()
  assert.equal(fs.existsSync(partial + '.part'), false)
})

test('cancelling a single-video run still removes everything it wrote', async () => {
  await cancelMidDownload('single')
  assert.equal(fs.existsSync(partial + '.part'), false)
  assert.equal(fs.existsSync(done), false)
  assert.deepEqual(extras.filter(file => fs.existsSync(file)), [])
  assert.equal(fs.existsSync(other), true, 'a file of another video stays')
  fs.rmSync(dir, {recursive: true, force: true})
})

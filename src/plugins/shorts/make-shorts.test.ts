import assert from 'node:assert/strict'
import fs from 'node:fs'
import http from 'node:http'
import type {AddressInfo} from 'node:net'
import os from 'node:os'
import path from 'node:path'
import test from 'node:test'
import {makeShorts} from './make-shorts.js'

const dir = fs.mkdtempSync(path.join(os.tmpdir(), 'antoine-make-shorts-test-'))
test.after(() => fs.rmSync(dir, {recursive: true, force: true}))

// a fake OpenShorts: a job moves through `statuses`, one per poll; clips are served from /videos/
let statuses: unknown[] = []
let hang: (url: string, method: string) => boolean = () => false
const requests: string[] = []
const server = http.createServer((req, res) => {
  req.resume()
  req.on('end', () => {
    const line = `${req.method} ${req.url}`
    requests.push(line)
    if (hang(req.url!, req.method!)) return
    const json = (value: unknown) => {
      res.writeHead(200, {'Content-Type': 'application/json'})
      res.end(JSON.stringify(value))
    }
    if (req.url === '/openapi.json') return json({})
    if (line === 'POST /api/uploads') return json({upload_id: 'u1', upload_url: '/api/uploads/u1', max_mb: 2048})
    if (req.method === 'PUT' || req.method === 'DELETE') return json({ok: true})
    if (line === 'POST /api/process') return json({job_id: 'j1'})
    if (req.url === '/api/status/j1') return json(statuses.length > 1 ? statuses.shift() : statuses[0])
    if (req.url!.startsWith('/videos/')) return res.end(`bytes of ${req.url}`)
    res.writeHead(404)
    res.end()
  })
})
await new Promise<void>(resolve => server.listen(0, '127.0.0.1', resolve))
test.after(() => {
  server.closeAllConnections()
  server.close()
})
const baseUrl = `http://127.0.0.1:${(server.address() as AddressInfo).port}`

const completed = {
  status: 'completed',
  result: {
    clips: [
      {video_title_for_youtube_short: 'The hook', video_url: '/videos/j1/clip_1.mp4'},
      {video_title_for_youtube_short: 'Why? Because', video_url: '/videos/j1/clip_2.mp4'},
    ],
  },
}
const video = (name: string) => {
  const file = path.join(dir, `${name}.mp4`)
  fs.writeFileSync(file, 'video bytes')
  return file
}
const reset = (next: unknown[]) => {
  statuses = next
  hang = () => false
  requests.length = 0
}
const run = (file: string, statusLog: string[] = [], abort = new AbortController()) =>
  makeShorts({file, baseUrl}, message => statusLog.push(message), abort.signal)
/** Aborts once `ready()` holds, checking every 20 ms. */
const abortWhen = (abort: AbortController, ready: () => boolean) => {
  const timer = setInterval(() => ready() && (abort.abort(), clearInterval(timer)), 20)
}

test('the clips are saved in order, named after their titles, as the statuses follow the phases', async () => {
  reset([{status: 'queued'}, {status: 'processing', logs: ['Transcribing…', 'Processing Clip 1…']}, completed])
  const statusLog: string[] = []
  const clips = await run(video('Talk'), statusLog)

  const folder = path.join(dir, 'Talk shorts')
  assert.deepEqual(clips, [path.join(folder, '01 The hook.mp4'), path.join(folder, '02 Why Because.mp4')])
  assert.equal(fs.readFileSync(clips[0]!, 'utf8'), 'bytes of /videos/j1/clip_1.mp4')
  assert.equal(fs.readFileSync(clips[1]!, 'utf8'), 'bytes of /videos/j1/clip_2.mp4')

  const phases = [...new Set(statusLog.map(line => line.replace(/ \d+%$/, '')))]
  assert.deepEqual(phases, ['making shorts…', 'uploading…', 'waiting for OpenShorts…', 'Processing Clip 1…', 'saving clips…'])
  assert.equal(statusLog.at(-1), 'saving clips… 100%')
})

test('a failed job reports its last log line', async () => {
  reset([{status: 'failed', logs: ['Transcribing…', 'Out of memory']}])
  await assert.rejects(run(video('Failed')), /^Error: OpenShorts couldn’t make shorts: Out of memory$/)
  assert.ok(!fs.existsSync(path.join(dir, 'Failed shorts')))
})

test('clips under 10 seconds are skipped, unless every clip is that short', async () => {
  const clip = (n: number, start: number, end: number) => ({video_title_for_youtube_short: `Clip ${n}`, video_url: `/videos/j1/clip_${n}.mp4`, start, end})
  reset([{status: 'completed', result: {clips: [clip(1, 0, 59), clip(2, 70, 74.6), clip(3, 80, 140)]}}])
  const kept = await run(video('Mixed'))
  assert.deepEqual(kept.map(file => path.basename(file)), ['01 Clip 1.mp4', '02 Clip 3.mp4'])

  reset([{status: 'completed', result: {clips: [clip(1, 0, 4), clip(2, 10, 15)]}}])
  assert.equal((await run(video('AllShort'))).length, 2)
})

test('a job with no clips says so', async () => {
  reset([{status: 'completed', result: {clips: []}}])
  await assert.rejects(run(video('Empty')), /found no moments to clip/)
})

test('Cancel while uploading gives the upload back', async () => {
  reset([completed])
  hang = (_url, method) => method === 'PUT'
  const abort = new AbortController()
  const job = run(video('Up'), [], abort)
  abortWhen(abort, () => requests.some(r => r.startsWith('PUT')))
  await assert.rejects(job, /^Error: Making shorts cancelled\.$/)
  assert.ok(requests.includes('DELETE /api/uploads/u1'))
  assert.ok(!requests.includes('POST /api/process'))
})

test('Cancel while waiting stops polling and says the job may still finish', async () => {
  reset([{status: 'processing'}])
  const abort = new AbortController()
  const job = run(video('Wait'), [], abort)
  abortWhen(abort, () => requests.some(r => r.startsWith('GET /api/status')))
  await assert.rejects(job, /may still finish the job in its own dashboard/)
  const polls = requests.filter(r => r.startsWith('GET /api/status')).length
  await new Promise(resolve => setTimeout(resolve, 2500))
  assert.equal(requests.filter(r => r.startsWith('GET /api/status')).length, polls)
})

test('Cancel while saving removes this run’s clips and the folder it made', async () => {
  reset([completed])
  hang = url => url === '/videos/j1/clip_2.mp4'
  const abort = new AbortController()
  const folder = path.join(dir, 'Save shorts')
  const job = run(video('Save'), [], abort)
  abortWhen(abort, () => fs.existsSync(path.join(folder, '01 The hook.mp4')))
  await assert.rejects(job, /^Error: Making shorts cancelled\.$/)
  assert.ok(!fs.existsSync(folder))
})

test('an existing shorts folder is reused, and what else is in it stays on Cancel', async () => {
  reset([completed])
  hang = url => url === '/videos/j1/clip_2.mp4'
  const folder = path.join(dir, 'Kept shorts')
  fs.mkdirSync(folder)
  fs.writeFileSync(path.join(folder, 'notes.txt'), 'mine')
  const abort = new AbortController()
  const job = run(video('Kept'), [], abort)
  abortWhen(abort, () => fs.existsSync(path.join(folder, '01 The hook.mp4')))
  await assert.rejects(job, /cancelled/)
  assert.deepEqual(fs.readdirSync(folder), ['notes.txt'])
})

import assert from 'node:assert/strict'
import fs from 'node:fs'
import http from 'node:http'
import type {AddressInfo} from 'node:net'
import os from 'node:os'
import path from 'node:path'
import test from 'node:test'
import {download, health, jobStatus, parseStatus, startJob, upload} from './openshorts.js'

const dir = fs.mkdtempSync(path.join(os.tmpdir(), 'antoine-shorts-test-'))
test.after(() => fs.rmSync(dir, {recursive: true, force: true}))

// a fake OpenShorts: each test sets the handler it needs
type Handler = (req: http.IncomingMessage, res: http.ServerResponse, body: Buffer) => void
let handler: Handler = (_req, res) => res.end('{}')
const requests: {method: string; url: string; headers: http.IncomingHttpHeaders; body: Buffer}[] = []
const server = http.createServer((req, res) => {
  const chunks: Buffer[] = []
  req.on('data', chunk => chunks.push(chunk))
  req.on('end', () => {
    const body = Buffer.concat(chunks)
    requests.push({method: req.method!, url: req.url!, headers: req.headers, body})
    handler(req, res, body)
  })
})
await new Promise<void>(resolve => server.listen(0, '127.0.0.1', resolve))
test.after(() => {
  server.closeAllConnections()
  server.close()
})
const base = `http://127.0.0.1:${(server.address() as AddressInfo).port}`
const json = (res: http.ServerResponse, value: unknown, status = 200) => {
  res.writeHead(status, {'Content-Type': 'application/json'})
  res.end(JSON.stringify(value))
}
const signal = () => new AbortController().signal

test('health: answering, not running, and too slow say different things', async () => {
  handler = (_req, res) => json(res, {openapi: '3.1.0'})
  await health(base, signal())
  await assert.rejects(health('http://127.0.0.1:1', signal()), /needs OpenShorts running/)
  handler = () => {}
  await assert.rejects(health(base, signal()), /isn’t answering/)
})

test('upload sends the file’s bytes exactly, with percents up to 100', async () => {
  const file = path.join(dir, 'Talk.mp4')
  const bytes = Buffer.alloc(300_000, 7)
  bytes.write('start', 0)
  fs.writeFileSync(file, bytes)
  requests.length = 0
  handler = (req, res) => {
    if (req.method === 'POST') return json(res, {upload_id: 'u1', upload_url: '/api/uploads/u1', max_mb: 2048, expires_in: 21600})
    json(res, {ok: true})
  }
  const percents: number[] = []
  assert.equal(await upload(base, file, percent => percents.push(percent), signal()), 'u1')

  const [slot, put] = requests
  assert.deepEqual(JSON.parse(slot!.body.toString()), {filename: 'Talk.mp4'})
  assert.equal(put!.method, 'PUT')
  assert.equal(put!.url, '/api/uploads/u1')
  assert.ok(put!.body.equals(bytes))
  assert.equal(put!.headers['content-length'], String(bytes.length))
  assert.equal(percents.at(-1), 100)
  assert.ok(percents.every((percent, i) => i === 0 || percent >= percents[i - 1]!))
})

test('a file over max_mb is refused before any byte is sent, and its slot given back', async () => {
  const file = path.join(dir, 'Big.mp4')
  fs.writeFileSync(file, Buffer.alloc(2 * 1024 * 1024))
  requests.length = 0
  handler = (req, res) => (req.method === 'POST' ? json(res, {upload_id: 'u2', upload_url: '/api/uploads/u2', max_mb: 1}) : json(res, {}))
  await assert.rejects(upload(base, file, () => {}, signal()), /This video is 2\.0 MB; OpenShorts takes at most 1 MB\./)
  assert.deepEqual(
    requests.map(r => `${r.method} ${r.url}`),
    ['POST /api/uploads', 'DELETE /api/uploads/u2'],
  )
})

test('startJob and jobStatus talk to the right routes', async () => {
  requests.length = 0
  handler = (req, res) =>
    req.method === 'POST' ? json(res, {job_id: 'j1'}) : json(res, {status: 'processing', logs: ['Transcribing…', 'Processing Clip 3…']})
  assert.equal(await startJob(base, 'u1', signal()), 'j1')
  assert.deepEqual(JSON.parse(requests[0]!.body.toString()), {upload_id: 'u1', acknowledged: true})
  assert.deepEqual(await jobStatus(base, 'j1', signal()), {state: 'waiting', log: 'Processing Clip 3…'})
  assert.equal(requests[1]!.url, '/api/status/j1')
})

test('parseStatus: every state, relative clip URLs and missing parts', () => {
  for (const status of ['queued', 'processing', 'delivering', 'something-new', undefined]) {
    assert.deepEqual(parseStatus({status}, base), {state: 'waiting'})
  }
  assert.deepEqual(parseStatus({status: 'failed', logs: ['a', 'Out of memory ', '  ']}, base), {state: 'failed', log: 'Out of memory'})
  assert.deepEqual(parseStatus({status: 'completed'}, base), {state: 'done', clips: []})
  assert.deepEqual(parseStatus({status: 'completed', result: null}, base), {state: 'done', clips: []})
  assert.deepEqual(
    parseStatus(
      {
        status: 'completed',
        result: {
          clips: [
            {video_title_for_youtube_short: 'Hook', video_url: '/videos/j1/clip_1.mp4', start: 64.92, end: 124.01},
            {video_url: 'https://cdn.example/clip_2.mp4'},
            {video_title_for_youtube_short: 'no url'},
          ],
        },
      },
      `${base}/`,
    ),
    {
      state: 'done',
      clips: [{title: 'Hook', url: `${base}/videos/j1/clip_1.mp4`, seconds: 124.01 - 64.92}, {url: 'https://cdn.example/clip_2.mp4'}],
    },
  )
  assert.deepEqual(parseStatus(null, base), {state: 'waiting'})
})

test('OpenShorts’ own error text is passed on', async () => {
  handler = (_req, res) => json(res, {detail: 'Upload expired'}, 404)
  await assert.rejects(startJob(base, 'u1', signal()), /^Error: OpenShorts: Upload expired$/)
  handler = (_req, res) => json(res, {detail: [{loc: ['body', 'upload_id'], msg: 'Field required'}]}, 422)
  await assert.rejects(startJob(base, 'u1', signal()), /^Error: OpenShorts: Field required$/)
  handler = (_req, res) => {
    res.writeHead(500)
    res.end('boom')
  }
  await assert.rejects(startJob(base, 'u1', signal()), /^Error: OpenShorts answered 500\.$/)
  await assert.rejects(startJob('http://127.0.0.1:1', 'u1', signal()), /^Error: OpenShorts stopped answering\.$/)
})

test('download saves the clip whole, through a .part file', async () => {
  handler = (_req, res) => res.end(Buffer.from('clip bytes'))
  const target = path.join(dir, '01 Hook.mp4')
  await download(`${base}/videos/j1/clip_1.mp4`, target, signal())
  assert.equal(fs.readFileSync(target, 'utf8'), 'clip bytes')
  assert.ok(!fs.existsSync(`${target}.part`))
})

test('a cancelled download leaves no .part file and no clip', async () => {
  handler = (_req, res) => {
    res.writeHead(200, {'Content-Length': '1000000'})
    res.write(Buffer.alloc(1000))
  }
  const target = path.join(dir, '02 Cut.mp4')
  const abort = new AbortController()
  const run = download(`${base}/videos/j1/clip_2.mp4`, target, abort.signal)
  setTimeout(() => abort.abort(), 100)
  await assert.rejects(run)
  assert.ok(!fs.existsSync(target))
  assert.ok(!fs.existsSync(`${target}.part`))
})

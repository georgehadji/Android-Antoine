import assert from 'node:assert/strict'
import test from 'node:test'
import type {Engine} from '../../../src/lib/use-yoink-flow.js'
import type {DownloadOptions} from '../../../src/lib/ytdlp.js'
import {createHandlers} from './ipc.js'

// The window is the less-trusted side: these check that nothing it sends gets
// executed or written as given, using a fake engine (no yt-dlp, no network).

const LINK = 'https://youtu.be/abc'
const CHOICES = [
  {kind: 'video' as const, label: '720p', args: ['-f', '22']},
  {kind: 'audio' as const, label: 'mp3', args: ['-x']},
]

function setup(over: Partial<Engine> = {}) {
  const log = {downloads: [] as DownloadOptions[], discarded: [] as string[], probed: [] as string[]}
  const engine: Engine = {
    ensureYtDlp: async () => 'C:/managed/yt-dlp.exe',
    probe: async (_ytdlp, url) => {
      log.probed.push(url)
      return {info: {title: 'A video'}, infoJsonPath: 'C:/tmp/info.json'}
    },
    buildChoices: () => CHOICES,
    downloadWithRefresh: async opts => {
      log.downloads.push(opts)
      return 'C:/Downloads/a.mp4'
    },
    findFfmpeg: async () => 'C:/ffmpeg.exe',
    discardInfoJson: async file => void log.discarded.push(file),
    loadHistory: () => [],
    addToHistory: url => [url],
    ...over,
  }
  return {log, handlers: createHandlers({...engine, outDir: () => 'C:/Downloads'})}
}

const noSend = () => {}

async function probed(handlers: ReturnType<typeof setup>['handlers']) {
  await handlers.ensure('e1', noSend)
  return handlers.probe('p1', LINK)
}

test('a link that is not http(s) never reaches yt-dlp', async () => {
  const {handlers, log} = setup()
  await handlers.ensure('e1', noSend)
  for (const bad of ['--exec=calc.exe', 'file:///C:/Windows/win.ini', 'not a link', 42, undefined]) {
    await assert.rejects(async () => handlers.probe('p1', bad), /doesn’t look like a link/)
  }
  assert.deepEqual(log.probed, [])
})

test('a download uses main’s own yt-dlp, folder, link and format, not anything from the window', async () => {
  const {handlers, log} = setup()
  const {probeId, choices} = await probed(handlers)
  assert.deepEqual(choices, CHOICES)
  const file = await handlers.download('d1', probeId, 1, noSend)
  assert.equal(file, 'C:/Downloads/a.mp4')
  assert.deepEqual(log.downloads, [
    {
      ytdlp: 'C:/managed/yt-dlp.exe',
      ffmpegLocation: 'C:/ffmpeg.exe',
      url: LINK,
      choice: CHOICES[1],
      outDir: 'C:/Downloads',
      infoJsonPath: 'C:/tmp/info.json',
    },
  ])
})

test('an unknown probe or a format outside the list is refused', async () => {
  const {handlers, log} = setup()
  const {probeId} = await probed(handlers)
  for (const [id, index] of [['nope', 0], [probeId, 2], [probeId, -1], [probeId, 0.5], [probeId, '0']] as const) {
    await assert.rejects(handlers.download('d1', id, index, noSend), /Bad request/)
  }
  assert.deepEqual(log.downloads, [])
})

test('cancel aborts the run it names, and a discarded probe can no longer be downloaded', async () => {
  let seen: AbortSignal | undefined
  const {handlers, log} = setup({
    downloadWithRefresh: (_opts, _handlers, signal) =>
      new Promise((_resolve, reject) => {
        seen = signal
        signal?.addEventListener('abort', () => reject(new Error('Download cancelled.')))
      }),
  })
  const {probeId} = await probed(handlers)
  const run = handlers.download('d1', probeId, 0, noSend)
  await new Promise(resolve => setImmediate(resolve))
  handlers.cancel('d1')
  await assert.rejects(run, /cancelled/)
  assert.equal(seen?.aborted, true)

  handlers.discard(probeId)
  assert.deepEqual(log.discarded, ['C:/tmp/info.json'])
  await assert.rejects(handlers.download('d2', probeId, 0, noSend), /Bad request/)
})

test('only a file this app downloaded may be shown in Explorer', async () => {
  const {handlers} = setup()
  const {probeId} = await probed(handlers)
  assert.equal(handlers.wasSaved('C:/Downloads/a.mp4'), false)
  await handlers.download('d1', probeId, 0, noSend)
  assert.equal(handlers.wasSaved('C:/Downloads/a.mp4'), true)
  assert.equal(handlers.wasSaved('C:/Windows/System32/cmd.exe'), false)
})

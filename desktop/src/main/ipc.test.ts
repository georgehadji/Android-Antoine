import assert from 'node:assert/strict'
import test from 'node:test'
import type {Engine} from '../../../src/lib/use-download-flow.js'
import {BOT_CHECK_MESSAGE, KeepPartials, type DownloadOptions} from '../../../src/lib/ytdlp.js'
import type {FileAction} from '../../../src/plugins/types.js'
import {createHandlers, isMediaFile, type RunEvent} from './ipc.js'

// The window is the less-trusted side: these check that nothing it sends gets
// executed or written as given, using a fake engine (no yt-dlp, no network).

const LINK = 'https://youtu.be/abc'
const CHOICES = [
  {kind: 'video' as const, label: '720p', args: ['-f', '22']},
  {kind: 'audio' as const, label: 'mp3', args: ['-x']},
]

/** A plugin action like Transcribe: works on sound files and writes a .txt and .srt. */
const fakeAction = (run: FileAction['run']): FileAction => ({
  id: 'transcribe',
  label: 'Transcribe',
  icon: 'captions',
  help: 'also write a transcript',
  appliesTo: file => /\.(mp4|mp3)$/i.test(file),
  run,
})

function setup(over: Partial<Engine> = {}, cookiesFrom?: string, run?: FileAction['run'], better = false) {
  const log = {downloads: [] as DownloadOptions[], discarded: [] as string[], probed: [] as string[], ran: [] as unknown[]}
  const action = fakeAction(
    run ??
      (async (file, tools, onStatus) => {
        log.ran.push({file, tools})
        onStatus('first transcription: fetching whisper.cpp… 50%')
        for (const percent of [40, 40, 100]) onStatus(`transcribing… ${percent}%`)
        return ['C:/Downloads/a.txt', 'C:/Downloads/a.srt']
      }),
  )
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
  return {log, handlers: createHandlers({...engine, actions: [action], outDir: () => 'C:/Downloads', cookiesFrom: () => cookiesFrom, better: () => better})}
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

test('a clip goes to the download only when it makes sense and the format is a video or its sound', async () => {
  const {handlers, log} = setup()
  const {probeId, choices} = await probed(handlers)
  const clipped = choices.findIndex(choice => choice.kind === 'video' || choice.kind === 'audio')
  await handlers.download('d1', probeId, clipped, noSend, {start: 80, end: 125})
  assert.deepEqual((log.downloads.at(-1) as {clip?: unknown}).clip, {start: 80, end: 125})
  for (const bad of [{start: 9, end: 3}, {start: '1'}, 'all']) {
    await assert.rejects(handlers.download('d1', probeId, clipped, noSend, bad), /Bad request/)
  }
  const other = choices.findIndex(choice => choice.kind !== 'video' && choice.kind !== 'audio')
  if (other >= 0) await assert.rejects(handlers.download('d1', probeId, other, noSend, {start: 0, end: 5}), /Bad request/)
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

test('an undoable cancel keeps the partial files until the probe is discarded, and the next download waits for the last', async () => {
  const events: string[] = []
  let runs = 0
  const {handlers} = setup({
    downloadWithRefresh: (_opts, _handlers, signal) =>
      new Promise((_resolve, reject) => {
        const run = ++runs
        events.push(`start ${run}`)
        signal?.addEventListener('abort', () =>
          setTimeout(() => {
            events.push(`stopped ${run}`)
            const remove = async () => void events.push(`removed ${run}`)
            void Promise.resolve(signal.reason instanceof KeepPartials ? signal.reason.keep(remove) : remove()).then(() => reject(new Error('Download cancelled.')))
          }, 20),
        )
      }),
  })
  const {probeId} = await probed(handlers)
  const first = handlers.download('d1', probeId, 0, noSend)
  await new Promise(resolve => setTimeout(resolve, 5))
  handlers.cancel('d1', true)
  const second = handlers.download('d2', probeId, 0, noSend)
  await assert.rejects(first, /cancelled/)
  await new Promise(resolve => setTimeout(resolve, 5))
  assert.deepEqual(events, ['start 1', 'stopped 1', 'start 2'])

  handlers.cancel('d2', true)
  handlers.discard(probeId) // before yt-dlp has stopped: removed as soon as it has
  await assert.rejects(second, /cancelled/)
  assert.deepEqual(events.slice(3).sort(), ['removed 1', 'removed 2', 'stopped 2'])
})

test('abortAll stops every run, waits for it to clean up, and releases every info file', async () => {
  let cleanedUp = false
  const {handlers, log} = setup({
    downloadWithRefresh: (_opts, _handlers, signal) =>
      new Promise((_resolve, reject) => {
        // like the real download: settles only after its partial files are removed
        signal?.addEventListener('abort', () => setTimeout(() => ((cleanedUp = true), reject(new Error('Download cancelled.'))), 30))
      }),
  })
  const {probeId} = await probed(handlers)
  const run = handlers.download('d1', probeId, 0, noSend).catch(() => {})
  await new Promise(resolve => setImmediate(resolve))
  assert.equal(handlers.busy(), true)
  await handlers.abortAll()
  assert.equal(cleanedUp, true)
  assert.deepEqual(log.discarded, ['C:/tmp/info.json'])
  await run
  assert.equal(handlers.busy(), false)
})

test('abortAll gives up waiting after its cap', async () => {
  const {handlers} = setup({downloadWithRefresh: () => new Promise(() => {})})
  const {probeId} = await probed(handlers)
  void handlers.download('d1', probeId, 0, noSend)
  await new Promise(resolve => setImmediate(resolve))
  const keepAlive = setInterval(() => {}, 1000) // the cap's timer is unref'd, as it must not hold the app open
  await handlers.abortAll(20) // resolves even though the run never settles
  clearInterval(keepAlive)
})

test('a burst of progress reaches the window once per interval, but every new part gets through', async () => {
  const {handlers} = setup({
    downloadWithRefresh: async (_opts, events) => {
      for (let i = 0; i < 1000; i++) {
        events.onProgress({downloadedBytes: i, part: i < 500 ? 0 : 1, totalParts: 2})
      }
      events.onProcessing()
      return 'C:/Downloads/a.mp4'
    },
  })
  const {probeId} = await probed(handlers)
  const sent: RunEvent[] = []
  await handlers.download('d1', probeId, 0, event => sent.push(event))
  // the loop runs well inside one interval: the first event of each part, then processing
  assert.deepEqual(
    sent.map(event => (event.type === 'progress' ? `part ${event.progress.part}` : event.type)),
    ['part 0', 'part 1', 'processing'],
  )
})

test('the sign-in browser from the settings reaches both the probe and the download', async () => {
  let probedWith: string | undefined
  const {handlers, log} = setup(
    {
      probe: async (_ytdlp, _url, _signal, cookies) => {
        probedWith = cookies
        return {info: {title: 'A video'}, infoJsonPath: 'C:/tmp/info.json'}
      },
    },
    'firefox',
  )
  const {probeId} = await probed(handlers)
  await handlers.download('d1', probeId, 0, noSend)
  assert.equal(probedWith, 'firefox')
  assert.equal(log.downloads[0]?.cookiesFromBrowser, 'firefox')
})

test('a bot check points at the sign-in setting while it is off, and at signing the browser in while it is on', async () => {
  const botCheck = {probe: async () => Promise.reject(new Error(BOT_CHECK_MESSAGE))}
  const off = setup(botCheck)
  await off.handlers.ensure('e1', noSend)
  await assert.rejects(off.handlers.probe('p1', LINK), /sign in at youtube\.com in your browser, then choose that browser in Settings → YouTube sign-in/)
  const firefox = setup(botCheck, 'firefox')
  await firefox.handlers.ensure('e1', noSend)
  await assert.rejects(firefox.handlers.probe('p1', LINK), error => {
    const {message} = error as Error
    return /Firefox isn’t signed in to YouTube/.test(message) && /Open Firefox, sign in at youtube\.com, then try again here\./.test(message)
  })
  const chrome = setup(botCheck, 'chrome')
  await chrome.handlers.ensure('e1', noSend)
  await assert.rejects(chrome.handlers.probe('p1', LINK), /Open Chrome, sign in at youtube\.com, close Chrome completely, then try again here\./)
  // anything else passes through untouched
  const other = setup({probe: async () => Promise.reject(new Error('Video unavailable'))}, 'firefox')
  await other.handlers.ensure('e1', noSend)
  await assert.rejects(other.handlers.probe('p1', LINK), error => (error as Error).message === 'Video unavailable')
})

test('a Chromium browser whose cookies yt-dlp cannot read points at Firefox', async () => {
  // yt-dlp 2026.11.23's own lines, from a real Windows machine
  for (const [browser, failure] of [
    ['edge', 'Failed to decrypt with DPAPI. See  https://github.com/yt-dlp/yt-dlp/issues/10927  for more info'],
    ['chrome', 'Could not copy Chrome cookie database. See  https://github.com/yt-dlp/yt-dlp/issues/7271  for more info'],
  ] as const) {
    const {handlers} = setup({probe: async () => Promise.reject(new Error(failure))}, browser)
    await handlers.ensure('e1', noSend)
    await assert.rejects(handlers.probe('p1', LINK), /keeps it locked away from other programs\. In Settings → YouTube sign-in, choose Firefox instead/)
  }
})

test('only a file this app downloaded may be shown in Explorer', async () => {
  const {handlers} = setup()
  const {probeId} = await probed(handlers)
  assert.equal(handlers.wasSaved('C:/Downloads/a.mp4'), false)
  await handlers.download('d1', probeId, 0, noSend)
  assert.equal(handlers.wasSaved('C:/Downloads/a.mp4'), true)
  assert.equal(handlers.wasSaved('C:/Windows/System32/cmd.exe'), false)
})

test('a plugin action runs only on a saved file it applies to, with main’s own ffmpeg', async () => {
  const {handlers, log} = setup()
  for (const bad of ['C:/Downloads/a.mp4', 'C:/Windows/win.ini', 42, undefined]) {
    await assert.rejects(handlers.runAction('t1', 'transcribe', bad, noSend), /Bad request/)
    assert.deepEqual(handlers.actionsFor(bad), [])
  }
  const {probeId} = await probed(handlers)
  await handlers.download('d1', probeId, 0, noSend)
  // the window learns only what draws the button
  assert.deepEqual(handlers.actionsFor('C:/Downloads/a.mp4'), [{id: 'transcribe', label: 'Transcribe', icon: 'captions'}])
  for (const unknown of ['translate', '__proto__', 7]) {
    await assert.rejects(handlers.runAction('t1', unknown, 'C:/Downloads/a.mp4', noSend), /Bad request/)
  }
  const events: RunEvent[] = []
  const written = await handlers.runAction('t2', 'transcribe', 'C:/Downloads/a.mp4', event => events.push(event))

  assert.deepEqual(log.ran, [{file: 'C:/Downloads/a.mp4', tools: {ffmpeg: 'C:/ffmpeg.exe', better: false}}])
  // each line once
  assert.deepEqual(
    events.map(event => event.type === 'status' && event.message),
    ['first transcription: fetching whisper.cpp… 50%', 'transcribing… 40%', 'transcribing… 100%'],
  )
  // what it wrote can be opened and dragged, but the action does not apply to it
  assert.deepEqual(written, ['C:/Downloads/a.txt', 'C:/Downloads/a.srt'])
  for (const file of written) assert.equal(handlers.wasSaved(file), true)
  assert.deepEqual(handlers.actionsFor('C:/Downloads/a.srt'), [])
  await assert.rejects(handlers.runAction('t3', 'transcribe', 'C:/Downloads/a.srt', noSend), /Bad request/)
})

test('a plugin action is cancelled by its id', async () => {
  let seen: AbortSignal | undefined
  const {handlers} = setup(
    {downloadWithRefresh: async () => 'C:/Downloads/a.mp3'},
    undefined,
    (_file, _tools, _onStatus, signal) =>
      new Promise((_resolve, reject) => {
        seen = signal
        signal.addEventListener('abort', () => reject(new Error('Transcription cancelled.')))
      }),
  )
  const {probeId} = await probed(handlers)
  await handlers.download('d1', probeId, 1, noSend)
  const run = handlers.runAction('t1', 'transcribe', 'C:/Downloads/a.mp3', noSend)
  await new Promise(resolve => setImmediate(resolve))
  assert.equal(handlers.busy(), true)
  handlers.cancel('t1')
  await assert.rejects(run, /cancelled/)
  assert.equal(seen?.aborted, true)
  assert.equal(handlers.busy(), false)
})

test('only video and audio files are opened; anything else is shown in Explorer', () => {
  assert.equal(isMediaFile('C:/Downloads/Me at the zoo.MP4'), true)
  assert.equal(isMediaFile('C:/Downloads/song.opus'), true)
  for (const file of ['C:/Downloads/x.exe', 'C:/Downloads/x.mp4.bat', 'C:/Downloads/x.lnk', 'C:/Downloads/mp4']) {
    assert.equal(isMediaFile(file), false, file)
  }
})

test('a playlist takes only videos it holds, each once, and no clip; a single video takes no list', async () => {
  const sent: unknown[] = []
  const {handlers, log} = setup({
    probe: async () => ({info: {title: 'list', _type: 'playlist', entries: [{}, {}, {}]}, infoJsonPath: 'C:/tmp/list.json'}),
    downloadWithRefresh: async (opts, handlers) => {
      log.downloads.push(opts)
      handlers.onFile?.('C:/Downloads/one.mp4')
      return 'C:/Downloads/one.mp4'
    },
  })
  const {probeId} = await probed(handlers)
  await handlers.download('d1', probeId, 0, event => sent.push(event), undefined, [1, 3])
  assert.equal(log.downloads.at(-1)?.playlist, true)
  assert.deepEqual(log.downloads.at(-1)?.items, [1, 3])
  assert.deepEqual(sent.filter(event => (event as {type: string}).type === 'file'), [{type: 'file', filepath: 'C:/Downloads/one.mp4'}])
  // a video it saved can be shown in its folder
  assert.equal(handlers.wasSaved('C:/Downloads/one.mp4'), true)
  for (const bad of [[], [0], [4], [1, 1], [1.5], ['1'], 'all']) {
    await assert.rejects(handlers.download('d1', probeId, 0, noSend, undefined, bad), /Bad request/)
  }
  await assert.rejects(handlers.download('d1', probeId, 0, noSend, {start: 0, end: 5}), /Bad request/)

  const single = setup()
  const video = await probed(single.handlers)
  await assert.rejects(single.handlers.download('d1', video.probeId, 0, noSend, undefined, [1]), /Bad request/)
})

test('with Better transcription on, an action is told to use its better model', async () => {
  const {log, handlers} = setup({}, undefined, undefined, true)
  await handlers.ensure('e1', noSend)
  const {probeId} = await handlers.probe('p1', 'https://example.test/v')
  const file = await handlers.download('d1', probeId, 0, noSend)
  await handlers.runAction('t1', 'transcribe', file, noSend)
  assert.deepEqual(log.ran, [{file, tools: {ffmpeg: 'C:/ffmpeg.exe', better: true}}])
})

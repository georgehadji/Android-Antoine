import assert from 'node:assert/strict'
import {PassThrough} from 'node:stream'
import test from 'node:test'
import {render, Text} from 'ink'
import React from 'react'
import {useDownloadFlow, type Engine} from './use-download-flow.js'

// The flow takes its I/O as an Engine, so the whole state machine runs here
// against fakes: no terminal, no yt-dlp, no network.

const URL_IN = 'https://youtu.be/abc'
const SAVED = '/out/a.mp4'

function setup(over: Partial<Engine> = {}) {
  const log = {discarded: [] as string[], history: [] as string[], outcomes: [] as unknown[]}
  const engine: Engine = {
    ensureYtDlp: async () => 'yt-dlp',
    probe: async () => ({info: {title: 'A video'}, infoJsonPath: 'info.json'}),
    buildChoices: () => [{kind: 'video', label: 'best', args: []}],
    downloadWithRefresh: async () => SAVED,
    findFfmpeg: async () => undefined,
    discardInfoJson: async file => {
      log.discarded.push(file)
    },
    loadHistory: () => [],
    addToHistory: url => {
      log.history.push(url)
      return [url]
    },
    ...over,
  }
  const current: {flow?: ReturnType<typeof useDownloadFlow>} = {}
  function Harness() {
    current.flow = useDownloadFlow({engine, outDir: '/out', onOutcome: outcome => log.outcomes.push(outcome)})
    return React.createElement(Text, null, current.flow.phase.name)
  }
  const stdout = Object.assign(new PassThrough(), {isTTY: true, columns: 80, rows: 24})
  const stdin = Object.assign(new PassThrough(), {isTTY: true, setRawMode: () => stdin, ref: () => stdin, unref: () => stdin})
  const app = render(React.createElement(Harness), {
    stdout: stdout as unknown as NodeJS.WriteStream,
    stdin: stdin as unknown as NodeJS.ReadStream,
    patchConsole: false,
  })
  return {log, app, flow: () => current.flow!}
}

async function until(condition: () => boolean) {
  for (let i = 0; i < 300 && !condition(); i++) await new Promise(resolve => setTimeout(resolve, 10))
  assert.ok(condition(), 'timed out waiting for the flow')
}

/** A download that never finishes by itself; it only ends when the flow aborts it. */
function hangingDownload(seen: {signal?: AbortSignal}): Engine['downloadWithRefresh'] {
  return (_opts, _handlers, signal) => {
    seen.signal = signal
    return new Promise((_resolve, reject) => signal?.addEventListener('abort', () => reject(new Error('aborted'))))
  }
}

test('a link goes input → picking → downloading → done, and is remembered', async () => {
  const {flow, log, app} = setup()
  assert.equal(flow().phase.name, 'input')
  flow().submitUrl(URL_IN)
  await until(() => flow().phase.name === 'picking')
  assert.equal(flow().choices.length, 1)
  flow().pick(0)
  await until(() => flow().phase.name === 'done')
  assert.deepEqual(flow().phase, {name: 'done', filepath: SAVED})
  assert.deepEqual(log.outcomes, [{filepath: SAVED}])
  assert.deepEqual(log.history, [URL_IN])
  app.unmount()
})

test('a playlist link is picked like a video, and saves only the videos ticked', async () => {
  const seen: {opts?: Parameters<Engine['downloadWithRefresh']>[0]} = {}
  const {flow, app} = setup({
    probe: async () => ({info: {title: 'list', _type: 'playlist', entries: [{title: 'one'}, {title: 'two'}, {title: 'three'}]}, infoJsonPath: 'list.json'}),
    downloadWithRefresh: async (opts, handlers) => {
      seen.opts = opts
      handlers.onFile?.('/out/one.mp3')
      handlers.onFile?.('/out/three.mp3')
      handlers.onWarning?.('one video is private')
      return '/out/three.mp3'
    },
  })
  flow().submitUrl(URL_IN)
  await until(() => flow().phase.name === 'picking')
  flow().pick(0, {start: 5}, [1, 3])
  await until(() => flow().phase.name === 'done')
  assert.equal(seen.opts?.playlist, true)
  assert.deepEqual(seen.opts?.items, [1, 3])
  assert.equal(seen.opts?.clip, undefined) // a playlist has no single video to cut
  assert.deepEqual(flow().phase, {name: 'done', filepath: '/out/three.mp3', files: ['/out/one.mp3', '/out/three.mp3'], warning: 'one video is private'})
  app.unmount()
})

test('an expired link shows as refreshing until the retry finishes', async () => {
  let finish = () => {}
  const {flow, app} = setup({
    downloadWithRefresh: async (_opts, handlers) => {
      handlers.onRefresh?.()
      await new Promise<void>(resolve => (finish = resolve))
      return SAVED
    },
  })
  flow().submitUrl(URL_IN)
  await until(() => flow().phase.name === 'picking')
  flow().pick(0)
  await until(() => {
    const phase = flow().phase
    return phase.name === 'downloading' && Boolean(phase.refreshing)
  })
  finish()
  await until(() => flow().phase.name === 'done')
  app.unmount()
})

test('going back mid-download aborts it, keeps the link in the box and releases the info file', async () => {
  const seen: {signal?: AbortSignal} = {}
  const {flow, log, app} = setup({downloadWithRefresh: hangingDownload(seen)})
  flow().submitUrl(URL_IN)
  await until(() => flow().phase.name === 'picking')
  flow().pick(0)
  await until(() => flow().phase.name === 'downloading' && Boolean(seen.signal))
  flow().goBack()
  await until(() => flow().phase.name === 'input')
  assert.equal(seen.signal?.aborted, true)
  assert.equal(flow().urlInput, URL_IN)
  assert.deepEqual(log.discarded, ['info.json'])
  assert.deepEqual(log.history, [])
  app.unmount()
})

test('a cancelled setup that still reports a step does not bring the probing screen back', async () => {
  let release = () => {}
  const {flow, app} = setup({
    // as provision.ts does: the version check ignores the signal, and a step is
    // reported before the update fetch notices the abort and throws
    ensureYtDlp: async (onStatus, signal) => {
      await new Promise<void>(resolve => (release = resolve))
      onStatus('checking for a yt-dlp update…')
      if (signal?.aborted) throw new Error('aborted')
      return 'yt-dlp'
    },
  })
  flow().submitUrl(URL_IN)
  await until(() => flow().phase.name === 'probing')
  flow().goBack()
  await until(() => flow().phase.name === 'input')
  release()
  await new Promise(resolve => setTimeout(resolve, 100))
  assert.equal(flow().phase.name, 'input')
  app.unmount()
})

test('yt-dlp is looked up once, then again after a day, so a long-open app gets its updates', async t => {
  t.mock.timers.enable({apis: ['Date'], now: 0})
  let ensured = 0
  const {flow, app} = setup({
    ensureYtDlp: async () => {
      ensured++
      return 'yt-dlp'
    },
  })
  const probeOnce = async () => {
    flow().submitUrl(URL_IN)
    await until(() => flow().phase.name === 'picking')
    flow().resetToInput()
  }
  await probeOnce()
  await probeOnce()
  assert.equal(ensured, 1)
  t.mock.timers.tick(24 * 60 * 60 * 1000 + 1)
  await probeOnce()
  assert.equal(ensured, 2)
  app.unmount()
})

test('closing the window mid-download aborts it', async () => {
  const seen: {signal?: AbortSignal} = {}
  const {flow, app} = setup({downloadWithRefresh: hangingDownload(seen)})
  flow().submitUrl(URL_IN)
  await until(() => flow().phase.name === 'picking')
  flow().pick(0)
  await until(() => Boolean(seen.signal))
  app.unmount()
  assert.equal(seen.signal?.aborted, true)
})

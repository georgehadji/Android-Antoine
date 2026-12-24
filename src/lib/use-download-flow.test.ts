import assert from 'node:assert/strict'
import {PassThrough} from 'node:stream'
import test from 'node:test'
import {render, Text} from 'ink'
import React from 'react'
import type {Clip} from './clip.js'
import {fixture} from './fixture-for-test.js'
import {UNDOABLE, useDownloadFlow, type Engine, type Phase} from './use-download-flow.js'
import {buildChoices, type ProbeResult, type VideoInfo} from './ytdlp.js'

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

// The transitions live in fixtures/flow.json, which the Android app's tests read too.
// A step is an event (what the user or the engine does) or what the flow must show next.
type Expect = {
  /** A name alone, or the whole phase. */
  phase: string | Phase
  choices?: number
  urlInput?: string
  history?: string[]
  outcomes?: unknown[]
  discarded?: string[]
  aborted?: boolean
  /** Options the download started with; null means not set. */
  download?: Record<string, unknown>
}
type Step =
  | {event: 'Submit'; text: string}
  | {event: 'ProbeStatus'; status: string}
  | {event: 'Probed'; info: VideoInfo}
  | {event: 'Pick'; index: number; clip?: Clip; items?: number[]}
  | {event: 'Finished'; files: string[]; warning?: string}
  | {event: 'Failed'; message: string}
  | {event: 'Back'}
  | {expect: Expect}

type Gate<T> = {promise: Promise<T>; resolve: (value: T) => void; reject: (error: Error) => void}

/** A promise the test settles; it fails by itself when the flow aborts, as a real probe or download does. */
function gate<T>(signal?: AbortSignal): Gate<T> {
  let resolve!: Gate<T>['resolve']
  let reject!: Gate<T>['reject']
  const promise = new Promise<T>((res, rej) => {
    resolve = res
    reject = rej
  })
  signal?.addEventListener('abort', () => reject(new Error('aborted')))
  return {promise, resolve, reject}
}

for (const {name, steps} of fixture<{cases: {name: string; steps: Step[]}[]}>('flow.json').cases) {
  test(name, async () => {
    const seen: {
      onStatus?: (status: string) => void
      probe?: Gate<ProbeResult>
      download?: Gate<string>
      opts?: Parameters<Engine['downloadWithRefresh']>[0]
      handlers?: Parameters<Engine['downloadWithRefresh']>[1]
      signal?: AbortSignal
    } = {}
    const {flow, log, app} = setup({
      ensureYtDlp: async onStatus => {
        seen.onStatus = onStatus
        return 'yt-dlp'
      },
      probe: (_ytdlp, _url, signal) => (seen.probe = gate<ProbeResult>(signal)).promise,
      buildChoices,
      downloadWithRefresh: (opts, handlers, signal) => {
        Object.assign(seen, {opts, handlers, signal})
        return (seen.download = gate<string>(signal)).promise
      },
    })
    for (const step of steps) {
      if ('expect' in step) {
        const {phase, download, ...rest} = step.expect
        const phaseName = typeof phase === 'string' ? phase : phase.name
        // "downloading" shows before the engine is asked, so wait for the download itself too
        await until(() => flow().phase.name === phaseName && (phaseName !== 'downloading' || Boolean(seen.download)))
        if (typeof phase !== 'string') assert.deepEqual(flow().phase, phase)
        if (rest.choices !== undefined) assert.equal(flow().choices.length, rest.choices)
        if (rest.urlInput !== undefined) assert.equal(flow().urlInput, rest.urlInput)
        if (rest.history) assert.deepEqual(log.history, rest.history)
        if (rest.outcomes) assert.deepEqual(log.outcomes, rest.outcomes)
        if (rest.discarded) assert.deepEqual(log.discarded, rest.discarded)
        if (rest.aborted) assert.equal(seen.signal?.aborted, true)
        for (const [key, value] of Object.entries(download ?? {})) {
          assert.deepEqual((seen.opts as Record<string, unknown>)[key] ?? null, value, key)
        }
        continue
      }
      switch (step.event) {
        case 'Submit':
          flow().submitUrl(step.text)
          break
        case 'ProbeStatus':
          await until(() => Boolean(seen.probe))
          seen.onStatus!(step.status)
          break
        case 'Probed':
          await until(() => Boolean(seen.probe))
          seen.probe!.resolve({info: step.info, infoJsonPath: 'info.json'})
          seen.probe = undefined
          break
        case 'Pick':
          flow().pick(step.index, step.clip, step.items)
          break
        case 'Finished':
          await until(() => Boolean(seen.download))
          for (const file of step.files) seen.handlers!.onFile?.(file)
          if (step.warning) seen.handlers!.onWarning?.(step.warning)
          seen.download!.resolve(step.files.at(-1)!)
          seen.download = undefined
          break
        case 'Failed':
          await until(() => Boolean(seen.download ?? seen.probe))
          ;(seen.download ?? seen.probe)!.reject(new Error(step.message))
          break
        case 'Back':
          flow().goBack()
          break
      }
      // let the flow act on the event; an event the flow must ignore gets longer, so a late change still lands before the next check
      await new Promise(resolve => setTimeout(resolve, step.event === 'ProbeStatus' || step.event === 'Back' ? 100 : 20))
    }
    app.unmount()
  })
}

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

test('a cancelled download can be undone, and lets go of its info file once it no longer can', async () => {
  const seen: {signal?: AbortSignal} = {}
  const picks: unknown[] = []
  const hang = hangingDownload(seen)
  const {flow, log, app} = setup({
    undoMs: 150,
    downloadWithRefresh: (opts, handlers, signal) => (picks.push(opts.clip), hang(opts, handlers, signal)),
  })
  flow().submitUrl(URL_IN)
  await until(() => flow().phase.name === 'picking')
  flow().pick(0, {start: 5})
  await until(() => picks.length === 1)
  flow().goBack()
  await until(() => flow().phase.name === 'input')
  assert.equal(seen.signal?.reason, UNDOABLE)
  assert.equal(flow().urlInput, URL_IN)
  assert.deepEqual(log.discarded, [])

  flow().undoCancel!()
  await until(() => picks.length === 2)
  assert.equal(flow().phase.name, 'downloading')
  assert.deepEqual(picks, [{start: 5}, {start: 5}])
  await new Promise(resolve => setTimeout(resolve, 200))
  assert.deepEqual(log.discarded, [], 'an undone cancel must not be cleaned up by its timer')

  flow().goBack()
  await until(() => log.discarded.length === 1)
  await until(() => flow().undoCancel === undefined)
  app.unmount()
})

test('a new link ends the chance to undo', async () => {
  const seen: {signal?: AbortSignal} = {}
  const {flow, log, app} = setup({undoMs: 60_000, downloadWithRefresh: hangingDownload(seen)})
  flow().submitUrl(URL_IN)
  await until(() => flow().phase.name === 'picking')
  flow().pick(0)
  await until(() => Boolean(seen.signal))
  flow().goBack()
  await until(() => flow().undoCancel !== undefined)
  flow().submitUrl(URL_IN)
  await until(() => flow().phase.name === 'picking')
  assert.deepEqual(log.discarded, ['info.json'])
  assert.equal(flow().undoCancel, undefined)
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

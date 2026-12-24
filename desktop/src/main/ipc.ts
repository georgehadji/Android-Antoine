import {randomUUID} from 'node:crypto'
import {isClip, type Clip} from '../../../src/lib/clip.js'
import {hasSound} from '../../../src/lib/media.js'
import {isProbablyUrl} from '../../../src/lib/platforms.js'
import type {Engine} from '../../../src/lib/use-download-flow.js'
import {isBotCheck, KeepPartials, type DownloadChoice, type DownloadProgress, type VideoInfo} from '../../../src/lib/ytdlp.js'
import type {FileAction} from '../../../src/plugins/types.js'

/** Pushed to the window while a run is going. */
export type RunEvent =
  | {type: 'status'; message: string}
  | {type: 'progress'; progress: DownloadProgress}
  | {type: 'processing'}
  | {type: 'refresh'}
  /** A playlist run saved one more video. */
  | {type: 'file'; filepath: string}
  /** A playlist run finished with some videos failed. */
  | {type: 'warning'; message: string}

export type ProbeReply = {probeId: string; info: VideoInfo; choices: DownloadChoice[]}

/** A plugin's file action as the window sees it: enough to draw its button. */
export type ActionInfo = Pick<FileAction, 'id' | 'label' | 'icon'>

/** `actions`: the plugins' file actions. `cookiesFrom`: the browser to sign in with, from the settings; undefined means none. */
type Deps = Engine & {actions: readonly FileAction[]; outDir: () => string; cookiesFrom: () => string | undefined; better?: () => boolean}
type Send = (event: RunEvent) => void

/**
 * yt-dlp's errors for a Chromium browser's cookies: the database is locked while the browser runs, and since
 * app-bound encryption (Chrome 127+, Edge) it can't be decrypted at all (yt-dlp issues 7271, 10927).
 */
const UNREADABLE_COOKIES = /Could not copy \w+ cookie database|Failed to decrypt with DPAPI/

const MAX_URL_LENGTH = 4096
const PROGRESS_INTERVAL_MS = 100

/**
 * Video, audio and caption files are opened with their default app; anything else is
 * only shown in Explorer. A yt-dlp older than 2024.07.01 doesn't limit the
 * extensions it writes (CVE-2024-38519), so a crafted page could save an .exe.
 */
export const isMediaFile = (file: string) => hasSound(file) || /\.(srt|txt)$/i.test(file)

function runId(value: unknown): string {
  if (typeof value !== 'string' || value.length === 0 || value.length > 64) throw new Error('Bad request.')
  return value
}

function url(value: unknown): string {
  // only an http(s) link reaches yt-dlp, so nothing the window sends can turn into a yt-dlp option
  if (typeof value !== 'string' || value.length > MAX_URL_LENGTH || !isProbablyUrl(value)) {
    throw new Error('That doesn’t look like a link — paste a full url.')
  }
  return value.trim()
}

/**
 * What the window may ask the main process to do. The window is the less-trusted
 * side, so it never hands over anything that gets executed or written: no yt-dlp
 * path, no format arguments, no folder, no temp-file path. It names a probe by an
 * id and a format by its index, and everything else stays here.
 */
export function createHandlers(deps: Deps) {
  let ytdlp: string | undefined
  const runs = new Map<string, {controller: AbortController; done: Promise<unknown>; keep?: KeepPartials['keep']}>()
  // `videos`: how many a playlist holds; undefined for a single video
  // `last`: its latest download; `removePartials`: what a cancelled one left, kept until it goes on or the probe is discarded
  type Probe = {url: string; infoJsonPath: string; choices: DownloadChoice[]; videos?: number; last?: Promise<unknown>; removePartials?: () => Promise<unknown>}
  const probes = new Map<string, Probe>()
  const saved = new Set<string>()

  async function track<T>(id: unknown, work: (signal: AbortSignal) => Promise<T>, keep?: KeepPartials['keep']): Promise<T> {
    const key = runId(id)
    if (runs.has(key)) throw new Error('Bad request.')
    const controller = new AbortController()
    const done = work(controller.signal)
    runs.set(key, {controller, done, keep})
    try {
      return await done
    } finally {
      runs.delete(key)
    }
  }

  /**
   * A bot check says what gets past it: the sign-in setting, or, with one set, signing that browser in to YouTube.
   * A sign-in browser whose cookies yt-dlp can't read says to use another.
   */
  function withSignInHint(error: unknown): unknown {
    const browser = deps.cookiesFrom()
    if (browser && error instanceof Error && UNREADABLE_COOKIES.test(error.message)) {
      const name = browser[0]!.toUpperCase() + browser.slice(1)
      return new Error(
        `Antoine can’t read ${name}’s YouTube sign-in: ${name} keeps it locked away from other programs. In Settings → YouTube sign-in, choose Firefox instead, sign in at youtube.com in Firefox, then try again.`,
      )
    }
    if (!isBotCheck(error)) return error
    if (!browser) {
      return new Error(
        `${(error as Error).message} Or get past it: sign in at youtube.com in your browser, then choose that browser in Settings → YouTube sign-in and try again.`,
      )
    }
    const name = browser[0]!.toUpperCase() + browser.slice(1)
    // Chromium browsers lock their cookie file while open; Firefox doesn't
    const close = browser === 'firefox' ? '' : `, close ${name} completely`
    return new Error(
      `YouTube is asking this network to prove it isn’t a bot, and ${name} isn’t signed in to YouTube, so Antoine’s sign-in through it didn’t help. Open ${name}, sign in at youtube.com${close}, then try again here.`,
    )
  }

  function discardProbe(probeId: string): Promise<unknown> | undefined {
    const probe = probes.get(probeId)
    if (!probe) return
    probes.delete(probeId)
    void deps.discardInfoJson(probe.infoJsonPath)
    return probe.removePartials?.()
  }

  return {
    ensure: (id: unknown, send: Send) =>
      track(id, async signal => {
        ytdlp = await deps.ensureYtDlp(message => send({type: 'status', message}), signal)
      }),

    probe: (id: unknown, link: unknown): Promise<ProbeReply> => {
      const target = url(link)
      return track(id, async signal => {
        if (!ytdlp) throw new Error('yt-dlp is not ready yet.')
        const {info, infoJsonPath} = await deps.probe(ytdlp, target, signal, deps.cookiesFrom()).catch(error => {
          throw withSignInHint(error)
        })
        if (signal.aborted) {
          void deps.discardInfoJson(infoJsonPath)
          throw new Error('Cancelled.')
        }
        const probeId = randomUUID()
        const choices = deps.buildChoices(info)
        probes.set(probeId, {url: target, infoJsonPath, choices, ...(info._type === 'playlist' ? {videos: info.entries?.length ?? 0} : {})})
        return {probeId, info, choices}
      })
    },

    /** `items`: of a playlist, only these videos, numbered from 1. */
    download: (id: unknown, probeId: unknown, choiceIndex: unknown, send: Send, clip?: unknown, items?: unknown): Promise<string> => {
      const probe = typeof probeId === 'string' ? probes.get(probeId) : undefined
      const choice = probe && typeof choiceIndex === 'number' && Number.isInteger(choiceIndex) ? probe.choices[choiceIndex] : undefined
      // a clip is a part of a video or its sound; other choices (captions) have no part to cut
      const clipOk = clip === undefined || (isClip(clip) && (choice?.kind === 'video' || choice?.kind === 'audio'))
      const playlist = probe?.videos !== undefined
      // a playlist has no single video to cut; its items are distinct places in it
      const itemsOk =
        items === undefined ||
        (playlist &&
          Array.isArray(items) &&
          items.length > 0 &&
          new Set(items).size === items.length &&
          items.every(item => Number.isInteger(item) && item >= 1 && item <= probe.videos!))
      if (!probe || !choice || !ytdlp || !clipOk || !itemsOk || (playlist && clip !== undefined)) return Promise.reject(new Error('Bad request.'))
      const binary = ytdlp
      // yt-dlp prints progress unthrottled; each event costs an IPC message, a taskbar update
      // and a render, and the bar can show ~10 a second. A new part always goes through.
      let sentAt = 0
      let sentPart = -1
      const sendProgress = (progress: DownloadProgress) => {
        const now = Date.now()
        if (progress.part === sentPart && now - sentAt < PROGRESS_INTERVAL_MS) return
        sentAt = now
        sentPart = progress.part
        send({type: 'progress', progress})
      }
      const previous = probe.last
      const keep: KeepPartials['keep'] = remove => {
        // discarded while yt-dlp was still stopping: nothing can go on from the files any more
        if (probes.get(String(probeId)) !== probe) return remove()
        const before = probe.removePartials
        probe.removePartials = () => Promise.all([before?.(), remove()])
        return undefined
      }
      const run = track(id, async signal => {
        // an undone cancel: the stopped yt-dlp must have let go of the partial files first
        await previous?.catch(() => {})
        const cookiesFromBrowser = deps.cookiesFrom()
        const filepath = await deps.downloadWithRefresh(
          {
            ytdlp: binary,
            ffmpegLocation: await deps.findFfmpeg(),
            url: probe.url,
            choice,
            outDir: deps.outDir(),
            infoJsonPath: probe.infoJsonPath,
            ...(cookiesFromBrowser ? {cookiesFromBrowser} : {}),
            ...(clip ? {clip: clip as Clip} : {}),
            ...(playlist ? {playlist, ...(items ? {items: items as number[]} : {})} : {}),
          },
          {
            onProgress: sendProgress,
            onFile: file => {
              saved.add(file)
              send({type: 'file', filepath: file})
            },
            onWarning: message => send({type: 'warning', message}),
            onProcessing: () => send({type: 'processing'}),
            onRefresh: () => send({type: 'refresh'}),
          },
          signal,
        )
          .catch(error => {
            throw withSignInHint(error) // a refresh re-extracts, and can meet the same check
          })
          .finally(() => {
            if (!signal.aborted) probe.removePartials = undefined // finished, or left for yt-dlp to resume
          })
        saved.add(filepath)
        return filepath
      }, keep)
      probe.last = run
      return run
    },

    /** The plugin actions that apply to a file this app saved. */
    actionsFor: (file: unknown): ActionInfo[] =>
      typeof file === 'string' && saved.has(file)
        ? deps.actions.filter(action => action.appliesTo(file)).map(({id, label, icon}) => ({id, label, icon}))
        : [],

    /** The window names a file only by what this app saved, and an action only by its id; the tools and their paths stay here. */
    runAction: (id: unknown, actionId: unknown, file: unknown, send: Send): Promise<string[]> => {
      const action = deps.actions.find(candidate => candidate.id === actionId)
      if (!action || typeof file !== 'string' || !saved.has(file) || !action.appliesTo(file)) return Promise.reject(new Error('Bad request.'))
      return track(id, async signal => {
        // each line once: a tool can report the same percent many times
        let last: string | undefined
        const status = (message: string) => message !== last && send({type: 'status', message: (last = message)})
        const written = await action.run(file, {ffmpeg: await deps.findFfmpeg(), better: deps.better?.() ?? false}, status, signal)
        for (const output of written) saved.add(output)
        return written
      })
    },

    /** `undoable`: a download keeps its partial files until its probe is downloaded again or discarded. */
    cancel: (id: unknown, undoable?: unknown) => {
      if (typeof id !== 'string') return
      const run = runs.get(id)
      run?.controller.abort(undoable === true && run.keep ? new KeepPartials(run.keep) : undefined)
    },

    discard: (probeId: unknown) => {
      if (typeof probeId === 'string') void discardProbe(probeId)
    },

    history: () => deps.loadHistory(),

    remember: (link: unknown) => deps.addToHistory(url(link)),

    /** Only files this app downloaded may be shown in Explorer. */
    wasSaved: (file: unknown): file is string => typeof file === 'string' && saved.has(file),

    busy: () => runs.size > 0,

    /**
     * The window closed: stop yt-dlp so it does not keep running with no UI, and
     * release every probe's info file. Settles once the runs have cleaned up
     * their partial files, or after `capMs`, so quitting can wait for it.
     */
    abortAll: (capMs = 5_000): Promise<void> => {
      for (const {controller} of runs.values()) controller.abort()
      const removed = [...probes.keys()].map(discardProbe)
      const settled = Promise.allSettled([...removed, ...[...runs.values()].map(run => run.done)])
      return Promise.race([settled, new Promise(resolve => setTimeout(resolve, capMs).unref())]).then(() => {})
    },
  }
}

export type Handlers = ReturnType<typeof createHandlers>

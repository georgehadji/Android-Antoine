import {UNDOABLE, type Engine} from '../../../src/lib/use-download-flow.js'
import type {DownloadChoice, VideoInfo} from '../../../src/lib/ytdlp.js'

/**
 * The flow's Engine, backed by the main process. The flow's own values are
 * stand-ins here: its "yt-dlp path" and "info file" are opaque tokens (the
 * real ones stay in main), and it names a format by its place in the list.
 */
const choicesByInfo = new WeakMap<VideoInfo, DownloadChoice[]>()
const choicesByProbe = new Map<string, DownloadChoice[]>()
let history: string[] = []

/** The flow reads history synchronously on mount, so fetch it before rendering. */
export async function loadHistoryFromMain() {
  history = await window.antoine.history()
}

/** Runs `work` under a fresh id; aborting the flow's signal cancels it in main. */
function cancellable<T>(signal: AbortSignal | undefined, work: (id: string) => Promise<T>): Promise<T> {
  // an 'abort' that already happened fires no event, so never start that run in main
  if (signal?.aborted) return Promise.reject(new Error('Cancelled.'))
  const id = crypto.randomUUID()
  const cancel = () => window.antoine.cancel(id, signal?.reason === UNDOABLE)
  signal?.addEventListener('abort', cancel, {once: true})
  return work(id).finally(() => signal?.removeEventListener('abort', cancel))
}

export const ipcEngine: Engine = {
  ensureYtDlp: (onStatus, signal) => cancellable(signal, id => window.antoine.ensure(id, onStatus)).then(() => 'main'),

  probe: (_ytdlp, url, signal) =>
    cancellable(signal, async id => {
      const {probeId, info, choices} = await window.antoine.probe(id, url)
      choicesByInfo.set(info, choices)
      choicesByProbe.set(probeId, choices)
      return {info, infoJsonPath: probeId}
    }),

  buildChoices: info => choicesByInfo.get(info) ?? [],

  downloadWithRefresh: (opts, handlers, signal) => {
    const probeId = opts.infoJsonPath ?? ''
    const index = choicesByProbe.get(probeId)?.indexOf(opts.choice) ?? -1
    return cancellable(signal, id =>
      window.antoine.download(id, probeId, index, opts.clip, opts.items, event => {
        if (event.type === 'progress') handlers.onProgress(event.progress)
        else if (event.type === 'processing') handlers.onProcessing()
        else if (event.type === 'refresh') handlers.onRefresh?.()
        else if (event.type === 'file') handlers.onFile?.(event.filepath)
        else if (event.type === 'warning') handlers.onWarning?.(event.message)
      }),
    )
  },

  findFfmpeg: async () => undefined, // main finds its own

  discardInfoJson: async probeId => {
    choicesByProbe.delete(probeId)
    window.antoine.discard(probeId)
  },

  loadHistory: () => history,

  undoMs: 10_000,

  addToHistory: url => {
    history = [url, ...history.filter(entry => entry !== url)]
    void window.antoine.remember(url).then(saved => (history = saved))
    return history
  },
}

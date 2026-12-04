import {contextBridge, ipcRenderer, type IpcRendererEvent} from 'electron'
import type {ProbeReply, RunEvent} from '../main/ipc.js'

type Reply<T> = {ok: true; value: T} | {ok: false; message: string}

async function call<T>(channel: string, ...args: unknown[]): Promise<T> {
  const reply = (await ipcRenderer.invoke(channel, ...args)) as Reply<T>
  if (!reply.ok) throw new Error(reply.message)
  return reply.value
}

/** Forwards a run's events to `onEvent` until the run settles. */
function withEvents<T>(id: string, onEvent: (event: RunEvent) => void, run: () => Promise<T>): Promise<T> {
  const channel = `yoinks:event:${id}`
  const listener = (_event: IpcRendererEvent, payload: RunEvent) => onEvent(payload)
  ipcRenderer.on(channel, listener)
  return run().finally(() => ipcRenderer.removeListener(channel, listener))
}

/** Everything the window can do. Plain data in and out; the main process checks every argument. */
const api = {
  initialUrl: () => call<string | undefined>('yoinks:initial-url'),
  ensure: (id: string, onStatus: (message: string) => void) =>
    withEvents(id, event => event.type === 'status' && onStatus(event.message), () => call<void>('yoinks:ensure', id)),
  probe: (id: string, url: string) => call<ProbeReply>('yoinks:probe', id, url),
  download: (id: string, probeId: string, choiceIndex: number, onEvent: (event: RunEvent) => void) =>
    withEvents(id, onEvent, () => call<string>('yoinks:download', id, probeId, choiceIndex)),
  cancel: (id: string) => ipcRenderer.send('yoinks:cancel', id),
  discard: (probeId: string) => ipcRenderer.send('yoinks:discard', probeId),
  history: () => call<string[]>('yoinks:history'),
  remember: (url: string) => call<string[]>('yoinks:remember', url),
  showInFolder: (file: string) => ipcRenderer.send('yoinks:show', file),
  onOpenUrl: (callback: (url: string) => void) => {
    const listener = (_event: IpcRendererEvent, url: string) => callback(url)
    ipcRenderer.on('yoinks:open-url', listener)
    return () => void ipcRenderer.removeListener('yoinks:open-url', listener)
  },
}

export type YoinksApi = typeof api

contextBridge.exposeInMainWorld('yoinks', api)

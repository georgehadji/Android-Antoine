import {contextBridge, ipcRenderer, type IpcRendererEvent} from 'electron'
import type {ProbeReply, RunEvent} from '../main/ipc.js'
import type {SettingsReply, Theme} from '../main/settings.js'

type Reply<T> = {ok: true; value: T} | {ok: false; message: string}

async function call<T>(channel: string, ...args: unknown[]): Promise<T> {
  const reply = (await ipcRenderer.invoke(channel, ...args)) as Reply<T>
  if (!reply.ok) throw new Error(reply.message)
  return reply.value
}

/** Forwards a run's events to `onEvent` until the run settles. */
function withEvents<T>(id: string, onEvent: (event: RunEvent) => void, run: () => Promise<T>): Promise<T> {
  const channel = `antoine:event:${id}`
  const listener = (_event: IpcRendererEvent, payload: RunEvent) => onEvent(payload)
  ipcRenderer.on(channel, listener)
  return run().finally(() => ipcRenderer.removeListener(channel, listener))
}

/** Everything the window can do. Plain data in and out; the main process checks every argument. */
const api = {
  initialUrl: () => call<string | undefined>('antoine:initial-url'),
  appInfo: () => call<{version: string; mica: boolean; accent?: string}>('antoine:app-info'),
  ensure: (id: string, onStatus: (message: string) => void) =>
    withEvents(id, event => event.type === 'status' && onStatus(event.message), () => call<void>('antoine:ensure', id)),
  probe: (id: string, url: string) => call<ProbeReply>('antoine:probe', id, url),
  download: (id: string, probeId: string, choiceIndex: number, onEvent: (event: RunEvent) => void) =>
    withEvents(id, onEvent, () => call<string>('antoine:download', id, probeId, choiceIndex)),
  cancel: (id: string) => ipcRenderer.send('antoine:cancel', id),
  discard: (probeId: string) => ipcRenderer.send('antoine:discard', probeId),
  history: () => call<string[]>('antoine:history'),
  remember: (url: string) => call<string[]>('antoine:remember', url),
  settings: () => call<SettingsReply>('antoine:settings'),
  setTheme: (theme: Theme) => call<SettingsReply>('antoine:set-theme', theme),
  pickFolder: () => call<SettingsReply>('antoine:pick-folder'),
  clipboardLink: () => call<string | undefined>('antoine:clipboard-link'),
  copy: (text: string) => ipcRenderer.send('antoine:copy', text),
  showInFolder: (file: string) => ipcRenderer.send('antoine:show', file),
  openFile: (file: string) => ipcRenderer.send('antoine:open', file),
  startDrag: (file: string) => ipcRenderer.send('antoine:drag', file),
  onOpenUrl: (callback: (url: string) => void) => {
    const listener = (_event: IpcRendererEvent, url: string) => callback(url)
    ipcRenderer.on('antoine:open-url', listener)
    return () => void ipcRenderer.removeListener('antoine:open-url', listener)
  },
  /** The app update that is downloaded and waiting, now and whenever one lands. */
  onUpdateReady: (callback: (version: string) => void) => {
    const listener = (_event: IpcRendererEvent, version: string) => callback(version)
    ipcRenderer.on('antoine:update-ready', listener)
    void call<string | undefined>('antoine:update-ready').then(version => version && callback(version), () => {})
    return () => void ipcRenderer.removeListener('antoine:update-ready', listener)
  },
  restartToUpdate: () => ipcRenderer.send('antoine:restart-to-update'),
}

export type AntoineApi = typeof api

contextBridge.exposeInMainWorld('antoine', api)

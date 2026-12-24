import {contextBridge, ipcRenderer, type IpcRendererEvent} from 'electron'
import {eventChannel, INVOKE, PUSH, SEND, type InvokeChannel, type SendChannel} from '../main/channels.js'
import type {Clip} from '../../../src/lib/clip.js'
import type {ActionInfo, ProbeReply, RunEvent} from '../main/ipc.js'
import type {Browser, SettingsReply, Theme, UpdateCheck} from '../main/settings.js'

type Reply<T> = {ok: true; value: T} | {ok: false; message: string}

async function call<T>(channel: InvokeChannel, ...args: unknown[]): Promise<T> {
  const reply = (await ipcRenderer.invoke(channel, ...args)) as Reply<T>
  if (!reply.ok) throw new Error(reply.message)
  return reply.value
}

const send = (channel: SendChannel, ...args: unknown[]) => ipcRenderer.send(channel, ...args)

/** Forwards a run's events to `onEvent` until the run settles. */
function withEvents<T>(id: string, onEvent: (event: RunEvent) => void, run: () => Promise<T>): Promise<T> {
  const channel = eventChannel(id)
  const listener = (_event: IpcRendererEvent, payload: RunEvent) => onEvent(payload)
  ipcRenderer.on(channel, listener)
  return run().finally(() => ipcRenderer.removeListener(channel, listener))
}

/** Everything the window can do. Plain data in and out; the main process checks every argument. */
const api = {
  initialUrl: () => call<string | undefined>(INVOKE.initialUrl),
  appInfo: () => call<{version: string; mica: boolean; accent?: string}>(INVOKE.appInfo),
  ensure: (id: string, onStatus: (message: string) => void) =>
    withEvents(id, event => event.type === 'status' && onStatus(event.message), () => call<void>(INVOKE.ensure, id)),
  probe: (id: string, url: string) => call<ProbeReply>(INVOKE.probe, id, url),
  /** `clip`: save only that part of the video. */
  download: (id: string, probeId: string, choiceIndex: number, clip: Clip | undefined, items: number[] | undefined, onEvent: (event: RunEvent) => void) =>
    withEvents(id, onEvent, () => call<string>(INVOKE.download, id, probeId, choiceIndex, clip, items)),
  /** The plugin actions for a file this app saved (Transcribe…). */
  actions: (file: string) => call<ActionInfo[]>(INVOKE.actions, file),
  /** Run one on that file; resolves with the files it wrote, the one to show first. Status lines read like "transcribing… 42%". */
  runAction: (id: string, actionId: string, file: string, onStatus: (message: string) => void) =>
    withEvents(id, event => event.type === 'status' && onStatus(event.message), () => call<string[]>(INVOKE.runAction, id, actionId, file)),
  /** `undoable`: a download keeps its partial files until its probe is downloaded again or discarded. */
  cancel: (id: string, undoable = false) => send(SEND.cancel, id, undoable),
  discard: (probeId: string) => send(SEND.discard, probeId),
  history: () => call<string[]>(INVOKE.history),
  remember: (url: string) => call<string[]>(INVOKE.remember, url),
  settings: () => call<SettingsReply>(INVOKE.settings),
  setTheme: (theme: Theme) => call<SettingsReply>(INVOKE.setTheme, theme),
  /** null turns the sign-in off. */
  setCookiesFrom: (browser: Browser | null) => call<SettingsReply>(INVOKE.setCookiesFrom, browser),
  setBetterTranscription: (on: boolean) => call<SettingsReply>(INVOKE.setBetterTranscription, on),
  pickFolder: () => call<SettingsReply>(INVOKE.pickFolder),
  clipboardLink: () => call<string | undefined>(INVOKE.clipboardLink),
  copy: (text: string) => send(SEND.copy, text),
  /** Both reject when the file is gone. */
  showInFolder: (file: string) => call<void>(INVOKE.show, file),
  openFile: (file: string) => call<void>(INVOKE.open, file),
  startDrag: (file: string) => send(SEND.drag, file),
  onOpenUrl: (callback: (url: string) => void) => {
    const listener = (_event: IpcRendererEvent, url: string) => callback(url)
    ipcRenderer.on(PUSH.openUrl, listener)
    return () => void ipcRenderer.removeListener(PUSH.openUrl, listener)
  },
  /** The app update that is downloaded and waiting, now and whenever one lands. */
  onUpdateReady: (callback: (version: string) => void) => {
    const listener = (_event: IpcRendererEvent, version: string) => callback(version)
    ipcRenderer.on(PUSH.updateReady, listener)
    void call<string | undefined>(INVOKE.updateReady).then(version => version && callback(version), () => {})
    return () => void ipcRenderer.removeListener(PUSH.updateReady, listener)
  },
  restartToUpdate: () => send(SEND.restartToUpdate),
  checkForUpdate: () => call<UpdateCheck>(INVOKE.checkForUpdate),
}

export type AntoineApi = typeof api

contextBridge.exposeInMainWorld('antoine', api)

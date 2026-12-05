// The IPC channel names, shared by main and preload so a typo is a type error, not a request
// that hangs or a message that is silently dropped. A leaf module: no imports, safe in preload.

/** The window asks and waits: `ipcRenderer.invoke` → `ipcMain.handle`. */
export const INVOKE = {
  initialUrl: 'antoine:initial-url',
  appInfo: 'antoine:app-info',
  ensure: 'antoine:ensure',
  probe: 'antoine:probe',
  download: 'antoine:download',
  actions: 'antoine:actions',
  runAction: 'antoine:run-action',
  updateReady: 'antoine:update-ready',
  checkForUpdate: 'antoine:check-for-update',
  history: 'antoine:history',
  remember: 'antoine:remember',
  settings: 'antoine:settings',
  setTheme: 'antoine:set-theme',
  setCookiesFrom: 'antoine:set-cookies-from',
  setBetterTranscription: 'antoine:set-better-transcription',
  pickFolder: 'antoine:pick-folder',
  clipboardLink: 'antoine:clipboard-link',
} as const

/** The window tells and moves on: `ipcRenderer.send` → `ipcMain.on`. */
export const SEND = {
  restartToUpdate: 'antoine:restart-to-update',
  cancel: 'antoine:cancel',
  discard: 'antoine:discard',
  copy: 'antoine:copy',
  show: 'antoine:show',
  open: 'antoine:open',
  drag: 'antoine:drag',
} as const

/** Main tells the window: `webContents.send` → `ipcRenderer.on`. */
export const PUSH = {
  openUrl: 'antoine:open-url',
  updateReady: 'antoine:update-ready',
} as const

/** A run's progress and status events go to a channel of their own. */
export const eventChannel = (id: unknown) => `antoine:event:${String(id)}`

export type InvokeChannel = (typeof INVOKE)[keyof typeof INVOKE]
export type SendChannel = (typeof SEND)[keyof typeof SEND]

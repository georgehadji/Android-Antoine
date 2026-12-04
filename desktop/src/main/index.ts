import path from 'node:path'
import {fileURLToPath} from 'node:url'
import {app, BrowserWindow, ipcMain, nativeTheme, shell, type IpcMainEvent, type IpcMainInvokeEvent} from 'electron'
import {nodeEngine} from '../../../src/lib/node-engine.js'
import {isProbablyUrl} from '../../../src/lib/platforms.js'
import {createHandlers, type RunEvent} from './ipc.js'

const here = path.dirname(fileURLToPath(import.meta.url))
const handlers = createHandlers({...nodeEngine, outDir: () => app.getPath('downloads')})
let win: BrowserWindow | undefined

const urlArgument = (argv: string[]) => argv.find(arg => isProbablyUrl(arg))

/** Only our own window may call in; there is no other, since new windows are refused. */
const fromOurWindow = (event: IpcMainEvent | IpcMainInvokeEvent) => Boolean(win) && event.sender === win!.webContents

const emitter = (event: IpcMainInvokeEvent, id: unknown) => (payload: RunEvent) => {
  if (!event.sender.isDestroyed()) event.sender.send(`antoine:event:${String(id)}`, payload)
}

/** Replies are {ok, value} or {ok, message}, so the window gets our error text and not Electron's wrapper. */
function handle(channel: string, work: (event: IpcMainInvokeEvent, ...args: unknown[]) => unknown) {
  ipcMain.handle(channel, async (event, ...args) => {
    if (!fromOurWindow(event)) return {ok: false, message: 'Bad request.'}
    try {
      return {ok: true, value: await work(event, ...args)}
    } catch (error) {
      return {ok: false, message: error instanceof Error ? error.message : String(error)}
    }
  })
}

function listen(channel: string, work: (...args: unknown[]) => void) {
  ipcMain.on(channel, (event, ...args) => {
    if (fromOurWindow(event)) work(...args)
  })
}

function registerIpc() {
  handle('antoine:initial-url', () => urlArgument(process.argv))
  handle('antoine:ensure', (event, id) => handlers.ensure(id, emitter(event, id)))
  handle('antoine:probe', (_event, id, url) => handlers.probe(id, url))
  handle('antoine:download', (event, id, probeId, index) => handlers.download(id, probeId, index, emitter(event, id)))
  handle('antoine:history', () => handlers.history())
  handle('antoine:remember', (_event, url) => handlers.remember(url))
  listen('antoine:cancel', id => handlers.cancel(id))
  listen('antoine:discard', probeId => handlers.discard(probeId))
  listen('antoine:show', file => {
    if (handlers.wasSaved(file)) shell.showItemInFolder(file)
  })
}

function createWindow() {
  win = new BrowserWindow({
    width: 560,
    height: 680,
    minWidth: 420,
    minHeight: 520,
    show: false,
    title: 'Antoine',
    titleBarStyle: 'hidden',
    titleBarOverlay: {color: '#00000000', symbolColor: nativeTheme.shouldUseDarkColors ? '#ffffff' : '#000000', height: 36},
    backgroundMaterial: 'mica', // Windows 11 22H2+; older Windows ignores it
    webPreferences: {
      preload: path.join(here, '../preload/index.cjs'),
      contextIsolation: true,
      sandbox: true,
      nodeIntegration: false,
    },
  })
  win.once('ready-to-show', () => win?.show())

  // the window shows only our page: links open in the browser, never in here
  win.webContents.setWindowOpenHandler(({url}) => {
    if (/^https?:\/\//.test(url)) void shell.openExternal(url)
    return {action: 'deny'}
  })
  win.webContents.on('will-navigate', event => event.preventDefault())
  win.on('closed', () => {
    win = undefined
  })

  if (process.env.ELECTRON_RENDERER_URL) void win.loadURL(process.env.ELECTRON_RENDERER_URL)
  else void win.loadFile(path.join(here, '../renderer/index.html'))
}

if (!app.requestSingleInstanceLock()) {
  app.quit()
} else {
  // a second launch focuses this window, and a link it was given lands in the box
  app.on('second-instance', (_event, argv) => {
    if (!win) return
    if (win.isMinimized()) win.restore()
    win.focus()
    const url = urlArgument(argv)
    if (url) win.webContents.send('antoine:open-url', url)
  })
  app.on('window-all-closed', () => app.quit())
  // stop yt-dlp, remove its partial files and release info files before the process exits
  let cleanedUp = false
  app.on('before-quit', event => {
    if (cleanedUp) return
    event.preventDefault()
    cleanedUp = true
    void handlers.abortAll().finally(() => app.quit())
  })
  void app.whenReady().then(() => {
    app.setAppUserModelId('com.antoine.app')
    registerIpc()
    createWindow()
  })
}

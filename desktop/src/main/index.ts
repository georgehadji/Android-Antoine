import fs from 'node:fs'
import path from 'node:path'
import {fileURLToPath} from 'node:url'
import {
  app,
  BrowserWindow,
  clipboard,
  dialog,
  ipcMain,
  Menu,
  nativeImage,
  nativeTheme,
  Notification,
  shell,
  systemPreferences,
  Tray,
  type IpcMainEvent,
  type IpcMainInvokeEvent,
  type NativeImage,
} from 'electron'
import electronUpdater from 'electron-updater'
import appIcon from '../../build/icon.png?asset'
import {nodeEngine} from '../../../src/lib/node-engine.js'
import {isProbablyUrl} from '../../../src/lib/platforms.js'
import {ACTIONS} from '../../../src/plugins/index.js'
import {eventChannel, INVOKE, PUSH, SEND, type InvokeChannel, type SendChannel} from './channels.js'
import {createHandlers, isMediaFile, type RunEvent} from './ipc.js'
import {hasMica, isBrowser, isTheme, loadSettings, saveSettings, usableAccent, type Settings, type SettingsReply, type UpdateCheck} from './settings.js'

const here = path.dirname(fileURLToPath(import.meta.url))
const SETTINGS_FILE = path.join(app.getPath('userData'), 'settings.json')
let settings = loadSettings(SETTINGS_FILE)
const outDir = () => settings.outDir ?? app.getPath('downloads')
const handlers = createHandlers({...nodeEngine, actions: ACTIONS, outDir, cookiesFrom: () => settings.cookiesFrom, better: () => settings.betterTranscription === true})
const fileIcons = new Map<string, NativeImage>() // a drag must start at once, so each saved file's icon is ready beforehand
let win: BrowserWindow | undefined
let tray: Tray | undefined // held, or it can be collected and vanish from the tray
let quitting = false // until the user quits, closing or minimizing only hides the window
let toast: Notification | undefined // held, or it can be collected before it is clicked
let updateReady: string | undefined // the version waiting to be installed

const UPDATE_CHECK_INTERVAL = 6 * 60 * 60 * 1000 // the app may stay open for days

/**
 * App updates come from GitHub Releases: checked on launch and every few hours,
 * downloaded in the background, and installed only when the user clicks
 * "Restart to update". The builds are unsigned, so nothing verifies who published
 * an update; it never installs without that click. yt-dlp updates itself separately.
 */
function checkForAppUpdate() {
  if (!app.isPackaged) return
  const {autoUpdater} = electronUpdater
  autoUpdater.autoInstallOnAppQuit = false
  autoUpdater.on('update-downloaded', ({version}) => {
    updateReady = version
    win?.webContents.send(PUSH.updateReady, version)
  })
  autoUpdater.on('error', error => console.error('update check failed:', error.message))
  // offline or no release yet: the next check tries again
  const check = () => void autoUpdater.checkForUpdates().catch(() => {})
  check()
  setInterval(check, UPDATE_CHECK_INTERVAL)
}

const urlArgument = (argv: string[]) => argv.find(arg => isProbablyUrl(arg))

/** Only our own window may call in; there is no other, since new windows are refused. */
const fromOurWindow = (event: IpcMainEvent | IpcMainInvokeEvent) => Boolean(win) && event.sender === win!.webContents

const emitter = (event: IpcMainInvokeEvent, id: unknown) => (payload: RunEvent) => {
  if (!event.sender.isDestroyed()) event.sender.send(eventChannel(id), payload)
}

/** Replies are {ok, value} or {ok, message}, so the window gets our error text and not Electron's wrapper. */
function handle(channel: InvokeChannel, work: (event: IpcMainInvokeEvent, ...args: unknown[]) => unknown) {
  ipcMain.handle(channel, async (event, ...args) => {
    if (!fromOurWindow(event)) return {ok: false, message: 'Bad request.'}
    try {
      return {ok: true, value: await work(event, ...args)}
    } catch (error) {
      return {ok: false, message: error instanceof Error ? error.message : String(error)}
    }
  })
}

function listen(channel: SendChannel, work: (...args: unknown[]) => void) {
  ipcMain.on(channel, (event, ...args) => {
    if (fromOurWindow(event)) work(...args)
  })
}

function settingsReply(): SettingsReply {
  const folder = outDir()
  return {theme: settings.theme, folder, folderName: path.basename(folder) || folder, cookiesFrom: settings.cookiesFrom, betterTranscription: settings.betterTranscription === true}
}

/** Saved first: a change that can't be kept is not applied, so the window keeps showing what is really set. */
function updateSettings(next: Settings): SettingsReply {
  try {
    saveSettings(SETTINGS_FILE, next)
  } catch (error) {
    const reason = error instanceof Error ? error.message : String(error)
    if (win) void dialog.showMessageBox(win, {type: 'error', message: 'Antoine couldn’t save this setting.', detail: `It is left as it was. Check that you can write to ${SETTINGS_FILE}, then try again.\n\n${reason}`})
    throw error
  }
  settings = next
  nativeTheme.themeSource = next.theme
  return settingsReply()
}

const symbolColor = () => (nativeTheme.shouldUseDarkColors ? '#ffffff' : '#000000')

/** The taskbar button mirrors the download: a fraction when the size is known, a pulse otherwise. */
function showTaskbarProgress(event: RunEvent) {
  if (!win) return
  if (event.type === 'progress' && event.progress.totalBytes) {
    win.setProgressBar(Math.min(1, event.progress.downloadedBytes / event.progress.totalBytes))
  } else if (event.type !== 'status') {
    win.setProgressBar(1, {mode: 'indeterminate'})
  }
}

/** A toast only when the window is in the background; clicking it shows the file. */
function notifySaved(file: string) {
  if (!win || win.isFocused() || !Notification.isSupported()) return
  toast = new Notification({title: 'Saved', body: path.basename(file)})
  toast.on('click', () => shell.showItemInFolder(file))
  toast.show()
}

/** The same for a download that failed; clicking it brings the window, which says why. */
function notifyFailed(message: string) {
  if (!win || quitting || win.isFocused() || !Notification.isSupported()) return
  toast = new Notification({title: 'Couldn’t get that video', body: message.slice(0, 200)})
  toast.on('click', showWindow)
  toast.show()
}

/** A file this app saved, if it is still there; the file actions work on nothing else. */
function savedFile(file: unknown): string {
  if (!handlers.wasSaved(file)) throw new Error('Bad request.')
  if (!fs.existsSync(file)) throw new Error('This file isn’t there any more. It may have been moved or deleted.')
  return file
}

function registerIpc() {
  handle(INVOKE.initialUrl, () => urlArgument(process.argv))
  handle(INVOKE.appInfo, () => ({
    version: app.getVersion(),
    mica: hasMica(),
    accent: process.platform === 'win32' ? usableAccent(systemPreferences.getAccentColor()) : undefined,
  }))
  handle(INVOKE.ensure, (event, id) => handlers.ensure(id, emitter(event, id)))
  handle(INVOKE.probe, (_event, id, url) => handlers.probe(id, url))
  handle(INVOKE.download, async (event, id, probeId, index, clip, items) => {
    const send = emitter(event, id)
    try {
      const file = await handlers.download(
        id,
        probeId,
        index,
        runEvent => {
          showTaskbarProgress(runEvent)
          send(runEvent)
        },
        clip,
        items,
      )
      const icon = await app.getFileIcon(file).catch(() => undefined)
      if (icon) fileIcons.set(file, icon)
      notifySaved(file)
      return file
    } catch (error) {
      const message = error instanceof Error ? error.message : String(error)
      if (message !== 'Download cancelled.') notifyFailed(message)
      throw error
    } finally {
      win?.setProgressBar(-1)
    }
  })
  handle(INVOKE.actions, (_event, file) => handlers.actionsFor(file))
  handle(INVOKE.runAction, async (event, id, actionId, file) => {
    const written = await handlers.runAction(id, actionId, file, emitter(event, id))
    for (const saved of written) {
      const icon = await app.getFileIcon(saved).catch(() => undefined)
      if (icon) fileIcons.set(saved, icon)
    }
    if (written[0]) notifySaved(written[0])
    return written
  })
  handle(INVOKE.updateReady, () => updateReady)
  // a found update downloads in the background, then arrives on PUSH.updateReady like a scheduled one
  handle(INVOKE.checkForUpdate, async (): Promise<UpdateCheck> => {
    if (updateReady) return 'ready'
    if (!app.isPackaged) return 'unavailable'
    const result = await electronUpdater.autoUpdater.checkForUpdates()
    return result?.isUpdateAvailable ? 'downloading' : 'up-to-date'
  })
  listen(SEND.restartToUpdate, () => {
    if (updateReady) electronUpdater.autoUpdater.quitAndInstall()
  })
  handle(INVOKE.history, () => handlers.history())
  handle(INVOKE.remember, (_event, url) => handlers.remember(url))
  handle(INVOKE.settings, () => settingsReply())
  handle(INVOKE.setTheme, (_event, theme) => {
    if (!isTheme(theme)) throw new Error('Bad request.')
    return updateSettings({...settings, theme})
  })
  // the name becomes a yt-dlp argument, so only a known browser (or null: off) is taken
  handle(INVOKE.setCookiesFrom, (_event, browser) => {
    if (browser !== null && !isBrowser(browser)) throw new Error('Bad request.')
    const {cookiesFrom: _off, ...rest} = settings
    return updateSettings(browser ? {...rest, cookiesFrom: browser} : rest)
  })
  handle(INVOKE.setBetterTranscription, (_event, on) => {
    if (typeof on !== 'boolean') throw new Error('Bad request.')
    const {betterTranscription: _off, ...rest} = settings
    return updateSettings(on ? {...rest, betterTranscription: true} : rest)
  })
  handle(INVOKE.pickFolder, async () => {
    const {canceled, filePaths} = await dialog.showOpenDialog(win!, {defaultPath: outDir(), properties: ['openDirectory', 'createDirectory']})
    return canceled || !filePaths[0] ? settingsReply() : updateSettings({...settings, outDir: filePaths[0]})
  })
  // only a link ever leaves the clipboard; anything else stays private
  handle(INVOKE.clipboardLink, async () => {
    const text = (await clipboard.readText()).trim()
    return text.length <= 4096 && isProbablyUrl(text) ? text : undefined
  })
  listen(SEND.cancel, (id, undoable) => handlers.cancel(id, undoable))
  listen(SEND.discard, probeId => handlers.discard(probeId))
  listen(SEND.copy, text => {
    if (typeof text === 'string') void clipboard.writeText(text.slice(0, 20_000))
  })
  handle(INVOKE.show, (_event, file) => shell.showItemInFolder(savedFile(file)))
  handle(INVOKE.open, async (_event, name) => {
    const file = savedFile(name)
    if (!isMediaFile(file)) return shell.showItemInFolder(file) // never run what a site managed to save as a program
    const problem = await shell.openPath(file)
    if (problem) throw new Error(problem)
  })
  listen(SEND.drag, file => {
    // without its icon (getFileIcon failed) the drag still works, just without a picture
    if (handlers.wasSaved(file) && win) win.webContents.startDrag({file, icon: fileIcons.get(file) ?? nativeImage.createEmpty()})
  })
}

function showWindow() {
  if (!win) return
  if (win.isMinimized()) win.restore()
  win.show()
  win.focus()
}

/** The tray icon is the way back to a hidden window, and the way to really quit. */
function createTray() {
  // a sharp 16px icon at every display scale, from the app's 512px icon
  const big = nativeImage.createFromPath(appIcon)
  const icon = nativeImage.createEmpty()
  for (const scaleFactor of [1, 1.25, 1.5, 2]) {
    const size = Math.round(16 * scaleFactor)
    icon.addRepresentation({scaleFactor, buffer: big.resize({width: size, height: size, quality: 'best'}).toPNG()})
  }
  tray = new Tray(icon)
  tray.setToolTip('Antoine')
  tray.setContextMenu(Menu.buildFromTemplate([
    {label: 'Show Antoine', click: showWindow},
    {type: 'separator'},
    {label: 'Quit', click: () => app.quit()},
  ]))
  tray.on('click', showWindow)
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
    titleBarOverlay: {color: '#00000000', symbolColor: symbolColor(), height: 36},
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
  // – and × send the window to the tray; downloads keep going there
  win.on('minimize', () => win?.hide())
  win.on('close', event => {
    if (quitting) return
    event.preventDefault()
    win?.hide()
  })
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
    showWindow()
    const url = urlArgument(argv)
    if (url) win.webContents.send(PUSH.openUrl, url)
  })
  app.on('window-all-closed', () => app.quit())
  // stop yt-dlp, remove its partial files and release info files before the process exits
  let cleanedUp = false
  app.on('before-quit', event => {
    quitting = true
    if (cleanedUp) return
    event.preventDefault()
    cleanedUp = true
    void handlers.abortAll().finally(() => app.quit())
  })
  void app.whenReady().then(() => {
    app.setAppUserModelId('com.antoine.app')
    nativeTheme.themeSource = settings.theme
    // the caption buttons are drawn by Windows, so they follow the theme by hand
    nativeTheme.on('updated', () => win?.setTitleBarOverlay({color: '#00000000', symbolColor: symbolColor(), height: 36}))
    registerIpc()
    createWindow()
    createTray()
    checkForAppUpdate()
  })
}

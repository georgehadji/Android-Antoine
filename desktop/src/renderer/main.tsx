import '@fontsource-variable/inter/opsz.css'
import {createRoot} from 'react-dom/client'
import {App} from './App.js'
import {loadHistoryFromMain} from './engine.js'
import './style.css'

// none of these is worth a blank window: without them the app starts with defaults
const [initialUrl, settings, appInfo] = await Promise.all([
  window.antoine.initialUrl().catch(() => undefined),
  window.antoine.settings().catch(() => undefined),
  window.antoine.appInfo().catch(() => undefined),
  loadHistoryFromMain().catch(() => {}),
])

const root = document.documentElement
if (appInfo?.accent) root.style.setProperty('--accent', appInfo.accent)
// without Mica (Windows 10) the page paints the window's background itself
root.classList.toggle('solid', !appInfo?.mica)

createRoot(document.getElementById('root')!).render(<App initialUrl={initialUrl} initialSettings={settings} version={appInfo?.version ?? ''} />)

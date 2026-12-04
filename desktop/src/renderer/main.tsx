import {createRoot} from 'react-dom/client'
import {App} from './App.js'
import {loadHistoryFromMain} from './engine.js'
import './style.css'

// neither is worth a blank window: without them the app starts empty
const [initialUrl] = await Promise.all([
  window.antoine.initialUrl().catch(() => undefined),
  loadHistoryFromMain().catch(() => {}),
])

createRoot(document.getElementById('root')!).render(<App initialUrl={initialUrl} />)

import {createRoot} from 'react-dom/client'
import {App} from './App.js'
import {loadHistoryFromMain} from './engine.js'
import './style.css'

const [initialUrl] = await Promise.all([window.yoinks.initialUrl(), loadHistoryFromMain()])

createRoot(document.getElementById('root')!).render(<App initialUrl={initialUrl} />)

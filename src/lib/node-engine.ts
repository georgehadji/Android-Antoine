import {addToHistory, loadHistory} from './history.js'
import {discardInfoJson} from './info-files.js'
import {ensureYtDlp, findFfmpeg} from './provision.js'
import type {Engine} from './use-download-flow.js'
import {buildChoices, downloadWithRefresh, probe} from './ytdlp.js'
import {pluginChoices} from '../plugins/index.js'

/** The flow's real I/O, for the terminal app. The desktop app supplies its own over IPC. */
export const nodeEngine: Engine = {
  ensureYtDlp,
  probe,
  buildChoices: info => [...buildChoices(info), ...pluginChoices(info)],
  downloadWithRefresh,
  findFfmpeg,
  discardInfoJson,
  loadHistory,
  addToHistory,
}

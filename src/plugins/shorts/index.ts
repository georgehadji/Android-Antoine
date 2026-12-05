import type {Plugin} from '../types.js'
import {makeShorts} from './make-shorts.js'
import {OPENSHORTS_URL} from './openshorts.js'

/** A video cut into short vertical clips by OpenShorts, a separate app the user runs. */
export const shorts: Plugin = {
  actions: [
    {
      id: 'shorts',
      label: 'Make shorts',
      icon: 'scissors',
      help: 'cut the video into short vertical clips, in a folder beside it\n(needs OpenShorts running: github.com/mutonby/openshorts)',
      appliesTo: file => /\.(mp4|webm|mkv|mov)$/i.test(file),
      run: (file, _tools, onStatus, signal) => makeShorts({file, baseUrl: OPENSHORTS_URL}, onStatus, signal),
    },
  ],
}

import type {Plugin} from '../types.js'
import {readAloud as speak} from './speak.js'
import {VOICEBOX_URL} from './voicebox.js'

/** A transcript read aloud into an .mp3 by Voicebox, a separate app the user runs. */
export const readAloud: Plugin = {
  actions: [
    {
      id: 'read-aloud',
      label: 'Read aloud',
      icon: 'volume',
      help: 'with --transcribe: read the transcript aloud into an .mp3\n(needs the Voicebox app running: voicebox.sh)',
      appliesTo: file => /\.txt$/i.test(file),
      run: async (file, tools, onStatus, signal) => {
        onStatus('reading aloud…')
        const mp3 = await speak({file, ffmpeg: tools.ffmpeg, baseUrl: VOICEBOX_URL}, percent => onStatus(`reading aloud… ${percent}%`), signal)
        return [mp3]
      },
    },
  ],
}

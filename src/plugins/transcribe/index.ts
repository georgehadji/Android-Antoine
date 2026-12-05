import {hasSound} from '../../lib/media.js'
import type {Plugin} from '../types.js'
import {ensureWhisper} from './install.js'
import {transcribe} from './whisper.js'

/** A saved file turned into a .txt and .srt beside it, with whisper.cpp fetched on first use. */
export const transcription: Plugin = {
  actions: [
    {
      id: 'transcribe',
      label: 'Transcribe',
      icon: 'captions',
      help: 'also write a .txt and .srt transcript\n(first use fetches whisper.cpp and a 148 MB speech model; 514 MB with --better)',
      appliesTo: hasSound,
      run: async (file, tools, onStatus, signal) => {
        const whisper = await ensureWhisper(onStatus, signal, tools.better)
        onStatus('transcribing…')
        const {txt, srt} = await transcribe({whisper, ffmpeg: tools.ffmpeg, file}, percent => onStatus(`transcribing… ${percent}%`), signal)
        return [txt, srt]
      },
    },
  ],
}

import type {Plugin} from '../types.js'
import {ensureWhisper} from './install.js'
import {transcribe} from './whisper.js'

/** Video and audio files: the ones with sound to transcribe. */
const HAS_SOUND = /\.(mp4|m4v|webm|mkv|mov|avi|flv|3gp|ts|mp3|m4a|aac|opus|ogg|oga|wav|flac|weba)$/i

/** A saved file turned into a .txt and .srt beside it, with whisper.cpp fetched on first use. */
export const transcription: Plugin = {
  actions: [
    {
      id: 'transcribe',
      label: 'Transcribe',
      icon: 'captions',
      help: 'also write a .txt and .srt transcript\n(first use fetches whisper.cpp and a 148 MB speech model; 514 MB with --better)',
      appliesTo: file => HAS_SOUND.test(file),
      run: async (file, tools, onStatus, signal) => {
        const whisper = await ensureWhisper(onStatus, signal, tools.better)
        onStatus('transcribing…')
        const {txt, srt} = await transcribe({whisper, ffmpeg: tools.ffmpeg, file}, percent => onStatus(`transcribing… ${percent}%`), signal)
        return [txt, srt]
      },
    },
  ],
}

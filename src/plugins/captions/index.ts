import {stripControlChars} from '../../lib/format.js'
import type {DownloadChoice, VideoInfo} from '../../lib/ytdlp.js'
import type {Plugin} from '../types.js'

/** --sub-langs takes regular expressions; a language key is matched as written. */
const exactly = (key: string) => key.replace(/[.*+?^${}()|[\]\\]/g, '\\$&')

/**
 * The captions in the video's own language, as an .srt next to where the video
 * would go: the uploader's track if there is one, else the site's speech
 * recognition of the original audio (YouTube keys it `<lang>-orig`; its other
 * automatic tracks are machine translations), else the uploader's first track.
 */
export function captionsChoice(info: VideoInfo): DownloadChoice | undefined {
  const own = Object.keys(info.subtitles ?? {}).filter(key => key !== 'live_chat')
  const auto = Object.keys(info.automatic_captions ?? {})
  // by primary subtag: the video can say "en-US" while its track is keyed "en" (or "en-eEY6OEpapPo")
  const lang = info.language?.split('-')[0]
  const inLanguage = (key: string) => key.split('-')[0] === lang
  const ownInLanguage = own.find(inLanguage)
  const autoOriginal =
    auto.find(key => key.endsWith('-orig') && inLanguage(key)) ?? auto.find(key => key.endsWith('-orig')) ?? auto.find(key => key === lang)
  const [key, automatic] = ownInLanguage ? [ownInLanguage, false] : autoOriginal ? [autoOriginal, true] : [own[0], false]
  if (!key) return undefined
  // keys can be opaque ("en-eEY6OEpapPo"); the site's track name reads better ("English")
  const track = ((automatic ? info.automatic_captions : info.subtitles)?.[key] as {name?: unknown}[] | undefined)?.[0]?.name
  const language = typeof track === 'string' && track ? stripControlChars(track).replace(/ \(Original\)$/, '') : key.replace(/-orig$/, '')
  return {
    kind: 'captions',
    label: `${automatic ? 'auto captions' : 'captions'} · srt · ${language}`,
    args: [
      '--skip-download',
      automatic ? '--write-auto-subs' : '--write-subs',
      '--sub-langs',
      exactly(key),
      // YouTube serves srt itself; anything else is converted (needs ffmpeg)
      '--sub-format',
      'srt/best',
      '--convert-subs',
      'srt',
      // an existing copy is skipped with no path printed, which would read as a failure
      '--force-overwrites',
    ],
    // yt-dlp still picks a video format, whose height would otherwise land in the name
    template: '%(title).60s [%(id)s].%(ext)s',
  }
}

/** A video's own captions, offered in the picker as an .srt. */
export const captions: Plugin = {
  choices: info => {
    const choice = captionsChoice(info)
    return choice ? [choice] : []
  },
}

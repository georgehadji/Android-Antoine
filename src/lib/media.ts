/** Video and audio files: the ones with sound. The desktop app opens these (and transcripts) in their own app; Transcribe takes them. */
export const SOUND_EXTENSIONS = 'mp4|m4v|webm|mkv|mov|avi|flv|3gp|ts|mp3|m4a|aac|opus|ogg|oga|wav|flac|weba'

export const hasSound = (file: string) => new RegExp(`\\.(${SOUND_EXTENSIONS})$`, 'i').test(file)

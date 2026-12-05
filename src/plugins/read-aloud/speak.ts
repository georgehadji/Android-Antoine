import fs from 'node:fs/promises'
import os from 'node:os'
import path from 'node:path'
import {errorCode, runTool} from '../../lib/run-tool.js'
import {splitText} from './split.js'
import {health, PCM_RATE, speech} from './voicebox.js'

/** The most /v1/audio/speech takes in one request. */
const MAX_PIECE = 10_000

/** `x.txt` → `x.voice.mp3`: beside the text, never over the downloaded `x.mp3`. */
export const voicePath = (file: string) => `${file.replace(/\.[^.\\/]+$/, '')}.voice.mp3`

/**
 * Read a text file aloud with Voicebox into `<name>.voice.mp3` beside it. The text goes in pieces
 * Voicebox can take; their raw PCM is appended and encoded to mp3 once, with ffmpeg.
 */
export async function readAloud(
  opts: {file: string; ffmpeg?: string; baseUrl: string},
  onProgress: (percent: number) => void,
  signal: AbortSignal,
): Promise<string> {
  const pieces = splitText(await fs.readFile(opts.file, 'utf8'), MAX_PIECE)
  if (pieces.length === 0) throw new Error('There’s no text to read aloud.')
  const work = await fs.mkdtemp(path.join(os.tmpdir(), 'antoine-voice-'))
  try {
    await health(opts.baseUrl, signal)
    const pcm = path.join(work, 'speech.pcm')
    const total = pieces.reduce((sum, piece) => sum + piece.length, 0)
    let done = 0
    for (const piece of pieces) {
      const audio = await speech(opts.baseUrl, piece, signal)
      // 16-bit samples: a stray byte would shift every later sample into noise
      await fs.appendFile(pcm, audio.length % 2 ? audio.subarray(0, -1) : audio)
      done += piece.length
      onProgress(Math.floor((done / total) * 100))
    }
    const mp3 = path.join(work, 'speech.mp3')
    const args = ['-nostdin', '-loglevel', 'error', '-f', 's16le', '-ar', String(PCM_RATE), '-ac', '1', '-i', pcm, '-c:a', 'libmp3lame', '-q:a', '4', mp3]
    await runTool(opts.ffmpeg ?? 'ffmpeg', args, undefined, signal).catch(error => {
      if (errorCode(error) === 'ENOENT') throw new Error('Reading aloud needs ffmpeg. Install it and try again.')
      throw error
    })
    const target = voicePath(opts.file)
    // copy, not rename: the temp folder can be on another drive
    await fs.copyFile(mp3, target)
    return target
  } catch (error) {
    if (signal.aborted) throw new Error('Reading aloud cancelled.')
    throw error
  } finally {
    await fs.rm(work, {recursive: true, force: true, maxRetries: 5, retryDelay: 100})
  }
}

import fs from 'node:fs/promises'
import os from 'node:os'
import path from 'node:path'
import {errorCode, runTool as run} from '../../lib/run-tool.js'
import type {Whisper} from './install.js'

export type Transcript = {txt: string; srt: string}

const PROGRESS = /progress\s*=\s*(\d+)%/

/** whisper-cli's `-pp` line ("whisper_print_progress_callback: progress =  42%") as a number. */
export function parseProgress(line: string): number | undefined {
  const match = PROGRESS.exec(line)
  return match ? Math.min(100, Number(match[1])) : undefined
}

/** The transcript files for `file`: its name with .txt and .srt for the extension. */
export function transcriptPaths(file: string): Transcript {
  const base = file.replace(/\.[^.\\/]+$/, '')
  return {txt: `${base}.txt`, srt: `${base}.srt`}
}

/**
 * Transcribe a saved video or audio file into `<name>.txt` and `<name>.srt` beside it.
 * ffmpeg first turns it into the 16 kHz mono WAV whisper.cpp reads; the language is detected.
 * shortcut: whisper-cli takes ANSI paths on Windows, so the work happens in the temp folder;
 * a user name outside the code page breaks that and the model path, move both if it bites.
 */
export async function transcribe(
  opts: {whisper: Whisper; ffmpeg?: string; file: string},
  onProgress: (percent: number) => void,
  signal?: AbortSignal,
): Promise<Transcript> {
  const work = await fs.mkdtemp(path.join(os.tmpdir(), 'antoine-whisper-'))
  try {
    const wav = path.join(work, 'audio.wav')
    const ffmpegArgs = ['-nostdin', '-loglevel', 'error', '-i', opts.file, '-vn', '-ar', '16000', '-ac', '1', '-c:a', 'pcm_s16le', wav]
    await run(opts.ffmpeg ?? 'ffmpeg', ffmpegArgs, () => {}, signal).catch(error => {
      if (errorCode(error) === 'ENOENT') throw new Error('Transcribing needs ffmpeg. Install it and try again.')
      throw error
    })
    const out = path.join(work, 'transcript')
    const threads = String(Math.min(8, os.availableParallelism()))
    const whisperArgs = ['-m', opts.whisper.model, '-f', wav, '-l', 'auto', '-t', threads, '-pp', '-otxt', '-osrt', '-of', out]
    await run(
      opts.whisper.cli,
      whisperArgs,
      line => {
        const percent = parseProgress(line)
        if (percent !== undefined) onProgress(percent)
      },
      signal,
    )
    const target = transcriptPaths(opts.file)
    // copy, not rename: the temp folder can be on another drive
    await fs.copyFile(`${out}.txt`, target.txt)
    await fs.copyFile(`${out}.srt`, target.srt)
    return target
  } catch (error) {
    if (signal?.aborted) throw new Error('Transcription cancelled.')
    throw error
  } finally {
    await fs.rm(work, {recursive: true, force: true, maxRetries: 5, retryDelay: 100})
  }
}

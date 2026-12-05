import fs from 'node:fs/promises'
import os from 'node:os'
import path from 'node:path'
import {errorCode, runTool as run} from '../../lib/run-tool.js'
import type {Whisper} from './install.js'
import {isSong, PAUSE_MS, parseDuration, parseSilence, SILENCE_MS, toLyrics, toParagraphs} from './paragraphs.js'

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
    // the map names the first audio stream, so a file without one fails with "matches no streams"
    const ffmpegArgs = ['-nostdin', '-loglevel', 'error', '-i', opts.file, '-map', '0:a:0', '-ar', '16000', '-ac', '1', '-c:a', 'pcm_s16le', wav]
    let noAudio = false
    await run(opts.ffmpeg ?? 'ffmpeg', ffmpegArgs, line => {
      if (line.includes('matches no streams')) noAudio = true
    }, signal).catch(error => {
      if (errorCode(error) === 'ENOENT') throw new Error('Transcribing needs ffmpeg. Install it and try again.')
      if (noAudio) throw new Error('This file has no sound to transcribe.')
      throw error
    })
    const out = path.join(work, 'transcript')
    const threads = String(Math.min(8, os.availableParallelism()))
    const whisperArgs = ['-m', opts.whisper.model, '-f', wav, '-l', 'auto', '-t', threads, '-pp', '-osrt', '-of', out]
    await run(
      opts.whisper.cli,
      whisperArgs,
      line => {
        const percent = parseProgress(line)
        if (percent !== undefined) onProgress(percent)
      },
      signal,
    )
    // the silences: their count tells a song from speech, the long ones are paragraph breaks;
    // a second read of the WAV takes seconds
    const silences: {end: number; duration: number}[] = []
    let length = 0
    const silenceArgs = ['-nostdin', '-i', wav, '-af', `silencedetect=noise=-35dB:d=${SILENCE_MS / 1000}`, '-f', 'null', '-']
    await run(opts.ffmpeg ?? 'ffmpeg', silenceArgs, line => {
      const silence = parseSilence(line)
      if (silence) silences.push(silence)
      length ||= parseDuration(line) ?? 0
    }, signal)
    const pauseEnds = silences.filter(silence => silence.duration >= PAUSE_MS).map(silence => silence.end)
    const target = transcriptPaths(opts.file)
    // copy, not rename: the temp folder can be on another drive
    await fs.copyFile(`${out}.srt`, target.srt)
    // whisper's own .txt is one line per segment; this reads as text, in paragraphs, or as lyrics for a song
    const srt = await fs.readFile(`${out}.srt`, 'utf8')
    await fs.writeFile(target.txt, isSong(silences.length, length, srt) ? toLyrics(srt, pauseEnds) : toParagraphs(srt, pauseEnds))
    return target
  } catch (error) {
    if (signal?.aborted) throw new Error('Transcription cancelled.')
    throw error
  } finally {
    await fs.rm(work, {recursive: true, force: true, maxRetries: 5, retryDelay: 100})
  }
}

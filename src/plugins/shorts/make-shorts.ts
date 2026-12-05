import fs from 'node:fs'
import {mkdir, rm, rmdir} from 'node:fs/promises'
import {setTimeout as sleep} from 'node:timers/promises'
import type {Status} from '../types.js'
import {clipPath, shortsFolder} from './names.js'
import {discardUpload, download, health, jobStatus, startJob, upload, type Clip} from './openshorts.js'

const POLL_MS = 2000
/** Clips shorter than this are skipped. */
const MIN_CLIP_SECONDS = 10
const CANCELLED = 'Making shorts cancelled.'

/**
 * Cuts `file` into short clips with OpenShorts and saves them in a `… shorts` folder beside it.
 * Phases: health → uploading → waiting → saving, each with its own status and its own cleanup.
 * Resolves with the clip paths in OpenShorts' order.
 */
export async function makeShorts({file, baseUrl}: {file: string; baseUrl: string}, onStatus: Status, signal: AbortSignal): Promise<string[]> {
  const cancelled = (error: unknown, message = CANCELLED) => (signal.aborted ? new Error(message) : error)

  onStatus('making shorts…')
  let uploadId: string
  try {
    await health(baseUrl, signal)
    // upload() gives its own slot back when it fails
    uploadId = await upload(baseUrl, file, percent => onStatus(`uploading… ${percent}%`), signal)
  } catch (error) {
    throw cancelled(error)
  }

  let jobId: string
  try {
    jobId = await startJob(baseUrl, uploadId, signal)
  } catch (error) {
    await discardUpload(baseUrl, uploadId)
    throw cancelled(error)
  }

  const clips = await waitForClips(baseUrl, jobId, onStatus, signal).catch(error => {
    // OpenShorts has no cancel route: the job carries on without us
    throw cancelled(error, `${CANCELLED} OpenShorts may still finish the job in its own dashboard.`)
  })
  return saveClips(file, clips, onStatus, signal)
}

async function waitForClips(baseUrl: string, jobId: string, onStatus: Status, signal: AbortSignal): Promise<Clip[]> {
  onStatus('waiting for OpenShorts…')
  // no overall timeout: a long video on CPU takes many minutes, and only Cancel stops it
  for (;;) {
    const job = await jobStatus(baseUrl, jobId, signal)
    if (job.state === 'failed') throw new Error(`OpenShorts couldn’t make shorts${job.log ? `: ${job.log}` : '.'}`)
    if (job.state === 'done') {
      if (job.clips.length === 0) throw new Error('OpenShorts found no moments to clip in this video.')
      // OpenShorts can cut a clip of a few seconds (4.6 s in a real run): too short to be a short.
      // If every clip is that short, keep them rather than save nothing.
      const long = job.clips.filter(clip => clip.seconds === undefined || clip.seconds >= MIN_CLIP_SECONDS)
      return long.length ? long : job.clips
    }
    onStatus(job.log ?? 'waiting for OpenShorts…')
    await sleep(POLL_MS, undefined, {signal})
  }
}

/** Saves the clips; on failure or Cancel, removes the ones this run wrote, and the folder if this run made it. */
async function saveClips(file: string, clips: Clip[], onStatus: Status, signal: AbortSignal): Promise<string[]> {
  const folder = shortsFolder(file)
  const madeFolder = !fs.existsSync(folder)
  await mkdir(folder, {recursive: true})
  const saved: string[] = []
  try {
    for (const [i, clip] of clips.entries()) {
      onStatus(`saving clips… ${Math.floor((i * 100) / clips.length)}%`)
      const target = clipPath(folder, i + 1, clip.title)
      await download(clip.url, target, signal)
      saved.push(target)
    }
    onStatus('saving clips… 100%')
    return saved
  } catch (error) {
    await Promise.all(saved.map(clip => rm(clip, {force: true})))
    // rmdir, not rm -r: it removes the folder only if nothing else was put in it meanwhile
    if (madeFolder) await rmdir(folder).catch(() => {})
    throw signal.aborted ? new Error(CANCELLED) : error
  }
}

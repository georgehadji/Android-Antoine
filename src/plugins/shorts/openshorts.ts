import fs from 'node:fs'
import {rename, rm, stat} from 'node:fs/promises'
import path from 'node:path'
import {Readable} from 'node:stream'
import {pipeline} from 'node:stream/promises'
import type {ReadableStream as WebReadableStream} from 'node:stream/web'
import {formatBytes} from '../../lib/format.js'
import {withTimeout} from '../../lib/timeout.js'

// The one file that knows OpenShorts' API (https://github.com/mutonby/openshorts, self-hosted): the
// rest of Antoine sees a Job, clip files, or an Error a person can read.

/** Where OpenShorts' backend listens; another machine's address works too. */
export const OPENSHORTS_URL = process.env.ANTOINE_OPENSHORTS_URL ?? 'http://127.0.0.1:8000'

const NOT_RUNNING = 'Make shorts needs OpenShorts running (github.com/mutonby/openshorts).'
const STOPPED = 'OpenShorts stopped answering.'
const HEALTH_TIMEOUT_MS = 3000
const POLL_TIMEOUT_MS = 30_000
const JSON_HEADERS = {'Content-Type': 'application/json'}

/** `seconds` is the clip's length from OpenShorts' start and end, when it gives both. */
export type Clip = {title?: string; url: string; seconds?: number}
export type Job = {state: 'waiting'; log?: string} | {state: 'done'; clips: Clip[]} | {state: 'failed'; log?: string}

const at = (base: string, route: string) => `${base.replace(/\/+$/, '')}${route}`
/** OpenShorts answers with paths like `/videos/…` or `/api/uploads/…`; its own CLI resolves them the same way. */
const resolve = (base: string, url: string) => new URL(url, `${base.replace(/\/+$/, '')}/`).href

/** Resolves when OpenShorts answers; rejects saying how to start it otherwise. */
export async function health(base: string, signal?: AbortSignal): Promise<void> {
  const limit = withTimeout(HEALTH_TIMEOUT_MS, signal)
  try {
    const reply = await fetch(at(base, '/openapi.json'), {signal: limit.signal})
    if (!reply.ok) throw new Error(NOT_RUNNING)
  } catch (error) {
    if (signal?.aborted) throw error
    // a busy OpenShorts (rendering on CPU) can answer late: that isn't "not running"
    throw new Error(limit.timedOut ? 'OpenShorts isn’t answering. Wait for it to finish what it’s doing and try again.' : NOT_RUNNING)
  } finally {
    limit.clear()
  }
}

/**
 * Sends `file` to OpenShorts and returns its upload id. `onProgress` gets the percent read so far.
 * A failed or cancelled upload gives its slot back.
 */
export async function upload(base: string, file: string, onProgress: (percent: number) => void, signal?: AbortSignal): Promise<string> {
  const size = (await stat(file)).size
  const slot = (await (
    await call(at(base, '/api/uploads'), {method: 'POST', headers: JSON_HEADERS, body: JSON.stringify({filename: path.basename(file)}), signal}, signal)
  ).json()) as {upload_id?: unknown; upload_url?: unknown; max_mb?: unknown}
  if (typeof slot.upload_id !== 'string') throw new Error('OpenShorts gave no upload slot.')
  const id = slot.upload_id
  try {
    if (typeof slot.max_mb === 'number' && size > slot.max_mb * 1024 * 1024) {
      throw new Error(`This video is ${formatBytes(size)}; OpenShorts takes at most ${slot.max_mb} MB.`)
    }
    let sent = 0
    async function* counted() {
      for await (const chunk of fs.createReadStream(file)) {
        sent += (chunk as Buffer).length
        onProgress(Math.floor((sent * 100) / (size || 1)))
        yield chunk as Buffer
      }
    }
    const target = typeof slot.upload_url === 'string' ? resolve(base, slot.upload_url) : at(base, `/api/uploads/${encodeURIComponent(id)}`)
    await call(
      target,
      {
        method: 'PUT',
        headers: {'Content-Type': 'application/octet-stream', 'Content-Length': String(size)},
        body: Readable.toWeb(Readable.from(counted())) as ReadableStream,
        duplex: 'half',
        signal,
      } as RequestInit,
      signal,
    )
    return id
  } catch (error) {
    await discardUpload(base, id)
    throw error
  }
}

/** Starts making shorts from an upload, with OpenShorts' defaults; returns the job id. */
export async function startJob(base: string, uploadId: string, signal?: AbortSignal): Promise<string> {
  const reply = await call(at(base, '/api/process'), {method: 'POST', headers: JSON_HEADERS, body: JSON.stringify({upload_id: uploadId, acknowledged: true}), signal}, signal)
  const {job_id} = (await reply.json()) as {job_id?: unknown}
  if (typeof job_id !== 'string') throw new Error('OpenShorts gave no job id.')
  return job_id
}

/** One look at a job; one stuck request can't hang the run. */
export async function jobStatus(base: string, jobId: string, signal?: AbortSignal): Promise<Job> {
  const limit = withTimeout(POLL_TIMEOUT_MS, signal)
  try {
    const reply = await call(at(base, `/api/status/${encodeURIComponent(jobId)}`), {signal: limit.signal}, signal)
    return parseStatus(await reply.json(), base)
  } finally {
    limit.clear()
  }
}

/** OpenShorts' status reply as a Job. Unknown states count as waiting, so a new one doesn't break Antoine. */
export function parseStatus(json: unknown, base: string): Job {
  const body = (json ?? {}) as {status?: unknown; logs?: unknown; result?: {clips?: unknown} | null}
  const logs = Array.isArray(body.logs) ? body.logs.filter((line): line is string => typeof line === 'string' && line.trim() !== '') : []
  const last = logs.at(-1)?.trim()
  const log = last ? {log: last} : {}
  if (body.status === 'failed') return {state: 'failed', ...log}
  if (body.status !== 'completed') return {state: 'waiting', ...log}
  type RawClip = {video_title_for_youtube_short?: unknown; video_url?: unknown; start?: unknown; end?: unknown}
  const clips = Array.isArray(body.result?.clips) ? (body.result.clips as RawClip[]) : []
  return {
    state: 'done',
    clips: clips
      .filter(clip => typeof clip?.video_url === 'string')
      .map(clip => {
        // OpenShorts writes a title per platform; the YouTube Shorts one fits a file name best
        const title = clip.video_title_for_youtube_short
        const {start, end} = clip
        return {
          ...(typeof title === 'string' && title.trim() ? {title} : {}),
          url: resolve(base, clip.video_url as string),
          ...(typeof start === 'number' && typeof end === 'number' ? {seconds: end - start} : {}),
        }
      }),
  }
}

/** Gives an unused upload slot back. Best effort: OpenShorts expires slots on its own. */
export async function discardUpload(base: string, uploadId: string): Promise<void> {
  const limit = withTimeout(HEALTH_TIMEOUT_MS)
  try {
    await fetch(at(base, `/api/uploads/${encodeURIComponent(uploadId)}`), {method: 'DELETE', signal: limit.signal})
  } catch {
    // nothing to do: the slot expires
  } finally {
    limit.clear()
  }
}

/** Saves one clip to `target`. It goes to `target.part` first, so a failed download never looks complete. */
export async function download(url: string, target: string, signal?: AbortSignal): Promise<void> {
  const reply = await call(url, {signal}, signal)
  if (!reply.body) throw new Error(STOPPED)
  const part = `${target}.part`
  try {
    await pipeline(Readable.fromWeb(reply.body as WebReadableStream), fs.createWriteStream(part), {signal})
    await rename(part, target)
  } catch (error) {
    await rm(part, {force: true})
    throw error
  }
}

/** fetch, with OpenShorts' error text on a non-2xx reply and a plain message when the connection fails. */
async function call(url: string, init: RequestInit, signal?: AbortSignal): Promise<Response> {
  const reply = await fetch(url, init).catch(error => {
    if (signal?.aborted) throw error
    throw new Error(STOPPED)
  })
  if (!reply.ok) throw new Error(await errorText(reply))
  return reply
}

/** FastAPI's `{detail}`: a string, or a list of validation errors with `msg`. */
async function errorText(reply: Response): Promise<string> {
  const body = (await reply.json().catch(() => undefined)) as {detail?: unknown} | undefined
  const detail = body?.detail
  const message = typeof detail === 'string' ? detail : Array.isArray(detail) ? (detail[0] as {msg?: unknown} | undefined)?.msg : undefined
  return typeof message === 'string' && message ? `OpenShorts: ${message}` : `OpenShorts answered ${reply.status}.`
}

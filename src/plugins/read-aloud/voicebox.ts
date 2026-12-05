import {withTimeout} from '../../lib/timeout.js'

// The one file that knows Voicebox's API (https://github.com/jamiepine/voicebox): the rest of
// Antoine sees bytes, or an Error a person can read.

/** Where Voicebox listens; another machine's address works too. */
export const VOICEBOX_URL = process.env.ANTOINE_VOICEBOX_URL ?? 'http://127.0.0.1:17493'

// Voicebox speaks with the voice bound to this client in its Settings → MCP, then its default voice.
// No Origin header is sent, so its DNS-rebinding check lets the request through.
const CLIENT = {'X-Voicebox-Client-Id': 'antoine'}
const NOT_RUNNING = 'Read aloud needs the Voicebox app running (voicebox.sh).'
const HEALTH_TIMEOUT_MS = 3000

/** What `/v1/audio/speech` returns for `response_format: 'pcm'`: 16-bit mono, little-endian. */
export const PCM_RATE = 24_000

const at = (base: string, route: string) => `${base.replace(/\/+$/, '')}${route}`

/** Resolves when Voicebox answers; rejects saying how to start it otherwise. */
export async function health(base: string, signal?: AbortSignal): Promise<void> {
  const limit = withTimeout(HEALTH_TIMEOUT_MS, signal)
  try {
    const reply = await fetch(at(base, '/health'), {headers: CLIENT, signal: limit.signal})
    if (!reply.ok) throw new Error(NOT_RUNNING)
  } catch (error) {
    if (signal?.aborted) throw error
    // a busy Voicebox (loading a model, speaking for another app) can answer late: that isn't "not running"
    throw new Error(limit.timedOut ? 'Voicebox isn’t answering. Wait for it to finish what it’s doing and try again.' : NOT_RUNNING)
  } finally {
    limit.clear()
  }
}

/**
 * `text` (at most 10 000 characters) spoken, as raw PCM at PCM_RATE. No timeout: a CPU engine can
 * take minutes; only `signal` stops it. Voicebox's own error text (no voice set, model not
 * downloaded…) is passed on as it is.
 */
export async function speech(base: string, text: string, signal?: AbortSignal): Promise<Buffer> {
  const reply = await fetch(at(base, '/v1/audio/speech'), {
    method: 'POST',
    headers: {...CLIENT, 'Content-Type': 'application/json'},
    body: JSON.stringify({model: 'tts-1', input: text, response_format: 'pcm'}),
    signal,
  }).catch(error => {
    if (signal?.aborted) throw error
    throw new Error(NOT_RUNNING)
  })
  if (!reply.ok) throw new Error(await errorText(reply))
  return Buffer.from(await reply.arrayBuffer())
}

/** OpenAI's error shape ({error: {message}}) on this route, FastAPI's ({detail}) on others. */
async function errorText(reply: Response): Promise<string> {
  const body = (await reply.json().catch(() => undefined)) as {error?: {message?: unknown}; detail?: unknown} | undefined
  const message = body?.error?.message ?? body?.detail
  return typeof message === 'string' && message ? `Voicebox: ${message}` : `Voicebox answered ${reply.status}.`
}

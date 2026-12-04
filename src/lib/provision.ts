import {spawn} from 'node:child_process'
import {createHash, randomUUID} from 'node:crypto'
import {createWriteStream} from 'node:fs'
import fs from 'node:fs/promises'
import os from 'node:os'
import path from 'node:path'
import {Readable} from 'node:stream'
import {pipeline} from 'node:stream/promises'
import {TRUSTED_KEYS, verifyDetachedSignature} from './release-signature.js'
import {withTimeout} from './timeout.js'
import {skipJsRuntimes} from './ytdlp.js'

// env override exists so tests can install into a temp dir instead of the real home
const ANTOINE_DIR = process.env.ANTOINE_BIN_DIR ?? path.join(os.homedir(), '.antoine', 'bin')
const RELEASE_BASE = 'https://github.com/yt-dlp/yt-dlp/releases/latest/download'

/** The standalone release binary for this machine, or undefined when the release has none (e.g. 32-bit ARM ships only a zip). */
function ytDlpAssetName(): string | undefined {
  if (process.platform === 'win32') return 'yt-dlp.exe'
  if (process.platform === 'darwin') return 'yt-dlp_macos'
  if (process.arch === 'arm64') return 'yt-dlp_linux_aarch64'
  return process.arch === 'x64' ? 'yt-dlp_linux' : undefined
}

const INSTALL_YOURSELF = 'Install yt-dlp yourself (for example: pip install yt-dlp) and try again.'

// async on purpose: a spawnSync here blocks the event loop, which freezes
// ink mid-frame — the user hits enter and sees nothing until it returns
/** stdout of a command that exited 0, or undefined if it failed to start, timed out or exited non-zero. */
function commandOutput(cmd: string, args: string[], timeout = 10_000): Promise<string | undefined> {
  return new Promise(resolve => {
    let child
    try {
      child = spawn(cmd, args, {stdio: ['ignore', 'pipe', 'ignore'], timeout, windowsHide: true})
    } catch {
      resolve(undefined)
      return
    }
    let output = ''
    child.stdout?.on('data', chunk => (output += chunk))
    child.on('error', () => resolve(undefined))
    child.on('close', code => resolve(code === 0 ? output : undefined))
  })
}

const commandWorks = async (cmd: string, args: string[]) => (await commandOutput(cmd, args)) !== undefined

/** SHA-256 for `asset` from a release `SHA2-256SUMS` file (`<hex>  <name>` per line). */
export function checksumFor(sums: string, asset: string): string | undefined {
  for (const line of sums.split('\n')) {
    const [hash, name] = line.trim().split(/\s+/)
    if (name?.replace(/^\*/, '') === asset && /^[0-9a-f]{64}$/i.test(hash ?? '')) return hash!.toLowerCase()
  }
  return undefined
}

// a system yt-dlp older than this is replaced by our own fresh copy: sites change
// their players often, and a distro package can be a year behind
const SYSTEM_MAX_AGE_MS = 90 * 24 * 60 * 60 * 1000

/** yt-dlp versions are release dates (2026.10.26, nightlies add .123456). Unreadable → not outdated, so a user's own build is kept. */
export function isOutdated(version: string, now = Date.now()): boolean {
  const date = releaseDate(version)
  return date !== undefined && now - date > SYSTEM_MAX_AGE_MS
}

/** yt-dlp learned --js-runtimes in 2025.11.12. Unreadable → assume a recent build, like isOutdated. */
export function predatesJsRuntimes(version: string): boolean {
  return (releaseDate(version) ?? Infinity) < Date.UTC(2025, 10, 12)
}

function releaseDate(version: string): number | undefined {
  const date = /^(\d{4})\.(\d{1,2})\.(\d{1,2})/.exec(version.trim())
  return date ? Date.UTC(+date[1]!, +date[2]! - 1, +date[3]!) : undefined
}

/**
 * Resolve a usable yt-dlp binary: a current system install first, then our own
 * managed copy (downloaded and kept fresh), which also replaces an old system install.
 */
export async function ensureYtDlp(onStatus: (message: string) => void, signal?: AbortSignal): Promise<string> {
  const systemVersion = await commandOutput('yt-dlp', ['--version'])
  if (systemVersion !== undefined && !isOutdated(systemVersion)) return 'yt-dlp'
  try {
    return await ensureManagedYtDlp(onStatus, signal)
  } catch (error) {
    if (systemVersion === undefined || signal?.aborted) throw error
    onStatus(`using your yt-dlp ${systemVersion.trim()} — it's old, so some sites may fail`)
    if (predatesJsRuntimes(systemVersion)) skipJsRuntimes('yt-dlp')
    return 'yt-dlp'
  }
}

async function ensureManagedYtDlp(onStatus: (message: string) => void, signal?: AbortSignal): Promise<string> {
  const local = path.join(ANTOINE_DIR, process.platform === 'win32' ? 'yt-dlp.exe' : 'yt-dlp')
  const asset = ytDlpAssetName()
  if (await commandWorks(local, ['--version'])) {
    if (asset) await updateIfStale(local, asset, onStatus, signal)
    return local
  }

  if (!asset) throw new Error(`yt-dlp has no download for this system (${process.platform}/${process.arch}). ${INSTALL_YOURSELF}`)

  const label = 'first run: fetching yt-dlp'
  onStatus(`${label}…`)
  await fs.mkdir(ANTOINE_DIR, {recursive: true})
  try {
    await withFetchLimit(signal, async limit =>
      installRelease(local, asset, await fetchExpectedHash(asset, limit), limit, onStatus, label),
    )
  } catch (error) {
    // another Antoine installed it first (on Windows the rename fails while that copy runs): use theirs
    if (await commandWorks(local, ['--version'])) return local
    throw error
  }
  return local
}

// shortcut: one flat ceiling for the whole fetch, so a very slow link (<~80 KB/s)
// fails; replace with a stall timer like download's if that ever bites
const FETCH_TIMEOUT_MS = 5 * 60 * 1000

export async function withFetchLimit<T>(
  signal: AbortSignal | undefined,
  work: (limit: AbortSignal) => Promise<T>,
  what = 'yt-dlp',
  timeoutMs = FETCH_TIMEOUT_MS,
): Promise<T> {
  const limit = withTimeout(timeoutMs, signal)
  try {
    return await work(limit.signal)
  } catch (error) {
    if (limit.timedOut) throw new Error(`Timed out fetching ${what}. Check your connection and try again.`)
    if (!signal?.aborted && isNetworkFailure(error)) throw networkError(error, what)
    throw error
  } finally {
    limit.clear()
  }
}

/** fetch's own failures: "fetch failed" before a response, "terminated" when the body is cut off. Any other TypeError is a bug, not the network. */
const isNetworkFailure = (error: unknown): error is TypeError =>
  error instanceof TypeError && (error.message === 'fetch failed' || error.message === 'terminated')

/** Says what a bare "fetch failed" means, keeping the system's reason (ENOTFOUND, a certificate code…) for whoever reads it. */
function networkError(error: TypeError, what: string): Error {
  const code = (error.cause as {code?: unknown} | undefined)?.code
  const reason = typeof code === 'string' ? ` (${code})` : ''
  // a certificate the system doesn't trust means something on the network is intercepting it, not that it's down
  if (typeof code === 'string' && /CERT|SIGNATURE|SELF_SIGNED/.test(code)) {
    return new Error(
      `Couldn’t download ${what}: the connection’s certificate isn’t trusted${reason}. A proxy or security software may be intercepting it.`,
      {cause: error},
    )
  }
  return new Error(`Couldn’t download ${what}. Check your internet connection and try again.${reason}`, {cause: error})
}

async function fetchRelease(name: string, signal: AbortSignal): Promise<Response> {
  const response = await fetch(`${RELEASE_BASE}/${name}`, {signal})
  if (!response.ok) throw new Error(`Could not fetch yt-dlp’s ${name} (${response.status}). Check your connection and try again.`)
  return response
}

/** The release's SHA2-256SUMS text, but only if yt-dlp's signature over it checks out against a key we ship. */
async function fetchVerifiedSums(signal: AbortSignal): Promise<string> {
  const [sums, sig] = await Promise.all(
    ['SHA2-256SUMS', 'SHA2-256SUMS.sig'].map(async name => Buffer.from(await (await fetchRelease(name, signal)).arrayBuffer())),
  )
  if (!verifyDetachedSignature(sums!, sig!, TRUSTED_KEYS)) {
    throw new Error(`yt-dlp’s release signature didn’t check out. ${INSTALL_YOURSELF}`)
  }
  return sums!.toString('utf8')
}

/** The verified SHA-256 of `asset` in the latest release. Checked before downloading ~18 MB we could not trust. */
async function fetchExpectedHash(asset: string, signal: AbortSignal): Promise<string> {
  const expected = checksumFor(await fetchVerifiedSums(signal), asset)
  if (!expected) throw new Error(`yt-dlp’s release does not list ${asset}. ${INSTALL_YOURSELF}`)
  return expected
}

const sha256File = async (file: string) => createHash('sha256').update(await fs.readFile(file)).digest('hex')

/** "first run: fetching yt-dlp… 42%" — undefined when the size is unknown, so the status stays as it was. */
export function downloadStatus(label: string, received: number, total: number): string | undefined {
  return total > 0 ? `${label}… ${Math.min(100, Math.floor((received / total) * 100))}%` : undefined
}

/** Write `response`'s body to `file`, reporting whole percents, and throw unless it hashes to `expected`. The caller removes `file` on failure. */
async function downloadVerified(
  response: Response,
  file: string,
  expected: string,
  signal: AbortSignal,
  onStatus: (message: string) => void,
  label: string,
  what: string,
): Promise<void> {
  if (!response.ok || !response.body) throw new Error(`Could not download ${what} (${response.status}). Check your connection and try again.`)
  const total = Number(response.headers.get('content-length'))
  const hash = createHash('sha256')
  let received = 0
  let lastStatus: string | undefined
  // a pass-through stage that counts and hashes; one status per whole percent, not per chunk
  const countBytes = async function* (source: AsyncIterable<Buffer>) {
    for await (const chunk of source) {
      received += chunk.length
      hash.update(chunk)
      const status = downloadStatus(label, received, total)
      if (status && status !== lastStatus) onStatus((lastStatus = status))
      yield chunk
    }
  }
  await pipeline(Readable.fromWeb(response.body as never), countBytes, createWriteStream(file), {signal})
  if (hash.digest('hex') !== expected) {
    throw new Error(`The downloaded ${what} failed its checksum check and was discarded. Try again.`)
  }
}

/** Download `asset`, require the verified hash, prove it runs, then move it over `local`. Leaves nothing behind on failure. */
async function installRelease(
  local: string,
  asset: string,
  expected: string,
  signal: AbortSignal,
  onStatus: (message: string) => void,
  label: string,
): Promise<void> {
  // unique, so two first runs at once never write the same file
  // shortcut: a hard kill mid-download leaves a stray *.download file; sweep old ones if they ever pile up
  const tmp = `${local}.${process.pid}-${randomUUID()}.download`
  try {
    await downloadVerified(await fetchRelease(asset, signal), tmp, expected, signal, onStatus, label, 'yt-dlp')
    await fs.chmod(tmp, 0o755)
    // a binary this system can't run (musl, wrong arch) would otherwise be re-downloaded on every launch
    if (!(await commandWorks(tmp, ['--version']))) {
      throw new Error(`The downloaded yt-dlp can’t run on this system. ${INSTALL_YOURSELF}`)
    }
    await fs.rename(tmp, local)
  } finally {
    // a cancelled or failed run must not leave a truncated file behind
    await fs.rm(tmp, {force: true})
  }
}

// the copy we manage is ours to keep fresh (a system install is not)
const STALE_AFTER_MS = 7 * 24 * 60 * 60 * 1000
const RETRY_AFTER_MS = 24 * 60 * 60 * 1000

// shortcut: two concurrent updates possible if two launches race, serialize if it ever bites
async function updateIfStale(local: string, asset: string, onStatus: (message: string) => void, signal?: AbortSignal): Promise<void> {
  const {mtimeMs} = await fs.stat(local)
  if (Date.now() - mtimeMs < STALE_AFTER_MS) return
  onStatus('checking for a yt-dlp update…')
  let stamp = new Date()
  try {
    await withFetchLimit(signal, async limit => {
      const expected = await fetchExpectedHash(asset, limit)
      // an up-to-date copy costs ~2 KB (sums + signature), not 18 MB
      if (expected !== (await sha256File(local))) await installRelease(local, asset, expected, limit, onStatus, 'updating yt-dlp')
    })
  } catch (error) {
    if (signal?.aborted) throw error // Esc: stop right away and leave the old copy alone
    // offline, rate-limited or the file is locked by another window: retry in a day, not on every launch
    stamp = new Date(Date.now() - STALE_AFTER_MS + RETRY_AFTER_MS)
  }
  await fs.utimes(local, stamp, stamp)
}

/** Files inside an Electron app.asar can't be executed; the build unpacks them next to it. A no-op everywhere else. */
export const outOfAsar = (file: string) => file.replace(/app\.asar(?=[\\/])/, 'app.asar.unpacked')

/**
 * Find ffmpeg for stream merging / mp3 extraction: system install first,
 * ffmpeg-static as fallback. Returns undefined if neither exists — yt-dlp
 * still works for single-file formats without it.
 * Looked up once per process: otherwise every download waits on one or two ffmpeg starts.
 * shortcut: an ffmpeg installed while the app runs is only seen after a restart.
 */
export const findFfmpeg = (): Promise<string | undefined> => (ffmpegLookup ??= lookUpFfmpeg())
let ffmpegLookup: Promise<string | undefined> | undefined

async function lookUpFfmpeg(): Promise<string | undefined> {
  if (await commandWorks('ffmpeg', ['-version'])) return undefined // on PATH, yt-dlp finds it itself
  try {
    const mod = await import('ffmpeg-static')
    const bundled = (mod.default ?? mod) as unknown as string | null
    const ffmpegPath = bundled && outOfAsar(bundled)
    if (ffmpegPath && (await commandWorks(ffmpegPath, ['-version']))) return ffmpegPath
  } catch {
    // ffmpeg-static not installed or unsupported platform
  }
  return undefined
}

/** whisper.cpp's command-line transcriber and the speech model it runs. */
export type Whisper = {cli: string; model: string}

// whisper-cli as OpenWhispr builds it (Windows zips carry the MSVC runtime DLLs it needs).
// The release isn't signed, so these pinned hashes are the trust: a bump is a reviewed change.
const WHISPER_TAG = '0.0.11'
const WHISPER_RELEASE = `https://github.com/OpenWhispr/whisper.cpp/releases/download/${WHISPER_TAG}`
const WHISPER_BUILDS: Partial<Record<string, {zip: string; sha256: string}>> = {
  'win32-x64': {zip: 'whisper-cpp-win32-x64-cpu.zip', sha256: 'b62b30d4b605f5202c8daa257e90c76ad65d3738de33534e798aecc27363eca8'},
  'darwin-arm64': {zip: 'whisper-cpp-darwin-arm64.zip', sha256: '87fd08d3f845eb7f127a6437384bad599206fb0724e3b2ddb438ea9b8f4f35be'},
  'darwin-x64': {zip: 'whisper-cpp-darwin-x64.zip', sha256: '72532174aed6fa44c683a5ffaca722186a9f1ce30035ae00ab1db8cc9ffc8be3'},
  'linux-x64': {zip: 'whisper-cpp-linux-x64-cpu.zip', sha256: '9e3413acfe44abe15ab21a1d8b516572a71c632046faaafadbbba78ba17c9669'},
}

// multilingual, 148 MB: the smallest model that transcribes well
const WHISPER_MODEL = {
  name: 'ggml-base.bin',
  url: 'https://huggingface.co/ggerganov/whisper.cpp/resolve/main/ggml-base.bin',
  sha256: '60ed5bc3dd14eea856493d334349b405782ddcaf0028d4b5df4088345fba2efe',
}
// a 148 MB model needs longer than the 5 min yt-dlp gets: 30 min allows ~85 KB/s
const MODEL_FETCH_TIMEOUT_MS = 30 * 60 * 1000

/** whisper-cli and the model, each fetched and verified on first use. */
export async function ensureWhisper(onStatus: (message: string) => void, signal?: AbortSignal): Promise<Whisper> {
  const build = WHISPER_BUILDS[`${process.platform}-${process.arch}`]
  if (!build) throw new Error(`Transcribing isn’t available on this system (${process.platform}/${process.arch}).`)
  const dir = path.join(ANTOINE_DIR, `whisper-${WHISPER_TAG}`)
  const cli = path.join(dir, build.zip.replace(/\.zip$/, process.platform === 'win32' ? '.exe' : ''))
  if (!(await commandWorks(cli, ['--help']))) await installWhisper(build, dir, cli, onStatus, signal)
  return {cli, model: await ensureModel(onStatus, signal)}
}

/** Zips open with the system's own tools: Windows 10+ and macOS ship a bsdtar that reads them. */
function unzipCommand(zip: string, into: string): [string, string[]] {
  if (process.platform === 'win32') return [path.join(process.env.SystemRoot ?? 'C:\\Windows', 'System32', 'tar.exe'), ['-xf', zip, '-C', into]]
  if (process.platform === 'darwin') return ['/usr/bin/tar', ['-xf', zip, '-C', into]]
  return ['unzip', ['-q', '-o', zip, '-d', into]]
}

async function installWhisper(
  build: {zip: string; sha256: string},
  dir: string,
  cli: string,
  onStatus: (message: string) => void,
  signal?: AbortSignal,
): Promise<void> {
  const label = 'first transcription: fetching whisper.cpp'
  onStatus(`${label}…`)
  const tmp = `${dir}.${process.pid}-${randomUUID()}`
  try {
    await fs.mkdir(tmp, {recursive: true})
    const zip = path.join(tmp, build.zip)
    await withFetchLimit(
      signal,
      async limit => downloadVerified(await fetch(`${WHISPER_RELEASE}/${build.zip}`, {signal: limit}), zip, build.sha256, limit, onStatus, label, 'whisper.cpp'),
      'whisper.cpp',
    )
    const [unzip, args] = unzipCommand(zip, tmp)
    if ((await commandOutput(unzip, args, 60_000)) === undefined) throw new Error('Couldn’t unpack whisper.cpp. Try again.')
    await fs.rm(zip)
    const unpacked = path.join(tmp, path.basename(cli))
    await fs.chmod(unpacked, 0o755)
    if (!(await commandWorks(unpacked, ['--help']))) throw new Error('The downloaded whisper.cpp can’t run on this system.')
    await fs.rm(dir, {recursive: true, force: true}) // a broken earlier copy
    await fs.rename(tmp, dir)
  } catch (error) {
    // another Antoine installed it first: use theirs
    if (await commandWorks(cli, ['--help'])) return
    throw error
  } finally {
    await fs.rm(tmp, {recursive: true, force: true})
  }
}

async function ensureModel(onStatus: (message: string) => void, signal?: AbortSignal): Promise<string> {
  const model = path.join(path.dirname(ANTOINE_DIR), 'models', WHISPER_MODEL.name)
  // only a verified download is ever renamed to this name
  if (await fs.stat(model).then(stats => stats.isFile(), () => false)) return model
  const label = 'first transcription: fetching the speech model'
  onStatus(`${label}…`)
  await fs.mkdir(path.dirname(model), {recursive: true})
  const tmp = `${model}.${process.pid}-${randomUUID()}.download`
  try {
    await withFetchLimit(
      signal,
      async limit => downloadVerified(await fetch(WHISPER_MODEL.url, {signal: limit}), tmp, WHISPER_MODEL.sha256, limit, onStatus, label, 'the speech model'),
      'the speech model',
      MODEL_FETCH_TIMEOUT_MS,
    )
    await fs.rename(tmp, model)
  } finally {
    await fs.rm(tmp, {force: true})
  }
  return model
}

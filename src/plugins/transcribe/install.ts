import {randomUUID} from 'node:crypto'
import fs from 'node:fs/promises'
import path from 'node:path'
import {ANTOINE_DIR, commandOutput, commandWorks, downloadVerified, unzipCommand, withFetchLimit} from '../../lib/provision.js'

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

type Model = {name: string; url: string; sha256: string; label: string; fetchTimeoutMs: number}

// a model needs longer than the 5 min yt-dlp gets: these allow ~85 KB/s
const MODELS: Record<'base' | 'better', Model> = {
  // multilingual, 148 MB: the smallest model that transcribes well
  base: {
    name: 'ggml-base.bin',
    url: 'https://huggingface.co/ggerganov/whisper.cpp/resolve/main/ggml-base.bin',
    sha256: '60ed5bc3dd14eea856493d334349b405782ddcaf0028d4b5df4088345fba2efe',
    label: 'the speech model',
    fetchTimeoutMs: 30 * 60 * 1000,
  },
  // 514 MB and about twice as slow, but it hears sung and non-English words base misses (Greek songs came out right)
  better: {
    name: 'ggml-medium-q5_0.bin',
    url: 'https://huggingface.co/ggerganov/whisper.cpp/resolve/main/ggml-medium-q5_0.bin',
    sha256: '19fea4b380c3a618ec4723c3eef2eb785ffba0d0538cf43f8f235e7b3b34220f',
    label: 'the better speech model',
    fetchTimeoutMs: 100 * 60 * 1000,
  },
}

/** whisper-cli and the model, each fetched and verified on first use. `better`: the larger, more accurate model. */
export async function ensureWhisper(onStatus: (message: string) => void, signal?: AbortSignal, better = false): Promise<Whisper> {
  const build = WHISPER_BUILDS[`${process.platform}-${process.arch}`]
  if (!build) throw new Error(`Transcribing isn’t available on this system (${process.platform}/${process.arch}).`)
  const dir = path.join(ANTOINE_DIR, `whisper-${WHISPER_TAG}`)
  const cli = path.join(dir, build.zip.replace(/\.zip$/, process.platform === 'win32' ? '.exe' : ''))
  if (!(await commandWorks(cli, ['--help']))) await installWhisper(build, dir, cli, onStatus, signal)
  return {cli, model: await ensureModel(MODELS[better ? 'better' : 'base'], onStatus, signal)}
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

async function ensureModel(spec: Model, onStatus: (message: string) => void, signal?: AbortSignal): Promise<string> {
  const model = path.join(path.dirname(ANTOINE_DIR), 'models', spec.name)
  // only a verified download is ever renamed to this name
  if (await fs.stat(model).then(stats => stats.isFile(), () => false)) return model
  const label = `first transcription: fetching ${spec.label}`
  onStatus(`${label}…`)
  await fs.mkdir(path.dirname(model), {recursive: true})
  const tmp = `${model}.${process.pid}-${randomUUID()}.download`
  try {
    await withFetchLimit(
      signal,
      async limit => downloadVerified(await fetch(spec.url, {signal: limit}), tmp, spec.sha256, limit, onStatus, label, spec.label),
      spec.label,
      spec.fetchTimeoutMs,
    )
    await fs.rename(tmp, model)
  } finally {
    await fs.rm(tmp, {force: true})
  }
  return model
}

# Transcription in Antoine: research note

Goal: turn a saved video or audio file into a transcript (`.txt` and `.srt` next to the file), reusing what
the Transcriber project (an OpenWhispr fork, MIT) proved works, without bending
Antoine's architecture.

## What Transcriber actually does

| Engine | How it runs | Fit for Antoine |
|---|---|---|
| whisper.cpp | Bundled `whisper-server` (OpenWhispr's fork, tag `0.0.11`), HTTP POST of 16 kHz mono WAV to `/inference` (`src/helpers/whisperServer.js:225-287, 1119-1226`) | **Yes, the engine to take** |
| Parakeet / Cohere / Qwen3 | `sherpa-onnx` websocket server, float32 frames, own chunker (`parakeetWsServer.js`, `parakeetServer.js`) | No: 680 MB model, much more moving code |
| Cloud (OpenAI, Groq, Deepgram, …) | BYO key, 25 MB upload cap (`ipcHandlers.js:15937-16356`) | No: keys, privacy, upload limits |
| `cliBridge.js` HTTP API | `POST /v1/transcribe` on 127.0.0.1:8200+, bearer token | No: needs OpenWhispr running and installed |

Its code is not liftable as-is: `whisperServer.js`, `debugLogger.js`, `modelDirUtils.js` import Electron's `app`,
every call goes through a policy gate, and it is CommonJS. What carries over is knowledge, not files:

- the whisper.cpp build to pin and the MSVC runtime DLLs that must sit beside the exe (`scripts/download-whisper-cpp.js:24-43`);
- ffmpeg first: whisper.cpp only reads 16 kHz mono PCM16 WAV (`ffmpegUtils.js:216-227`);
- `--language auto` (whisper.cpp defaults to English otherwise) and `--max-len 4096`, never `--no-timestamps`,
  which silently skips audio (`whisperServer.js:248-263`, their issues #1348, #2150);
- model URLs and sizes from `model-registry/registry/whisper.json`.

Keep OpenWhispr's MIT copyright notice in a notices file for anything copied verbatim.

## Antoine's rules this must keep

1. Machine work lives in `src/lib/*` and is shared by the CLI and the desktop app (as `ytdlp.ts`, `provision.ts`).
2. Flows depend on an engine port, not on Node: `nodeEngine` (CLI) and `ipcEngine` (window) implement it
   (`src/lib/use-download-flow.ts:30-39`).
3. Downloaded executables are verified before they run (`provision.ts:186-226`: pinned hash, temp file, `--version` check, rename).
4. The window never names anything that is executed or written. It names runs by id and files only if
   `wasSaved(file)` (`desktop/src/main/ipc.ts:43-48, 160`).
5. Every IPC channel lives in `channels.ts`, with exactly one handler; `channels.test.ts` enforces it.
6. Long runs take an `AbortSignal`, report status/progress as `RunEvent`s, and clean up partial files.

## Recommended design

**Engine:** whisper.cpp, run one-shot per file (`whisper-cli`), not as a server. Antoine transcribes one file and
exits; a server only pays off when the model must stay warm between dictations. One-shot gives `.srt`/`.txt`
output natively (`-osrt -otxt -of <base>`), progress lines (`-pp`), and kill-on-abort exactly like yt-dlp.

> Unverified: whether OpenWhispr's `whisper-cpp-win32-x64-cpu.zip` (1.2 MB, sha256 `b62b30d4…eca8`) contains
> `whisper-cli.exe`. Upstream `ggml-org/whisper.cpp` v1.9.6 publishes no Windows assets. If the zip has no CLI,
> use the fork's `whisper-server-win32-x64-cpu.zip` (sha256 `7fca7353…fd3`) started per job on a free port,
> POST `response_format=srt` then `text`, stop it. Same module surface either way.

**Model:** one, `ggml-base.bin` (148 MB, multilingual, sha256
`60ed5bc3dd14eea856493d334349b405782ddcaf0028d4b5df4088345fba2efe`). Offer `small` (488 MB,
`1be3a9b2…987b`) or `large-v3-turbo-q5_0` (574 MB, `39422170…7e2`) only if users ask for accuracy.

**Provisioning:** both binary and model downloaded on first use into `~/.antoine/bin` and `~/.antoine/models`,
pinned SHA-256 in code. Not bundled: the installer stays 145 MB, differential updates stay small, and the npm CLI
gets the same path. Generalise `installRelease` (its messages say "yt-dlp") rather than writing a second downloader.

### New and changed pieces

| Where | What |
|---|---|
| `src/lib/whisper.ts` (new) | `transcribe({whisper, model, ffmpeg, file}, {onProgress}, signal) → {txt, srt}`: ffmpeg → temp WAV, spawn whisper, parse `progress = N%`, tree-kill on abort, delete temp WAV in `finally` |
| `src/lib/provision.ts` | `ensureWhisper(onStatus, signal)`, `ensureWhisperModel(onStatus, signal)` reusing a generalised `installRelease` |
| `src/lib/use-transcribe-flow.ts` (new) | Small state machine `idle → preparing → transcribing(progress) → done({txt, srt}) / error`, taking a `TranscribeEngine` port. Kept apart from `useDownloadFlow` so the download flow is untouched |
| `src/lib/node-engine.ts` | add `nodeTranscribeEngine` |
| `src/lib/args.ts`, `headless.ts`, `cli.tsx` | `--transcribe` with `--best`/`--mp3`: after saving, write `<name>.txt` and `<name>.srt`, print their paths |
| `desktop/src/main/channels.ts` | `INVOKE.transcribe` (+ status/progress over `eventChannel(id)`); cancel reuses `SEND.cancel` |
| `desktop/src/main/ipc.ts` | `transcribe(id, file, send)`: reject unless `wasSaved(file)`, run through `track()` so cancel and `abortAll` work; add the outputs to `saved` |
| `desktop/src/preload/index.ts`, `renderer/engine.ts` | `transcribe(id, file, onEvent)` |
| `desktop/src/renderer/screens.tsx` | DoneScreen: a "Transcribe" button; progress inline; then a file card for the `.txt`/`.srt` (open, show in folder, drag) |
| `isMediaFile` | add `txt|srt` to what may be opened, or open them with "show in folder" only |

Language: auto by default. A settings row (like YouTube sign-in) only if auto-detect proves wrong in practice.

## Cheaper first step worth doing anyway

Many YouTube videos already carry captions. yt-dlp can save them with no model at all:
`--write-subs --write-auto-subs --sub-langs "<lang>.*" --convert-subs srt --skip-download`. Offer "Get captions"
when the probe's `info.subtitles`/`automatic_captions` is non-empty, and fall back to Whisper otherwise. This
touches only `ytdlp.ts` and the Done screen.

## Costs and risks

- Speed on CPU (INFERRED): `base` runs several times faster than real time on a modern laptop; `large` does not.
- Disk: 148 MB model plus about 2 MB binary, once.
- Windows: the exe needs the MSVC runtime DLLs shipped beside it (OpenWhispr's 0.0.10+ zips include them).
- Licences: whisper.cpp MIT, model weights MIT (OpenAI Whisper). ffmpeg-static is GPL-3.0, already shipped today.
- Trust: the fork's release is not signed; the pinned hash is the guarantee, so a pin bump is a reviewed code change.

## Suggested order

1. Captions via yt-dlp (small, no new binaries).
2. `whisper.ts` + provisioning + `--transcribe` in the CLI, with tests (progress parsing, abort cleanup, hash mismatch).
3. Desktop: channel, handler, preload, Done-screen button.

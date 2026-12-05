# Text to voice in Antoine with Voicebox: research note

Goal: let Antoine turn text into speech as a plugin, using [Voicebox](https://github.com/jamiepine/voicebox)
(MIT, v0.7.2, December 2026), without bending Antoine's architecture: core never imports a plugin, the window
never talks to a tool, and a plugin is a folder under `src/plugins/` plus one registry line.

**Status (December 2026):** Read aloud and both chaining changes are built, per `READ-ALOUD-PLAN.md`, in
`src/plugins/read-aloud/`. Tested against a fake Voicebox (unit tests and end to end, CLI and desktop app); not
yet run against a real Voicebox install. Dub (below) is not started.

## What Voicebox is

- A local voice studio: a Tauri app with a Python FastAPI server, 9 TTS engines (Qwen3-TTS, Kokoro, LuxTTS,
  Chatterbox, …), voice cloning from a few seconds of audio, Whisper dictation, a local LLM, an MCP server and a
  dubbing pipeline.
- The server listens on `http://127.0.0.1:17493`. It takes `--host`, `--port`, `--data-dir` and `--parent-pid`
  (it exits when that process dies).
- Size: the Windows installer is 547 MB, and the CUDA server alone is 1 GB plus 2 GB of CUDA libraries. Each engine
  downloads its model on first use (Kokoro 82M is the smallest; Qwen3-TTS 1.7B is several GB). Releases publish
  no standalone CPU server: it ships only inside the app.
- Since 0.7 the server answers only `Host: localhost|127.0.0.1|[::1]`, and rejects any `Origin` header that is not
  its own app. A request without `Origin`, like Node's `fetch` from Antoine's main process or CLI, is accepted.
  There is no token.

## The endpoints a plugin would use

| Endpoint | Use | Limits |
|---|---|---|
| `GET /health` | is Voicebox running | |
| `POST /v1/audio/speech` `{model, input, voice?, response_format, speed}` | text → audio file, synchronous, OpenAI-compatible | `input` ≤ 10 000 characters; no progress; `wav`, `mp3`, `flac`, `opus` (mp3 only if its libsndfile has it) |
| `GET /v1/audio/voices` | saved profiles and built-in presets | |
| `POST /generate` + `GET /generate/{id}/status` (SSE) + `POST /generate/{id}/cancel` | text → audio, asynchronous, cancellable | `text` ≤ 50 000 characters; needs a `profile_id` |
| `POST /dub/projects` `{path, target_languages, consent, auto_generate}` → jobs → `POST /dub/projects/{id}/export` `{format: mp4, output_path}` | dub a video into another language in its speakers' cloned voices | needs `consent: true` |

With `X-Voicebox-Client-Id: antoine` and no `voice`, Voicebox uses the voice bound to that client in its own
Settings → MCP, then its default voice. Antoine needs no voice setting of its own. When neither is set, the
reply says so in words a user can act on ("No voice given and no default voice configured…").

## How it fits the plugin contract

A **Read aloud** action, in `src/plugins/voicebox/index.ts`:

- `appliesTo`: `.txt` files, which are the transcripts Transcribe writes.
- `run(file, tools, onStatus, signal)`:
  1. `GET /health` with a short timeout. If it fails, throw "Read aloud needs Voicebox running (voicebox.sh)".
  2. Read the text and split it at sentence ends into pieces of at most 10 000 characters.
  3. For each piece, `POST /v1/audio/speech` with `response_format: 'wav'`. Pass `signal` so Cancel aborts the
     request, and report `reading aloud… N%` by pieces done.
  4. Join the pieces and encode them to `<name>.voice.mp3` with `tools.ffmpeg`. Antoine already has ffmpeg, so
     it doesn't depend on Voicebox's mp3 support.
  5. Return `[mp3]`.
- Antoine never installs Voicebox, unlike whisper.cpp: it is 0.5–3 GB and comes with its own GPU choices. The
  user installs and opens Voicebox, and the action finds it. The address is overridable with
  `ANTOINE_VOICEBOX_URL` (default `http://127.0.0.1:17493`).
- The action is about 60 lines plus a test with a fake server. It uses no new dependency, and core and IPC need
  no change.

## The two core changes it needs

Read aloud works on what Transcribe writes, but today an action only runs on the downloaded file:

1. **Desktop:** `ActionPanel` shows its output in a `FileCard` without that file's own actions. When an output
   finishes, it should ask main `actionsFor(output)` and render the same panels, so the chain is
   Download → Transcribe → Read aloud. Main already adds outputs to `saved`, so the IPC boundary stays as it is.
2. **CLI:** `runHeadless` runs each action on `report.files` only. Later actions should also receive earlier
   actions' outputs, so `antoine --best --transcribe --read-aloud <url>` chains. The order of the flags already
   sets the order of the actions.

## Later: Dub (video → another language)

Voicebox's dub pipeline transcribes, translates with its local LLM, speaks the lines in the cloned voices of the
speakers, and exports an mp4. As an action on a saved video, it would make Antoine "download this in Greek". It
needs two things the contract doesn't have yet:

- **Options for an action:** a target language. That would mean adding an optional
  `options?: {id, label, values}[]` to `FileAction`, shown as `--dub=el` in the CLI and as a select next to the
  button in the window.
- **Consent per run:** Voicebox requires `consent: true` because it clones real people's voices. A downloaded
  video's speakers didn't agree to that, so Antoine must ask on every run and never default it to true. See
  Voicebox's `RESPONSIBLE_USE.md`.

## Not a fit

- A picker row: speech isn't a format of the video being downloaded.
- Bundling Voicebox or its server inside Antoine: it adds gigabytes, Python and PyTorch, and its own updater.
  Antoine stays a small client of a separate app.
- The MCP server: it is meant for agents, and plain HTTP does the same job here with less.

## Open questions

- Should Read aloud also apply to `.srt`? It would read the lines, but the timings would be lost.
- Speed and `instructions` ("speak slowly"): leave them at Voicebox's defaults until the contract has options.
- Long transcripts on CPU: Kokoro is fast, but Qwen3-TTS on CPU may take longer than the video itself. The
  percent by pieces keeps that visible, and Cancel stops after the current piece.

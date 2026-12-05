# Video clipping in Antoine with OpenShorts: research note

Goal: let Antoine cut a saved video into short clips as a plugin, using
[OpenShorts](https://github.com/mutonby/openshorts) (MIT, December 2026, about 10k stars), without bending
Antoine's architecture: core never imports a plugin, the window never talks to a tool, and a plugin is a folder
under `src/plugins/` plus one registry line. Same shape as Read aloud with Voicebox (`VOICEBOX-PLAN.md`).

**Status (December 2026):** Make shorts is built, per `SHORTS-PLAN.md`, in `src/plugins/shorts/`, with a folder
card for its clips in the desktop app. Tested against a fake OpenShorts (unit tests and end to end, CLI and
desktop app), and run against a real OpenShorts install with a local Ollama picking the moments: a 9-minute
video gave six 1080×1920 clips with captions in about 10 minutes on the CPU. OpenShorts' pinned mediapipe
0.10.14 is gone from PyPI (upstream issue #225), so that install needed a local patch to build.

## What OpenShorts is

- An AI clip generator: from a long video it picks 3 to 15 moments of 15 to 60 seconds (more for sources past
  30 minutes, up to 60), and renders each as a finished clip: reframed to 9:16 with face tracking, captioned,
  with a hook line, a virality score, titles and descriptions.
- Python 3.11 and FastAPI, run with Docker Compose: the backend on port 8000, a React dashboard on 5175 and a
  Remotion renderer on 3100. The image carries CPU torch, YOLOv8, mediapipe, faster-whisper, PySceneDetect and
  ffmpeg, so it needs 8 GB+ of RAM and several GB of disk. An 8-minute video takes 5 to 8 minutes on CPU, about a
  minute with an NVIDIA GPU.
- Moment picking sends the transcript (never the video) to Gemini, or to any OpenAI-compatible local server
  (Ollama, LM Studio…) when `LLM_BASE_URL` is set. Anything that looks at frames (automatic layout, silent
  videos) still needs a Gemini key; without one it falls back to a plain face-tracked crop.
- The same software runs hosted at api.openshorts.app (paid from $12/month, watermarked free plan, `osk_` API
  keys). Hosting is out of scope for Antoine by default: it uploads the user's video to a third party.

## The endpoints a plugin would use (self-hosted, `http://localhost:8000`)

Read from `app.py` and `cli/openshorts_cli.py`. Self-hosted has no accounts, so no auth header is needed.

| Call | Does | Notes |
|---|---|---|
| `POST /api/uploads` `{filename}` | reserves an upload slot | answers `{upload_id, upload_url, max_mb: 2048, expires_in: 21600}` |
| `PUT /api/uploads/{id}` | the raw file bytes | streamed to disk; 2 GB cap |
| `POST /api/process` | starts a job | `{upload_id, acknowledged: true}`, plus optional `output_format` (`vertical`, `horizontal`, `square`), `captions`, `auto_hook`, `target_clips`, `clip_min_seconds`, `clip_max_seconds`, `layouts`; answers `{job_id}` |
| `GET /api/status/{job_id}` | polls the job | `{status, logs[], result}`; status is `queued`, `processing`, `delivering`, `completed` or `failed`; `result.clips[]` has `title` and `video_url` |
| `GET {video_url}` | one clip's mp4 | served from `/videos/…` |
| `DELETE /api/uploads/{id}` | drops an unused slot | |

- The Gemini key goes in an `X-Gemini-Key` header, or the server falls back to `GEMINI_API_KEY` in its own
  `.env`. Antoine should not hold the key: the user sets it on their OpenShorts server, as Voicebox keeps its own
  voice settings.
- There is no endpoint to cancel a running job. Antoine can stop waiting and delete an unused upload, but a job
  that has started runs on in OpenShorts.
- `POST /api/process` also takes a `url`, but Antoine has already downloaded the file (with the user's cookies
  when needed), so it uploads that file instead of making OpenShorts download it again.

## Ways to add it

1. **A gateway plugin to a self-hosted OpenShorts (recommended).** Same pattern as Read aloud: the user runs
   OpenShorts, Antoine sends it the file over HTTP and saves the clips. No Python or ML stack in Antoine.
2. Run OpenShorts' `main.py` directly (`python main.py -i <file> -o <dir> --format vertical`). It needs a Python
   3.11 environment with torch, YOLO, mediapipe and ffmpeg on the user's machine, outside Docker, and its output
   (a metadata JSON plus files) is less of a contract than the REST API. No.
3. Port the pipeline to Node. Tens of thousands of lines of Python and ML models. No.
4. The hosted API with an `osk_` key: possible through the same gateway by setting `ANTOINE_OPENSHORTS_URL` and a
   key, but it uploads the user's video and costs money, so it is never the default.

A manual trim (pick a start and end, ffmpeg `-ss`/`-to`) is a different and much smaller feature. The plugin
contract can't express it yet: `FileAction.run` takes a file, not options, and the window has no way to ask for
times.

## How it fits the plugin contract

`src/plugins/clips/`, mirroring `src/plugins/read-aloud/`:

- `openshorts.ts`, the gateway and the only file that knows OpenShorts' API:
  - `OPENSHORTS_URL = process.env.ANTOINE_OPENSHORTS_URL ?? 'http://127.0.0.1:8000'`;
  - a health check with `withTimeout`, reporting "Make shorts needs OpenShorts running (see its README)". Which
    route to probe is still open: `/openapi.json` exists on every FastAPI app;
  - `upload(file)`: the slot, then a PUT that streams the file with `fs.createReadStream` (Node's `fetch` needs
    `duplex: 'half'` for a stream body);
  - `process(uploadId)`, `status(jobId)` and `download(videoUrl, target)`. Errors pass on the server's `detail`.
- `clip.ts`, the shell: upload, start, poll every 2 s, pass the newest log line to `onStatus` (no percent, so the
  bar is indeterminate), then download each clip to `<name> shorts/NN <title>.mp4` beside the video. Title
  characters Windows forbids are replaced. Cancel stops polling and deletes the upload if no job started yet.
- `index.ts`: id `shorts`, label "Make shorts", a `scissors` icon (Lucide), `appliesTo` video files (`.mp4`,
  `.webm`, `.mkv`, `.mov`), help `cut the video into short vertical clips\n(needs OpenShorts running: github.com/mutonby/openshorts)`.
- Registry: `[captions, transcription, readAloud, shorts]`; the `scissors` path in `desktop/src/renderer/icons.tsx`.
- CLI: `antoine --best --shorts <url>` works with no core change, and chaining applies: `--shorts --transcribe`
  transcribes every clip.

## What it changes outside the plugin

- **Many outputs on the Saved screen: one folder card (decided).** Since c73da2b, every file an action writes
  gets its own card and action buttons; 6 to 12 clips that way won't fit at 420×520. So when an action's outputs
  all sit in one folder other than the saved file's, the done state shows a single folder card instead: a folder
  icon, "12 clips" and the folder name, with a Show in folder button. It offers no further actions;
  transcribing every clip stays a CLI chain (`--shorts --transcribe`). The rule keys on where the files are, not
  on the plugin, so `ActionPanel` needs no knowledge of shorts, and Transcribe and Read aloud (which write beside
  the saved file) keep their file cards. Show in folder reveals the first clip, which main already allows, so
  main doesn't change. The build plan is [SHORTS-PLAN.md](SHORTS-PLAN.md).
- **Wait time.** Minutes per video on CPU, so the progress line should say what OpenShorts is doing (its log
  lines are readable: "Transcribing…", "Processing Clip 3…").
- **Fair use.** Cutting someone else's video into clips to repost is where copyright risk is highest. The
  README's fair-use note should mention clipping.

## Open questions

- Which route is the best health check, and whether `video_url` is relative on self-hosted (the CLI handles both).
- Whether `result.clips[]` carries start and end times, to name files by time instead of index.
- How long OpenShorts keeps finished jobs on disk, and whether Antoine should leave them or ask it to delete them
  (no delete route was found for jobs).
- Whether to expose `output_format` and `target_clips` (through env vars, as the contract has no options yet).

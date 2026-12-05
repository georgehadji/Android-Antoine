# Make shorts: build plan

Builds what [CLIPPING-PLAN.md](CLIPPING-PLAN.md) found:

- a **Make shorts** plugin that sends a saved video to a self-hosted OpenShorts and saves the clips it makes in
  a folder beside the video;
- the **folder card**: when an action writes its files into a folder of their own, the Saved screen shows one
  card for that folder instead of one card per file.

## Ground rules from the current architecture

These hold for every step below, as they did for Read aloud ([READ-ALOUD-PLAN.md](READ-ALOUD-PLAN.md)):

- **Plugins stay leaves.** Core (`src/lib`, the desktop app) imports only `src/plugins/index.ts`, never a
  plugin's folder. A plugin may import from `src/lib`.
- **The trust boundary stays in main.** The window never talks to OpenShorts and never names a path main didn't
  save. Main already adds every action output to `saved`.
- **The contract stays as it is.** `FileAction.run(file, tools, onStatus, signal) → string[]` is enough: Make
  shorts needs no options (OpenShorts' defaults: vertical, captioned, its own clip count), and the folder card
  is decided from the returned paths alone.
- **Functional, no classes.** Plain functions and data, I/O at the edges, discriminated unions for state, and
  dependencies passed as parameters (base URL, signal), as in `voicebox.ts` and `createHandlers(deps)`.
- **No new dependencies.** Node's `fetch`, `stream` and `timers/promises` cover upload, download and polling.

## Module plan

| Module | Role | Paradigm / pattern | Why this one |
|---|---|---|---|
| `src/plugins/shorts/names.ts` | `shortsFolder(video)`, `clipPath(folder, index, title)` | **Pure functions** | Naming has the edge cases (Windows-forbidden characters, long titles, duplicates) and no I/O, so it is tested directly. |
| `src/plugins/shorts/openshorts.ts` | `health`, `upload`, `startJob`, `jobStatus`, `discardUpload`, `download` | **Gateway / anti-corruption layer** over OpenShorts' REST API, with a pure **parser** (`parseStatus`) at the boundary | The only file that knows OpenShorts' routes, JSON shapes and error bodies. The rest of Antoine sees a typed `Job` union and readable `Error`s. If OpenShorts changes, only this file does. |
| `src/plugins/shorts/make-shorts.ts` | `makeShorts({file, baseUrl}, onStatus, signal) → clip paths` | **Imperative shell** around an explicit **state machine** (uploading → waiting → saving), with resources scoped in `try`/`finally` | The job is long and has distinct phases with different statuses and different cleanup. Writing the phases as one sequence keeps the cleanup rules in one place. |
| `src/plugins/shorts/index.ts` | The `Plugin` with one `FileAction` | **Strategy** object in the **Registry** (`PLUGINS`) | How every feature plugs in: declarative id, label, icon, help, `appliesTo`, and a `run` that calls `makeShorts`. |
| `src/plugins/index.ts` | Add `shorts` | Registry (one line) | The only place a plugin is wired in. |
| `desktop/src/renderer/text.ts` | `outputFolder(source, files)` | **Pure function** | Whether outputs form a folder of their own is a rule on paths. Kept apart from React so `text.test.ts` covers it. |
| `desktop/src/renderer/screens.tsx` | `FolderCard`; `ActionPanel`'s done state picks it or the file cards | **Presentational component** plus the existing per-panel **state machine** (`ActionRun`) | The done state now has two views of one result; the choice is one call to the pure rule. |
| `desktop/src/renderer/icons.tsx` | Add `scissors` | Data (one entry) | The plugin's icon must exist, or the window falls back to a file. |

Main (`desktop/src/main`) does not change. The folder card's button reveals the first clip with the existing
`show` message, which already accepts any saved file, and Explorer opens on the shorts folder with that clip
selected. This replaces the note in `CLIPPING-PLAN.md` that main's check would have to widen to folders.

### `names.ts`

```ts
/** `Talk [id] 720p.mp4` → `Talk [id] 720p shorts`, beside it. */
export function shortsFolder(video: string): string
/** `03 The best moment.mp4`: index from 1, two digits, the title made safe for Windows, macOS and Linux. */
export function clipPath(folder: string, index: number, title: string | undefined): string
```

- Characters `<>:"/\|?*` and control characters become spaces; runs of spaces collapse; trailing dots and spaces
  go (Windows drops them silently).
- The title is cut to 80 characters at a word boundary, so the full path stays well under 260 characters.
- No title, or nothing left after cleaning: `03.mp4`.
- The index makes every name unique, even when OpenShorts gives two clips the same title.

### `openshorts.ts`

- `OPENSHORTS_URL = process.env.ANTOINE_OPENSHORTS_URL ?? 'http://127.0.0.1:8000'`. There is no settings UI,
  as with Voicebox.
- `health(base, signal)`: `GET /openapi.json` under a 3 s `withTimeout`. Refused:
  `Make shorts needs OpenShorts running (github.com/mutonby/openshorts).` Timed out:
  `OpenShorts isn’t answering. Wait for it to finish what it’s doing and try again.` (the lesson from Voicebox).
- `upload(base, file, onProgress, signal) → uploadId`:
  1. `POST /api/uploads` with `{filename}` gives `{upload_id, upload_url, max_mb}`.
  2. A file over `max_mb` fails before sending a byte, with the size and the limit.
  3. `PUT upload_url` with the body `Readable.toWeb(fs.createReadStream(file))`, `duplex: 'half'` and a
     `Content-Length`; the read stream counts bytes for `onProgress(percent)`.
- `startJob(base, uploadId, signal) → jobId`: `POST /api/process` with `{upload_id, acknowledged: true}`.
- `jobStatus(base, jobId, signal) → Job`, each poll under a 30 s `withTimeout`, so one stuck request can't hang
  the run.
- `parseStatus(json): Job`, pure and exported for tests:

  ```ts
  type Job =
    | {state: 'waiting'; log?: string}          // queued, processing, delivering
    | {state: 'done'; clips: {title?: string; url: string}[]}
    | {state: 'failed'; log?: string}
  ```

  Unknown statuses count as waiting, so a new OpenShorts state doesn't break Antoine. A `completed` job with no
  clips is `done` with `[]`. Relative `video_url`s are resolved against the base, as OpenShorts' own CLI does.
- `discardUpload(base, uploadId)`: `DELETE /api/uploads/{id}`, best effort, 3 s cap.
- `download(url, target, signal)`: `pipeline(Readable.fromWeb(body), createWriteStream(target + '.part'))` with
  the signal, then rename. A cancelled or failed download never leaves a file that looks complete.
- Errors: a non-2xx reply throws `OpenShorts: <detail>` from FastAPI's `{detail}` body (a string, or the first
  validation message), else `OpenShorts answered <status>.` A refused connection mid-run means OpenShorts
  stopped: `OpenShorts stopped answering.`

### `make-shorts.ts`

The run is a sequence of phases, each with its own status and its own cleanup:

| Phase | Status shown | On cancel or error |
|---|---|---|
| health | `making shorts…` | nothing to clean |
| uploading | `uploading… N%` | `discardUpload` (best effort) |
| waiting | OpenShorts' newest log line, else `waiting for OpenShorts…` | stop polling. OpenShorts has no cancel route, so the message says the job may still finish in its own dashboard |
| saving | `saving clips… N%` (by clips) | delete the clips this run wrote, and the folder if this run created it |

- Polling: `jobStatus`, then `await setTimeout(2000, undefined, {signal})` from `node:timers/promises`, so Cancel
  wakes it at once. There is no overall timeout: a long video on CPU takes many minutes, and only the user's
  Cancel stops it.
- A failed job throws `OpenShorts couldn’t make shorts: <last log line>`. A done job with no clips throws
  `OpenShorts found no moments to clip in this video.`
- An existing `… shorts` folder is reused. Clips with the same names are overwritten, as Transcribe overwrites
  its outputs; other files in the folder are left alone.
- Returns the clip paths in OpenShorts' order. The CLI prints one per line; the window gets them through main,
  which adds each to `saved`.

### `index.ts`

```ts
export const shorts: Plugin = {
  actions: [{
    id: 'shorts',
    label: 'Make shorts',
    icon: 'scissors',
    help: 'cut the video into short vertical clips, in a folder beside it\n(needs OpenShorts running: github.com/mutonby/openshorts)',
    appliesTo: file => /\.(mp4|webm|mkv|mov)$/i.test(file),
    run: (file, _tools, onStatus, signal) => makeShorts({file, baseUrl: OPENSHORTS_URL}, onStatus, signal),
  }],
}
```

- The registry order is `[captions, transcription, readAloud, shorts]`.
- The contract test in `plugins.test.ts` already checks the id, label, icon and help; `shorts` isn't a core flag.
- `--shorts` needs `--best` (an `--mp3` download doesn't apply, and says so through the existing "doesn’t apply"
  path). `--best --shorts --transcribe` transcribes every clip through the existing pipeline.

### Folder card: `text.ts` and `screens.tsx`

```ts
/** The folder an action's outputs share, when it isn't the source's own folder and there is more than one. */
export function outputFolder(source: string, files: readonly string[]): string | undefined
```

- It compares parent folders with the existing `pathParts`, case-insensitively when the path looks like
  Windows. One output, or outputs beside the source (Transcribe, Read aloud), give `undefined`.
- In `ActionPanel`'s done state:
  - `folder` set: `<FolderCard folder={folder} files={run.files} />`, with no `FileActions` under it.
  - otherwise: the current file cards and their `FileActions`.
- `FolderCard` reuses `FileCard`'s layout and classes: the `folder` icon, the title `12 clips`, the folder's
  name underneath, and one Show in folder button that sends `show` for `files[0]`. No drag (main's drag takes one
  file) and no Open (it would play only the first clip).
- Its accessible name says what it is: `12 clips in “Talk shorts”`.

## Order of work

Each step leaves the suite green and is its own commit, unless the standing rule (commit only when asked) says
otherwise.

1. **Folder card.** Add `outputFolder` and its tests in `text.test.ts`, then `FolderCard` and the choice in
   `ActionPanel`. It is generic: check it in the app with a fake action that writes two files into a subfolder,
   and check that Transcribe still shows file cards.
2. **Names and gateway.** Add `names.ts` and `openshorts.ts` with their tests. Tests use a real `node:http`
   server on port 0:
   - health OK, refused, and slow (timed out);
   - the PUT receives the file's bytes exactly, with upload percents;
   - a file over `max_mb` is refused before upload;
   - `parseStatus` handles every status, relative URLs and a missing clip list;
   - `detail` errors pass through;
   - a cancelled download leaves no `.part` file and no clip.
3. **The plugin.** Add `make-shorts.ts` and `index.ts` with their tests, the registry line and the `scissors`
   icon. The fake server moves a job from queued to processing to completed and serves two small clips. Tests:
   - the clips are saved in order with the right names;
   - the statuses follow the phases;
   - a `failed` job reports its last log line;
   - Cancel while uploading discards the upload;
   - Cancel while waiting stops polling;
   - Cancel while saving removes this run's clips and the folder it made.
4. **End-to-end check:**
   - Run a fake OpenShorts on port 8000 in the scratchpad. It serves two small mp4s made with ffmpeg's `testsrc`
     and moves each job through its states over a few seconds.
   - Drive the app over CDP: download a video → Make shorts → upload percent → log lines → the folder card. Then
     Show in folder, and Cancel in each phase. Check the layout at 420×520.
   - Run the CLI: `--best --shorts` and `--best --shorts --transcribe`.
   - A run against the real OpenShorts needs Docker, a multi-GB image and a Gemini key or a local LLM. Ask before
     setting that up.
5. **Docs and release.** Add Make shorts to the README's File actions section. Extend the fair-use note to cover
   clipping. Mark `CLIPPING-PLAN.md` as built, then release when asked.

## Risks and how the plan handles them

| Risk | Handling |
|---|---|
| OpenShorts not running, or busy | `health` fails fast with how to start it; slow and refused get different messages |
| No Gemini key or local LLM on the server | OpenShorts fails the job with its own message, passed through as the last log line |
| A large file | The size is checked against `max_mb` before uploading; the upload is streamed, never read into memory |
| A long job on CPU | Live log lines, no overall timeout, Cancel at any time |
| Cancel can't stop OpenShorts | The message says the job may still finish in OpenShorts; Antoine stops waiting and deletes the unused upload when it can |
| Half-written clips | Downloads go to `.part` then rename; Cancel and failure remove this run's clips |
| OpenShorts changes its API | Only `openshorts.ts` knows it; its tests pin the shapes Antoine relies on, and unknown statuses count as waiting |
| Unsafe titles as file names | `clipPath` cleans them, keeps them short and adds an index |
| Many clips on the Saved screen | The folder card |
| Reposting other people's clips | The fair-use note; Antoine adds no publishing |

## Not in this plan

- Options inside Antoine (format, clip count, captions, hook). Those wait for action options in the contract.
- Starting or installing OpenShorts from Antoine.
- The hosted OpenShorts API and `osk_` keys.
- Publishing to social networks.
- A manual trim with start and end times.

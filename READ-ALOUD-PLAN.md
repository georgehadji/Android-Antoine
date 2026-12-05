# Read aloud, and actions that chain: build plan

Builds what [VOICEBOX-PLAN.md](VOICEBOX-PLAN.md) found:

- a **Read aloud** plugin that sends a transcript to a running Voicebox and saves the speech as an mp3;
- the two core changes that let one action run on another's output: Download → Transcribe → Read aloud, in the
  window and in the CLI.

## Ground rules from the current architecture

These hold for every step below:

- **Plugins stay leaves.** Core (`src/lib`, the desktop app) imports only `src/plugins/index.ts`, never a plugin's
  folder. A plugin may import from `src/lib`.
- **The trust boundary stays in main.** The window never talks to Voicebox or names a path that main didn't
  save. Main already adds every action output to `saved`, so chaining needs no IPC change.
- **The contract stays as it is.** `FileAction`, `Tools` and `Status` are enough for Read aloud. Per
  `src/plugins/types.ts`, an extension point is added only when a real feature needs one.
- **The codebase is functional, so the plan adds no classes.** Modules are plain functions and data, with I/O at
  the edges and a discriminated union wherever there is state (`ActionRun`). Nothing here needs a class, a DI
  container or an event bus; dependencies are passed as parameters, which is how `runHeadless(…, actions)` and
  `createHandlers(deps)` already work.

## Module plan

| Module | Role | Paradigm / pattern | Why this one |
|---|---|---|---|
| `src/lib/run-tool.ts` (new, moved out of `whisper.ts`) | Run a tool to completion; stream its lines; reject with the last line of stderr | **Facade** over `child_process.spawn` | Transcribe and Read aloud both run ffmpeg. One copy keeps `windowsHide`, abort and the error shape the same. |
| `src/plugins/read-aloud/split.ts` | Split text into pieces of at most N characters, at sentence ends | **Pure function** (functional core) | It has no I/O, is deterministic and is the part most likely to have edge-case bugs, so it is tested directly. |
| `src/plugins/read-aloud/voicebox.ts` | `health(base, signal)`, `speech(base, text, signal) → Buffer` | **Gateway / anti-corruption layer** over Voicebox's HTTP API | Voicebox's endpoints, headers, PCM format and OpenAI-shaped errors stay in one file. The rest of Antoine sees bytes, or an `Error` with a readable message. If Voicebox changes, only this file does. |
| `src/plugins/read-aloud/speak.ts` | `readAloud({file, ffmpeg, baseUrl}, onProgress, signal) → mp3 path` | **Imperative shell** with scoped resources: a temp folder in `try`/`finally`, the same shape as `transcribe()` | It mirrors the existing whisper pipeline, so a reader who knows one knows the other. Cleanup can't be skipped on error or cancel. |
| `src/plugins/read-aloud/index.ts` | The `Plugin` with one `FileAction` | **Strategy** object in the existing **Registry** (`PLUGINS`) | This is how every feature plugs in. It stays declarative: id, label, icon, help, `appliesTo`, and a `run` that calls `readAloud`. |
| `src/plugins/index.ts` | Add `readAloud` to `PLUGINS` | Registry (one line) | It is the only place a plugin is wired in. |
| `src/lib/headless.ts` | Later actions also take earlier actions' outputs | **Pipeline** (a fold over the actions with a growing pool of files) | The order of the flags is the order of the actions. Each step sees everything saved so far. |
| `desktop/src/renderer/screens.tsx` | Each output of an action shows its own actions | **Composite** (a recursive `FileActions` component) plus the existing **state machine** per panel | A file and its outputs are a tree; one component renders any node of it. `DoneScreen` becomes its root. |
| `desktop/src/renderer/icons.tsx` | Add `volume` | Data (one entry) | The plugin's icon must exist, or the window falls back to a file. |

### `split.ts`

```ts
/** Pieces of `text`, each at most `max` characters, cut after . ! ? … or a line break where possible. */
export function splitText(text: string, max: number): string[]
```

- Collapse runs of whitespace, then fill each piece greedily with whole sentences.
- A sentence longer than `max` is cut at its last space before `max`, or at `max` if it has no space.
- Empty or whitespace-only text returns `[]`.
- Invariants for the tests:
  - every piece is ≤ `max`;
  - no piece is empty;
  - joining the pieces with spaces gives back the normalized text.

### `voicebox.ts`

- `VOICEBOX_URL = process.env.ANTOINE_VOICEBOX_URL ?? 'http://127.0.0.1:17493'`. There is no settings UI.
  Pointing it at Voicebox on another machine works, because Voicebox accepts non-loopback connections with any
  `Host`.
- `health(base, signal)`: `GET /health` under a 3 s `withTimeout`. If nothing answers, throw
  `Read aloud needs the Voicebox app running (voicebox.sh).`
- `speech(base, text, signal)`:
  - Send `POST /v1/audio/speech` with body `{model: 'tts-1', input: text, response_format: 'pcm'}` and header
    `X-Voicebox-Client-Id: antoine`.
  - Omit `voice`, so Voicebox picks the voice bound to "antoine" in its Settings → MCP, then its default voice.
  - Send no `Origin` header, so the call passes Voicebox's Host and Origin checks.
  - On success, return the body: 16-bit mono PCM at 24 kHz. Voicebox resamples any engine to that rate.
  - On a non-2xx reply, throw `error.message` from Voicebox's OpenAI-shaped body. It is already written for
    people, e.g. "No voice given and no default voice configured…", or the 400 that says the engine's model
    isn't downloaded yet.
  - There is no flat timeout: a CPU engine can take minutes per piece. Only the user's Cancel aborts.
- Tested against a real `node:http` server on port 0:
  - health OK, and connection refused;
  - PCM bytes passed through unchanged;
  - an error body becomes its message;
  - the `X-Voicebox-Client-Id` header is sent;
  - the request is aborted on cancel.

### `speak.ts`

1. `pieces = splitText(await readFile(file), 10_000)`. If empty, throw `There’s no text to read aloud.`
2. Make a temp folder `antoine-voice-*`. For each piece, append `await speech(…)` to `speech.pcm`, and report
   `reading aloud… N%` weighted by characters done.
3. Run ffmpeg through `runTool`:
   `-nostdin -loglevel error -f s16le -ar 24000 -ac 1 -i speech.pcm -c:a libmp3lame -q:a 4 <out>`.
   Raw PCM can be appended and joined with no WAV-header or concat-list handling. If ffmpeg is missing (ENOENT),
   say `Reading aloud needs ffmpeg. Install it and try again.`, as Transcribe does.
4. The output goes beside the text file as `<name>.voice.mp3`:
   - From `x.txt` that gives `x.voice.mp3`, which never overwrites the downloaded `x.mp3`.
   - It overwrites an earlier `x.voice.mp3`, as Transcribe overwrites its own outputs.
   - ffmpeg writes to the temp folder and the file is then copied, because the temp folder can be on another
     drive.
5. In `finally`, remove the temp folder. On abort, throw `Reading aloud cancelled.`
6. Tested with a fake Voicebox and a fake ffmpeg, the way `headless-run.test.ts` patches `child_process.spawn`:
   - the pieces arrive in order;
   - percent statuses are reported;
   - the output name is right;
   - no temp folder is left after success, failure or cancel.

### `index.ts`

```ts
export const readAloud: Plugin = {
  actions: [{
    id: 'read-aloud',
    label: 'Read aloud',
    icon: 'volume',
    help: 'read the transcript aloud into an .mp3 (with --transcribe)\n(needs the Voicebox app running: voicebox.sh)',
    appliesTo: file => /\.txt$/i.test(file),
    run: async (file, tools, onStatus, signal) => {
      onStatus('reading aloud…')
      await health(VOICEBOX_URL, signal)
      return [await readAloud({file, ffmpeg: tools.ffmpeg, baseUrl: VOICEBOX_URL}, p => onStatus(`reading aloud… ${p}%`), signal)]
    },
  }],
}
```

- The registry order is `[captions, transcription, readAloud]`.
- The contract test in `plugins.test.ts` already checks the id. `read-aloud` passes its pattern and isn't a core
  flag.

## Chaining

### CLI: `src/lib/headless.ts`

Replace "each action runs on `report.files`" with a pool of files that grows:

```ts
let pool = report.files
for (const action of requested) {
  const inputs = pool.filter(file => action.appliesTo(file))
  if (inputs.length === 0 && pool.length > 0) { /* existing “doesn’t apply” message, failed = true */ }
  const written: string[] = []
  for (const file of inputs) { …run…; written.push(...outputs) }
  pool = [...pool, ...written]
}
```

- `antoine --mp3 --transcribe --read-aloud <url>` prints the mp3, the .txt, the .srt, then the .voice.mp3, each
  on its own line.
- An action runs only on files that existed before it started, never on its own outputs, so it can't loop.
- Test in `headless-run.test.ts`: two fake actions, where B applies only to A's output. Check that B runs, the
  output order, and that `--b` alone still reports "doesn’t apply".
- The `--help` line for `--read-aloud` says "with --transcribe".

### Desktop: `desktop/src/renderer/screens.tsx`

Extract the list that `DoneScreen` renders into a recursive component:

```tsx
/** The actions for one saved file, each with its panel; `ran` holds the ids already used up this chain. */
function FileActions({filepath, ran}: {filepath: string; ran: readonly string[]})
```

- It owns the `actions(filepath)` fetch, the `live` guard, and the "Couldn’t list…" error that live in
  `DoneScreen` today.
- It renders one `ActionPanel` per action whose id isn't in `ran`. This stops loops through the user's own
  clicks, such as Transcribe → Read aloud → Transcribe on the `.voice.mp3`. Each action is offered once per
  chain.
- In its done state, `ActionPanel` renders `<FileActions filepath={first} ran={[...ran, action.id]} />` under
  the output's `FileCard`. Only the first output gets actions: the `.srt` from Transcribe is listed as
  "Also saved".
- `DoneScreen` renders `<FileActions filepath={filepath} ran={[]} />`.
- Main is unchanged:
  - `actionsFor` already accepts outputs, because `runAction` adds them to `saved`;
  - `isMediaFile` already opens `.mp3`;
  - leaving the screen still cancels any running panel through each panel's own effect.
- Layout: three cards and two status lines must fit the minimum 420×520 window. Check this in the app. If they
  don't fit, add `overflow-y: auto` to the done screen's container rather than shrinking the cards.

## Order of work

Each step leaves the suite green and is its own commit.

1. **Extract `runTool`.** Move `run` from `whisper.ts` to `src/lib/run-tool.ts` and export it. `whisper.ts`
   imports it. No behaviour changes; the whisper tests must still pass unchanged.
2. **Chaining in the CLI.** Change `headless.ts` and add its test. This works with today's plugins and is
   independent of Voicebox.
3. **Chaining in the window.** Add `FileActions` and its recursion. Check in the app that Transcribe on an
   mp3 → its .txt card → still no further action (Read aloud isn't registered yet), with no regression.
4. **The Read aloud plugin.** Add `split.ts`, `voicebox.ts`, `speak.ts`, `index.ts` and their tests, the
   registry line, and the `volume` icon.
5. **End-to-end check:**
   - Start a tiny fake Voicebox on port 17493 that answers `/health` and returns 1 s of PCM silence.
   - Drive the app over CDP: Download mp3 → Transcribe → Read aloud → a `.voice.mp3` card, then Cancel mid-way.
     Do the same with the CLI.
   - A test against the real Voicebox needs it installed (547 MB plus a model). Ask before downloading it.
6. Update `VOICEBOX-PLAN.md`'s status and the README's feature list, then release.

## Risks and how the plan handles them

| Risk | Handling |
|---|---|
| Voicebox not running, or no voice set | `health` fails fast with how to fix it; Voicebox's own "no voice" text is shown as is |
| Engine model not downloaded in Voicebox | Voicebox answers 400 with what to download; the message is passed through and Antoine never starts a download there |
| A slow CPU engine on a long transcript | Percent by pieces, Cancel between and during pieces; no timeout that would kill a long but healthy run |
| Voicebox changes its API | Only `voicebox.ts` knows it; the gateway's tests pin the shapes Antoine relies on |
| ffmpeg missing | The same message as Transcribe |
| Chains that loop or never end | CLI: an action never sees its own outputs. Window: each action is offered once per chain |
| A voice the user cloned from someone else | Voicebox's responsibility and settings; Antoine only names a client id and never sends audio for cloning |

## Not in this plan

- Choosing a voice, speed or language inside Antoine. That waits for action options, which Dub needs anyway.
- Installing or starting Voicebox from Antoine.
- Dub.
- Read aloud for `.srt`.

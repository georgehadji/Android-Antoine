# Shared test cases

Two test suites read these files:

- the TypeScript tests in `src/lib/` (`npm test`);
- the Kotlin tests of the Android app's `core` module (see `docs/ANDROID-PLAN.md`, step 4).

A rule that changes on one side must change here, so the other side fails until it follows.

## Rules for all files

- An English text (`message`, `label`, `warning`) is the desktop's exact wording. The Android app keeps its wording in `strings.xml`, so its tests compare the kind (`error`, `failure`), not the text.
- Folders are written the POSIX way (`/out/...`).
- `name` and `note` are for people. Tests use `name` as the test's title.
- JSON has no `NaN` and no `undefined`. Cases that need them stay in the TypeScript tests.

## Files

| File | Function | A case is |
|---|---|---|
| `clip.json` | `parseTime`, `parseClip`, `clipLabel`, `isClip` | input and result. `seconds: null` and `clip: null` mean "none". A failed `parseClip` has `error` (the kind) and `message`. |
| `choices.json` | `buildChoices` | `info` (what the probe returns) and the complete list of `choices`. |
| `download-args.json` | `downloadArgs` | `opts`, then: `has` (each list must appear as a run of arguments next to each other), `hasNot` (arguments that must be absent), `output` (the value after `-o`). The complete argument list differs between desktop and Android, so the cases name only the shared part. |
| `errors.json` | `cleanYtDlpError`, `isBotCheck`, `isExpiredLinkError` | `stderr` from yt-dlp, the cleaned `message`, and `failure`: `BotCheck`, `ExpiredLink` or `Tool`. |
| `flow.json` | the download flow (`use-download-flow.ts`, `reduce()` on Android) | a list of `steps`. See below. |
| `signature.json` | `verifyDetachedSignature` | a change to the real pair in `signature/`, and `valid`. |
| `urls.json` | `isProbablyUrl`, `detectPlatform` | `isProbablyUrl`: an `input` and whether it is `ok`. `detectPlatform`: a `url`, the platform `key` (`generic`: a site we don't know, named by its `host`; `unknown`: not a link). The labels are English and stay in the TypeScript code. |
| `checksums.json` | `checksumFor` | a `SHA2-256SUMS` text (`sums`), an `asset`, and the `hash` it gets (`null`: none). |

## `flow.json` steps

A step is an event or an expectation.

Events:

| Event | Meaning |
|---|---|
| `Submit` | the user enters `text` |
| `ProbeStatus` | the setup reports `status` |
| `Probed` | the probe returns `info` |
| `Pick` | the user picks choice `index`, with an optional `clip` and playlist `items` |
| `Finished` | the download saved `files`, with an optional `warning` |
| `Failed` | the probe or the download failed with `message` |
| `Back` | the user goes back |

An `expect` step names what must be true next:

- `phase`: a name alone, or the complete phase.
- `choices`: how many choices are shown.
- `urlInput`: the text in the link box.
- `history`: the links remembered.
- `outcomes`: the results reported to the caller.
- `discarded`: the probe's info files released.
- `aborted`: the running download was cancelled.
- `download`: options the download started with. `null` means "not set".

## `signature.json` fields

- `flipData`, `flipSignature`: flip the lowest bit of the byte at this position.
- `signatureHex`: use these bytes as the signature.
- `signatureLength`: keep only this many bytes of the signature.
- `trusted: false`: verify with no trusted key.
- A negative number counts from the end.

The two files in `signature/` are signed bytes. `.gitattributes` stops Git from changing their line endings.

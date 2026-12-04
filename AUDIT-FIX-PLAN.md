# Audit fix plan (ponytail audit, 2026-11-06)

This plan covers all 8 numbered findings from the audit, plus the 3 smaller items it left out.
It also adds one item found while planning (§12). Nothing here is implemented yet.

## Ground rules

- **Keep the current layers.** `cli.tsx` is the entry shell. `app.tsx` and the components render.
  `use-yoink-flow.ts` is the state machine. `lib/*` holds the logic that does not need a terminal.
  No new layers, frameworks or dependencies.
- **Functional core, imperative shell.** Each fix puts its decision in a small pure function:
  parse, check, or build arguments. Thin code around it does the I/O. The pure function gets the
  test. Examples already in the repo: `checksumFor`, `parseDownloadLine`, `buildChoices`.
- **Fail closed on trust.** If yt-dlp can't be verified, nothing gets installed or swapped in.
  The error tells the user what to do.
- **Tests use the existing technique.** Patch `child_process.spawn` (or `fetch`) before the
  dynamic import, then call `syncBuiltinESMExports()`. Each test file runs in its own process.
- **One commit per step.** Every step can be reverted alone with `git revert <sha>`.
- **Done means** `npm test`, `npm run typecheck` and `npm run build` pass locally, and CI passes
  on ubuntu + windows × node 22/lts.

## Order

| Phase | Items | Files | Why this order |
|---|---|---|---|
| A. Quick, independent | 3, 5, 6, 7, 8, 11 | `cli.tsx`, `format.ts`, `ytdlp.ts`, `theme.ts`, `args.test.ts`, `FIX-PLAN.md` | Small, low risk. Removes noise before the bigger change. |
| B. Provisioning rework | 2, 9, 10, then 1 | `provision.ts`, new `release-signature.ts`, provision tests, fixtures | One file, one design. 9 and 10 fall out of 2. 1 builds on the new helper. |
| C. Tests for untested logic | 4 | `ytdlp.ts`, `use-yoink-flow.ts`, `headless.ts`, `cli.tsx`, new tests, `ci.yml` | Pulls two rules out of shell code so they can be tested. |
| D. Found while planning | 12 | `use-yoink-flow.ts` | Confirm first, then a one-line fix. |

Phase A steps don't depend on each other. Phase B steps must go in the order listed.

---

## Phase A — quick fixes

### 3. Clean up on SIGTERM / SIGHUP (`src/cli.tsx`)

**Problem.** Cleanup lives in `process.on('exit')`: leave the alternate screen, turn off mouse
tracking, kill yt-dlp (`ytdlp.ts:285`). Node's default action for SIGTERM and SIGHUP ends the
process without running `exit` handlers.

**Design.** Each mode needs a different response, so add one line to each branch:

- **Scripted mode** (`cli.tsx:65`): treat TERM and HUP like Ctrl-C. Abort the controller. The
  download promise then rejects with "Download cancelled". `removePartials` deletes half-written
  files, and the existing `catch` exits with code 1.
  ```ts
  for (const signal of ['SIGINT', 'SIGTERM', 'SIGHUP'] as const) process.once(signal, () => controller.abort())
  ```
- **Text UI** (next to the `uncaughtException` handlers, `cli.tsx:110`): exit with the standard
  code, which runs the `exit` handlers.
  ```ts
  for (const signal of ['SIGTERM', 'SIGHUP'] as const) {
    process.on(signal, () => process.exit(128 + os.constants.signals[signal])) // 143 / 129; runs the exit handlers
  }
  ```
  `.part` files stay. yt-dlp resumes from them next time, as it does after a stall.

**Security / safety.** `once` in scripted mode means a second signal still kills the process,
so a stuck abort can't trap the user.

**Windows note.** A SIGTERM from outside never reaches a Windows process (it uses
`TerminateProcess`). SIGHUP does arrive when the console window closes. So the HUP case is the
one that matters on Windows.

**Test.** Add one case to the new `cli` exit-code test (§4c). Start a scripted run, send
`SIGTERM` (skip this on win32), and assert the exit code is 1 and no `.part` file is left.
**Size:** +4 lines.

### 5. `shortenPath` and look-alike home folders (`src/lib/format.ts:29`)

**Problem.** It uses a plain prefix check. With home `/home/al`, the path `/home/alice/x.mp4`
shows as `~ice/x.mp4`.

**Design.** Count it as "in home" only when the next character is a separator, or when the path
is home itself. Keep the original text. Don't use `path.relative`: it rewrites separators and
behaves differently per OS, which would make the pure function OS-dependent in tests.
```ts
const next = filepath[homedir.length]
const inHome = filepath.startsWith(homedir) && (next === undefined || next === '/' || next === '\\')
const pretty = inHome ? `~${filepath.slice(homedir.length)}` : filepath
```

**Test** (new `format.test.ts`):
- `/home/al/x.mp4` → `~/x.mp4`
- `/home/alice/x.mp4` → unchanged
- `C:\Users\al\D\x.mp4` with home `C:\Users\al` → `~\D\x.mp4`
- `C:\Users\al2\x.mp4` → unchanged

Pure function, so it runs the same on both CI operating systems. **Size:** +2 lines.

### 6. Strip control characters from yt-dlp error text (`src/lib/ytdlp.ts:408`)

**Problem.** `cleanYtDlpError` passes on website-supplied text. Scripted mode prints it raw with
`console.error`, so escape sequences can reach the terminal. In the TUI, Ink strips them
(verified with Ink 7.1).

**Design.** Add a pure helper next to the other text helpers in `format.ts` and apply it once, in
`cleanYtDlpError`. Every error path uses that function: probe, download, playlist warning.
```ts
/** Drop C0/C1 control characters (ESC, BEL, CSI…) so untrusted text can't drive the terminal. */
export const stripControlChars = (text: string) => text.replace(/[\u0000-\u001f\u007f-\u009f]/g, '')
```
C1 (`\u0080-\u009f`) is in the range on purpose: some terminals treat `\u009b` as CSI.

**Also check (no code unless it fails).** Scripted mode prints file paths to stdout, and those
contain the title. yt-dlp's filename sanitizer should already drop control characters. Confirm
with one stand-in run whose title holds `\x1b]0;x\x07`. If they get through, report it — don't
"fix" the path. A changed path would point to a file that doesn't exist.

**Test.** Add a case to `ytdlp.test.ts`: `ERROR: [youtube] abc: bad \x1b]52;c;ZXZpbA==\x07 thing`
→ `abc: bad ]52;c;ZXZpbA== thing`. The part that matters: no `\x1b` and no `\x07` left.
**Size:** +2 lines.

### 7. Dead lines in the theme files (`src/theme.ts:3,5`, `src/lib/args.test.ts:4`)

- `theme.ts:3` → `import type {ThemeMode} from './theme-mode.js'` (`THEME_MODES` is unused here).
- `theme.ts:5` → `export {nextThemeMode, type ThemeMode} from './theme-mode.js'`. `app.tsx` needs
  `nextThemeMode`. Nothing outside the tests needs `isThemeMode` or `THEME_MODES` from here.
- `args.test.ts:4` → import `isThemeMode` and `nextThemeMode` from `../theme-mode.js`, and
  `themeFor` from `../theme.js`.

**Check.** Run grep after the edit. The only importers of `THEME_MODES` should be in
`theme-mode.ts`. Typecheck catches any import that's left. **Size:** −2 lines.

### 8. Delete the finished plan (`FIX-PLAN.md`)

`git rm FIX-PLAN.md`. Every item in it shipped, and git history keeps it. Add one line to
`ARCH-AUDIT.md` that points to the commit range of this plan. **Size:** −421 doc lines.
When this plan is done, delete it the same way.

### 11. A literal `%` in `-o` gets expanded (`src/lib/ytdlp.ts:322`)

**Problem.** The output folder is joined into yt-dlp's `-o` template. A folder named
`~/clips/100%(raw)` gets read as template fields. Files land in a different folder, or yt-dlp
rejects the template.

**Design.** Pull the argument list out of `download()` into a pure, exported function. This is
also the seam that §4 needs. Escape the folder there. In yt-dlp output templates, `%%` is a
literal `%`.
```ts
export function downloadArgs(opts: DownloadOptions): string[] { /* the current list, unchanged, except: */
  // a literal % in the folder name must not start a template field
  path.join(opts.outDir.replaceAll('%', '%%'), OUTPUT_TEMPLATE),
}
```
`download()` calls `downloadArgs(opts)`. Name the existing inline options type
`DownloadOptions`, so `download`, `downloadArgs` and §4a share it.

**Test** (`ytdlp.test.ts`): with `outDir: '/x/100%(id)s'`, the value after `-o` starts with
`/x/100%%(id)s`, and `OUTPUT_TEMPLATE` is still unescaped. Do one real-binary check by hand:
download into a `50%` folder. **Size:** +3 lines, plus moved lines.

---

## Phase B — provisioning rework (`src/lib/provision.ts`)

### 2. Verify yt-dlp against a signing key held in the repo

**Problem.** `SHA2-256SUMS` and the binary come from the same release. A tampered release passes
the check. The weekly `-U` self-update uses the same trust: yt-dlp's own updater checks
`SHA2-256SUMS` only (verified in `yt_dlp/update.py`), not the signature.

**Facts checked while planning:**
- Release `2026.10.26` ships `SHA2-256SUMS.sig` and `SHA2-512SUMS.sig`.
- The `.sig` is a binary OpenPGP v4 signature packet. In bytes: `89 02 33 04 00 01 0a`, which
  means old-format tag 2, length 563, version 4, type 0x00 (binary document), RSA, SHA-512.
- Its hashed area holds the issuer fingerprint `AC0CBBE6848D6A873464AF4E57CF65933B5A7581`.
- yt-dlp publishes the key as `public.key` in its repo.

**Options considered:**
- *Pin a version and its hashes in the repo.* Rejected. The 7-day `-U` then pulls an unverified
  binary anyway, so the pin protects only the first week.
- *Shell out to `gpg`.* Rejected. It isn't installed on most Windows machines or in many
  containers.
- *A small OpenPGP signature checker on `node:crypto`.* **Chosen.** About 50 lines, no
  dependency. The trust anchor becomes the key in our repo, which ships through the npm package.

**Design.**

1. **New pure module `src/lib/release-signature.ts`.** It exports
   `verifyDetachedSignature(data: Buffer, sig: Buffer, keys: TrustedKey[]): boolean`. The key
   type is `TrustedKey = {fingerprint: string; key: KeyObject}`. Steps:
   - Parse one packet header. Accept old format (`0x88`–`0x8b`) and new format (`0xc2`).
     Reject any other tag.
   - Require version 4, type `0x00`, public-key algorithm 1 (RSA), and hash algorithm 8
     (SHA-256) or 10 (SHA-512).
   - Read the hashed subpackets. Require an issuer-fingerprint subpacket (type 33) that matches a
     trusted key. Never trust the *unhashed* issuer key ID: anyone can change it.
   - Build the signed message: `data ‖ sig[version … end of hashed subpackets] ‖ 0x04 0xff ‖
     uint32be(length of that slice)`.
   - Read the MPI and left-pad it to the modulus length.
     `crypto.verify('sha512' | 'sha256', message, key, signature)` hashes the message and checks
     the PKCS#1 v1.5 padding.
   - Any parse error or out-of-bounds read → return `false`. Never throw on untrusted input.
2. **The key as a constant.** It lives in the same module, as a JWK
   `{kty: 'RSA', n, e}` → `createPublicKey({key, format: 'jwk'})`. Store it with its fingerprint
   in an exported `TRUSTED_KEYS` array. To get it: export `public.key` once, then confirm the
   fingerprint. A test recomputes the v4 fingerprint from `n`, `e` and the creation time (SHA-1
   over the key packet) and compares it to the constant. That way a pasting mistake fails CI.
   An array leaves room for a key rotation: a new Yoinks release can add the next key before
   yt-dlp switches to it.
3. **In `provision.ts`, one shared path for first install and update:**
   ```ts
   async function fetchVerifiedSums(signal: AbortSignal): Promise<string>
   // fetch SHA2-256SUMS and SHA2-256SUMS.sig in parallel, verify, or throw
   // "yt-dlp's release signature didn't check out. <INSTALL_YOURSELF>"

   async function installRelease(local: string, asset: string, expected: string, signal: AbortSignal): Promise<void>
   // download to a unique temp file → sha256 → chmod → `--version` runs → rename over `local`
   // this is today's body of ensureYtDlp, moved here unchanged except for the temp name (§10)
   ```
   First install: `checksumFor(await fetchVerifiedSums(...), asset)` → `installRelease`.
   §9 covers the update.

**Security notes:**
- What's verified is the bytes of the SUMS file, before parsing. `checksumFor` still rejects
  malformed hashes.
- The fetch timeout (`FETCH_TIMEOUT_MS`) covers the `.sig` fetch too.
- No env override for the keys. A test seam is the exported `TRUSTED_KEYS` array, which tests
  push a generated key into. Code inside the process could already do anything, so this adds no
  real attack surface. Add a comment saying so.
- **Trade-off to accept:** if yt-dlp rotates its key without warning, first installs fail closed
  with "install yt-dlp yourself" until Yoinks ships the new key. Updates keep the working copy.

**Tests:**
- `release-signature.test.ts` with a **real fixture**: `src/lib/fixtures/SHA2-256SUMS` and
  `SHA2-256SUMS.sig` from release `2026.10.26`, a few KB in total.
  - The real pair verifies.
  - Flipping one byte of the SUMS fails.
  - Flipping one byte of the signature fails.
  - Changing the hashed fingerprint fails.
  - An empty or short buffer returns `false` and doesn't throw.
- `provision-fetch.test.ts`: generate an RSA key in the test and push it into `TRUSTED_KEYS`.
  Sign the test SUMS with a 15-line helper that builds a v4 signature packet. Add cases for a
  missing `.sig` and a bad `.sig`. In both, nothing gets installed and the bin folder stays empty.

**Size:** about +90 lines (module + provision changes), about +80 test lines, fixtures.
**Rollback:** revert the commit. This brings back the same-origin checksum and `-U`.

### 9. Esc doesn't stop a running update (the smaller item; fixed by §2)

**Problem.** `updateIfStale` runs `-U` with no abort signal. Esc during "updating yt-dlp…" waits
up to 60 s.

**Design.** Replace `-U` with the verified path from §2, and pass the caller's `signal` through.
```ts
async function updateIfStale(local, asset, onStatus, signal) {
  if (fresh) return
  onStatus('checking for a yt-dlp update…')
  try {
    const expected = checksumFor(await fetchVerifiedSums(signal), asset)
    if (expected && expected !== (await sha256File(local))) await installRelease(local, asset, expected, signal)
    stamp(now)
  } catch (error) {
    if (signal?.aborted) throw error // Esc: stop right away and leave the old copy alone
    stamp(now - STALE_AFTER_MS + RETRY_AFTER_MS) // offline / rate-limited / locked file: retry in a day
  }
}
```
- When the copy is already current, the check costs about 2 KB of network (SUMS and sig), not
  18 MB.
- On Windows, a rename over a copy another Yoinks window is running fails with `EPERM`/`EBUSY`.
  That ends up in the retry-in-a-day branch, which is correct.
- The existing tests in `provision-update.test.ts` change from counting `-U` calls to counting
  fetches. Add cases: "Esc during the update rejects and leaves the old file" and "a matching
  hash only refreshes the timestamp".

### 10. Two first runs at once share one temp file (the smaller item; fixed by §2)

**Problem.** Both runs write `${local}.download`, so their writes can mix.

**Design.** Name the temp file in `installRelease` uniquely:
`${local}.${process.pid}-${randomUUID()}.download`. `rename` is atomic on the same volume. The
second rename replaces an identical verified file, or on Windows hits `EPERM` because the first
copy is running. In that case, run `commandWorks(local, ['--version'])`. If it succeeds, use the
copy that's there instead of failing.
`// shortcut: a hard kill mid-download leaves a stray *.download file; sweep old ones if they ever pile up`
The existing fetch tests match `endsWith('.download')`, so they still pass. **Size:** +4 lines.

### 1. Old system yt-dlp is never checked (`src/lib/provision.ts:55`)

**Problem.** A yt-dlp on PATH wins even when it's a year old. A distro package often is, and then
downloads fail with raw extractor errors.

**Design.** Prefer our own managed copy when the system one is old, and fall back to the system
one if we can't get ours. This needs no UI changes.
1. Split `commandWorks` into `commandOutput(cmd, args, timeout): Promise<string | undefined>`,
   which returns stdout on exit 0 (stdio `['ignore', 'pipe', 'ignore']`). Keep `commandWorks` as
   a one-line wrapper around it.
2. Add a pure, exported function:
   ```ts
   /** yt-dlp versions are release dates (2026.10.26, nightlies add .123456). Unreadable → not outdated. */
   export function isOutdated(version: string, now = Date.now()): boolean
   ```
   Parse `^(\d{4})\.(\d{1,2})\.(\d{1,2})` → `Date.UTC`. Return true when the date is more than
   `SYSTEM_MAX_AGE_MS = 90 days` old. Dev or git builds that don't parse → `false`, so a user's
   own build is never overridden.
3. `ensureYtDlp`:
   ```ts
   const systemVersion = await commandOutput('yt-dlp', ['--version'])
   if (systemVersion !== undefined && !isOutdated(systemVersion)) return 'yt-dlp'
   try {
     return await ensureManagedYtDlp(onStatus, signal) // today's local-copy / update / first-install path
   } catch (error) {
     if (systemVersion === undefined || signal?.aborted) throw error
     onStatus(`using your yt-dlp ${systemVersion.trim()} — it's old, so some sites may fail`)
     return 'yt-dlp'
   }
   ```

**Decision (2026-11-06): fetch a fresh copy.** This changes behavior. A user with an old system
yt-dlp gets an 18 MB download on first run, into `~/.yoinks/bin`. The rejected alternative was
to keep the system copy and add an "N days old" hint to failure messages. That would need
plumbing through `use-yoink-flow` and `cli.tsx`, and it would still leave the download broken.

**Security.** The managed copy goes through the verified path from §2. The system binary is
still used only as a working fallback, never as something we change.

**Tests:**
- `provision.test.ts`: `isOutdated` with `2026.10.26` (fresh), `2025.01.01` (old),
  `2026.10.26.123456` (nightly, fresh) and `abc` (false).
- `provision-fetch.test.ts`: a stub where `yt-dlp --version` prints `2024.01.01` → the managed
  copy gets installed and returned. Plus a variant where the fetch fails → `'yt-dlp'` is
  returned, along with the status line.

**Size:** about +20 lines.

---

## Phase C — tests for untested logic (§4)

Two rules today live inside shell code: the expired-link retry (in a React hook) and the exit
codes (at the top level of `cli.tsx`). There's no Ink testing library, and none will be added.
So move each rule into `lib/` as a plain async function, and test that.

### 4a. Expired-link retry → `downloadWithRefresh` in `ytdlp.ts`

```ts
/** Download from the probe's cached info; if its media links have expired (403/410), extract fresh once. */
export async function downloadWithRefresh(opts: DownloadOptions, handlers: DownloadHandlers & {onRefresh?: () => void}, signal?: AbortSignal)
```
The body is the `try/catch` from `use-yoink-flow.ts:147-157`, moved unchanged.
`use-yoink-flow` calls it with `onRefresh: () => setPhase(…refreshing: true)`. The hook loses
about 8 lines.

**Test** (`ytdlp-refresh.test.ts`, stand-in pattern from `ytdlp-cancel.test.ts`). The stand-in
records its argv to a file. When given `--load-info-json`, it prints
`ERROR: unable to download video data: HTTP Error 403: Forbidden` to stderr and exits 1.
Otherwise it prints an absolute path and exits 0. Assert:
- The result is that path.
- `onRefresh` was called once.
- The second call has no `--load-info-json`.

A second case: an error with no 403/410 (`HTTP Error 404`) is not retried, and only one call
happens.

### 4b. `probe()`

**Test** (`ytdlp-probe.test.ts`, same stand-in):
- Valid JSON → `info.title` matches, and `infoJsonPath` exists with the same content.
- Exit 1 with an `ERROR:` line → the cleaned message.
- Exit 0 with non-JSON output → `Could not parse video info`.

Clean up the info file afterwards with `discardInfoJson`.

### 4c. Exit codes → `runHeadless` in `headless.ts`

Move the body of `cli.tsx:62-93` into
```ts
export async function runHeadless(args: CliArgs, outDir: string, io: {out: (line: string) => void; err: (text: string) => void; isTTY: boolean}, signal: AbortSignal): Promise<number>
```
It returns the exit code: 0 when done, 1 on error or when the playlist finished with failures.
`cli.tsx` keeps only the signal wiring and `process.exit(await runHeadless(…))`.

**Test** (`headless-run.test.ts`, stand-in yt-dlp plus a spawn stub so `ensureYtDlp` resolves):
- Success → 0, and `out` received exactly the file path.
- yt-dlp exits 1 → 1, and `err` starts with `yoinks:`.
- Playlist where one entry fails → 1, and the finished files are still printed to `out`.
- Aborted → 1, with no `.part` left. This covers §3's scripted-mode path on every OS without
  sending a real signal.

### 4d. `install.sh`

Add a CI step on the ubuntu job only: `shellcheck install.sh`. shellcheck is preinstalled on
GitHub's ubuntu runners. Fix whatever it reports. A full install test would need network and a
global npm prefix, and isn't worth the cost.

**Size:** about +40 lines moved, about +150 test lines, 1 CI line.

---

## Phase D — found while planning

### 12. Quitting the TUI mid-download may keep Node alive until the download finishes

**Evidence (not yet conclusive).** In the quit harness from the audit (run 2), Ink exited right
after Ctrl-C. The process then lived another **58.7 s** — the rest of the stand-in download —
before exiting. `use-yoink-flow` never aborts its controller on unmount. So the yt-dlp child's
pipes keep the event loop alive, and the download finishes into the folder after the user quit.

**Confirm first.** Rerun the scratch harness with a real TTY, or by hand: start a long download,
press Ctrl-C, and time how long the shell prompt takes to come back.

**Fix if confirmed** (`use-yoink-flow.ts`). One effect, so the hook owns the lifecycle of what it
starts:
```ts
useEffect(() => () => abortRef.current?.abort(), []) // quitting mid-run cancels it, so partials are removed
```
The abort runs through the existing cancel path: kill the tree, then `removePartials`. Node then
exits on its own.

**Test.** Covered at the unit level by §4c's abort case, plus the manual timing check.
**Size:** +1 line.

---

## Final check (after all phases)

1. `npm test`, `npm run typecheck` and `npm run build` pass on Windows locally.
2. Push and wait for green CI on all 4 jobs.
3. Real first run on a clean folder (`YOINKS_BIN_DIR=$(mktemp -d)`) against live GitHub. This
   checks the real signature, and a real `--best` download from it.
4. Real update path: set the managed copy's mtime 8 days back and launch. Expect "checking for a
   yt-dlp update…" and no 18 MB download when the copy is current.
5. Then delete this file (§8) and update `ARCH-AUDIT.md`.

## Not covered

- macOS. CI has no macOS runner, so the signature and install path there are checked only by
  code reading.
- Linux musl (Alpine). The release ships `yt-dlp_musllinux`, but `ytDlpAssetName` doesn't map
  musl. Today's "can't run on this system" error stays the answer there.
- `src/components/logo.tsx` and `README.md` were not audited.

# Windows desktop app plan (2026-11-06)

Goal: ship Antoine as a normal Windows app, installed with one click from a `.exe`, with a
high-end, Apple-style UI that still behaves like a Windows 11 app. The terminal CLI keeps
working exactly as it does today. Phase 1 is done (commit 16604b1). Phase 2 is done
(2026-12-04): the window downloads a real video end to end. Phase 3 is done (commits 70109d5,
130bf56). Phase 4 is built (2026-12-04, notes under Phase 4); the first release is not tagged
yet. Phase 5: the automated checks ran on 2026-12-04 (notes under Phase 5); the manual
checklist there is still open.

Revised 2026-12-04 after research: Apple design language (Phase 3), and a full list of what a
standalone install must ship (next section). The research found one real gap: YouTube now
needs a JavaScript runtime next to yt-dlp, and nothing in Antoine provides one yet.

## What a standalone install has to contain

Nothing may be assumed on the user's PC: no Node, no Python, no ffmpeg, no deno.

| Piece | Size (approx.) | How it gets there | Notes |
|---|---|---|---|
| Electron (Chromium + Node) | installer ~80–100 MB | in the installer | Brings its own Chromium, so no WebView2 dependency. Measure the real size in Phase 4. |
| App code + shared `src/lib` | < 5 MB | in the installer (`app.asar`) | |
| Inter font, Lucide icons | < 1 MB | in the installer | Both free licences (OFL, MIT). |
| ffmpeg | ~80 MB | in the installer (`ffmpeg-static`, `asarUnpack`) | Needed to merge best video + audio and for mp3. **GPL**: ship its licence text and a link to the matching source in an About / Licences view. |
| yt-dlp.exe | ~18 MB | first-run download, signed-release check (`provision.ts`) | Already built. The official exe bundles the EJS challenge-solver scripts. |
| **JavaScript runtime for YouTube** | 2–100 MB | **not solved yet**, see below | Without one, YouTube formats go missing or downloads fail. This happened during the 180-video playlist run until `--js-runtimes node` was added by hand. |
| User data | — | `~/.antoine` | Shared with the CLI; the uninstaller leaves it. |

**The JavaScript runtime gap.** Since late 2025, yt-dlp needs an external JS runtime to solve
YouTube's challenges. Only deno is enabled by default; others need `--js-runtimes
NAME[:PATH]`. Supported: deno (≥ 2.3), node (≥ 22), QuickJS / QuickJS-NG, bun (deprecated).
Antoine never passes `--js-runtimes` today, so it only works where deno happens to be installed.

Options, smallest first:

1. **Node already running Antoine** (CLI): pass `--js-runtimes node:<process.execPath>`. One
   line, no download, Node ≥ 22 is already required by `package.json`. Do this first; it fixes
   the CLI.
2. **Electron as the Node runtime** (desktop): point yt-dlp at the app's own exe with
   `ELECTRON_RUN_AS_NODE=1` in the child's environment. No extra bytes, but it needs the
   `RunAsNode` fuse left **on**, which the hardening below turns off. It also needs a spike to
   confirm yt-dlp's version check and Node's permission flags work through Electron.
3. **QuickJS-NG `qjs.exe`** (≥ 0.12.0, about 2 MB) shipped next to yt-dlp. Tiny and sandboxed
   by nature. Older builds take minutes per solve, and yt-dlp writes temp files for it (a small
   TOCTOU risk named in yt-dlp's own docs).
4. **deno** downloaded on first run with a checksum, like yt-dlp. The recommended runtime, but
   ~40 MB zipped, and deno publishes checksums only, not a signature, so it is a weaker trust
   path than yt-dlp's.

Result: option 1 shipped for the CLI (commit b6c945d). Option 2 was tested in Phase 2 and
works: with Electron 45 (Node 24.23), yt-dlp ran `electron.exe --permission -` as its Node and
solved YouTube's challenge. `ytdlp.ts` now sets `ELECTRON_RUN_AS_NODE=1` for yt-dlp when it
runs inside Electron, so the `RunAsNode` fuse must stay on. QuickJS is not needed.

## Decision: Electron, in a `desktop/` folder

| Option | Verdict |
|---|---|
| **Electron** (chosen) | All of `src/lib` is Node code: spawning yt-dlp, the signed-release check, provisioning, history. Electron runs it unchanged in its main process. React 19 is already in use, so the renderer is a normal React app. Windows 11 Mica, the native title-bar buttons, taskbar progress, toasts and auto-update are all built in. Every Apple-style effect (blur, springs, squircle corners) is plain Chromium CSS. Cost: an installer of roughly 80–100 MB before ffmpeg. |
| Tauri | Smaller shell, but the core would need a Node sidecar (a bundled Node binary of about 70 MB, so the size win is gone) or a rewrite in Rust. That means two languages and two copies of the trust logic. |
| Node single-executable (SEA) of the TUI | About a day of work, but it is still a terminal app. It does not give a "high quality UI". Worth doing later as a separate small item if a standalone `antoine.exe` CLI is wanted. |

**Why a separate `desktop/` folder with its own `package.json`:** if Electron and
`electron-updater` were added to the root `package.json`, `npm install -g antoine-dl` would pull
them in for CLI users. `desktop/` imports the shared code with relative paths (`../src/lib/...`),
and the bundler (electron-vite) pulls it in. No workspace restructure, and no code is copied.

## Ground rules

- **One state machine, two shells.** `use-download-flow.ts` stays the only place the
  input → probing → picking → downloading → done/error flow lives. The CLI and the desktop app
  both use it. It gets its I/O passed in (an "engine"), instead of importing Node modules.
- **The renderer never touches Node.** `contextIsolation: true`, `sandbox: true`,
  `nodeIntegration: false`. A strict content security policy. Everything goes through a small
  preload API. The main process checks every IPC argument (a URL, a choice index, a probe id),
  because the renderer is the less-trusted side.
- **The trust rules do not change.** yt-dlp is still fetched from the signed release and
  checked against the pinned key. The desktop app gets no shortcut around `provision.ts`.
- **Same test technique.** Pure functions get the tests. IPC handlers are plain Node functions,
  tested with the existing spawn-patching approach.
- **One commit per step.** Done means: root `npm test` / `typecheck` / `build` pass, the
  desktop build passes, and CI passes.

## Phases

| Phase | What | Size |
|---|---|---|
| 0. Decisions | The open questions at the end | — |
| 1. Shared-core prep | Small changes in `src/`, so the code works in both shells | ~1 day |
| 2. Desktop skeleton | Secure window, IPC, the full flow working with a plain UI | ~2 days |
| 3. UI and UX | The design, every screen, Windows integration, accessibility | ~4–5 days |
| 4. Packaging and release | Installer, icon, signing, auto-update, CI release on tag | ~2 days |
| 5. QA | Manual checks on real Windows 10 and 11 | ~1 day |

### Phase 1 — Shared-core prep (in `src/`, the CLI must not change)

1. **Hide console windows.** A GUI app that spawns a console program (yt-dlp.exe, ffmpeg,
   taskkill) flashes a black console window each time. Add `windowsHide: true` to the three
   `spawn` calls (`ytdlp.ts:48`, `ytdlp.ts:57`, `provision.ts:33`). This has no effect on the
   CLI.
2. **Pass the engine into the flow.** `useDownloadFlow({..., engine})`, where `engine` holds
   `ensureYtDlp`, `probe`, `downloadWithRefresh`, `findFfmpeg`, `discardInfoJson`,
   `loadHistory` and `addToHistory`, with their current signatures. `app.tsx` passes the Node
   versions. After this the hook imports only types plus `platforms.ts`, which is pure. The
   playlist message also becomes a prop, because the desktop copy cannot say "run antoine
   --playlist".
3. **Thumbnails.** Add `thumbnail?: string` to `VideoInfo`. yt-dlp's `-J` output already
   includes it.
4. **ffmpeg inside a packaged app.** `ffmpeg-static` returns a path inside `app.asar`, which
   cannot be executed. Map `app.asar` to `app.asar.unpacked` in `findFfmpeg` (this does nothing
   outside Electron), and unpack the binary in the build config (Phase 4).
5. **First-run progress.** `installRelease` reports download percent through the existing
   `onStatus` callback ("getting yt-dlp… 42 %"), so the first run never looks frozen.
6. Tests: a flow test that uses a fake engine (cancel, refresh, playlist error), now possible
   without a terminal.

### Phase 2 — Desktop skeleton (`desktop/`)

```
desktop/
  package.json          electron, electron-vite, electron-builder, electron-updater, vite, react
  electron.vite.config.ts
  electron-builder.yml
  src/main/index.ts     window, single-instance lock, IPC handlers
  src/main/ipc.ts       probe/download/cancel/settings — wraps ../../src/lib, validates input
  src/preload/index.ts  contextBridge: window.antoine = {probe, download, cancel, ...}
  src/renderer/         React app; engine = IPC-backed version of the same signatures
```

- **IPC shape.** `probe(url)` returns `{probeId, info, choices}`. The info-json path stays in
  main, keyed by `probeId`, so the renderer never sees temp paths. `download(probeId,
  choiceIndex)` streams progress events. `cancel(runId)` aborts the main-side
  `AbortController`. Main also handles `pickFolder`, `showInFolder`, `openFile`,
  `getSettings` / `setSettings`, and the clipboard (Electron's `clipboard` module, so no
  PowerShell is spawned).
- **Window.** About 560×680, resizable with a minimum size. `titleBarStyle: 'hidden'` plus
  `titleBarOverlay` gives native Windows caption buttons. `backgroundMaterial: 'mica'` (Windows
  11 22H2 and later only; do not set `transparent: true`, which disables it). Show the window on
  `ready-to-show`, so there is no white flash.
- **JS-runtime spike.** Run one YouTube probe with yt-dlp pointed at the Electron exe
  (`--js-runtimes node:<exe>`, `ELECTRON_RUN_AS_NODE=1`). Record whether formats come back.
  This decides option 2 or 3 in "What a standalone install has to contain".
- **Hardening.** `setWindowOpenHandler` denies new windows. Navigation is blocked. External
  links go through `shell.openExternal`, http(s) only. The CSP is `img-src https: data:`, for
  thumbnails.
- **Single instance.** A second launch focuses the existing window. If it carries a URL
  argument, that URL is prefilled.
- Exit criterion: paste a link, pick a format, and the file lands, with an unstyled UI.

**Phase 2 as built (2026-12-04).**
- Electron 45.6, electron-vite 6, Vite 8, React 19.2.7 (pinned to the CLI's copy, with
  `resolve.dedupe`, so the shared flow and the window use one React).
- Electron 45 no longer downloads its binary on install; `desktop/package.json` runs
  `install-electron` as `postinstall`.
- The window never sends a yt-dlp path, format arguments, a folder or a temp path. It names a
  probe by id and a format by index; main keeps the rest (`desktop/src/main/ipc.ts`, 5 tests).
  Every IPC call checks that it came from our window.
- Checked by driving the real window over the DevTools protocol: probe, format list, progress
  and "Saved" for a YouTube video, with no console errors.
- Moved to Phase 3, because they need UI: folder picker and settings, clipboard chip, Open
  file, drag-out, toasts, taskbar progress, title-bar symbol colour following theme changes.
- Not checked yet: the dev server (`npm run dev`) under the CSP, and a second launch passing
  a link.

### Phase 3 — UI and UX

**Look: Apple's design language, Windows' chrome and behaviour.** Copy what makes Apple apps
feel expensive (type, space, materials, motion, restraint). Do not copy what would feel fake or
break licences on Windows (traffic-light buttons, SF fonts, SF Symbols).

| Element | Choice | Why |
|---|---|---|
| Font | **Inter** (variable, OFL), bundled as woff2, with its display optical size for titles. Fallback `Segoe UI Variable`. | Closest free match to SF Pro. Apple's SF licence allows SF only for mock-ups of Apple-platform UIs, and bars running it on non-Apple systems, so SF Pro cannot ship. |
| Type scale | Apple's HIG steps mapped to Inter: large title 34, title 22, body 15–17, caption 12. Tight tracking on big sizes, `font-variant-numeric: tabular-nums` for progress numbers. | The hierarchy is most of the "Apple" look. Tabular numbers stop the % and speed from jittering. |
| Icons | **Lucide** (MIT), 1.5 px stroke, one size per context. | SF Symbols has the same Apple-only licence as SF. |
| Material | Window: `backgroundMaterial: 'mica'` (Electron, Windows 11 22H2+). Sheets and popovers: CSS `backdrop-filter: blur(30px) saturate(180%)` over a translucent fill. Solid fill on Windows 10 and under `prefers-reduced-transparency`. | Gives the frosted, layered depth of macOS without a native plug-in. |
| Shape | 12 px radius on cards, 8 px on controls, `corner-shape: squircle` (Chromium supports it, so Electron does) for Apple's continuous corners. Hairline 1 px borders at low alpha, soft large-radius shadows. | Continuous corners are the detail people notice without knowing why. |
| Colour | Neutral greys, one accent. Accent from `systemPreferences.getAccentColor()`, default Antoine blue. Light and dark from `nativeTheme`, both WCAG AA. | Restraint: colour only on the primary action and progress. |
| Motion | Spring curves via CSS `linear()` easing (no library), 200–350 ms. Phase changes cross-fade and the card resizes smoothly. All off under `prefers-reduced-motion`. | Springs are the Apple feel. CSS `linear()` makes them with zero dependencies. |
| Controls | Segmented control (Video / Audio), switch toggles, pill buttons, sheets that slide from the top edge for settings. | Familiar Apple patterns, all simple HTML + CSS. |
| Chrome | `titleBarStyle: 'hidden'` + `titleBarOverlay` with a transparent colour, so the native Windows min/max/close buttons sit on the material. No fake traffic lights. | Fake macOS buttons on Windows read as a cheap knock-off and break Snap layouts. |

- The Antoine logo (`assets/logo-*.svg`) is the only brand element. Platform glyphs (YouTube, X,
  …) are small monochrome marks.
- Design reference before building: one static mock per screen (light and dark), reviewed
  before any React work, so the look is agreed once.

**Screens** (one per flow phase, so no new states are invented):

| Phase | Screen |
|---|---|
| input | A large paste field, autofocused. When the window gains focus and the clipboard holds a link, a chip offers "Paste link from clipboard". Ctrl+V anywhere pastes and starts. A link dropped onto the window starts. ↑ or a dropdown shows history. The save folder is shown below with a "Change" button. |
| probing | A card skeleton with the platform glyph and the status line. First run: "One-time setup: getting yt-dlp (18 MB)…" with real progress, so the first run never looks frozen. |
| picking | A card with thumbnail, title, uploader and duration. Format choices as large radio rows (best quality pre-selected, size shown), with the audio/mp3 row set apart. A "Download" button that is the default for Enter. Esc goes back. |
| downloading | A progress bar with % · speed · time left · size. The Windows taskbar button shows the same progress (`setProgressBar`). Paused-looking states are named: "processing…" (indeterminate) and "link expired, refreshing…". A Cancel button. |
| done | "Saved" with the file name. Three actions: **Open**, **Show in folder** and **Download another**. The file card can be dragged out into Explorer or a chat app (`webContents.startDrag`). If the window is not focused, a Windows toast is shown, and clicking it opens the folder. |
| error | A plain-language message (already cleaned by `cleanYtDlpError`). **Try again**, which keeps the link, plus "Copy details". |

**Keyboard and accessibility.**
- Every action can be reached with Tab, with a visible focus ring. Enter means the primary
  action and Esc means back or cancel, the same as in the TUI.
- `aria-live="polite"` announces phase changes and progress at 10 % steps (not every tick).
- Labelled controls. Tested with Narrator.
- Works at 100–200 % display scaling and with Windows high-contrast mode
  (`forced-colors`).

**Settings** (a small sheet, not a page): download folder, and theme (system/light/dark).
Nothing else in v1.

### Phase 4 — Packaging and release

- **Installer.** electron-builder, NSIS, `oneClick`, per-user (installs to `%LOCALAPPDATA%`,
  no admin prompt, and updates without UAC). A Start-menu shortcut, uninstall from Settings →
  Apps. App ID `com.antoine.app`, so toasts and taskbar grouping work.
- **Icon.** A multi-size `.ico` (16–256) made from the logo.
- `asarUnpack: node_modules/ffmpeg-static/**`.
- **Electron fuses.** `EnableNodeCliInspectArguments` off, `OnlyLoadAppFromAsar` on, ASAR
  integrity on. `RunAsNode` off too, unless the JS-runtime spike picks option 2 (see "What a
  standalone install has to contain"). A shipped app should not double as a general Node
  runtime without a reason.
- **Code signing.** Without it, Windows SmartScreen shows "Windows protected your PC" on first
  run, which is the worst possible first impression. Choices (decision 2):
  - **Azure Artifact Signing** (renamed from Trusted Signing) through electron-builder's
    `azureSignOptions`. Cheapest real option, but Microsoft Q&A answers say individual
    developers are accepted only in the USA and Canada; elsewhere it needs a registered
    organisation. Check the official prerequisites page before counting on it.
  - **An OV certificate from a commercial CA**, a few hundred dollars a year. Keys must now
    live on a hardware token or a cloud HSM, so CI signing needs the CA's cloud signing service.
  - **A free open-source signing programme** (for example SignPath Foundation), if the repo
    qualifies. Not checked yet.
  - Unsigned at first: SmartScreen warns until the installer builds up reputation.
- **Auto-update.** `electron-updater` reads GitHub Releases. It checks on launch, downloads in
  the background, and shows "Restart to update" in the app, never as a modal. yt-dlp keeps its
  own update path (`updateIfStale`), separate from app updates.
- **CI.** A new `release-desktop.yml` triggered by `desktop-v*` tags runs on `windows-latest`:
  root tests, desktop build, sign, then publish the installer and `latest.yml` to the GitHub
  Release. The existing `ci.yml` gains a desktop typecheck and build step (no packaging) on
  every push.

**As built (2026-12-04).** Decisions: unsigned for now (decision 2), publisher "Polytonik"
(decision 3), own version starting at 0.1.0 with `desktop-v*` tags (decision 4).

- electron-builder 26 config lives in `desktop/package.json` (`build`). `npm run dist` makes
  `dist/Antoine-Setup-<version>.exe` locally (138 MB for 0.1.0). The release workflow builds the same way
  and uploads the exe, its blockmap and `latest.yml` with one `gh release create`. Per-user one-click NSIS, app ID `com.antoine.app`.
- Icon: `desktop/build/icon.svg` (the logo's block "A" on the accent blue), rendered to
  `build/icon.png` (512 px); electron-builder makes the `.ico` from it.
- Fuses: `RunAsNode` stays **on** (yt-dlp uses the app as its Node runtime), NODE_OPTIONS and
  `--inspect` off, ASAR integrity and only-load-from-ASAR on.
- Auto-update: `electron-updater` checks on launch and every 6 hours (packaged builds only),
  downloads in the background, and the input screen's footer shows "Restart to update". It
  installs only on that click, never on quit: unsigned builds give no publisher check, so an
  update must not run unattended. It follows the repo's *latest* GitHub Release, so a
  non-desktop release published there later would break app updates.
- npm `overrides` lift electron-builder's `tar` to 8.x and minimatch 7–11.0.7 to 11.0.10 to
  clear their advisories; `npm run dist` still packages with them.
- `release-desktop.yml` refuses a tag that doesn't match `desktop/package.json`'s version.
  Signing is a later switch: add `CSC_LINK` / `CSC_KEY_PASSWORD` secrets (or
  `azureSignOptions`) and pass them to the release step.
- Verified: the packaged `win-unpacked\Antoine.exe` went through probe, pick, download and the
  error screen with a YouTube link. Not yet run: the installer itself, an update from one
  release to the next, uninstall (Phase 5).

### Phase 5 — QA (manual, on real machines)

- Windows 11 and Windows 10. A fresh user profile, so first-run provisioning is exercised.
- First run offline: a clear error with Try again, and no stuck spinner.
- A slow connection (throttled), a 403 or 410 mid-download (the refresh path), cancel at every
  phase, and quitting mid-download (partials removed, which is §12 of the audit plan).
- No console window flashes at any point.
- Light, dark and high-contrast modes. 100 %, 150 % and 200 % scaling. Narrator through the
  whole flow.
- Install, update from the previous release, uninstall. `~/.antoine` is left in place (it is
  shared with the CLI).
- SmartScreen behaviour of the signed installer downloaded through Edge.

**As run (2026-12-04), on one Windows 11 PC (build 26300).** These checks drove the packaged app
over the DevTools protocol. Each run used a fresh profile and a minimal PATH, so the yt-dlp
and ffmpeg already installed on this PC were hidden.

- First run: provisioning shows "One-time setup: getting yt-dlp… N %". The first probe took
  33 s. Once yt-dlp was present, a probe took 13 s.
- Offline: the error shows in 0.3 s with Try again, and Try again keeps the link.
  **Fixed:** the error used to be the raw "fetch failed". It now says to check the
  connection and names the system's reason, such as `(ENOTFOUND)`. An untrusted certificate
  gets its own message, which points at a proxy (`src/lib/provision.ts`).
- Settings: a `settings.json` saved with a byte-order mark (Notepad, PowerShell 5.1) was
  ignored without a word. **Fixed:** `loadSettings` strips the mark.
- Cancel while probing and cancel mid-download both go back with the link kept. A cancelled
  679 MB download leaves no `.part` file. Quitting mid-download leaves no files either.
- Esc goes back from the picking screen, and Esc on the error screen keeps the link.
- Audio only: the mp3 is made with the bundled ffmpeg, with ffmpeg off PATH.
- Accessibility tree: every control has a name on the input, picking, done and error
  screens.
- Forced colours (emulated): **Fixed:** the page now paints `Canvas` itself. It used to rely
  on the window's Mica behind a high-contrast theme.
- 420×520 at 200 %: the picking screen fits.
- Install, update and uninstall, using a local update feed:
  - The per-user install goes to `%LOCALAPPDATA%\Programs\antoine-desktop`. The publisher
    shows as Polytonik. The install makes a Start menu and a desktop shortcut.
  - Update: 0.1.0 shows "Restart to update" after it downloads 0.1.1. One click installs
    0.1.1 and starts it again.
  - Uninstall removes the folder, the registry entry and both shortcuts. It keeps
    `%APPDATA%\Antoine` and `~/.antoine`.
  - **Added** `desktop/build/installer.nsh`: uninstall now also removes the updater's
    cached installer (about 145 MB), also after an update. During an update the cache stays.
  - A test pitfall: a `USERPROFILE` override (used above to fake a fresh `~/.antoine`) is
    inherited by the updater's installer and the uninstaller. NSIS then looks for the Start
    menu and the cache inside the fake home and leaves the real ones behind. Run install and
    uninstall tests with the real profile.

**Manual checklist, still open** (it needs a person or another machine):

- [ ] Windows 10 (a VM is fine). It has no Mica, so the window must paint a solid background,
      and every screen must stay readable.
- [ ] Narrator (Ctrl+Win+Enter) through paste, probe, pick, download, done and error:
  - The choices read as one radio group.
  - Progress is announced but not on every tick.
  - The done and error screens are announced.
- [ ] A real contrast theme (Settings › Accessibility › Contrast themes) on every screen:
      a solid background, visible borders, and a visible focus ring.
- [ ] Real 150 % and 200 % display scaling at the smallest window size: no clipped text.
- [ ] Switch the system theme between light and dark while the app is open.
- [ ] No console window flashes during first-run setup, probe, download or mp3 conversion.
- [ ] A throttled connection: progress keeps moving, and Cancel still works.
- [ ] A dropped connection mid-download (unplug for about a minute, then reconnect): the
      download resumes, or the error screen offers Try again. This is the nearest practical
      stand-in for a 403 or 410 mid-download.
- [ ] After the first two real releases:
  - Update from `desktop-v0.1.0` through GitHub. The download should be differential, using
    the old blockmap.
  - Uninstall. The Start menu shortcut and `%LOCALAPPDATA%\antoine-desktop-updater` should
    be gone.
- [ ] SmartScreen: download the unsigned installer from the release through Edge. Note what
      the warning says, and the clicks needed to get past it.

## Not in v1 (named so they are not forgotten)

- A download queue or several downloads at once. The engine design allows several flow
  instances later.
- Playlists in the UI. v1 shows the same "this is a playlist" message with desktop wording.
- A browser extension, a `antoine://` link handler, and "Share to" targets.
- macOS and Linux desktop builds, the Microsoft Store, winget.
- Bundling yt-dlp.exe in the installer. First-run download with progress is simpler and keeps
  one trust path.

## Open decisions

1. **Stack.** Electron as above, or only a standalone CLI `antoine.exe` (Node SEA, about a day)?
2. **Code signing.** Which of the Phase 4 options? Azure Artifact Signing depends on where the
   publisher is registered (individuals: USA and Canada only).
3. **Name and identity.** Decided: the author and publisher is Polytonik. LICENSE keeps
   Pablo Stanley's copyright line, since the code descends from his yoinks (MIT requires it).
4. **Versioning.** Should the desktop app share the CLI's version number (simpler), or have its
   own (`desktop-v*` tags, as above)?
5. **Microsoft Store.** Free for individual developers, and the Store signs the package, which
   removes SmartScreen. But Store policy on apps that download from YouTube is a real rejection
   risk. Try it, or stay with a direct installer?
6. **Look.** Apple design language with native Windows caption buttons (as planned), or a full
   macOS imitation including traffic-light buttons? The plan recommends the first.

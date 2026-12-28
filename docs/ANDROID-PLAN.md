# Antoine for Android: architecture and build plan

Status: plan. Step 1 (the shared fixtures in `fixtures/`) is done. Step 2 (the native builds in `android/tools`) is done, and the x86_64 files ran on a 16 KB-page emulator, and the arm64 files ran on a phone in step 3. Step 4 (the `core` module in `android/core`) is done: 122 tests pass on the JVM against the shared fixtures. Step 3 (the Python spike, `android/spike`) is done, on emulators and on an arm64 phone: yt-dlp, our ffmpeg and QuickJS-NG downloaded and merged a YouTube video and an mp3 (results in §3.3). On the phone, a foreground service kept the jobs running with the screen off, and the WebView sign-in worked. A targetSdk 37 build ran on Android 17. Step 5 is built. Built: the `ytdlp` module with `YtDlpUpdater` (§3.3), the `tools` module (§3.2), and in `app` the job list, the runner, the saver, the foreground service, waiting for network and the mobile-data setting (§3.6). Its two checks passed on the Android 17 emulator and on the arm64 phone: a job ran with the screen off and saved to Downloads, and a job killed mid-download showed as interrupted and resumed on Retry. Airplane mode, Wi-Fi only and the updater also passed on the phone. Step 6 is built (§3.7): the Compose screen, the share entry and saved state. It passed on the Android 17 emulator and on the phone: a video shared from the YouTube app saved as an mp4 to Download/Antoine, and the screen came back after `adb shell am kill`. Step 7 is built (§3.7): the playlist checklist, the clip fields, the YouTube sign-in and a Settings screen. On the phone, two ticked videos of a 13-video playlist saved as mp3s, a 0:05–0:12 clip saved as a 7.0 s mp4, and a sign-in with Google's 2-step check saved the cookies. A download then used them: yt-dlp wrote the file back, still owner-only. Step 9 is done except a TalkBack pass by hand (§3.7). Step 10 is under way (§7.5): see the notes after §3.7. Written 2026-12-06. It builds on [ANDROID-RESEARCH.md](ANDROID-RESEARCH.md) and turns its recommendation into modules, designs and steps. Revised the same day after a production-readiness review: see §0 point 4 and §7. Transcription was then dropped from the first version: see §0 point 5.

## 0. Changes from the research

Two decisions in the research change here. Both make the app simpler.

1. **yt-dlp reports through its Python hooks, not through printed lines.**
   - The bridge passes `progress_hooks`, `postprocessor_hooks` and a `logger` to `YoutubeDL`.
   - These give typed dictionaries: bytes, total, speed, eta, the file name, which post-processor is running, and the final path.
   - So `parseDownloadLine` and the `ANTOINE|` progress template do not need porting.
   - Each `YoutubeDL` instance has its own hooks. There is no global `sys.stdout` to share, so a probe and a download can run at the same time.
2. **yt-dlp runs in the app process; whisper runs in a process of its own (`:stt`).**
   - yt-dlp is pure Python. Its failures are exceptions, and its ffmpeg and QuickJS work already runs in child processes. In-process cancel is enough:
     - a progress hook raises `DownloadCancelled`
     - ffmpeg and QuickJS children are killed
     - yt-dlp's `socket_timeout` stops a network call from hanging forever
   - whisper is native code holding up to ~1 GB. A crash, or Android's low-memory killer, would take the whole app down with it, including the UI and a queued download. In its own process, only the transcription fails, and the app says why.
   - The low-memory killer also picks the biggest process first. That is now `:stt`, not the UI.
   - The IPC is tiny: a bound service with a `Messenger`, carrying three message types (progress, done, failed). Text results travel as files, not as messages.
3. **Five Gradle modules instead of three** (section 2). Each tool sits behind an interface (a "port") defined in `core`, so it can be swapped without touching the rest. The youtubedl-android fallback is one example.
4. **A production-readiness review changed these points.** Sources are in §7.8.
   - **Android 17 (API 37) is out.** It kills a process that passes a memory limit based on the device's RAM. At targetSdk 37 it also refuses native files loaded with `System.load()` unless they are read-only. See §3.4 and §4.
   - **`Application.onCreate` also runs in `:stt`.** The app graph and the Python warm-up now run in the main process only (§3.3).
   - **Job files leave the cache folder**, which Android may empty at any time. The job list is now saved to disk (§3.5, §3.6).
   - **yt-dlp ignores config files and plugin folders** (§3.3).
   - **After an app update, the bundled yt-dlp can be newer than a downloaded one.** The newer one now wins (§3.3).
   - **IzzyOnDroid's rule of thumb is 30 MB per APK.** The research estimated 35–45 MB. There is now a size budget (§7.5).
   - **New §7** covers tests, diagnostics, accessibility, device coverage, releases, upkeep and a threat model. The plan grows from about 13 to about 17 weeks.
5. **Transcription is not in the first version** (the owner's decision, 2026-12-06). v0.1.0 is the downloader only.
   - **Out of v0.1.0:** the `stt` module and its `:stt` process, whisper.cpp, the speech models, the `lyrics` rules in `core`, the `SpeechToText`, `MediaTool` and `FileAction` ports, `ProcessRunner`, the Kotlin `Ffmpeg` class, and the Transcribe button.
   - Their designs stay in this document, marked **deferred**. The feature can come back later as one new module plus those pieces.
   - **ffmpeg and QuickJS-NG stay.** yt-dlp starts them itself, so v0.1.0 has no Kotlin code that starts a process.
   - The Android 17 memory limit no longer threatens v0.1.0. It matters again when transcription returns.
   - The plan drops from about 17 weeks to about 13. Adding transcription later costs about 3 weeks (§5, step 8).

Section 5 of the research (the architecture sketch) is replaced by section 2 below. Section 6 sets the targets for speed, CPU, memory, safety and security, and says how each is met and checked.

---

## 1. Principles

- **Functional core, imperative shell.** Every rule worth testing is a pure function over immutable data, in a module with no Android in it. Android code only moves data in and out.
- **Unidirectional data flow.** State flows down as a `StateFlow`; user actions flow up as calls. Each screen draws one state value.
- **Same seams as the desktop.** The desktop hands its download flow an `Engine` (`src/lib/use-download-flow.ts`). Android splits that into small ports, one per tool (§2). Tests swap in fakes.
- **Platform first, libraries last.** The ladder for each need:
  1. Kotlin's standard library and coroutines
  2. Android's own APIs: DownloadManager, MediaStore, foreground services, DataStore
  3. a new library, only when the first two can't do it

  No Hilt, Room, Retrofit or OkHttp in v1.
- **Typed errors at the edges.** Tools fail with strings. The edge turns them into a sealed `Failure` type once, and the UI only ever reads that type.
- **Structured concurrency.** Every long job is a coroutine. Cancelling the job cancels everything under it, and `finally` blocks clean up partial files.

---

## 2. Modules

Four Gradle modules in v0.1.0, in a new `android/` folder at the repo root, plus shared test fixtures at the repo root. A fifth, `stt`, is deferred with transcription (§0 point 5). The design is hexagonal (ports and adapters):
- `core` defines what the app needs, as interfaces.
- One module per tool implements them.
- `app` wires them together.

```
fixtures/                     shared by `npm test` and Gradle tests (JSON)
android/
  core/    Kotlin/JVM library: rules + ports (interfaces). No Android.
  tools/   Android library: ffmpeg and QuickJS-NG executables (deferred: ProcessRunner, Ffmpeg API)
  ytdlp/   Android library: Chaquopy, antoine_bridge.py, YtDlp adapter, YtDlpUpdater
  stt/     deferred, not in v0.1.0: whisper.cpp JNI, SttService (":stt" process), Models
  app/     Android app: UI, jobs, Saver, Cookies, settings, wiring (AppGraph)
```

Dependency direction:
- `core` depends on nothing.
- `tools` depends on `core`.
- `ytdlp` and `stt` depend on `core` and `tools`.
- `app` depends on all of them.
- No adapter depends on another adapter's internals. Kotlin `internal` hides them, and Gradle's `api`/`implementation` split keeps them off other modules' classpaths.

Why five:
- **`core`** runs its tests on the plain JVM in seconds, with no emulator. Most rules live here.
- **`tools`** is used by both downloading (merge, mp3) and transcription (WAV, silencedetect). It is the one place that starts child processes. Every child gets the same timeouts, kill-on-cancel and stderr cap.
- **`ytdlp`** is the only module with the Chaquopy Gradle plugin. Its Python packaging doesn't slow the other modules' builds. Switching to the youtubedl-android fallback replaces this one module.
- **`stt`** holds the slow C++ build, which Gradle caches. It also holds the `:stt` process. A future speech engine (sherpa-onnx, a newer whisper) replaces this module.
- **`app`** is Android glue and UI, split by package.

**Ports** (in `core`, implemented by adapters):

```kotlin
interface MediaSource {                                   // ytdlp
  suspend fun probe(url: String, auth: Auth?): Probe
  fun download(req: DownloadRequest): Flow<DownloadEvent>
}
interface SpeechToText {                                  // stt
  fun transcribe(audio: File, model: ModelId): Flow<SttEvent>   // Progress | Segments | Failed
}
interface MediaTool {                                     // tools
  suspend fun toWav16k(input: File, out: File)
  suspend fun silences(wav: File): SilenceReport
}
interface FileStore { suspend fun save(file: File, kind: Kind): SavedFile }   // app (MediaStore)
interface FileAction {                                    // app; how Done-screen features plug in
  val id: String
  fun accepts(file: SavedFile): Boolean
  fun run(file: SavedFile): Flow<JobEvent>
}
```

**v0.1.0 has only `MediaSource` and `FileStore`.** `SpeechToText`, `MediaTool` and `FileAction` are deferred with transcription.

`FileAction` mirrors the desktop's plugin actions (`FileAction` in `desktop/src/main/ipc.ts`):
- Transcribe is the first one.
- A later feature (captions, read-aloud) is a new module that implements it and registers in `AppGraph`.
- No other code changes.

```
┌──────────────────────────────── app ────────────────────────────────┐
│ ui/  Compose, MainViewModel (MVI)   jobs/  JobRepository, WorkService │
│ share/  ACTION_SEND                 storage/  Saver (FileStore)      │
│ signin/  WebView → cookies          settings/  DataStore   AppGraph  │
└──────┬──────────────────────┬───────────────────────┬────────────────┘
       │                      │                       │ bind (Messenger)
┌──────▼───────┐   ┌──────────▼───────────┐   ┌───────▼──────────────────┐
│ core         │   │ ytdlp                │   │ stt      process ":stt"  │
│ flow/ reduce │◄──│ YtDlp : MediaSource  │   │ SttService               │
│ ytdlp/ rules │   │ antoine_bridge.py    │   │ Whisper : SpeechToText   │
│ clip/ lyrics/│   │ YtDlpUpdater         │   │ whisper_jni.cpp, v1.9.6  │
│ verify/ url/ │   └──────────┬───────────┘   │ Models (DownloadManager) │
│ ports        │◄─────────────┼───────────────└───────┬──────────────────┘
└──────────────┘   ┌──────────▼───────────────────────▼──┐
                   │ tools   Ffmpeg : MediaTool          │
                   │ ProcessRunner, libffmpeg.so, libqjs │
                   └─────────────────────────────────────┘
```

---

## 3. Module designs

### 3.1 `core`: the rules (pure Kotlin/JVM)

**Paradigm:** functional.
- Immutable `data class`es and `sealed interface`s.
- Total functions: no exceptions for expected cases. A parse that can fail returns a sealed result.
- No I/O, no coroutines, no Android.

**Packages and what they port:**

| Package | Ports | Main API |
|---|---|---|
| `flow` | `use-download-flow.ts` | `sealed interface Phase`, `sealed interface Event`, `fun reduce(state: FlowState, event: Event): Transition` (the new state and the `Effect`s to run) |
| `ytdlp` | `buildChoices`, `scoreVideo`, `downloadArgs`, `cleanYtDlpError`, `isExpiredLinkError`, `BOT_CHECK_MESSAGE` | `fun buildChoices(info: VideoInfo): List<Choice>`, `fun downloadArgs(opts): List<String>`, `fun classify(message: String): Failure` |
| `clip` | `clip.ts` | `fun parseClip(from, to, duration): ClipResult`, `fun clipLabel(clip): String` |
| `lyrics` (deferred) | `paragraphs.ts`, `parseProgress`-free parts of `whisper.ts` | `parseSrt`, `toSrt(segments)`, `isSong`, `toLyrics`, `toParagraphs`, `parseSilence`, `parseDuration` |
| `verify` | `release-signature.ts`, `checksumFor` | `fun verifyDetachedSignature(data, sig, keys): Boolean`, `fun checksumFor(sums, asset): String?` |
| `url` | `isProbablyUrl`, `detectPlatform` (`platforms.ts`) | `fun firstUrl(sharedText: String): String?` (Android only: reads at most 4 KB, http and https only) |

**The flow as a reducer (MVI):**
- The TypeScript hook mixes state changes and side effects.
- Here they split. `reduce()` is pure and only decides the next state.
- The ViewModel runs the effects and feeds their results back as events.

```kotlin
sealed interface Phase {
  data class Input(val warning: String? = null) : Phase
  data class Probing(val status: String) : Phase
  data object Picking : Phase
  data class Downloading(val jobId: Long) : Phase   // progress lives in JobRepository
  data class Done(val files: List<SavedFile>, val warning: String? = null) : Phase
  data class Error(val failure: Failure) : Phase
}

sealed interface Event {
  data class Submit(val text: String) : Event
  data class ProbeStatus(val status: String) : Event
  data class Probed(val info: VideoInfo) : Event
  data class Pick(val index: Int, val clip: Clip?, val items: List<Int>?) : Event
  data class Finished(val files: List<SavedFile>, val warning: String?) : Event
  data class Failed(val failure: Failure) : Event
  data object Back : Event
}
```

- Every transition the desktop's `use-download-flow.test.ts` checks becomes a fixture: state + event → state.
- Out-of-order events are dropped in the reducer, not in callbacks. The desktop guards against them with one `AbortSignal` per run. Here `FlowState.run` counts the runs, and `ProbeStatus`, `Probed`, `Finished` and `Failed` carry the run they belong to. A late result from a cancelled run is dropped, even after the user has started another one; the probe's info file is still released.
- **What the built code does differently from the sketch above** (step 4):
  - `reduce` returns a `Transition`: the new `FlowState` and a list of `Effect`s (`StartProbe`, `StartDownload`, `Abort`, `DiscardInfo`). The ViewModel runs them. Aborting and releasing the info file are effects, not state.
  - `Probing.status` is `String?` (null before the setup's first report), `Input.warning` is an enum (`NotALink`), and `Downloading(choice, playlist)` has no `jobId`: the ViewModel keeps the job it started, and progress stays in the job list.
  - `Probed` also carries the info file's path. A `Submit` is heard in any phase (a link shared while the app is open replaces the running work); a bad link only shows a warning on the Input screen.
  - `Choice` carries `height` and `approxBytes`, not a label: the app words the label from them, in the user's language. `buildChoices` and `downloadArgs` keep only what both platforms share; cookies and progress come through the bridge.

**Errors** are one sealed type, shared by downloader and transcriber:

```kotlin
sealed interface Failure {
  data object BotCheck : Failure
  data object ExpiredLink : Failure          // 403/410 → engine retries once without cached info
  data class Stalled(val seconds: Int) : Failure
  data object NoAudio : Failure
  data object NoSpace : Failure
  data object TimeLimit : Failure            // Android 15 foreground-service budget
  data object Interrupted : Failure          // Android killed the app mid-job; Retry resumes from the .part file
  data class SttCrashed(val model: ModelId, val outOfMemory: Boolean) : Failure   // :stt died; the exit reason says why
  data class Network(val what: String) : Failure
  data class Tool(val message: String) : Failure   // cleaned yt-dlp/ffmpeg text
}
```

- `NoAudio` and `SttCrashed` are deferred with transcription.
- `classify()` holds the regexes from `cleanYtDlpError`.
- The words shown to users live in the app's `strings.xml`, not in `core`, so they can be translated.

**Tests:**
- JUnit 6 reads `fixtures/*.json` (JUnit 5's successor; same annotations).
- One fixture file per ported function: `choices.json`, `download-args.json`, `errors.json`, `clip.json`, `flow.json`, `signature.json`, and two added in step 4: `checksums.json` (`checksumFor`) and `urls.json` (`isProbablyUrl`, `detectPlatform`). `lyrics.json` comes with transcription.

### 3.2 `tools`: ffmpeg, QuickJS-NG and child processes

**Paradigm:** one guarded doorway for every child process.

**In v0.1.0 this module only ships the two binaries and tells `ytdlp` where they are.** yt-dlp starts ffmpeg and QuickJS-NG itself. `ProcessRunner` and `Ffmpeg` below are deferred: Kotlin needs them only once it runs ffmpeg for transcription.

**`ProcessRunner`** (~80 lines) is the only code in the app that starts a process: `suspend fun run(exe, args, onLine, limits): Int`.
- **Arguments:** always a list, through `ProcessBuilder`. There is never a shell and never string concatenation, so a title or URL can't inject a command.
- **Environment:** cleared to a minimal set: `PATH`, `HOME` and `TMPDIR` set to the app's cache. Nothing from the app's environment leaks into tools.
- **Output:**
  - stdout and stderr are read line by line on `Dispatchers.IO`.
  - Only the last 64 KB of stderr is kept, in a ring buffer, for the error message. A chatty ffmpeg can't grow memory.
- **Cancel:** a coroutine cancel calls `destroy()`, then `destroyForcibly()` after 2 s. Cleanup runs in `finally`.
- **Watchdog:** a silence limit per call, as on the desktop.

**`Ffmpeg : MediaTool`:**
- `toWav16k` runs the desktop's arguments (`-map 0:a:0 -ar 16000 -ac 1 -c:a pcm_s16le`), and maps "matches no streams" to `Failure.NoAudio`.
- `silences` runs `silencedetect` and parses its lines with `core.parseSilence`/`parseDuration`.

**The binaries** are plain executables named `libffmpeg.so` and `libqjs.so` in `jniLibs`.
- `useLegacyPackaging = true`, so Android extracts them to `nativeLibraryDir`, where they may run.
- They are built by a separate CI workflow, `android-natives.yml`, from scripts in `android/tools/scripts/`, with NDK r28.
- The workflow publishes them as release assets with SHA-256 sums.
- A Gradle task downloads them and checks pinned hashes before the build. This is the same trust model as `install.ts`. No binaries go into git.
- **ffmpeg is configured with `--disable-everything`, then only what Antoine uses is turned on:**
  - demuxers: mov (mp4, m4a), matroska (webm), mp3, wav, aac, flac, ogg, hls, mpegts
  - muxers: mp4, ipod (m4a), matroska, webm, mp3, wav
  - audio decoders: aac, opus, vorbis, mp3, flac, pcm
  - **video decoders: h264, hevc, vp9.** Video is copied, never re-encoded, but step 2 showed that ffmpeg needs a decoder to read a stream's size and pixel format while probing. Without h264 it refuses an HLS stream (MPEG-TS has no size header); without vp9 it refuses to put vp9 into an mp4. AV1 has no decoder: its size is in the stream header, and the host test puts AV1 into an mp4 without one. Measured on the Android builds, these three add 1.5 MB on arm64-v8a (3.43 to 4.95 MB) and 2.6 MB on x86_64 (3.84 to 6.45 MB).
  - encoder: libmp3lame (and pcm for wav)
  - filters: aresample, aformat, anull and the buffer pair (silencedetect returns with transcription)
  - protocols: file, pipe, http, https, tcp, tls, hls, crypto. yt-dlp's `--download-sections` has ffmpeg fetch the ranges itself.
  - TLS: mbedTLS 3.6 (Apache-2.0), so ffmpeg is built `--enable-version3` (LGPL v3, no GPL part)
  - The list is `android/tools/scripts/ffmpeg-components.sh`. A host test checks that nothing else is in the build.

  Every decoder left out is attack surface and megabytes left out.
- **ffmpeg's TLS needs a certificate list, and gets it from one local patch.** ffmpeg checks certificates by default and has no list of its own. yt-dlp passes it no `-ca_file`, and ffmpeg's HLS demuxer does not pass `-ca_file` on to its segment requests (tested). So https from ffmpeg fails on Android unless something is changed. The build applies `android/tools/patches/ffmpeg-ca-from-env.patch` (about ten lines): with no `ca_file`, mbedTLS reads the file named by `SSL_CERT_FILE`. The app sets `SSL_CERT_FILE` to Chaquopy's certifi file, which is also what Python's `ssl` honours. Certificate checking stays on; a missing file means a refused connection.
- **Hardening flags** for all three native builds (ffmpeg, QuickJS-NG, whisper):
  - `-fstack-protector-strong -D_FORTIFY_SOURCE=2`
  - `-Wl,-z,relro,-z,now,-z,noexecstack`
  - `-pie`, and `-Wl,-z,max-page-size=16384` for 16 KB pages
  - `scripts/check.sh` reads each finished file and fails on a missing protection (including fortified libc calls), an unaligned segment or a library outside Android
- **Built sizes (step 2, stripped):** `libffmpeg.so` 4.95 MB (arm64-v8a) and 6.45 MB (x86_64); `libqjs.so` 1.23 MB and 1.28 MB. Per APK that is about 6.2 MB (arm64), before Python, yt-dlp and the app.
- **Run on an emulator (2026-12-07):** Android 36 `google_apis_ps16k` x86_64 image, page size 16384, with hardware acceleration. `libffmpeg.so` started and ran the jobs yt-dlp gives it: it merged mp4 (h264 + aac) and webm (vp9 + opus) with `-c copy`, made an mp3 from aac and from opus, and cut a clip with `-c copy`. Over https it refused a certificate without a CA file and got past TLS with `SSL_CERT_FILE` set to a Mozilla bundle (the fetch then failed in the demuxer, because the trimmed build has no PNG support; so this check is partial). `libqjs.so` ran a script. The arm64 files, and a real YouTube challenge in QuickJS, ran on a phone in step 3 (§3.3). The test files came from the container's full ffmpeg, as in `test-host.sh`.
- **Built in step 5 (`android/tools`).** An Android library that holds only the two files in `src/main/jniLibs` (not in git). `fetch.sh` copies them from the build container and refuses any file whose SHA-256 differs from `tools/SHA256SUMS`. Before each build, a Gradle task (`checkNatives`) checks both files against the same sums, so a build without them fails. `SHA256SUMS` keeps LF line endings (`.gitattributes`): `sha256sum -c` reads a CR as part of the file name. When `android-natives.yml` has published a release, `fetch.sh` downloads its assets instead, against the same sums.
- **Repeatable:** two builds in two fresh containers, at the same folders and with the same toolchain, gave the same SHA-256 for the arm64 files. The CI image is pinned by digest; its apt packages (gcc, cmake, nasm) are not, and the CI log prints their versions.

### 3.3 `ytdlp`: yt-dlp on Chaquopy

**Paradigm:** an adapter that turns Python callbacks into Kotlin `Flow`s, behind the `MediaSource` port.

**`antoine_bridge.py`** (~100 lines):

```python
def probe(argv, cookies) -> str               # trimmed JSON (see below); full JSON saved to a file
def download(argv, cookies, listener, cancel)  # listener.progress(dict) / processing(name) / file(path) / warning(msg)
```

- It builds options with `yt_dlp.parse_options(argv)`, so `core.downloadArgs` stays the single source of the command line.
- It adds `progress_hooks`, `postprocessor_hooks`, a `logger` and `socket_timeout=30`.
- It runs `YoutubeDL(opts).download_with_info_file(...)`, or `.download([url])` when there is no cached info.
- **`--` goes before the URL** in every argv, so a "link" starting with `-` can never be read as an option.

**The Kotlin side:**
- Kotlin wraps `download` in `callbackFlow`:
  - The hook dictionaries become `DownloadEvent`s.
  - Closing the flow sets `cancel`, and the next hook raises `DownloadCancelled`.
- yt-dlp's `DownloadError` text goes to `core.classify()`.
- `ExpiredLink` needs no retry of its own: when a download from the info file fails, yt-dlp's `download_with_info_file` already tries once more from the info's `webpage_url` (seen in 2026.12.06's source). The desktop's `downloadWithRefresh` repeats that.
- The adapter adds these arguments, not `core`:
  - `--js-runtimes quickjs:<nativeLibraryDir>/libqjs.so`
  - `--ffmpeg-location <nativeLibraryDir>/libffmpeg.so`
  - `--cache-dir <cacheDir>/yt-dlp`, because the default `~/.cache` does not exist on Android. The spike showed this does **not** save the JS challenge: yt-dlp 2026.12.06 solves it again on every extraction (see the spike results below)
  - `--ignore-config` and `--no-plugin-dirs`, so yt-dlp never reads a config file or loads plugin code from a folder. `parse_options` reads config files unless told not to.
- Stall watchdog: a coroutine `withTimeout` restarts on every event, with the desktop's limits (2 min preparing, 90 s downloading, none while processing).

**Built in step 5 (`android/ytdlp`).** What differs from the sketch above:
- **The ports** are in `core/Ports.kt`: `MediaSource.probe(url, cookies, onStatus)` and `download(request, outDir, cookies): Flow<DownloadEvent>`, and `FileStore.save(path, kind)`. A known failure is a `FailureException(Failure)`. `core` now has `kotlinx-coroutines-core` as an `api` dependency, only for `Flow` in these signatures.
- **Only strings cross the bridge.** `probe(argv, cookies, info_path, listener, cancel)` and `download(argv, cookies, listener, cancel)` return one JSON object: `{"info": trimmed}` or `{}`, `{"error": text}` with yt-dlp's `ERROR:` lines for `classify()`, or `{"cancelled": true}`. Each event is a JSON string passed to `listener.event` (a public `EventSink` class, so Chaquopy can call it). Only a bug in the bridge raises. This avoids parsing Chaquopy's exception text.
- **yt-dlp reports errors and goes on.** Its command-line default (`ignoreerrors='only_download'`) makes `extract_info` return `None` and `download` return 1, without raising. The bridge keeps the logger's error lines and returns them.
- **Cancel** is an `AtomicBoolean`. The progress and postprocessor hooks check it, and so does the logger, so a probe stops too. The Kotlin side sets it when the caller is cancelled and waits until yt-dlp has stopped.
- **Finished files** come from a postprocessor that runs `after_move` (yt-dlp's `post_hooks` option is listed as deprecated).
- **The link goes last, after `--`.** `core.downloadArgs` puts it first; the adapter moves it.
- **Tests:** `src/test/python/test_bridge.py` (pytest, 9 tests) runs the bridge on desktop Python against a local HTTP server, with a config file that would turn every download into a dry run, to show it is ignored. `BridgeTest` (JVM) checks the argv and the JSON parsing. `YtDlpTest` (instrumented, 3 tests, passed on the Android 17 emulator) probes, downloads from the saved info, fails on a 404, and stops on cancel, against a local server. On Android, `InetAddress.getLoopbackAddress()` is `::1`, so the test server binds `127.0.0.1` by name.
- `fetch.sh` puts the pinned yt-dlp in the module's assets. The app copies it to `filesDir` once per install or update; Python imports it from there.

**Speed and memory:**
- **Warm start.** `Python.start()` plus `import yt_dlp` takes about a second. It runs on a background thread when the app starts, and again on a share intent, before the first screen needs it. A probe never pays it on the UI path.
- **Main process only.** Android runs `Application.onCreate` in every process of the app, so it runs in `:stt` too. `Application` checks `Application.getProcessName()` and builds `AppGraph`, `JobRepository` and Python only in the main process. Otherwise `:stt` would load Python for nothing.
- **Trimmed probe.** A YouTube info JSON is often 0.5–2 MB, most of it caption and format detail the app never shows.
  - The bridge writes the full JSON to a file, for `--load-info-json`.
  - It returns only what `core` reads: title, uploader, duration, thumbnail, `_type`, entry titles and durations, and per format id/ext/codecs/height/abr/tbr/sizes.
  - The full JSON never enters Kotlin memory.
- **Concurrency:** at most one probe and one download at a time. They share the GIL, which is fine for network-bound work. After each job the bridge drops its references and calls `gc.collect()`.

**`YtDlpUpdater`** (port of `provision.ts`):
1. At most once a day, in the background, fetch `yt-dlp`, `SHA2-256SUMS` and `SHA2-256SUMS.sig` with `HttpURLConnection`, over HTTPS only.
2. Check the signature with `core.verify`, then check the file's SHA-256.
3. Write it to `filesDir/yt-dlp.zip` through a temp file and an atomic rename.
4. The new version loads at the next process start.
   - Unlike the desktop, the probe never waits for an update: a working bundled copy is always there.
   - **Newest wins.** After an app update, the bundled copy can be newer than an old download. At start, compare the two version strings, load the newer, and delete a download that is older than the bundled copy.
   - **Smoke check.** A download is used only after `import yt_dlp` and `YoutubeDL({})` both succeed. If either fails, delete the download and fall back to the bundled copy.

**Built in step 5 (`YtDlpUpdater.kt`).** What differs from the sketch above:
- **One file per version.** A download is `filesDir/yt-dlp-updates/yt-dlp-<version>.zip`, not one `yt-dlp.zip`. Python's zipimport reads the zip again, by its path, each time a module loads, and yt-dlp loads its extractors late. A file replaced under a running process would break that process's next import. So a file is never replaced; at start the newest one wins and the others are deleted.
- **The version** comes from `yt_dlp/version.py` inside the file. Java's `ZipFile` reads the release file as it is, with its `#!` line in front.
- **The daily check** writes a `checked` stamp before it fetches. Offline or refused, the next try is a day later, not every start. It runs on the app's start thread, after Python warms up.
- **Cost.** When the copy in use has the signed hash, the check fetches only `SHA2-256SUMS` and its signature (a few KB). The check ignores the mobile-data setting; a release is about 3 MB.
- **HTTPS.** The release link is HTTPS, and `HttpURLConnection` follows a redirect only to the same scheme.
- **Smoke check failure** logs the Python error, takes the file's path and every `yt_dlp*` module out of Python, deletes the file and loads the bundled copy.
- **Tests:** `YtDlpUpdaterTest` (JVM, 9 tests) serves a release signed by a generated key from a local server: a newer release is kept under its version, the check runs at most once a day, the copy in use costs only the sums, a wrong signature or hash leaves nothing, the newest download wins at start, and one older than the bundled copy is deleted. It also reads the version of the real release file.
- **On the emulator (2026-12-08):** the check ran against GitHub; 2026.12.06 is the latest, so nothing was downloaded. A planted "2099.01.01" file that fails to import was logged, deleted, and the bundled copy loaded; an mp3 job then ran.

**TLS certificates:**
- Chaquopy ships its own list of certificate authorities (certifi), because OpenSSL can't always read Android's.
- A compromised authority forced the Chaquopy 17.2.0 release ([#1490](https://github.com/chaquo/chaquopy/issues/1490), 2026-11-25).
- A yt-dlp update can't fix a bad list. Only an app release can, so the app needs a fast release path (§7.6).
- **ffmpeg uses the same list.** The adapter sets `SSL_CERT_FILE` to certifi's file for the whole process; Python's `ssl` and the patched ffmpeg (§3.2) both read it. Child processes inherit the variable.

**Spike results (step 3, 2026-12-07).** The spike is `android/spike` (a separate Gradle build: `fetch.sh`, then `gradlew -p spike :app:assembleDebug`). It ran on the x86_64 emulator from §3.2's check (Android 36, 16 KB pages, a fast desktop CPU). It has not run on a phone.
- **What works.** Python 3.13 on Chaquopy 17.2.0 with AGP 9.5.3 loads the yt-dlp 2026.12.06 release file from `filesDir` (`fetch.sh` pins the version and checks it against a SHA-256 kept in the script). `libffmpeg.so` and `libqjs.so` run from `nativeLibraryDir` as child processes. yt-dlp finds both (`JS runtimes: quickjs-ng-0.18.0`, `exe versions: ffmpeg 9.1`), solves YouTube's JS challenge, and downloads and merges a video (mp4) and makes an mp3. The `yt_dlp_ejs` solver script needs no extra work: the yt-dlp release file carries it. certifi installs with pip, but the bridge must still set `SSL_CERT_FILE` to `certifi.where()` itself, for ffmpeg (see the certificates part above).
- **Times** (emulator): `import yt_dlp` 1.3–2.0 s; the first probe 14–15 s, of which about 9.3 s is QuickJS solving the challenge and about 5 s is six network requests. A download from the probe's saved info takes 1–2 s for a video or an mp3 (a 19 s video). Peak memory of the whole app process (ART and Python together, not ffmpeg or QuickJS) 244–262 MB.
- **Times** (phone, 2026-12-07): a Xiaomi 24095PCADG (MediaTek MT6878, HyperOS, Android 16, arm64, 4 KB pages, 11 GB RAM), on Wi-Fi, with the app on screen. `import yt_dlp` 1.1–1.5 s. A probe 10.4–13.1 s over five runs, of which QuickJS solving the challenge is 5.8–6.4 s: faster than the emulator's 9.3 s. A fresh download from the saved info took 6.2 s for the 19 s video (merged mp4) and 1.0–2.3 s for the mp3. Peak memory of the whole app process 286–300 MB.
- **In the background, a plain activity loses the network on this phone.** With the screen locked, or after Home with the screen on, `import yt_dlp` took 4.2–4.8 s and every probe failed at once with `[Errno 7] No address associated with hostname`. `ping` from adb worked at the same time. One run with a phone call in front took 37.8 s (QuickJS 29.7 s). So jobs must run in the `dataSync` foreground service (§3.6), started while the app is on screen, as planned.
- **The foreground service keeps the network.** The spike's `Work` service (`dataSync`, with a partial wake lock, no Wi-Fi lock) ran the probe, the video and the mp3 with the screen off (Dozing) and after Home: probe 10.7–11.5 s, as fast as on screen. Peak memory 262–263 MB.
- **The WebView sign-in works.** The spike's `SignIn` activity (plan §3.5's hardening) loaded Google's sign-in page for YouTube; Google did not refuse the WebView. On leaving the screen it wrote 24 cookies with YouTube's `SAPISID`, mode 0600 in `noBackupFilesDir`. `CookieManager.getCookie` gives name=value pairs only (HttpOnly ones too), so the file uses `.youtube.com` / `.google.com`, path `/`, secure, and a 30-day expiry.
- **Google's country domain.** During sign-in Google went to `accounts.google.gr` (cross-domain sign-in). The allow-list sent it to the browser; YouTube's cookies were complete without it. That URL can carry a sign-in token, so the app must cancel it, not hand it to the browser (§3.5).
- **A probe with the cookies.** yt-dlp switched to its signed-in client (`tv downgraded`) and ran QuickJS twice: probe 20.7 s, 15 formats instead of 25. The video and the mp3 downloaded. yt-dlp writes the cookies back to the file when a `YoutubeDL` closes (3.2 KB became 5.0 KB, still mode 0600), so the file is the live copy after sign-in. The bridge now gives yt-dlp a copy in memory, and saves the renewed cookies only if the file is still the one it read. Before that, a sign-out during a download brought the cookies back.
- **The challenge is solved again on every extraction.** yt-dlp 2026.12.06 turns its own preprocessed-player cache off (`_ENABLE_PREPROCESSED_PLAYER_CACHE = False`), and a second probe took the same 13–14 s with `cachedir` set. So the saved probe info is the only thing that avoids a second 9 s (6 s on the phone): the download must load it, never extract again.
- **Load the saved info the way `--load-info-json` does.** The probe's JSON carries its own pick (`requested_formats`, and fields merged from it). Handed to yt-dlp as it is, a download of one format got a 403 for itag 251, 140 and 395 (the request had mixed parameters), while a merge worked. After `sanitize_info(info, True)`, which the command line does first, every single format and the merge worked. The bridge must go through `parse_options` and `download_with_info_file` (as planned), or call `sanitize_info` itself.
- **The info's leftover `height` names an mp3 "… 240p.mp3".** The output template reads `height` from the probe's video pick. Audio choices need their own template (`Choice.template`), checked by a test.
- **Bot check.** After repeated test runs (a few probes and downloads within about half an hour) from one IP, one download got "Sign in to confirm you're not a bot". That is the path §3.5 (cookies, WebView sign-in) covers.
- **Two builds are not the same by default.** `app.imy`, `requirements-common.imy` and `build.json` differ (compiled `.pyc` files). With `chaquopy { defaultConfig { pyc { src = false; pip = false } } }` all 72 files of two clean builds had equal checksums, and the app still ran (import 2.0 s instead of 1.3 s, not compared like for like). Use it.
- **APK sizes** (debug, both ABIs, 31.6 MB): Chaquopy's Python files 9.6 MB (this includes the per-ABI parts of both), yt-dlp 2.9 MB, dex 2.5 MB, Chaquopy's native libraries 4.9 MB per ABI, our ffmpeg and QuickJS 3.1 MB (arm64) and 3.5 MB (x86_64) compressed. One ABI is about 20.8 MB before minifying (the APK minus its x86_64 files). certifi, the only extra package, adds 128 KB (`requirements-common.imy`).
- **Gotchas.** Package names with `;` need extra quotes with `sdkmanager.bat` (cmd splits them); a JRE has no compiler, so Gradle needs a JDK; `curl` and `docker cp` need path conversion off or on, not mixed (Git Bash).
- **targetSdk 37 works.** The spike built with compileSdk and targetSdk 37 ran on an Android 17 emulator (`google_apis_ps16k` x86_64, API 37, 16 KB pages): import 2.7 s, probe 14.8 s, the video and the mp3, peak memory 276 MB. Nothing was refused. Chaquopy's own libraries load from the installed `nativeLibraryDir`, which is read-only. The Python modules it extracts to `filesDir` are loaded by Python's importer, not by `System.load()`; some are mode 0400 and some (`bootstrap-native`, `java/chaquopy.so`) 0600, and both kinds loaded. The memory limiter did not act on this run.
- **Go/no-go so far.** Chaquopy: go. yt-dlp in-process with our ffmpeg: go. QuickJS-NG: go. It takes about 6 s per extraction on the phone (9 s on the emulator). Show "Preparing…" while the probe runs; the saved-info design keeps it to once per link.

### 3.4 `stt`: whisper.cpp in its own process (deferred)

**Not in v0.1.0.** This section is the design to build from when transcription returns.

**Paradigm:**
- An isolated worker process.
- C++ only where unavoidable: a thin JNI layer with no logic in it.
- A Kotlin facade that hides handles and threads.
- `stt` only produces timed segments. All lyric and paragraph rules stay in `core`, in the app process.

**`SttService`:**
- `android:process=":stt"`, not exported.
- `WorkService` binds it with `BIND_AUTO_CREATE | BIND_IMPORTANT`, so `:stt` runs at the foreground service's priority. **Verify this in the spike.** If it doesn't hold, `SttService` becomes a `mediaProcessing` foreground service itself.
- Messages over a `Messenger`:
  - in: `Start(wav, model, segmentsOut, threads)`
  - out: `Progress(percent)`, `Done`, `Failed(code)`
- Segments are written to a JSON file. Only paths cross the process boundary.
- **Cancel:** unbinding sets the cancel flag. If whisper hasn't stopped after 5 s, `:stt` kills itself.
- **Crashes:** if `:stt` dies mid-job (`onServiceDisconnected`), the job fails with `Failure.SttCrashed(model, outOfMemory)`.
  - On API 30+, `ActivityManager.getHistoricalProcessExitReasons` gives the real reason the `:stt` process died.
  - Out of memory is `REASON_LOW_MEMORY` or `REASON_MEMORY_LIMITER`. Android 17.0 and 17.1 report the limiter as `REASON_OTHER` with "MemoryLimiter" in the description.
  - `REASON_CRASH_NATIVE` is a bug. It goes into the diagnostics report (§7.2).
  - On API 29 the reason is unknown, so the app assumes out of memory.
  - When memory ran out and the job used the better model, the UI offers the base model.

**whisper JNI (`whisper_jni.cpp`, ~200 lines):**
- `long init(String modelPath)` and `void free(long ctx)`.
- `void transcribe(long ctx, String wavPath, long fromMs, long toMs, int threads, String outJson, ProgressListener l, CancelFlag c)`:
  - The native side memory-maps the WAV.
  - It converts 16-bit samples to float for one chunk at a time.
  - No audio crosses JNI as a Java array, and no whole-file float copy exists.
  - `progress_callback` calls `l.onProgress(percent)`, and `abort_callback` reads `c.isCancelled()`.
- Language `auto`, as on desktop. VAD off at first; see §5, step 9.

**Chunking bounds memory and enables thermal control:**
- 16 kHz float audio is 64 KB a second, so an hour is 230 MB.
- The facade feeds whisper windows of at most 10 minutes, each up to 38 MB, using `whisper_full_with_state` on one loaded model.
- Each window ends at the silence nearest the 10-minute mark. The silences come from `MediaTool.silences`, which now runs **before** whisper, so no window cuts a word.
- Segment times are offset by the window's start.
- Songs are under 10 minutes, so they run as one window, exactly as on desktop.

**Kotlin facade:**

```kotlin
class Whisper private constructor(private val ctx: Long) : AutoCloseable {
  companion object { suspend fun load(model: File): Whisper }   // on Dispatchers.Default
  suspend fun transcribe(wav: File, windows: List<LongRange>, out: File, onProgress: (Int) -> Unit)
  override fun close()                                          // always, in finally: the model is freed after every job
}
```

**CPU:**
- **Threads = performance cores, at most 6.** Performance cores are those whose `cpuinfo_max_freq` is at least 70% of the fastest core's. Little cores slow the whole thread pool down. The research's S25 data showed more threads getting slower past 6.
- **Thermal:** a `PowerManager` thermal-status listener is checked between windows.
  - At `SEVERE`, the next window uses half the threads.
  - At `CRITICAL`, it waits until the status falls back to `MODERATE`.
  - Progress shows "cooling down".
- Build: CMake via Gradle, NDK r28 (16 KB aligned), `GGML_CPU_ALL_VARIANTS=ON`, `GGML_BACKEND_DL=ON`, Release only. That gives dotprod and i8mm kernels on phones that have them. ABIs `arm64-v8a` and `x86_64`. whisper.cpp is a git submodule pinned to `v1.9.6`.
- Debug builds set `android:memtagMode="async"`, so Arm MTE (Pixel 8 and later) catches memory bugs in the native code during testing.

**Memory guard before loading a model:**
- The better model is offered only when `ActivityManager.MemoryInfo.totalMem` ≥ 6 GB.
- It loads only when `availMem` ≥ 1.5 GB at that moment. Otherwise the app says so and offers base.
- **Android 17's memory limit.** Android 17 kills a process that passes a limit based on the device's RAM. It applies to every app, whatever its targetSdk.
  - The docs don't give the limit's size.
  - whisper.cpp reads the whole model into memory, so medium-q5_0 is the model at risk.
  - Step 2 measures both models on an Android 17 phone and tests lower limits with `adb shell am memory-limiter`. The 6 GB rule may rise.
- `ActivityManager.isLowRamDevice()` hides transcription altogether.

**`Models`** (port of `install.ts`):
- Android's **DownloadManager** fetches the model into `getExternalFilesDir("models")`. It resumes after network drops and shows its own notification. A 539 MB file on a phone needs both.
- Wi-Fi only by default (`setAllowedOverMetered(false)`), with a "use mobile data" choice.
- Free space is checked first (`StatFs` ≥ size + 10%).
- When the download finishes, check SHA-256 (streamed, 64 KB buffer). Rename only on a match; delete on a mismatch.
- The same pinned hashes as desktop, from one Kotlin constant.

### 3.5 `app`: storage and sign-in

**Transcribe (deferred)** is the first `FileAction`. It only orchestrates the ports:
1. Copy the source `Uri` to the work folder, unless it is already the job's own work file.
2. `MediaTool.toWav16k`.
3. `MediaTool.silences`. One pass gives the window cuts, the `isSong` count and the pause ends.
4. `SpeechToText.transcribe` gives segments.
5. `core.toSrt`, then `core.isSong ? toLyrics : toParagraphs`.
6. `FileStore.save` saves both files.
7. In `finally`, delete the WAV, segments and copies.

**Saver : FileStore:**
- **Work folder.** Jobs write to `filesDir/work`, not to the cache folder.
  - Android may delete cache files at any time when the device runs low on space. That would break a running download, or a `.part` file kept for resume.
  - Only yt-dlp's own `--cache-dir` stays in the cache. Losing it costs one slower probe.
- **Space first.** Before a download, `StatFs` on the work folder must show twice the choice's estimated size free, because a video+audio merge briefly holds both parts and the result. Otherwise the job fails at once with `Failure.NoSpace` instead of minutes later.
- **Saving:**
  - It inserts into `MediaStore.Downloads` (`Download/Antoine/`) or `MediaStore.Audio` (`Music/Antoine/`) with `IS_PENDING=1`.
  - It copies with `FileChannel.transferTo`, which copies in the kernel with no Java buffers.
  - It sets `IS_PENDING=0`, then deletes the work file.
- **On failure:** it deletes the pending entry, so no half file shows up in the gallery.
- **No overwrites:** MediaStore renames duplicates ("name (1).mp4"), so a user's file is never replaced.
- **Names:** the desktop's template (title, `[id]`, height, clip label), sanitised again for MediaStore.
- **Startup sweep:** delete work files older than 24 hours that no saved job owns, like the desktop's `sweepStaleInfoFiles`.

**Sign-in (WebView → cookies):**
- `SignInActivity` hosts a WebView that starts at `accounts.google.com`, then goes to `youtube.com`.
- **Hardening:**
  - Navigation is allowed only to `accounts.google.com`, `*.google.com` and `*.youtube.com`. Google's own sign-in hosts on country domains (`accounts.google.gr` and so on) are cancelled: their URLs can carry a sign-in token, and YouTube's cookies are complete without them (spike, §3.3). Anything else opens in the user's browser.
  - No `addJavascriptInterface`.
  - `setAllowFileAccess(false)` and `setAllowContentAccess(false)`.
  - Safe Browsing on.
  - `FLAG_SECURE`, so the sign-in screen can't be captured or shown in the recent-apps list.
- **The cookies file:**
  - In `onStop`, `CookieManager.getCookie` for YouTube and Google domains is written as Netscape `cookies.txt` in `noBackupFilesDir`, with mode 0600. `onBackPressed` is not enough: with predictive back it is not called.
  - It is excluded from backup and device transfer (`dataExtractionRules`).
  - It is never logged.
- Sign-out deletes the file and clears the WebView's cookies and storage.
- `--cookies <file>` is passed only when the file exists.

### 3.6 `app/jobs`: background work

**Paradigm:** a single source of truth plus an actor.

**`JobRepository`** is a process-wide singleton created in `Application`.
- It holds `StateFlow<List<Job>>`.
- A `Job` is immutable:

  ```kotlin
  data class Job(id, kind: Download /* Transcribe later */, title, state: Queued|Running(progress)|Done(files)|Failed(Failure)|Cancelled)
  ```

- `submit()` and `cancel()` are the only writers.
- The UI and the notification both read the flow. Nothing else holds job state.

**`WorkService`** is a foreground service and the only place jobs run.
- It consumes a `Channel<Job>` one job at a time.
  - This is the desktop's model too.
  - Phones throttle hard under parallel CPU and network load.
- The foreground type is set per job with `ServiceCompat.startForeground`:
  - `dataSync` for downloads
  - deferred: `mediaProcessing` for transcription on API 35+, `dataSync` below
- **Transcription jobs (deferred)** bind `SttService` in `:stt` for the job's length, and unbind when it ends. `:stt` then exits, and its memory goes back to the system.
- **Wake locks:** a foreground service doesn't stop the CPU sleeping when the screen is off.
  - Each job holds a `PARTIAL_WAKE_LOCK`, with a timeout of the job's watchdog limit.
  - Downloads also hold a `WifiLock`, so Wi-Fi power saving doesn't throttle them.
  - Both are released in `finally`, so a crash or cancel never leaves them held.
- **Network changes:** yt-dlp's own retries (10 per request and per fragment, by default) ride out a switch from Wi-Fi to mobile data. If a job still fails with `Network`, its Retry button resumes from the `.part` file.
- One ongoing notification shows the running job:
  - progress, sampled to once a second (`Flow.sample`)
  - a Cancel action
  - queued count
- When a job ends, a separate notification with an "Open" action (the saved file's `Uri`) appears.
- `onTimeout` (Android 15's 6-hour budget) cancels the running job as `Failed(TimeLimit)` and calls `stopSelf()`.
- The service stops itself when the queue is empty.
- `submit()` starts the service with `startForegroundService` only while an Activity is visible. Since API 31, Android blocks starting a foreground service from the background, so this must happen in the UI.
- **The queue is bounded and saved to disk.**
  - It holds at most 50 jobs. A playlist is one job, however long, so the bound is never felt in practice.
  - `JobRepository` writes the job list to `filesDir/jobs.json` on every state change, but not on progress ticks. It writes a temp file and renames it, so the file is never half-written.
  - If Android kills the process, the next start reads the file:
    - A job that was `Running` becomes `Failed(Interrupted)` with a Retry button. yt-dlp resumes from the `.part` file.
    - Queued jobs stay queued. They start when the user opens the app, because a foreground service can't start from the background.
  - `WorkService` returns `START_NOT_STICKY`, so Android never restarts it with no job to run.
  - Finished and failed jobs older than 7 days are dropped from the file. The user can take one, or all of them, off the list earlier. The saved files stay.
- **Starting can fail.** `startForegroundService` can still throw `ForegroundServiceStartNotAllowedException`, for example when the app leaves the screen at that moment. The job then stays `Queued`, and the app says to open Antoine to continue.
- **No network.** A `ConnectivityManager.NetworkCallback` tells the service when the network is gone. The job shows "waiting for network", and the stall watchdog pauses instead of failing the job.
- **Mobile data.** A setting says what a download does on a metered network: ask when the choice is over 100 MB (the default), always allow, or Wi-Fi only.
- **Notifications off.** Without `POST_NOTIFICATIONS` the job still runs, and the app's own screen shows progress. The app says once that no progress or "done" notice will show.
- **Phones that kill background apps.** Some makers stop apps despite a foreground service. If the last exit reason shows the app was killed mid-job (§7.2), show a one-time tip with a button to the app's battery settings.

**Built in step 5 (`android/app`).** What differs from the sketch above:
- **Files.** `Jobs.kt` (`Job`, `JobState`, `JobRepository`), `JobRunner.kt`, `Saver.kt`, `WorkService.kt`, `AntoineApp.kt` (with `AppGraph`). A temporary `DebugActivity` submits links and lists the jobs until step 6.
- **`JobRunner`** has no Android code, so JVM tests run it against fake ports (`JobsTest`). It runs one job: the space check, the download into `filesDir/work/<job id>`, then `FileStore.save` for each file. A done job deletes its folder; a cancelled one does 15 s later, once Undo is over; a failed one keeps it for Retry.
- **Writers.** Besides `submit` and `cancel`, the list has `retry`, `remove` (ended jobs only) with `restore` for its Undo, and the runner's own writes (`start`, `progress`, `saved`, `finish`). Progress ticks are not saved. Saves run on one background thread, in order: a temp file, synced, then a rename. A failed save (a full disk) keeps the list in memory, and the next change saves it again.
- **Cancel.** The runner watches its own job in the list. When the job leaves `Running` (the user cancelled it, or `onTimeout` failed it with `TimeLimit`), the runner stops yt-dlp. The notification's Cancel action and the screen both just call `cancel`. Once the files are being saved, a cancel no longer stops the job: it ends `Done`, because its files are in Downloads. If the service itself goes away mid-job, the job ends `Failed(Interrupted)`.
- **Stall watchdog:** 2 minutes with no event from yt-dlp ends the attempt as `Stalled`. The `.part` file stays. The runner tries again after 5 s, then after 20 s, and then the job fails. An attempt that brought something starts that count again. It is the only failure besides a lost network that is tried again: any other one is the site's answer. The watchdog pauses while a postprocessor runs: an mp3 encode of a long recording sends nothing for minutes.
- **Saving.** `Saver` copies; the runner deletes the work folder once every file is saved. Each saved file is recorded in the job at once (`saved`). A retried playlist reports its finished files again (they are still in the work folder), and the recorded ones are not saved twice. A download that ends with no file fails instead of showing "Saved". When some videos of a playlist fail, the others are saved and the job is `Done` with a `warning`, as on the desktop. If the network went away, the job waits for it instead.
- **Space check:** `File.usableSpace`, which is what `StatFs` gives.
- **Wake lock:** one per job, with a 6-hour timeout, the same as Android 15's budget for dataSync.
- **No `WifiLock`.** `WIFI_MODE_FULL_HIGH_PERF` is deprecated and has no effect since Android 14 (API 34). The partial wake lock is what kept the network on the phone in step 3.
- **Startup sweep:** it deletes work folders and probe info files that no job names, and only those untouched for a day, so it never races a job submitted while it runs.
- **The core types the list saves** (`DownloadRequest`, `Choice`, `Clip`, `Failure`, `SavedFile`) are now `@Serializable`, and each `Failure` has a fixed serial name. The file is read entry by entry: an entry a later version can't read is dropped, not the whole list.
- **The debug screen** reads its adb extras (`url`, `go`) only in a debuggable build: its activity is exported, as the launcher.
- **Run on the Android 17 emulator (2026-12-08):** a video and an mp3 were saved to `Download/Antoine` and `Music/Antoine`, with QuickJS-NG and the ffmpeg merge; the mp3 job ran with the screen asleep. A 720p download (100 MB) was killed with `kill -9` twice. Each time the app showed it as `Interrupted`, and Retry resumed it: the `.part` file never shrank. After Retry, about 14 s passed before the download went on (Python's start and yt-dlp's extraction). The finished file was saved and the work folder was empty.
- **Run on the arm64 phone (Android 16, Wi-Fi, 2026-12-08):** the same 720p download ran from start to end with the screen off (`Dozing`) and was saved in 67 s. There was no DNS error this time; in step 3 that error ended a plain activity's download. Killed with `kill -9` at 31 MB, then reopened and retried, it went on from the `.part` file after about 9 s. The file was the same size as the first one, and MediaStore saved it as "… 720p (1).mp4", leaving the first file as it was.
- **Waiting for network.** `ConnectionMonitor` follows the default network with one `NetworkCallback` (it needs `ACCESS_NETWORK_STATE`). The runner gets it as a `StateFlow`, so the JVM tests drive it. With no network a job stays `Running` with `waiting = Network`, and the stall watchdog's clock stops. yt-dlp gives up within seconds with no network at all (`[Errno 7] No address associated with hostname. Giving up after 10 retries`). When that happens after the network went away, the runner waits for it and runs the download again, which resumes from the `.part` file.
- **`classify` knows the network now.** It returned `Tool` for every socket error, so a lost network looked like a tool failure. Socket words (no address, name resolution, unreachable, connection reset, timed out) now give `Failure.Network`. A `[Errno 28]` full disk stays `Tool`. Both cases are in `fixtures/errors.json`.
- **Mobile data.** The setting (`Settings`, in SharedPreferences) is Ask (the default), Always or Wi-Fi only. On a metered network a job that may not use it waits with `waiting = Wifi`. If Wi-Fi goes away mid-download, the download stops at once and waits; it resumes when Wi-Fi comes back or the user allows it. "Use mobile data" on the notification, or on the screen, allows it for that job (`allowMetered`), whatever the setting. Ask lets a choice of 100 MB or less go. A choice with no size estimate also goes, for now: step 6 should sum a playlist's items.
- **A waiting job holds the service and its wake lock.** One job runs at a time, so the queue waits behind it. Android 15's 6-hour budget still ends it as `TimeLimit`.
- **Tests:** `JobsTest` now has 20 tests, 6 of them for the network: waiting at the start, resuming after yt-dlp gave up offline, no stall while offline, Wi-Fi only until the user's OK, losing Wi-Fi mid-download, and the Ask rule.
- **Run on the Android 17 emulator (2026-12-08):** airplane mode at 26.9 MB of a 720p download. The job showed "waiting for Network" for 40 s. After airplane mode went off, it went on from 26.9 MB and was saved. With Wi-Fi off and the setting on Wi-Fi only, an mp3 job waited. The notification said "Waiting for Wi-Fi" with a "Use mobile data" action. The job ran after "Use mobile data" and, in a second run, after Wi-Fi came back. Before the `classify` fix, the same airplane-mode run failed the job as `Tool`.
- **Run on the arm64 phone (Android 16, Wi-Fi, screen off, 2026-12-08):** the updater's daily check ran against GitHub with no error and downloaded nothing. Airplane mode went on at 14% of a 720p download. The notification said "Waiting for a network" for 33 s. About 15 s after airplane mode went off, Wi-Fi was back; the download went on from 16% and was saved. With Wi-Fi off the phone had no network (its mobile data is off), so an mp3 job waited for a network, as it should. When Wi-Fi came back the job ran, but YouTube answered with its bot check; Retry saved it. That first request right after a reconnect may be what YouTube flagged.
- **Wi-Fi only on the phone's mobile data (same day, screen on):** with Wi-Fi off the default network was cellular, and an mp3 job showed "waiting for Wifi". The notification said "Waiting for Wi-Fi" with a "Use mobile data" action. After "Use mobile data" the job ran and was saved. A second job waited until Wi-Fi came back, then ran and was saved.
- **Not yet:** a title from the probe (a job shows its link until step 6).

### 3.7 `app/ui`: screens

**Paradigm:** declarative Compose with MVI.
- `MainViewModel` holds `StateFlow<FlowState>` from `core.reduce`, and turns intents into effects through the ports (`MediaSource`, `JobRepository`).
- Tests and previews use fakes of the ports.
- Composables are stateless functions of `(state, onEvent)`. That makes previews and Compose UI tests trivial.

**Speed and memory:**
- Progress reaches the UI sampled to 4 times a second. The UI never redraws faster than a person can read.
- State classes are immutable `data class`es. With Compose's strong skipping (on by default since Kotlin 2.0.20), unchanged parts of the screen are not redrawn.
- Playlists show in a `LazyColumn`, so a 1,000-item list builds only the rows on screen.
- **Thumbnails** use a ~30-line loader:
  - `HttpURLConnection` plus `BitmapFactory` with `inSampleSize`, decoded to the view's size.
  - It keeps a small `LruCache` of 8 MB.
  - There is only one thumbnail per screen, so an image library isn't needed.
- **Startup:**
  - A Baseline Profile, generated by a Macrobenchmark module in step 9, precompiles the startup and picking paths.
  - `androidx.profileinstaller` is included. Without Google Play, it is what installs the Baseline Profile on the device.
  - R8 full mode shrinks code and resources.
  - The first frame doesn't wait for Python (see §3.3).

**State that survives:** Android can kill the app while it is in the background. The user expects to come back to the same screen.
- `SavedStateHandle` keeps the link, the phase name and the picked choice.
- A restored `Picking` phase probes again. The yt-dlp cache makes that fast.
- A restored `Downloading` phase reads its job from `JobRepository`, which is saved to disk (§3.6).
- Tested with "Don't keep activities" and `adb shell am kill`.

**Navigation:** one activity screen with a Settings state, and `SignInActivity` (step 7 dropped the routes). Inside `Main`, the `Phase` decides what shows, as in desktop `App.tsx`. The phases are not routes, so Back is one rule: `Event.Back`.

**Screens** follow the desktop's (`desktop/src/renderer/screens.tsx`):
- **Input:** a link field, Paste and Go, and recent links from history. The next step is the blue button: Paste for an empty box, then Go.
- **Probing:** “Looking at the link…”. yt-dlp’s own status lines are not shown: they are written for a terminal. The grey shapes sit where the picture and the title will be.
- **Picking:**
  - title, thumbnail and length. In a window under 480 dp high, the picture is small and beside the title, so the choices stay in view
  - choices grouped as video, audio and subtitles. The subtitles are the site's own, in the video's language, saved as `.srt` (`.vtt` from a site without it)
  - clip from/to fields when the link is not a playlist and subtitles are not picked
  - a checklist of items when it is a playlist
- **Progress:** reads the job from `JobRepository`. A queued download has no bar until it starts.
- **Done:** one saved file with Open and Share buttons. Several files are one list: a tap opens a file, and its Share icon is at the end. A finished download's card works the same way. A playlist's card names the folder, and says in the normal text colour when some videos are missing. A Transcribe button comes with transcription. Share grants read access to the file's `Uri` explicitly (`FLAG_GRANT_READ_URI_PERMISSION` plus `ClipData`). Android 18 will stop granting it automatically.
- **Error:** the `Failure` text, with a sign-in button on `BotCheck`. yt-dlp’s commonest errors get plain sentences (`ui/Failures.kt`); its own words are behind Details.

**Phone and tablet:**
- `currentWindowAdaptiveInfo()` gives the window size class.
- Compact width: one pane. The start screen lists every running job and the last three that ended, so a download never goes out of reach.
- Medium or expanded: `ListDetailPaneScaffold`, with the flow on the left and the jobs list on the right.
- The app never locks orientation.
- Predictive back is on.
- The app draws edge to edge, which Android enforces at targetSdk 36. Every screen pads for the system bars, the display cutout and the keyboard (`WindowInsets.safeDrawing`, `imePadding`).
- A hardware keyboard works throughout: Tab order, Enter to submit, Esc for Back, Ctrl+V to paste. Tablets and Chromebooks need this.
- Accessibility rules are in §7.3.

**Theme:** the desktop's look on Material 3's parts: its accent, light and dark colours, grouped cards, pill buttons and Lucide icons, in the phone's own font. Light and dark follow the system, unless Settings says otherwise. No dynamic colour. The tokens are in `ui/Theme.kt`, the shared pieces in `ui/Kit.kt`; screens use those, not colours of their own.

**Built in step 6** (`app/ui`):
- `MainViewModel` runs core's effects. A download is a job the screen follows, not one it owns: Back on the download screen leaves the app and the job goes on.
- `SavedStateHandle` keeps the link, the phase and the job id. A restored Picking phase probes again. A restored download screen follows its job. With no saved state, a fresh start shows a job still running.
- History lives in the `settings` SharedPreferences, not DataStore. Ten links are too few to need DataStore.
- One screen, no Navigation Compose yet. `Settings` and `SignIn` come in step 7.
- Picking shows the choices only. The playlist checklist and the clip fields are step 7.
- `DebugActivity` moved to the debug build's manifest, for adb.
- Compose 1.13 needs compileSdk 37.1 or later. The app compiles against 37.2; targetSdk stays 37.
- Tests: 9 JVM tests for the view model, with a fake `MediaSource`, a real `JobRepository` and a `SavedStateHandle` copied as Android restores it. 5 Compose tests of the stateless `Screen` with fake actions. The accessibility checks are not on yet.
- On the emulator: a link shared to the app, picking, an mp4 and an mp3 saved, Share and the history. The Picking and Done screens came back after `adb shell am kill`.
- `am kill` does nothing while a download runs: the foreground service keeps the process. The JVM test covers a download screen restored after a real process death.

**Built in step 7** (`app/ui`, `app/SignIn.kt`):
- Settings has the quality to tick first (`Quality`), mobile data, the theme, the YouTube sign-in, Clear recent links, Check for updates, the betas switch, About and Report a problem. A playlist offers no heights, so there a height setting ticks Best available.
- The theme is the phone's, light or dark. Android 12+ keeps the choice for the app (`setApplicationNightMode`), so the splash screen follows it. Below that, the activity overrides its own configuration (`ui/Theme.kt`).
- Settings and About are pages of `MainScreen`, not a Navigation Compose route. Sign-in is its own activity, `SignInActivity`. With one screen and one activity, routes add nothing yet.
- The picking screen is a `LazyColumn`, so a long playlist builds only the rows on screen. All videos start ticked. All ticked sends no `--playlist-items`; some ticked sends their numbers.
- A playlist probe returns its entries from `sanitize_info(info)`, as `-J` prints them. The saved info file is cleaned with `sanitize_info(info, True)`, which drops `entries`. So a playlist downloads by its link, not from the info file.
- Clips cut at keyframes on Android. Our ffmpeg has no video encoder, so `--force-keyframes-at-cuts` cannot run. `DownloadOptions.exactCuts` is false on Android, and the screen says a clip may start a few seconds early.
- The clip fields ask for Android's time keyboard, because Compose's number keyboards often have no colon. A wrong time shows at its field, which scrolls into view.
- Icons beside text take their size in sp (`Modifier.iconSize`), so they grow with it.
- "Download another" and Back leave a running download, which goes on as a job. Cancel offers Undo for 10 s. The runner keeps a cancelled job's work folder for 15 s, so an undone download goes on from its `.part` file. The view model keeps the offer (`UndoableJobs`), so a rotation or a visit to Settings doesn't lose it.
- The Downloads list can be tidied: Remove on each ended card and Clear finished above them, both with Undo. A tap on a saved playlist shows its files on the Done screen (`Event.Show`).
- `progressText` says how a running job is going, in the same words on its card, on its screen and in the notification: "12 MB of 80 MB · 2.1 MB/s · 3 min left", a step such as "Making the MP3…", or why it waits. A playlist shows no time left, because the sizes of its later videos are unknown. `Bridge.kt` turns yt-dlp's postprocessor names into our `Step`.
- The app asks for notifications once, when the first download starts.
- A playlist's quality comes before its videos: a long list would hide it.
- `Slides` moves between screens. A deeper one slides in from the end, and Back takes it out under the finger. Android 16 and later send the back gesture's progress; older versions only play the slide.
- A download's buttons name it to a screen reader: "Open, <title>".
- Open and Share say so when no app opens the file, or when the file is gone. Android throws `SecurityException` for a deleted file.
- A link shared while Settings is open closes Settings, so its video shows.
- The bridge sets `FFmpegPostProcessor._ffmpeg_location` as yt-dlp's `main()` does. Without it, `FFmpegFD.available()` ignores `--ffmpeg-location` and a clip fails with "ffmpeg is not installed".
- yt-dlp waits in silence while ffmpeg fetches a clip: Cancel did nothing, and the watchdog failed any clip that took over 2 minutes. `ClipPopen` in the bridge looks every second: it stops ffmpeg on a cancel, and reports the file's growth as progress.
- Cookies: `Cookies` writes a Netscape file to `noBackupFilesDir` once YouTube's `SAPISID` is set. Every probe and download reads the file at the time it starts. Sign out deletes the file, the WebView's cookies and its storage.
- `SignInActivity` keeps the WebView on https Google and YouTube hosts. Google country domains are skipped, and the WebView goes to YouTube instead. On the phone, Google went to `accounts.google.gr` after its 2-step check; cancelled alone, the page stopped there and the screen stayed open. Other links open in the browser. Logs name the host only. The window has `FLAG_SECURE`.
- The error screen for `BotCheck` has a "Sign in to YouTube" button.
- Tests: 3 JVM tests for the cookies file and the routing, a view model test for the cookies path, 2 more Compose tests (the playlist ticks, the clip checks), 2 more bridge tests (a playlist probe from a local RSS feed, the ffmpeg location).

**Built in step 9 so far** (`app/ui`):
- A window 600 dp or wider shows the flow on the left and `JobsPane` on the right. Each job shows its state, with Cancel while it runs and Try again once it failed or was cancelled. Settings stays full-width.
- A `Row` under `BoxWithConstraints`, not `ListDetailPaneScaffold`: both panes always show, nothing navigates between them, and it needs no new dependency.
- Tested in landscape on the phone (about 940 dp wide): Try again in the pane re-ran a failed clip and saved it. One more Compose test covers the pane's buttons.
- About (from Settings): the version, the fair-use note, the privacy note from §7.6, and every open-source part with its licence and a link. FFmpeg's link goes to `android/tools`, where its source and configure flags are.
- The fair-use note shows once, as a dialog at the first start.
- `Diagnostics` (§7.2): an uncaught-exception handler keeps the Java stack trace in `filesDir/crash.txt`. The next start after a crash, ANR or memory kill shows "Antoine stopped unexpectedly" with Send report. Settings has Report a problem. The report has the app, yt-dlp and Android versions, the device, the last 5 exit reasons with ANR traces, and the last Java crash. It opens as an email to `hello@polytonik.co`, or in the share sheet on a phone with no email app.
- Android keeps exit reasons across a data wipe and a reinstall. The first start marks them seen, so a fresh install shows no report.
- Not built yet from §7.2: the in-memory log of the last 500 lines, and yt-dlp's Python traceback for a `Failure.Tool`.
- Tested on the Android 17 emulator: the note once, `adb shell am crash` then the dialog and the report in the share sheet.
- Accessibility checks: `ScreensTest` calls `enableAccessibilityChecks()` before every test, so touch targets, contrast and labels fail the test. Settings and About have tests of their own. 10 tests pass.
- Hardware keyboard: Esc is Back (`MainActivity.onKeyUp`). Enter in the link field already submitted. Ctrl+V and Tab come from Compose's text field and focus order.
- Debug builds turn on the pseudolocales. In en-XA at 200% font, every string was translated, but the Input screen's button row did not wrap: Settings got one letter wide. The button rows are `FlowRow` now.
- TalkBack: each screen's title is a polite live region, so a new phase is read once. Progress ticks are not live, so they stay quiet.
- Baseline Profile: the `:baselineprofile` module (`com.android.test` and `androidx.baselineprofile` 1.5.0) drives a cold start to the Input screen, then Settings and back. `./gradlew :app:generateBaselineProfile` writes `app/src/release/generated/baselineProfiles` (17,070 rules, also used as the startup profile). `profileinstaller` installs it where Play's cloud profiles don't reach.
- The journey grants the notification permission first: when this was built, a fresh install asked at start, and the prompt hid the Input screen.
- `StartupBenchmark` measures a cold start without and with the profile: `./gradlew :baselineprofile:connectedBenchmarkReleaseAndroidTest`. On an emulator add `-Pandroid.testInstrumentationRunnerArguments.androidx.benchmark.suppressErrors=EMULATOR`.
- On the Android 17 emulator, the median time to first display was 1,860 ms without the profile and 1,446 ms with it, over 10 runs each. The emulator is no mid-range phone: the §6 target (800 ms or less) still needs the phone. The benchmark uninstalls the app at the end, so it wipes the app's data and the YouTube sign-in.
- On the POCO X7 (24095PCADG, MediaTek MT6878, 12 GB, Android 16), the median time to first display was 703 ms without the profile and 539 ms with it, over 10 cold starts each. That meets §6's 800 ms. The slowest start with the profile was 635 ms.
- HyperOS needed two workarounds. First, it drops broadcasts to a stopped app unless Autostart (app op 10008) is on, and Macrobenchmark talks to profileinstaller by broadcast. The tests now turn Autostart on in `@Before`. Second, it cancels Gradle's USB installs (`INSTALL_FAILED_USER_RESTRICTED`), and Gradle still reports success. On that phone, install both `benchmarkRelease` APKs with `adb install -r -t`, then run `adb shell am instrument -w -e class antoine.baselineprofile.StartupBenchmark antoine.baselineprofile/androidx.test.runner.AndroidJUnitRunner`.
- Idle CPU on the phone: the Saved screen's main thread used 23 ticks in 30 s while drawing no frames. The spike app and Settings used 0. The cause was `sample(250.milliseconds)` on the jobs flow, whose ticker woke the main thread 4 times a second forever. It is now `transform { emit(it); delay(250.milliseconds) }`: still 4 updates a second at most, and nothing when nothing changes. Afterwards, the whole process used 0 ticks in 60 s. `WorkService` keeps its `sample(1.seconds)`, since it only runs while there is work.
- A Perfetto trace of a 29 MB download (360p, about 8 s) on the phone, with the benchmark build: 612 frames in 30 s, 11 janky (1.8%), 11 slow on the UI thread, 99th percentile 27 ms. Memory after it was 161 MB PSS (§6 allows 250 MB). The trace is not in the repository: open it in ui.perfetto.dev to see the slow frames. HyperOS blocks simpleperf's events, so the trace and `/proc` ticks are the tools there.
- Foldable and tablet: the emulator, resized to a Pixel Fold open (2208×1840, 420 dpi) and a Pixel Tablet (2560×1600, 320 dpi), shows the flow and the Downloads pane side by side. The fair-use note sits in the middle.
- Labels on the phone: a uiautomator dump of each screen (Input, Settings, About, the probe and Pick) found no clickable or checkable control without text or a description, itself or in its children. The only one flagged was Pick's Back button cut off at the screen edge; scrolled into view, it reads "Back". The thumbnail has no description, since the title below it says the same.
- About's links are spans inside each part's text, not nodes of their own, so a dump can't show whether TalkBack offers them. That is for the TalkBack pass.
- The slow frames, read with Perfetto's trace_processor: 6 frames over 16 ms on the main thread, one per progress update. The main thread was running, not waiting for a CPU. Each spent about 11 ms recomposing, 7 ms measuring and laying out, and 8 ms drawing.
- The release build had no R8: `app/build.gradle.kts` had no release block. R8 is on now, with resource shrinking. Python calls `EventSink.event` by name through Chaquopy, so `:ytdlp`'s `consumer-rules.pro` keeps it. On the phone with R8: a probe, an MP3, a 0:05–0:12 clip and the 29 MB download all worked, and logcat showed no crash or missing class.
- The same download with R8: no main-thread frame over 16 ms, 1 janky frame in 432 (0.23%, before 1.8%), 99th percentile 20 ms (before 27 ms), an average main-thread frame of 1.8 ms (before 2.4 ms), and 138 MB PSS (before 161 MB).
- Cold start with R8, median of 10: 524 ms without the profile and 493 ms with it (before 703 and 539 ms).
- `generateBaselineProfile` still works with R8 on. The new profile has 16,361 rules.
- Not done yet: a TalkBack pass by hand (the About links in particular).

**Built in step 10 so far** (§7.5):
- One APK per ABI. Release sizes: 22.6 MB for arm64-v8a and 23.0 MB for x86_64, inside the 30 MB budget. `android/scripts/size-budget.sh` checks it in CI.
- Two clean local builds of the same commit gave byte-identical unsigned APKs.
- On GitHub, the first try at a beta release failed that check: two machines listed the entries of Chaquopy's `build.json` in a different order. The build now sorts them (`ytdlp/build.gradle.kts`).
- Lint runs in CI and passes. It found two crashes on Android 10–12: `InputStream.readNBytes` needs API 33, and the thumbnails and the yt-dlp updater used it. `core`'s `readAtMost` replaces it.
- The download notification opened `DebugActivity`, which release builds don't have, so a tap did nothing. It opens `MainActivity` now, and `DebugActivity` lives in `src/debug`.
- `ci.yml` has an `android` job: the fixtures, the bridge's pytest, unit tests, Lint and the size budget.
- `release-android.yml` builds twice and compares the APKs, then signs them in the protected `android-release` environment. It checks the signer against `android/release-cert.sha256` and publishes the APKs, `SHA256SUMS`, `mapping.txt` and the changelog.
- `tools/fetch.sh` downloads the natives from the `android-natives-v1` release. `--container` copies them from a local build instead.
- The in-app updater (`Updater.kt`) reads the releases once a day, offers betas only when Settings says so, and only says "update it elsewhere" when another installer manages the app. It downloads over HTTPS into private storage, not through DownloadManager: an APK of about 23 MB needs no system download, and the file never sits in shared storage. The update runs in the updater's own scope, so a rotation neither ends it nor lets a second one start.
- The updater checked out end to end on the Android 17 emulator, against a test server through `adb reverse`. Version 1 updated itself to version 2. An APK signed by another key was refused, and the app stayed on version 2. On a real phone (Xiaomi, Android 16), the published `0.1.0-beta.1` updated itself to `0.1.0-beta.2` and kept its settings and YouTube sign-in.
- `SECURITY.md`, the issue form and `fastlane/metadata/android/en-US/` are in the repo.
- Gradle dependency verification: `android/gradle/verification-metadata.xml` pins a SHA-256 for every dependency and plugin. A changed hash fails the build. aapt2 differs by OS, so the Linux jar's hash, taken from Google Maven, sits beside the Windows one.
- CI compiles the instrumented tests too. One had stopped compiling and nothing noticed.
- detekt runs in CI and in the release build, and a finding fails both. It is 2.0.0-alpha.7, because the stable 1.23 predates Kotlin 2.5. `android/detekt.yml` fits the defaults to this code: guard clauses with early returns, Compose's long PascalCase functions, and lines up to 150 characters. The few deliberate broad catches carry a `@Suppress` with the reason.
- The release key exists and `android/release-cert.sha256` pins its certificate. The `android-release` environment holds the key and needs the owner's approval to run. `0.1.0-beta.1` was the first release through it.
- Private vulnerability reporting is on.
- The version is set to `0.1.0-beta.20`, versionCode 20. `0.1.0-beta.3` was tagged and built, but not published.
- A power cut soon after the first start can leave Chaquopy's unpacked files empty, because it doesn't force them to disk. Python then ends the process at every start, with no exception to catch. `YtDlp.start` leaves a marker while Python starts; if the marker is still there next time, it unpacks everything again.
- Not done yet:
  - registering the package and key for developer verification;
  - the CycloneDX list, the nightly device matrix and canary, and a MobSF scan;
  - screenshots for the store metadata.

### 3.8 `app/share` and settings

- **Share entry:**
  - The `MainActivity` intent filter takes `ACTION_SEND` with `text/plain`.
  - `core.url.firstUrl(text)` picks the link and dispatches `Event.Submit`.
  - Shared text is untrusted input:
    - Only the first 4 KB is read.
    - Only `http` and `https` links pass. `file:`, `content:`, `intent:` and `javascript:` are refused.
    - The link travels as data, after `--`, never as an option.
  - A shared link skips the Input screen, like the desktop's `initialUrl`.
  - `launchMode="singleTop"` handles a share while the app is open.
- **Transcribe a phone file (deferred):** `ActivityResultContracts.OpenDocument` with `audio/*` and `video/*`, then `JobRepository.submit(Transcribe(uri))`.
- **Settings:** Jetpack DataStore Preferences holds:
  - signed in (yes/no; the cookies file is the truth)
  - deferred: transcription model, base or better
  - the last yt-dlp update check
  - recent links: the 10 most recent, like `history.ts`
  - mobile data: ask, always or Wi-Fi only (§3.6)
  - beta updates: on or off (§7.5)
  - a schema version number, so a later release can migrate old settings

---

## 4. Cross-cutting decisions

| Topic | Decision |
|---|---|
| Language level | Kotlin 2.5, JVM target 17, coroutines 1.10+, kotlinx.serialization for `VideoInfo` and fixtures. Gradle 9.9.3 (the wrapper pins its checksum); tests on JUnit 6.1 |
| SDK levels | minSdk 29, compileSdk 37, targetSdk 37. Step 3 showed that Chaquopy's native modules load under Android 17's read-only rule for `System.load()` (§3.3). No statement from Chaquopy on this was found, so a Chaquopy update must pass the same run before it ships |
| ABIs | arm64-v8a, x86_64; per-ABI APKs |
| Dependency injection | Manual: one `AppGraph` built in `Application`, constructor injection everywhere |
| HTTP | `HttpURLConnection` for small files, `DownloadManager` for models; no HTTP library |
| JSON | kotlinx.serialization (`ignoreUnknownKeys`, since yt-dlp's JSON is large) |
| Logging | `android.util.Log` behind a `debug` flag, like `src/lib/debug.ts`. Release builds strip debug logs with R8 `-assumenosideeffects`. Never log cookies or full URLs with tokens |
| Build speed | Gradle configuration cache and build cache. Native binaries are prebuilt and cached. Debug builds are arm64 only (`abiFilters`) |
| Shrinking | R8 full mode and resource shrinking. Keep rules only for Chaquopy and JNI entry points |
| Exported components | Only `MainActivity` (launcher + share). Every service, `SignInActivity` and every receiver is `exported="false"` |
| App's own network | A network security config file with `cleartextTrafficPermitted="false"`; Android plans to deprecate the `usesCleartextTraffic` attribute. The updater, thumbnails and models use HTTPS only. A thumbnail is refused over 2 MB. Python's sockets don't go through this setting, so yt-dlp can still reach sites that are http-only |
| Backups | Settings and history may back up. Cookies live in `noBackupFilesDir`, which is never backed up, and the backup rules leave out the copy the WebView keeps |
| Supply chain | Gradle dependency verification (`verification-metadata.xml`, SHA-256). GitHub Actions pinned to commit SHAs. Python packages pinned with hashes. Native binaries (§3.2), models (§3.4) and yt-dlp (§3.3) all checked before use |
| Release key | Kept in a GitHub environment that needs a reviewer to run, with an offline backup. Signed with schemes v2 + v3, so the key can rotate. The in-app updater checks that the downloaded APK's signer matches the installed app's before offering it |
| Privacy | No analytics and no crash-reporting service. Diagnostics stay on the device until the user shares them (§7.2). History stays on the device and can be cleared |
| Languages | English at launch. The build generates `localeConfig`, so Android's per-app language setting works once a translation lands. Counts use `plurals`. Layouts must pass the `en-XA` (long text) and `ar-XB` (right-to-left) pseudolocales |
| Static checks | Android Lint (security checks included) and detekt fail CI. StrictMode and LeakCanary run in debug builds |
| Strings | All user text in `strings.xml`; the desktop's sentences are the source for English |
| Package name | `io.github.georgehadji.antoine`, chosen by the owner on 2026-12-24. It is permanent, and developer verification registers it |
| Versioning | `android-vX.Y.Z` tags, like `desktop-vX.Y.Z`, with `-beta.N` for pre-releases. versionCode is a plain counter that goes up by one with every release, betas included, and both ABIs share it. A code computed from X.Y.Z would give a beta and its final release the same number |
| Licence | MIT, with an About screen listing Chaquopy, yt-dlp, QuickJS-NG and ffmpeg (LGPL, with a link to source and configure flags) |

---

## 5. Implementation plan

Each step ends in something that runs or a test that passes. Effort is for one developer who knows Kotlin. Steps 1, 2 and 3 start together. Step 3 needs step 2's ffmpeg and QuickJS-NG builds by its second half.

| # | Step | Work | Done when | Effort |
|---|---|---|---|---|
| 1 | **Shared fixtures** | Add `fixtures/` at the repo root. Move the cases from `clip.test.ts`, the `buildChoices`/`downloadArgs`/`cleanYtDlpError` parts of `ytdlp.test.ts`, `use-download-flow.test.ts` and `release-signature.test.ts` into JSON. The TS tests read the JSON. | `npm test` green, desktop unchanged | 2 days |
| 2 | **Native builds** | `android/tools`: scripts plus `android-natives.yml` building `libffmpeg.so` (trimmed LGPL configure) and `libqjs.so` with NDK r28 and the hardening flags. A throwaway app runs both on a real phone and on a 16 KB-page emulator image. Record each binary's size. | On a phone, ffmpeg merges a video file and an audio file and makes an mp3; QuickJS-NG runs a script | 4 days |
| 3 | **Python spike** | `android/ytdlp` with Chaquopy 17.2 (Python 3.13), the bundled yt-dlp zip, `antoine_bridge.py`. Probe and download a YouTube video and an mp3 through the hooks, with QuickJS-NG and our ffmpeg. Time a cold Python start, the JS challenge, and a second probe with `--cache-dir` warm. Try the WebView sign-in. Build once with targetSdk 37 to test the read-only native rule. Check that two builds give the same Python files. Record the Python part of the APK with and without each extra package. | One video and one mp3 land on a real phone. **Go/no-go** on Chaquopy, QuickJS, WebView sign-in | 1 week |
| 4 | **`core` port** | Gradle `core` module with the ports; port `ytdlp`, `clip`, `url`, `verify`, `flow` against the fixtures, TDD style: fixture test first, then the function. | All fixture tests green on the JVM | 1 week |
| 5 | **Adapters + jobs** | `ytdlp` (`YtDlp`, `YtDlpUpdater`, warm start, trimmed probe), `Saver`, `JobRepository`, `WorkService` with wake locks, notifications, cancel, watchdog, expired-link retry, space check, the saved job list, waiting for network, the mobile-data setting. Tests: `pytest` runs the bridge on desktop Python; a local HTTP server serves an mp4 that yt-dlp's generic extractor downloads offline; a cancelled download leaves no files. | A job runs with the screen off and saves to Downloads. Killing the app mid-download shows the job as interrupted, and Retry resumes it | 2 weeks |
| 6 | **UI MVP** | `MainViewModel` + screens Input → Picking → Progress → Done/Error, the share entry with input checks, the notification permission prompt, history, thumbnail loader, edge-to-edge insets, saved state, the labels and touch targets from §7.3. Compose UI tests with fakes of the ports and accessibility checks on. | Share a YouTube link from the YouTube app, get an mp4 or mp3 in the gallery or music app. The screen comes back after `adb shell am kill` | 2 weeks |
| 7 | **Playlists, clips, sign-in** | Playlist checklist (`--playlist-items`), clip fields (keyframe cuts, with a note saying so), `SignInActivity` + cookies, sign-in button on `BotCheck`. | Same download features as desktop 0.1.19 | 1 week |
| 8 | **Transcription (deferred, not in v0.1.0)** | First the whisper spike that left step 2, about 1 week: submodule, JNI, CMake, `:stt`, timings and peak memory for base and medium-q5_0 on two real phones, memory against Android 17's limit (`adb shell am memory-limiter`), `BIND_IMPORTANT` with the screen off. Also `ProcessRunner`, `Ffmpeg`, and the `lyrics` rules with their fixtures. Then: `stt`: `SttService`, windowed transcription, thread choice, thermal backoff, memory guard, `Models` via DownloadManager with hash check. The Transcribe `FileAction`, and Transcribe for picked files. Tests: killing `:stt` mid-job fails the job cleanly with the app alive; a 2-hour file stays within the memory target. | A song gives the same `.txt` lyrics as the desktop for the same file and model | about 3 weeks, not in the total |
| 9 | **Tablet, polish, performance** | `ListDetailPaneScaffold`, jobs list pane, About/licences, first-launch fair-use note, string pass, pseudolocale check, hardware keyboard, the diagnostics report (§7.2), a TalkBack pass and a 200% font pass. Baseline Profile + Macrobenchmark. Perfetto trace of a download. | §6 targets met on a mid-range phone; looks right on a phone, a foldable and a tablet emulator | 2 weeks |
| 10 | **Release pipeline + security pass** | `release-android.yml`: tests, Lint, detekt, dependency verification, the size budget, a build-twice comparison, per-ABI APKs signed in a protected environment, the release assets from §7.5. The in-app updater (§7.5). The nightly device matrix and canary (§7.1). `SECURITY.md`, issue template, store metadata. Manifest export review and a MobSF static scan. Register package and key for developer verification. | `android-v0.1.0-beta.1` published as a pre-release and installable through Obtainium; two CI builds give the same APK; scan has no high findings | 2 weeks |
| 11 | **Beta** | Run the release checklist (§7.1) on two real phones. Give the beta to a few testers for at least a week. Fix what they find, and ship `beta.2` if needed. Then tag the stable release and send the IzzyOnDroid request. | `android-v0.1.0` published; no open crash or data-loss bug | 1.5 weeks |
| — | **Later** | F-Droid; translations; frame-accurate clips with Media3 Transformer; PO tokens if the default clients fail; optional Node runtime. | as needed | — |

**Total: about 13 weeks** for one developer, for the downloader alone. Steps 1–3 run side by side in the first two weeks.
- The research said 8–10 weeks. The first version of this plan said 13 with transcription, because it counted the shared fixtures, tests, performance and security work.
- The production review added about 4: saved state and jobs, accessibility, diagnostics, reproducible releases with an updater, and a beta.
- Dropping transcription removes about 4: step 8, the whisper half of step 2, and the lyrics rules and fixtures.
- Adding transcription later costs about 3 weeks (step 8).

### Order and gates

1. **Week 1–2:** steps 1, 2 and 3 in parallel.
   - Gate: the step-3 go/no-go.
   - If Chaquopy fails, switch to youtubedl-android 0.18.1, which makes the app GPL-3.0. Only the `ytdlp` module changes; the rest of the plan stays.
   - Second gate: the measured sizes. If the arm64 APK can't get near 30 MB, decide then between asking IzzyOnDroid for an exception and GitHub-only releases (§7.5).
2. **Week 3–5:** steps 4 and 5. `core` comes first; the adapters use it.
3. **Week 6–8:** steps 6 and 7. The downloader is usable by the end, so ship a private test APK then.
4. **Week 9–12:** steps 9 and 10, ending in the first public beta.
5. **Week 12–13:** step 11, the beta, then the stable release.

### Definition of done for v0.1.0

- Share or paste a link from YouTube, X, Instagram or Threads. Pick a resolution or mp3. The file lands in Downloads or Music.
- A playlist (all or picked items) and a clip both work.
- YouTube sign-in through the app gets past the bot check where the desktop's Firefox sign-in does.
- Transcription is not part of v0.1.0 (§0 point 5).
- Works in portrait and landscape on phones and tablets, light and dark.
- yt-dlp updates itself, with its signature checked. The app tells the user when a new APK exists.
- All `core` fixture tests and the instrumented download test pass in CI.
- Killing the app at any point loses no saved file and no job. The user comes back to the same screen.
- The whole flow works with TalkBack, at 200% font size and with a hardware keyboard.
- Installing over the last beta keeps settings, history and the sign-in.
- A crash can be reported from inside the app, with nothing sent unless the user sends it.
- The release is reproducible, signed with the registered key, and inside the size budget or covered by an agreed exception.

---

## 6. Quality targets

Each quality has a target, the design choices that meet it, and the check that proves it.

- Numbers marked *est.* are starting targets. The spikes (steps 2 and 3) replace them with measured ones.
- Targets and checks that name whisper, `:stt`, speech models or transcription are **deferred** with the feature. They apply again when it returns.
- "Mid-range phone" means a 2023 or newer phone with 6 GB RAM and a Snapdragon 7-series or similar. Write down which one in step 2.

| Quality | Target | How the design meets it | How it is checked |
|---|---|---|---|
| **Modularity** | Swapping a tool touches one module. A new file feature touches no existing module. | Ports in `core`, one adapter module per tool (§2). `FileAction` for features. `internal` and `implementation` hide adapter internals. Manual wiring in one place (`AppGraph`). | The compiler enforces it: adapters can't see each other. Step 3's go/no-go tests it for real: the youtubedl-android fallback must fit inside `ytdlp`. |
| **Scalability** | A 1,000-item playlist and a 2-hour recording work, with memory that doesn't grow with length. 50 queued jobs. | Flat-playlist probe and `LazyColumn`. Trimmed probe JSON. Windowed transcription. Bounded queue. Bounded stderr. Streaming copies and hashes. | An instrumented test with a 1,000-entry playlist fixture. The 2-hour transcription test in step 8. |
| **Speed** | Cold start to the input screen ≤ 800 ms (*est.*). Share → choices ≤ 5 s on Wi-Fi once the yt-dlp cache is warm (*est.*). Base transcription ≤ 0.5× real time on a 2023+ flagship. | Baseline Profile and R8. Python warmed off the UI path. `--cache-dir` reuse. The probe never waits for an update. Cached info JSON reused for the download. dotprod/i8mm kernels. | Macrobenchmark startup test. Timings logged in the spikes and in step 9. |
| **CPU** | No work when nothing is running. The UI stays smooth during transcription. Throttling is never made worse. | Event-driven flows with no polling. UI progress at most 4 times a second, notifications once. whisper threads = performance cores, at most 6, on `Dispatchers.Default` off the UI thread. Thermal backoff between windows. One job at a time. | Perfetto trace in step 9: no main-thread work over 16 ms during a transcription, and no CPU use when idle. |
| **Memory** | App process ≤ 250 MB during a download (*est.*). `:stt` ≤ 600 MB with base and ≤ 1.3 GB with medium-q5_0 (*est.*), whatever the audio length. No leaks. | No whole-file buffers anywhere: mmap and window the audio, kernel copies, streamed hashes. The model is freed after every job and `:stt` exits. The full info JSON stays on disk. The thumbnail cache is capped at 8 MB. Memory guard before the better model loads. | `dumpsys meminfo` in instrumented tests. LeakCanary in debug. The 2-hour test. |
| **Safety (data and stability)** | No half file is ever visible. No user file is ever overwritten. A crash in whisper never takes the app down. A full disk fails at once, not after 10 minutes. | `IS_PENDING` and atomic renames. MediaStore renaming. Cleanup in `finally`; `.part` kept for resume on a stall, removed on a cancel (the desktop's rule). `:stt` isolation. Space checks. Wake locks always released. One sealed `Failure` type, so every failure has a message. | Tests for cancel (no files left), killing `:stt` mid-job, a full disk on the emulator, and the 6-hour `onTimeout` path. |
| **Security** | Nothing runs that hasn't been checked. No secrets leave the app's private storage. No input can become a command. | yt-dlp signature, pinned hashes for models and binaries, dependency verification, pinned Actions. A protected release key, with a signer check before an update. Argument lists, no shell. `--` before URLs. Share input limited to 4 KB of http(s). Cookies at 0600 in `noBackupFilesDir`, never logged. A locked-down WebView. Only one exported activity. A trimmed ffmpeg. Hardening flags, and MTE in debug. No analytics. | Lint security checks and detekt in CI. Manifest review and a MobSF scan before each release. A test that a `-`-leading "URL" and a `file:` share are refused. |
| **Reliability** | Killing the app loses no saved file and no job. A job survives the screen turning off, Doze and a network switch. An update never loses data. | Saved job list and saved screen state. Work files outside the cache. Wake locks, network waiting, yt-dlp retries. `START_NOT_STICKY`. Exit reasons read at start. | The release checklist and the upgrade test (§7.1). The nightly device matrix. |
| **Accessibility** | The whole flow works with TalkBack, at 200% font size, and with a keyboard alone. | The rules in §7.3. Stateless composables make labels and focus order easy to test. | Compose accessibility checks in CI. A TalkBack and font-size pass before each release. |
| **Operability** | A user's crash can be diagnosed without telemetry. A fix reaches users within days. Anyone can rebuild the released APK. | Local diagnostics report (§7.2). Beta channel and in-app updater. Reproducible builds, with mapping files and symbols kept per release (§7.5). | Two CI builds compared on every release. A decoded stack trace from a test crash in step 9. |

### What was weighed and left out

- **Hilt, Room, Retrofit, OkHttp, Coil.** Each solves a problem this app doesn't have at this size. Manual wiring, DataStore, `HttpURLConnection`, DownloadManager and a 30-line thumbnail loader cover it. Each can come in later behind the same ports.
- **A separate process for yt-dlp.** Python failures are exceptions, and its native work already runs in child processes. Only whisper earns isolation.
- **Parallel jobs.** Phones throttle. Two jobs at once finish later than one after the other, and use twice the memory.
- **Encrypting the cookies file.** Android already encrypts app storage per user, and the file is private to the app. Jetpack Security's `EncryptedFile` is deprecated, and a key held in the same app adds no real protection here.
- **A GPU for whisper.** The research found Vulkan and OpenCL crashes on Adreno. Revisit when whisper.cpp fixes them; it would only change `stt`.
- **A crash-reporting library or service (ACRA, Sentry, Crashlytics).** Android's own exit-reason API plus one crash handler gives the same report with no dependency and no data leaving the phone (§7.2).
- **A remote kill switch or remote settings.** They need a server, or a file the app trusts blindly. The signed yt-dlp update and a fast app release cover the same need.
- **Screenshot tests.** The app has six screens. The manual pass on a phone, a foldable and a tablet in step 9 is cheaper than keeping golden images current.
- **WorkManager.** One foreground service runs both kinds of job. The saved job list gives the restart behaviour this app needs.

---

## 7. Production readiness

This section covers what turns a working app into one that can be shipped, supported and updated. Each item is the smallest thing that does the job. Items about `:stt`, whisper and speech models are deferred with transcription.

### 7.1 Tests

| Layer | What runs | When |
|---|---|---|
| `core` | JUnit over the shared fixtures | every push; takes seconds |
| Python bridge | `pytest` on desktop Python: `antoine_bridge.py` against a local HTTP server, covering the hooks, cancel and the trimmed probe | every push |
| Adapters | Instrumented tests on one Gradle Managed Device (API 36): the offline download, `Saver`, cancel | every pull request |
| UI | Compose tests with fake ports, with `enableAccessibilityChecks()` from `ui-test-junit4-accessibility` | every pull request |
| Device matrix | The instrumented suite on API 29, 33, 35, 36 and 37, on one 16 KB-page image and on one tablet profile | nightly |
| Canary | A real probe of one public video per supported site | nightly |
| Upgrade | Install the last release. Add history and a sign-in. Install the new build. Everything must survive | each release |
| Hands-on | The checklist below, on two real phones | each release |

- The bridge is plain Python, so most of its bugs show up on a desktop in seconds, with no emulator.
- The canary is a warning, not a gate. CI addresses often get the bot check. Three failures in a row open an issue.

**Release checklist** (by hand, about an hour):
1. Download for 30 minutes with the screen off and Doze forced: `adb shell dumpsys deviceidle force-idle`. Whether a foreground service keeps its network in Doze was not verified; this test settles it.
2. Repeat on a phone whose maker is known to stop background apps, with battery saver on.
3. Turn airplane mode on and off mid-download. Switch from Wi-Fi to mobile data.
4. Fill the storage. Expect `NoSpace` at once.
5. Rotate, split the screen and fold the phone in every phase.
6. Share a link from the YouTube app while a job runs.
7. Go through the whole flow with TalkBack, then at 200% font size.
8. Run `adb shell am kill` during Picking and during a download. Expect the same screen back.
9. Run `adb shell monkey` for 10 minutes. Expect no crash.

### 7.2 Diagnostics without telemetry

Nothing is sent anywhere unless the user sends it.

- **Why the app died.** At start, the main process reads `ActivityManager.getHistoricalProcessExitReasons` (API 30+) for both processes.
  - It gives the reason: Java crash, native crash, ANR, low memory, the Android 17 memory limiter, or killed by the user.
  - It gives the ANR trace, and on API 31+ the native crash dump (`getTraceInputStream`).
- **Java stack traces.** The exit reason carries no Java stack. One `Thread.setDefaultUncaughtExceptionHandler` writes the trace to `filesDir/crash.txt`, then hands over to the default handler. This also covers API 29.
- **Log.** The last 500 log lines stay in memory and are written to a file on a crash.
  - Links are cut down to the site name.
  - Titles, cookies and tokens never enter the log.
- **What the user sees.** After a crash, ANR or memory kill, the next start shows "Antoine stopped unexpectedly" with a **Send report** button. Settings has "Report a problem", which builds the same report at any time.
- **The report** is one text file:
  - app version and versionCode, yt-dlp version, Android version, device model, ABI
  - the exit reason and the trace
  - the log
  - yt-dlp's Python traceback, when the failure was a `Failure.Tool`
- **Decoding.** Each release keeps R8's `mapping.txt` and the unstripped native libraries as release assets.

### 7.3 Accessibility and input

- Every icon button has a content description. The thumbnail is decorative and has none.
- Touch targets are at least 48 dp.
- At 200% font size nothing is cut off. Choice rows wrap; they don't shrink.
- Progress bars carry their value for screen readers. A change of state ("Downloading", "Done", an error) is announced once. Progress ticks are not announced.
- Colour is never the only signal. An error has an icon and words.
- Every action can be reached and run with a keyboard or switch access, in a sensible order.
- An error message says what happened and what to do next.

### 7.4 Devices and Android versions

- **Supported:** Android 10 to 17, on arm64-v8a and x86_64. Phones with a 32-bit-only system are not supported. Say so in the README and in each release's notes.
- **Manifest:** `android.hardware.touchscreen` is marked `required="false"`, so Chromebooks and desktop windows are not shut out. No other hardware feature is required.
- **Large screens:** the app is resizable and works in split screen and desktop windows. At targetSdk 37, Android ignores orientation and size limits on screens 600 dp and wider anyway.
- **16 KB pages:** all native code is built with NDK r28 and runs in CI on a 16 KB image.
- **Low-RAM devices** hide transcription (§3.4).
- **Each new Android release:** read both of its "behaviour changes" pages. Raise compileSdk within a month. Raise targetSdk within six months, once the device matrix passes.

### 7.5 Releases

- **Size budget.**
  - IzzyOnDroid's rule of thumb is 30 MB per APK, with exceptions for some larger apps ([inclusion policy](https://izzyondroid.org/docs/general/AppInclusionPolicy/)). YTDLnis is listed there at 66.7 MiB, so exceptions are real.
  - The budget is 30 MB for the arm64 APK. CI prints each APK's size and fails when one passes the budget.
  - Levers, in order: the trimmed ffmpeg; dropping yt-dlp extras the app doesn't need (`brotli`, `mutagen`, `pycryptodomex` are all optional to yt-dlp; check which sites need them); stripping tests and unused modules from Python's standard library, if Chaquopy allows it.
  - If the spikes show 30 MB is out of reach, set the budget to the measured size plus 10%, and ask IzzyOnDroid for an exception.
- **Channels:** beta, then stable.
  - A beta is a GitHub pre-release tagged `android-vX.Y.Z-beta.N`.
  - The updater offers betas when Settings says so. The switch starts on in a beta and off in a stable version, until the user sets it. Up to beta 14 it always started off, so those installs hear of a new beta only once it is on.
  - Every stable release is a beta first, for at least 3 days.
- **In-app updater:**
  - It reads the GitHub releases API at most once a day. After a failed check it tries again at the first start an hour or more later: GitHub allows 60 anonymous requests an hour from one address, and a mobile network shares one between many phones.
  - DownloadManager fetches the APK for the device's ABI.
  - Before offering it, the app checks three things: the SHA-256 from the release's sums file, that the signer is the installed app's signer, and that the versionCode is higher.
  - It installs through a `PackageInstaller` session. The first time, the user must allow "install unknown apps". On Android 12+, an app that updates itself and declares `UPDATE_PACKAGES_WITHOUT_USER_ACTION` needs no system dialog after that ([SessionParams](https://developer.android.com/reference/kotlin/android/content/pm/PackageInstaller.SessionParams)). The app still asks before each update. Xiaomi's Android refuses an install without the dialog (`INSTALL_FAILED_ABORTED: Permission denied`, seen on HyperOS 3 going from beta 2 to beta 4), so the app asks for the dialog there. A phone that got beta 2 or 4 through the app's own updater needs one install by hand.
  - If another installer manages the app (Obtainium, an F-Droid client), the updater only says a new version exists. `getInstallSourceInfo` tells which.
- **Reproducible builds from the first release.**
  - JDK, Gradle, the Android Gradle plugin, NDK and build-tools are pinned. Native builds take no timestamps.
  - CI builds twice from clean checkouts and compares the unsigned APKs.
  - IzzyOnDroid marks reproducible apps, and F-Droid needs it to publish our own signature. Keeping it from day one is cheaper than adding it later.
  - **Unverified:** whether Chaquopy's compiled Python files come out the same on every build. Step 3 checks.
- **Release assets:** the per-ABI APKs, `SHA256SUMS`, `mapping.txt`, native symbols, a CycloneDX list of dependencies, and the changelog.
- **Store metadata** lives in `fastlane/metadata/android/en-US/`: title, descriptions, screenshots and `changelogs/<versionCode>.txt`. F-Droid and IzzyOnDroid read that layout.
- **Signature check in CI:** `apksigner verify --print-certs` must print the pinned certificate hash.
- **No rollback.** Android refuses to install an older version over a newer one, so a bad release is fixed by a new release. Site breakages don't need one: the yt-dlp update handles them.
- **Developer verification:** register the package name and the key before the first public beta, not after.

### 7.6 Upkeep

- **Dependency bot** (Renovate or Dependabot), weekly: Gradle dependencies, GitHub Actions hashes, pinned Python packages, the whisper.cpp submodule.
- **Release within a week** when any of these ships a security fix: Chaquopy (Python, OpenSSL, the certificate list), ffmpeg, QuickJS-NG, whisper.cpp. The native binaries are rebuilt by `android-natives.yml`.
- The bundled yt-dlp is raised to the latest at every release.
- **`SECURITY.md`** says how to report a vulnerability in private.
- **The issue template** asks for the diagnostics report.
- **Privacy note** in the README and the About screen. It names everything the app connects to:
  - the sites the user downloads from
  - GitHub, for yt-dlp and app updates
  - Hugging Face, for speech models, once transcription returns
  - Google, only when the user signs in

  Nothing else, and nothing is collected.

### 7.7 Threat model

| Threat | Where it enters | Defence |
|---|---|---|
| A hostile link or shared text | Share intent, paste | 4 KB cap, http(s) only, `--` before the URL, argument lists with no shell |
| Hostile site content | yt-dlp's JSON, the JS challenge, thumbnails | QuickJS-NG runs as a child process with a minimal environment. The probe is trimmed before Kotlin sees it. Thumbnails are HTTPS only and capped at 2 MB. No config files, no plugin folders |
| A hostile media file | ffmpeg | A child process with only the decoders Antoine uses, under a watchdog. whisper only ever reads a WAV that our ffmpeg wrote |
| A network attacker | Updates, models, downloads | HTTPS for the app's own calls. A signature or pinned hash on everything that runs. Certificate transparency comes by default at targetSdk 37 |
| Other apps on the phone | Intents, exported components, screen capture | One exported activity. Explicit, immutable `PendingIntent`s. `FLAG_SECURE` on the sign-in screen. Cookies in private storage |
| A compromised dependency or CI | Gradle, pip, Actions, the release job | Verification metadata, pinned hashes, a protected signing environment, reproducible builds |
| A lost phone or a backup | The cookies file | Not backed up. Sign-out wipes it |

**Accepted risk:** ffmpeg, QuickJS-NG and Python run under the app's own user. A working exploit in one of them could read the cookies file. Android's isolated processes can't run executables, so there is no cheap fix. The trimmed ffmpeg, the hardening flags and fast security releases keep the risk small.

### 7.8 What the review checked

All fetched on 2026-12-06.

- **Android 17 is released; Android 18 is in preview.** The memory limiter, `REASON_MEMORY_LIMITER`, the `usesCleartextTraffic` plan and the Android 18 change to URI grants are in [behaviour changes: all apps](https://developer.android.com/about/versions/17/behavior-changes-all). The read-only rule for `System.load()`, certificate transparency by default and the large-screen change are in [behaviour changes: apps targeting 17](https://developer.android.com/about/versions/17/behavior-changes-17).
- **Not found:** the size of the Android 17 memory limit, and any Chaquopy statement on targetSdk 37.
- **Exit reasons:** [ApplicationExitInfo](https://developer.android.com/reference/android/app/ApplicationExitInfo). Native crash dumps come with API 31.
- **Accessibility checks in Compose tests:** [Compose accessibility testing](https://developer.android.com/develop/ui/compose/accessibility/testing).
- **Chaquopy's certificate list:** [chaquopy #1490](https://github.com/chaquo/chaquopy/issues/1490).
- **yt-dlp's `--ignore-config` and `--no-plugin-dirs`:** the option list in the [README](https://github.com/yt-dlp/yt-dlp).
- **From general knowledge, not re-checked:** that Android may empty the cache folder, that `profileinstaller` installs Baseline Profiles outside Play, the fastlane metadata layout, and unique versionCodes per ABI.

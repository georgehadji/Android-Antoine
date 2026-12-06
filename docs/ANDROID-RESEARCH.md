# Antoine for Android: research and recommendation

Status: research only, nothing built. Written 2026-12-06.

Scope: an Android app for phones and tablets with two features:

1. The downloader. Paste or share a link, pick a format, download. Playlists and clips too.
2. Transcription. A `.srt` and a `.txt`, with the `.txt` laid out as lyrics when the audio is a song.

Sources carry a date. **[OLD]** marks a source from before 2025-12. "Fetched" means the page showed no date and was read on 2026-12-06.

---

## 1. Recommendation in short

Build a native app in **Kotlin + Jetpack Compose**.

- Run yt-dlp in **Chaquopy** (embedded CPython, MIT), not in youtubedl-android.
- Ship **QuickJS-NG** as yt-dlp's JavaScript runtime.
- Ship **our own LGPL build of the ffmpeg executable**.
- Run **whisper.cpp v1.9.6** through a small JNI layer of our own, CPU only.
- **Port** the pure TypeScript logic to Kotlin (about 500 lines). Check the port against shared test fixtures.
- Distribute **signed APKs on GitHub Releases**, split per ABI, for arm64-v8a and x86_64. Add an in-app update check, then IzzyOnDroid and Obtainium. Later, F-Droid. Not Google Play.

Why:

- Every hard part is native Android work: Python, ffmpeg, whisper, foreground services, MediaStore, the share sheet. React Native or Capacitor would still need all of it written in Kotlin, behind a bridge.
- The TypeScript we could reuse is small and pure. Porting it is cheaper than embedding a JS engine to run it.
- youtubedl-android, the library Seal and YTDLnis started from, is barely maintained, its ffmpeg package is reported broken, and it is GPL-3.0. Chaquopy is maintained, supports 16 KB pages, and is MIT. That keeps Antoine MIT.

---

## 2. What the existing code does, and what carries over

| Desktop piece | What it does | On Android |
|---|---|---|
| `src/lib/ytdlp.ts` `probe` | `yt-dlp -J --flat-playlist`, saves the info JSON | Same args, run in Chaquopy |
| `buildChoices`, `scoreVideo`, `MP3_ARGS`, `BEST_CHOICE` | Turns formats into "1080p · mp4 · ~120 MB" and "audio only · mp3" | **Port** to Kotlin, same rules |
| `downloadArgs` | Builds the download command line (template, clip, playlist items) | **Port**; output dir becomes the app cache |
| `parseDownloadLine` + `ANTOINE|` progress template | Reads progress, merge/extract phases, final paths | **Port**; feed it stdout lines from Python |
| `cleanYtDlpError`, `BOT_CHECK_MESSAGE`, `isExpiredLinkError` | Friendly errors, bot-check detection, 403/410 retry | **Port** |
| Silence watchdog (`SILENCE_LIMIT_MS`) | Kills a stalled run | **Port** |
| `src/lib/provision.ts` | Fetches yt-dlp, checks the signed `SHA2-256SUMS`, daily re-check | **Port** the idea: fetch the `yt-dlp` zipimport file and verify it with the same pinned key |
| `src/lib/release-signature.ts` | OpenPGP RSA check of yt-dlp's signature | **Port** with `java.security` (RSA + SHA-256) |
| `src/lib/use-download-flow.ts` | input → probing → picking → downloading → done/error | **Port** to a `ViewModel` with a `StateFlow<Phase>` (sealed class) |
| `src/lib/clip.ts` | Parses "1:20", builds the clip label | **Port** (48 lines) |
| `src/plugins/transcribe/whisper.ts` | ffmpeg → 16 kHz WAV → whisper-cli → silencedetect → `.txt`/`.srt` | Same pipeline; whisper runs through JNI, not a CLI |
| `src/plugins/transcribe/paragraphs.ts` | `parseSrt`, `isSong`, `toLyrics`, `toParagraphs` | **Port** (199 lines) |
| `src/plugins/transcribe/install.ts` | Model download with pinned SHA-256 | **Port**; the same two hashes apply (checked below) |
| `desktop/src/main/ipc.ts` sign-in hints | "Choose Firefox in Settings → YouTube sign-in" | **Rewrite**: on a phone, sign-in is an in-app WebView |
| `--cookies-from-browser` | Reads a desktop browser's cookies | **Replace** with `--cookies <file>` written from the WebView |

The terminal UI (Ink), Electron and the other plugins (read-aloud, shorts, captions) do not come over.

### Keeping two copies honest

The port makes two copies of the same rules. To stop them drifting:

- Move the cases in `paragraphs.test.ts`, the `buildChoices` tests and the `parseDownloadLine` tests into JSON fixtures (input → expected output) in a shared folder.
- The TypeScript tests and the Kotlin JUnit tests both read those fixtures.
- A change in one language fails the other's tests until it is ported.

Running the TypeScript itself on Android was considered and rejected:

- Jetpack's `androidx.javascriptengine` is async-only and needs a WebView sandbox ([release notes](https://developer.android.com/jetpack/androidx/releases/javascriptengine), 1.2.0-alpha01, 2026-11-18).
- Running it through the QuickJS-NG binary we ship anyway would work, but would put a process spawn and a JSON round trip on every call.
- Both cost more than 500 lines of Kotlin.

---

## 3. Components

Sizes are per arm64-v8a APK unless noted. "Est." means estimated, not measured.

| Component | Library and version | Licence | Size | Notes |
|---|---|---|---|---|
| UI | Jetpack Compose, BOM `2026.12.00`; material3-adaptive `1.3.0` (2026-08-12) | Apache-2.0 | ~5 MB est. | [BOM](https://developer.android.com/develop/ui/compose/bom) (fetched); [adaptive](https://developer.android.com/jetpack/androidx/releases/compose-material3-adaptive) |
| Language | Kotlin `2.5.0` (2026-12-02) | Apache-2.0 | — | |
| Python | Chaquopy `17.2.0` (2026-10-26), Python 3.13 | MIT | ~15 MB est. (youtubedl-android's Python zip is 14.3 MB) | Supports 16 KB pages since 17.0 (2025-12-01). [changelog](https://chaquo.com/chaquopy/doc/current/changelog.html) |
| yt-dlp | Official `yt-dlp` zipimport file, latest release (2026.12.06 today) | Unlicense | ~3.2 MB | Bundles the EJS scripts. Updated in the app, see §4.2 |
| yt-dlp extras | `certifi`, `brotli`, `mutagen`, `pycryptodomex` via Chaquopy pip | various, permissive | ~3 MB est. | What `yt-dlp[default]` adds; check each has a Chaquopy wheel |
| JS runtime | QuickJS-NG ≥ 0.12.0, built with NDK r28 as `libqjs.so` | MIT | ~1 MB | yt-dlp needs a JS runtime for YouTube, see §4.1 |
| ffmpeg | FFmpeg 8.x or 9.x, own NDK r28 build, LGPL configure, as `libffmpeg.so` | LGPL-2.1+ | ~10 MB est. for a trimmed build (youtubedl-android's full one is 35.6 MB) | Needs: mp4/webm/m4a/mp3 muxers, libmp3lame, aac/opus/vorbis decoders, `aresample`, `silencedetect` |
| Transcription | whisper.cpp `v1.9.6` (2026-11-23), own JNI, NDK r28 | MIT | ~3 MB est. | [release](https://github.com/ggml-org/whisper.cpp/releases/tag/v1.9.6) |
| Speech model (default) | `ggml-base.bin` | MIT | 147,951,465 B, downloaded on first use | SHA-256 `60ed5bc3…2efe`, same as desktop |
| Speech model (opt-in) | `ggml-medium-q5_0.bin` | MIT | 539,212,467 B, downloaded on demand | SHA-256 `19fea4b3…220f`, same as desktop |
| VAD (optional) | `ggml-silero-v6.2.0.bin` | MIT | ~864 KB | Built into whisper.cpp since 2025-05 [OLD], [PR #3065](https://github.com/ggml-org/whisper.cpp/pull/3065) |

**APK estimate: about 35–45 MB for arm64-v8a**, models not included.

For comparison:
- YTDLnis v1.9.1.1 (2026-10-19): 66.7 MiB for arm64-v8a.
- Seal v1.13.1 (2024-10-16 [OLD]): 41.1 MiB for arm64-v8a.

Model hashes: the Hugging Face API lists the same SHA-256 values the desktop pins in `install.ts` ([HF tree](https://huggingface.co/api/models/ggerganov/whisper.cpp/tree/main); repo last changed 2024-10-29 [OLD]).

---

## 4. Findings by area

### 4.1 Running yt-dlp on Android

**youtubedl-android** ([yausername/youtubedl-android](https://github.com/yausername/youtubedl-android)):
- Maven coordinates are `io.github.junkfood02.youtubedl-android:{library,ffmpeg,aria2c}`. The `JunkFood02` fork of the repo is dead (last push 2024-12-02 [OLD]).
- Latest release 0.18.1, 2025-11-16 [OLD], marked pre-release. It bundles:
  - Python 3.12.11
  - yt-dlp 2025.11.12
  - FFmpeg 7.1.1
  - aria2 1.37.0
  - QuickJS (`libqjs.so`)
- minSdk 24.
- It always passes `--js-runtimes quickjs:<path>`.
- It updates yt-dlp with `YoutubeDL.updateYoutubeDL(ctx, UpdateChannel.STABLE)`, through the GitHub releases API.
- No release in about 13 months, and maintainers do not answer new issues. Open problems:
  - [#369](https://github.com/yausername/youtubedl-android/issues/369) (2026-10-14): the 0.18.1 ffmpeg AAR lacks `libc++_shared.so`, so ffmpeg fails to load.
  - [#365](https://github.com/yausername/youtubedl-android/issues/365) (2026-09-12): five libraries are not 16 KB aligned.
  - [#371](https://github.com/yausername/youtubedl-android/issues/371) (2026-10-16): it ships the old Bellard QuickJS, which takes seconds per request.
- Licence: GPL-3.0. Linking it would make Antoine's Android app GPL.

**How the known apps do it:**
- [Seal](https://github.com/JunkFood02/Seal) uses youtubedl-android 0.17.3. It has no JS runtime ([#2502](https://github.com/JunkFood02/Seal/issues/2502), 2026-04-16). Its last code commit was 2025-04-06 [OLD]. Treat it as unmaintained.
- [YTDLnis](https://github.com/deniscerri/ytdlnis) is very active: v1.9.1.1 on 2026-10-19, nightlies daily.
  - Since v1.8.8 (2026-03-11) it ships its own runtime packages: Python 3.14.10, ffmpeg 9.0.2, aria2c and bash.
  - It bundles QuickJS, and offers Node (42 MB) and Deno (91 MB) as add-on APKs ([ytdlnis-packages](https://github.com/deniscerri/ytdlnis-packages/releases)).
  - Its v1.8.8 notes give the key constraint: executables downloaded at runtime cannot run on targetSdk > 28. Binaries must sit in the APK's `jniLibs`.

**Chaquopy** ([changelog](https://chaquo.com/chaquopy/doc/current/changelog.html)):
- 17.2.0 (2026-10-26), MIT.
- Python 3.10–3.15, minSdk 24, AGP 7.3–9.5.
- 32-bit ABIs only with Python ≤ 3.11.
- Gradle-native and in-process.
- It brings no ffmpeg and no JS runtime. We add those ourselves.

**JavaScript runtime** ([yt-dlp EJS wiki](https://github.com/yt-dlp/yt-dlp/wiki/EJS), last edited 2026-07-12; [announcement #15012](https://github.com/yt-dlp/yt-dlp/issues/15012), 2025-11-12 [OLD]):
- yt-dlp needs an external JS runtime for full YouTube support.
- Supported runtimes:
  - Deno ≥ 2.3.0: the default and the only one enabled by default.
  - Node ≥ 22.
  - QuickJS ≥ 2023-12-9, or any QuickJS-NG. QuickJS older than 2025-04-26, or QuickJS-NG older than 0.12.0, can take "several minutes".
  - Bun: deprecated.
- Without a runtime, yt-dlp falls back to fewer clients and users see HTTP 403s.
- The desktop passes `--js-runtimes node:<path>`. On Android we pass `--js-runtimes quickjs:<nativeLibraryDir>/libqjs.so`.
- QuickJS-NG is about 1 MB. Node is 42 MB and Deno is 91 MB (YTDLnis add-ons).
- Measure QuickJS-NG's challenge time in the spike. If it is too slow, offer Node as an optional download, as YTDLnis does.

**Why Chaquopy over the alternatives:**
- It is maintained, MIT, 16 KB-ready, and uses current Python. yt-dlp now needs Python ≥ 3.11.
- python-for-android (v2026.05.09) is built around Kivy.
- A hand-built CPython, as YTDLnis does, means maintaining a toolchain.
- **Fallback:** if Chaquopy shows a blocker in the spike, use youtubedl-android 0.18.1. Add `libc++_shared.so` ourselves, and accept GPL-3.0.

**Running yt-dlp in-process:**
- Call `yt_dlp.parse_options(argv)`, then `YoutubeDL(opts)`. The command-line args from `downloadArgs` stay the same.
- Redirect `sys.stdout` to a Kotlin callback, line by line, so the ported `parseDownloadLine` works unchanged.
- To cancel, a progress hook raises `yt_dlp.utils.DownloadCancelled`. An ffmpeg child process is killed directly.
- Run the worker in its own process (`android:process=":work"`). A hung Python can then be killed without taking the UI with it.

### 4.2 Updating yt-dlp on the device

Python code is data, not a native executable, so the "no exec from writable storage" rule does not apply to it.

Same design as `provision.ts`:

1. Once a day, at most, fetch `yt-dlp`, `SHA2-256SUMS` and `SHA2-256SUMS.sig` from `https://github.com/yt-dlp/yt-dlp/releases/latest/download/`.
2. Verify the signature with the pinned yt-dlp key (port of `release-signature.ts`). Then check the file's SHA-256.
3. Save it to `filesDir`, put it first on `sys.path`, and fall back to the bundled copy if it fails to import.

The zipimport build bundles the EJS scripts, so a yt-dlp update also updates the challenge solver.

youtubedl-android's updater reads the GitHub releases API. Whether it checks yt-dlp's signature was not verified. Ours does.

### 4.3 YouTube's bot check on a phone

- **Sign-in:** a WebView opens youtube.com. After login, read `CookieManager` cookies, write a Netscape `cookies.txt`, and pass `--cookies <file>`.
  - Seal does this ([WebViewPage.kt](https://github.com/JunkFood02/Seal), 2024-10-14 [OLD]).
  - YTDLnis adds incognito and persistent modes (v1.9.0, 2026-09-07; v1.9.1, 2026-10-18).
- This replaces the desktop's "choose Firefox" advice. On Android there is no browser-cookie problem to solve.
- **Unknown:** Google sometimes refuses sign-in inside embedded WebViews. Test it in the spike.
- **Account risk:** the yt-dlp wiki warns that using an account with yt-dlp can get it flagged or banned. Say so in the sign-in screen, and suggest a spare account.
- **PO tokens** ([PO Token Guide](https://github.com/yt-dlp/yt-dlp/wiki/PO-Token-Guide), edited 2026-07-12):
  - `tv` and `android_vr` need none.
  - `web`, `mweb`, `android` and `ios` need them for video streams.
  - yt-dlp's current defaults are `tv_samsung,visionos`, and `tv_downgraded,web` when logged in. The guide does not yet say what these need.
- YTDLnis is the only Android app found that makes PO tokens on the device:
  - v1.9.0 runs the bgutil server through Deno.
  - On 2026-12-05 it added a WebView BotGuard provider plugin.
  - YTDLnis is GPL-3.0, so we can learn from it but not copy its code into an MIT app.
- Plan: ship without PO tokens. Add them later only if the default clients stop working.
- **Unverified:** whether mobile-data IPs are flagged less often. No primary source says so.
- yt-dlp's wiki gives rough limits of about 300 videos an hour as a guest and about 2000 signed in (2025-06-11 [OLD]). Big playlists can hit these.

### 4.4 ffmpeg now that ffmpeg-kit is retired

- **ffmpeg-kit** retired on 2025-01-06 [OLD]. Its binaries were pulled after 2025-04-01, and the repo is archived.
- **[FFmpegKitNext](https://github.com/arthenica/ffmpeg-kit-next)** v9.0.2 (2026-10-24) is source-only, with no Maven artifact.
- **`dev.ffmpegkit-maintained:ffmpeg-kit-full:8.1.7`** is a community fork, pushed 2026-12-01, with 16 KB support. It is in-process only.
- **Media3 Transformer** uses MediaCodec. Android has **no MP3 encoder**, so it cannot make the mp3 choice.

The deciding fact: yt-dlp calls an `ffmpeg` executable for merging, `-x --audio-format mp3` and clips. The transcription pipeline does too (WAV conversion and `silencedetect`). So we need the executable, not a library API.

Plan:
- Build ffmpeg with NDK r28 in CI, LGPL configure.
- Ship it in `jniLibs` as `libffmpeg.so`, with `useLegacyPackaging = true` so it is extracted to `nativeLibraryDir` and allowed to run.
- Point yt-dlp at it with `--ffmpeg-location`.
- Build scripts to learn from: youtubedl-android's ffmpeg module and the `ytdlnis-packages` repo.

**Clips:** `--force-keyframes-at-cuts` re-encodes the video. An LGPL build has no libx264, which is GPL.
- First version: cut without forced keyframes. The cut lands on the nearest keyframe, a few seconds off. Say so in the clip screen.
- Later: frame-accurate cuts with Media3 Transformer trimming, which uses the hardware encoder. Not verified for this use.

### 4.5 whisper.cpp on Android

- **Latest release:** v1.9.6 (2026-11-23).
- **No official AAR.** The [`examples/whisper.android`](https://github.com/ggml-org/whisper.cpp/tree/master/examples/whisper.android) app is the starting point:
  - Kotlin + JNI, built with CMake from Gradle.
  - It still pins NDK r25 and builds only an `armv8.2-a+fp16` variant.
  - [#3913](https://github.com/ggml-org/whisper.cpp/pull/3913) (2026-06-30) forced Release builds because Debug builds were very slow.
  - [#3440](https://github.com/ggml-org/whisper.cpp/issues/3440): its `.so` files are not 16 KB aligned. Closed stale on 2026-09-06.
- What we do differently:
  - Use NDK r28, which aligns to 16 KB by default.
  - Enable `GGML_CPU_ALL_VARIANTS` + `GGML_BACKEND_DL`, so phones with dotprod and i8mm get faster kernels.
  - Call `whisper_full` with a progress callback. Write the `.srt` from the segments ourselves.
- **Speed.** No primary source has base or medium numbers on mid-range phones. The closest data points:
  - base q5_1 on a Galaxy S25 Ultra: about 0.28× real time with 6 threads. More threads was slower ([openWispr #88](https://github.com/RohitAg13/openWispr/pull/88), 2026-10-06).
  - small q8_0 on a Pixel 10: about 0.67× real time, 497 MB peak ([Notitia #294](https://github.com/NotitiaEIP/Notitia/pull/294), 2026-11-30).
  - small on Snapdragon 8 Elite Gen 5: about 1.0× real time on CPU ([discussion #3943](https://github.com/ggml-org/whisper.cpp/discussions/3943), 2026-07-17).
  - **Estimate, not measured:** medium-q5_0 runs at 2–3× real time on a flagship, so a 4-minute song takes 8–12 minutes. Mid-range phones are slower still.
- **Memory** (README, f16 models): base about 388 MB, medium about 2.1 GB. medium-q5_0 should need less, but no figure is published. It should fit on a 6–8 GB phone.
- **GPU:** Vulkan and OpenCL on Adreno crash on several devices:
  - [#2765](https://github.com/ggml-org/whisper.cpp/issues/2765), closed 2026-09-08.
  - [#3708](https://github.com/ggml-org/whisper.cpp/issues/3708), open, 2026-03-15.

  Use the CPU only.
- **Models: download, don't bundle.** base alone would triple the APK. Reuse the desktop's design: download on first use, check the pinned SHA-256, and rename only after the check passes. Offer medium-q5_0 as "slower, better for sung and non-English words", the same wording the desktop uses.
- Consider `ggml-small-q5_1.bin` (190 MB, SHA-256 `ae85e4a9…11bb`) as a middle option, if the spike shows medium is too slow.
- **Songs:** Whisper on full songs has about 35% WER even with large models ([Jam-ALT, arXiv 2311.13987](https://arxiv.org/abs/2311.13987), 2023 [OLD]).
  - Whisper invents text on instrumental parts ([#4099](https://github.com/ggml-org/whisper.cpp/issues/4099), 2026-10). Silero VAD and `suppress_nst` help.
  - Turning VAD on changes the timing that `isSong` and `toLyrics` read, so test it against the existing fixtures first.
- **Alternatives:**
  - sherpa-onnx v2.0.3 (2026-11-22) has a Kotlin AAR with Whisper through ONNX. Not clearly better, and we would lose the ggml models and pinned hashes.
  - Moonshine covers fewer languages, with non-commercial terms for some.
  - Android's `SpeechRecognizer` is built for dictation, not files of singing.

  Verdict: stay with whisper.cpp.

### 4.6 Background work, saving and sharing

- **Long jobs:** use a foreground service, started from the Activity while the app is visible ([background-start rules](https://developer.android.com/develop/background-work/services/fgs/restrictions-bg-start), fetched).
  - Downloads use the type `dataSync`.
  - Transcription uses `mediaProcessing` on Android 15+, and `dataSync` below.
  - Android 15 gives each type 6 hours per 24 hours. The service must stop itself in `onTimeout` ([timeouts](https://developer.android.com/develop/background-work/services/fgs/timeout), updated 2026-12-04). That is plenty for this app.
- Google prefers **user-initiated data transfer jobs** for downloads on Android 14+ ([UIDT](https://developer.android.com/develop/background-work/background-tasks/uidt), updated 2026-12-04). Why we don't use them:
  - A download here ends with CPU work (merge, mp3).
  - Transcription is not a transfer at all.
  - One service type for both keeps one code path.
  - Play's review of service types does not apply off Play.

  Revisit this if downloads get stopped in practice.
- **Notifications:** `POST_NOTIFICATIONS` is a runtime permission on Android 13+. Without it the service still runs, but its progress notification only shows in Task Manager. Ask on first download.
- **Saving:**
  - yt-dlp needs a real file path, so it writes to the app's cache.
  - When a file is done, copy it into MediaStore with `IS_PENDING`, then delete the cache copy:
    - video goes to `MediaStore.Downloads`, `Download/Antoine/`
    - mp3 goes to `MediaStore.Audio`, `Music/Antoine/`
  - `.txt` and `.srt` go next to the media, in Downloads.
  - API 29+ needs no storage permission for files the app creates ([MediaStore guide](https://developer.android.com/training/data-storage/shared/media), fetched).
  - With **minSdk 29**, there is no legacy storage code at all.
- **Share sheet:** an `ACTION_SEND` / `text/plain` intent filter ([receiving shares](https://developer.android.com/training/sharing/receive), fetched). Shared text can hold a title around the link, so take the first `http(s)://` URL, then apply the ported `isProbablyUrl`.
- **Transcribing a file already on the phone:** use the system file picker (`ACTION_OPEN_DOCUMENT`), copy the file to the cache, and transcribe that copy.

### 4.7 Stack comparison

| | Kotlin + Compose | React Native 0.88 / Expo 58 | Capacitor 9.1 | Kotlin Multiplatform |
|---|---|---|---|---|
| TS reuse | Port about 500 lines | Runs as-is on Hermes | Runs as-is | Port |
| yt-dlp, ffmpeg, whisper | Direct | Native modules in Kotlin | Native plugins in Kotlin | Direct on Android |
| Long background work | FGS directly | Native module; `expo-background-task` is periodic, 15-minute minimum ([docs](https://docs.expo.dev/versions/latest/sdk/background-task/)) | Background Runner: 10-minute cap, 15-minute interval ([docs](https://capacitorjs.com/docs/apis/background-runner)) | Same as native |
| Share intent, MediaStore | Direct | Native module or library | Plugin | Direct |
| Phone/tablet layouts | `ListDetailPaneScaffold`, window size classes | Hand-made | CSS | Compose Multiplatform |
| Verdict | **Chosen** | Two languages, a bridge, and the hard parts still in Kotlin | Same, plus a webview UI | No gain for an Android-only app |

**Tablets:** Android 16 (targetSdk 36) ignores orientation and resize locks on screens of 600 dp and wider. Android 17 removes the opt-out ([Android 16 changes](https://developer.android.com/about/versions/16/behavior-changes-16), [Android 17 changes](https://developer.android.com/about/versions/17/behavior-changes-17), fetched). So design for any size from day one:
- Phone: one screen at a time.
- Tablet: link, info and choices on the left; progress and finished files on the right.

---

## 5. Architecture sketch

Superseded by [ANDROID-PLAN.md](ANDROID-PLAN.md). The plan keeps yt-dlp in the app process and isolates only whisper, in a `:stt` process. It also reads yt-dlp's Python hooks rather than its printed lines.

```
┌────────────────────── app process ──────────────────────┐
│ MainActivity (Compose)                                   │
│   ├─ ShareReceiver: ACTION_SEND text/plain → url         │
│   ├─ DownloadViewModel  ← port of use-download-flow.ts   │
│   │     Phase: Input | Probing | Picking | Downloading   │
│   │            | Done | Error   (sealed class)           │
│   ├─ Screens: Input, Picking (choices, playlist items,   │
│   │   clip), Progress, Done, Settings (sign-in, model)   │
│   └─ SignInActivity: WebView → cookies.txt               │
└───────────────┬─────────────────────────────────────────┘
                │ bound service / Flow of events
┌───────────────▼──────── ":work" process ────────────────┐
│ WorkService (foreground: dataSync | mediaProcessing)     │
│   ├─ YtDlp.kt          ← port of ytdlp.ts: buildChoices, │
│   │                      downloadArgs, parseDownloadLine,│
│   │                      cleanYtDlpError, watchdog        │
│   │     └─ Chaquopy Python → yt_dlp (updatable zip)       │
│   │           ├─ --js-runtimes quickjs:libqjs.so          │
│   │           └─ --ffmpeg-location libffmpeg.so           │
│   ├─ Updater.kt        ← port of provision.ts +           │
│   │                      release-signature.ts             │
│   ├─ Transcriber.kt    ← port of whisper.ts               │
│   │     ├─ libffmpeg.so: 16 kHz WAV, silencedetect        │
│   │     ├─ libwhisper_jni.so (whisper.cpp v1.9.6)         │
│   │     └─ Lyrics.kt   ← port of paragraphs.ts            │
│   ├─ Models.kt         ← port of install.ts (SHA-256)     │
│   └─ Saver.kt          MediaStore copy, IS_PENDING        │
└──────────────────────────────────────────────────────────┘
Shared JSON fixtures: src/**/*.test.ts  ⇄  android JUnit
```

Where it could live: an `android/` folder in this repo, next to `desktop/`. Then the shared fixtures and the TypeScript sources sit in one place.

---

## 6. Distribution

- **Google Play: do not plan on it.**
  - The Device and Network Abuse policy bans apps that use a service "in a manner that violates its terms of service" ([policy](https://support.google.com/googleplay/android-developer/answer/9888379), fetched).
  - YouTube's terms forbid downloading unless expressly allowed.
  - Play has removed apps for this before (FrostWire, 2015 [OLD]).
  - Seal, YTDLnis and NewPipe are all absent from Play.
- **GitHub Releases** is the main channel.
  - Sign with one release key, kept offline. Use APK signature schemes v2 and v3; v3 allows key rotation later ([apksigner](https://developer.android.com/tools/apksigner)).
  - Build per-ABI APKs with Gradle `splits { abi { … } }` ([docs](https://developer.android.com/build/configure-apk-splits)).
  - An in-app check reads the GitHub "latest release" API and offers the matching APK. Installing it needs the user's "install unknown apps" permission.
- **ABIs:** ship **arm64-v8a** (almost every phone and tablet) and **x86_64** (emulators, Chromebooks). Skip armeabi-v7a:
  - Chaquopy supports 32-bit only on Python ≤ 3.11.
  - whisper is impractical on such phones.
  - No current figure for the share of 32-bit-only devices was found.
- **IzzyOnDroid:** serves our own signed APKs from GitHub, and requires FOSS ([info](https://apt.izzysoft.de/fdroid/index/info), fetched). YTDLnis and NewPipe are listed there.
- **Obtainium** (v1.7.5, 2026-11-23) tracks GitHub releases directly. Name the APK assets clearly, for example `antoine-<version>-arm64-v8a.apk`.
- **F-Droid:** accepts YouTube downloaders. Seal, NewPipe and YTDLnis are there, marked with the `NonFreeNet` anti-feature ([anti-features](https://f-droid.org/docs/Anti-Features/)). It builds from source:
  - The ffmpeg, QuickJS-NG and whisper builds must be reproducible in their build server.
  - With a reproducible build, F-Droid can publish our own signature (`AllowedAPKSigningKeys`, [docs](https://f-droid.org/docs/Reproducible_Builds/)). That lets users move between channels.
  - Do this last.
- **Android developer verification** ([overview](https://developer.android.com/developer-verification), fetched):
  - Enforced since 2026-09-30 in Brazil, Indonesia, Singapore and Thailand, for installs through participating stores. Global rollout is "in 2027".
  - Google says it applies "regardless of your app's download source", so expect GitHub installs to be covered in 2027.
  - Plan to register the package name and signing key. Registration takes ID plus a $25 fee; up to 50 devices need no ID.
  - Unregistered apps can still be installed through a slower "advanced flow" (a one-time 24-hour wait) or through ADB.

---

## 7. Legal and fair use

Same position as the README's "A note on fair use": Antoine is a personal-archiving tool. Downloading may break a platform's terms of service. Download only what you have the right to keep. Show a short version of this on first launch.

Licences:
- **Allowed:** Chaquopy (MIT), yt-dlp (Unlicense), QuickJS-NG (MIT), whisper.cpp (MIT), an LGPL ffmpeg. All of these keep the Android app MIT.
- **Avoid in an MIT app:**
  - youtubedl-android (GPL-3.0)
  - a GPL ffmpeg build (libx264)
  - code copied from Seal or YTDLnis (both GPL-3.0)
- **LGPL ffmpeg:** the separate executable meets the LGPL. Add a notice and a link to the exact source and configure flags in the About screen.
- **MP3 patents** have expired. libmp3lame is LGPL.
- **Sign-in:** warn that signing in ties downloads to the user's Google account, and that yt-dlp's docs warn such accounts can be flagged.

---

## 8. Risks and unknowns

1. **YouTube keeps changing.** JS challenges, PO tokens and new clients arrive every few months. The in-app yt-dlp update is the defence. The risk is the time between YouTube's change and yt-dlp's fix. That is the same as on desktop.
2. **QuickJS-NG speed.** If solving challenges takes many seconds on a mid-range phone, every probe feels slow. Fallback: an optional Node download (42 MB), as YTDLnis does.
3. **Chaquopy in a separate process, plus yt-dlp's subprocess calls to ffmpeg.** This should work, but nobody has documented it for yt-dlp. Prove it in the spike.
4. **Our own ffmpeg build.** Configure flags, 16 KB alignment, and keeping it current are on us. Fallback: youtubedl-android's ffmpeg AAR, after adding `libc++_shared.so` ourselves (GPL-3.0 then applies).
5. **WebView sign-in** may be refused by Google. Then the bot check has no fix on mobile networks that get flagged.
6. **whisper speed on mid-range phones** is unmeasured. medium-q5_0 may take more than 3× real time and heat the phone. Thermal behaviour is unmeasured.
7. **Lyrics quality** depends on the model. The `isSong` thresholds were tuned on desktop output. Same model and same thresholds should give the same result, but check against the fixtures.
8. **Clips** are keyframe-accurate only in the first version.
9. **Developer verification** may make sideloading harder in 2027. Register early.
10. **Two copies of the logic** can drift. Shared fixtures are the guard, so they must exist before the port.

---

## 9. Phased plan

Rough effort, one developer who knows Kotlin.

| Phase | What | Effort | Done when |
|---|---|---|---|
| 0. Spike | Chaquopy + yt-dlp zip + QuickJS-NG + our ffmpeg build on one real phone. Probe and download one YouTube video, one mp3, one playlist. WebView sign-in. `whisper-bench` with base and medium-q5_0 on a flagship and a mid-range phone. | 1–1.5 weeks | Go/no-go on Chaquopy vs youtubedl-android, QuickJS vs Node, and medium as an option |
| 1. Shared fixtures | Move the TS test cases for `paragraphs`, `clip`, `buildChoices`, `parseDownloadLine` and `cleanYtDlpError` into JSON fixtures. The TS tests read them. | 2–3 days | `npm test` passes on the fixtures |
| 2. Downloader MVP | Compose app with share/paste, probe, choices, foreground service with a progress notification, cancel, MediaStore save, the signed yt-dlp updater, and friendly errors including the bot check. | 2–3 weeks | A shared YouTube link becomes an mp4 or mp3 in Downloads/Music |
| 3. Playlists, clips, sign-in | Picking playlist items, keyframe clips, the sign-in WebView with a cookies file, sign-in hints in errors. | 1–1.5 weeks | Same features as desktop 0.1.19 for downloading |
| 4. Transcription | whisper.cpp JNI (NDK r28, CPU variants), model download with hash check, port of `whisper.ts` and `paragraphs.ts` checked against the fixtures, `.txt`/`.srt` saved, transcribing picked files. | 2 weeks | A song becomes lyrics that match desktop output for the same file and model |
| 5. Tablets and release | List-detail layout, dark/light themes, About screen with licences, GitHub Actions building signed per-ABI APKs, in-app update check, IzzyOnDroid submission. | 1–1.5 weeks | First public APK |
| 6. Later | F-Droid with reproducible builds, developer verification, frame-accurate clips (Media3), PO tokens if needed, optional Node runtime. | as needed | |

**Total to a first public release: about 8–10 weeks.**

# Antoine

<picture>
  <source media="(prefers-color-scheme: dark)" srcset="assets/logo-dark.svg">
  <img src="assets/logo-light.svg" alt="Antoine" width="348">
</picture>

download any video. paste. pick. done.

Download videos from YouTube, X/Twitter, Instagram, Threads, TikTok and
1,800+ other sites — right from your terminal. Paste a url, pick a
resolution (or audio-only mp3), done. No popups, no fake download buttons,
no sketchy redirects.

<img src="assets/home.png" alt="Antoine home screen — paste a link and hit download" width="100%">

## Install

On macOS and Linux, install straight from this repo:

```sh
curl -fsSL https://raw.githubusercontent.com/georgehadji/Antoine/main/install.sh | sh
```

It clones to `~/.antoine/app`, builds, and links `~/.local/bin/antoine`. Run it
again to update. On Windows, use the development steps below
(`npm install`, `npm run build`, `npm link`).

Requires Node 22+. Everything else (yt-dlp, ffmpeg) is fetched or bundled
automatically.

## Usage

```sh
$ antoine https://youtu.be/dQw4w9WgXcQ    # straight to the format picker
$ antoine                                 # prompts for a url
$ antoine --theme light                   # force the light palette
$ antoine -o ~/Videos <url>               # save somewhere other than ~/Downloads
```

### Scriptable mode

`--best` and `--mp3` skip the picker, download, print the saved file path to
stdout (progress and messages go to stderr) and exit. The exit code is `0` on
success and `1` on any failure.

```sh
$ antoine --best https://youtu.be/dQw4w9WgXcQ            # best quality, mp4
$ antoine --mp3 -o ~/Music https://youtu.be/dQw4w9WgXcQ  # audio only
$ file=$(antoine --best <url>)                           # capture the path
$ antoine --mp3 --playlist <playlist-url>                # every video, one path per line
```

With `--playlist`, videos that fail (private, removed) are skipped; the rest
are saved and Antoine exits `1` with the reason on stderr. In the interactive
app a playlist link goes to the format picker too and saves every video; the
desktop app also lets you tick which videos to save.

To keep only part of a video, give `--clip` a start and an end
(`seconds`, `m:ss` or `h:mm:ss`). Leave one side empty for the beginning or the
end. The file name says which part it is:

```sh
$ antoine --mp3 --clip 1:20-2:05 <url>   # …  clip 1m20s-2m05s.mp3
$ antoine --best --clip 10:00- <url>     # from 10:00 to the end
```

In the desktop app, the **Only part** fields under the formats do the same.

### File actions

Plugins can act on what you saved. Flags run in the order you give them, and
each one also takes the files the earlier ones wrote:

```sh
$ antoine --mp3 --transcribe <url>               # + .txt and .srt transcripts (whisper.cpp)
$ antoine --mp3 --transcribe --read-aloud <url>  # + the transcript read aloud, .voice.mp3
$ antoine --best --shorts <url>                  # + short vertical clips, in "<name> shorts/"
$ antoine --best --shorts --transcribe <url>     # + transcripts of the video and of each clip
```

The `.txt` transcript reads as text in paragraphs. A song (audio over a minute
that almost never goes quiet, with words that repeat) gets lyrics instead: a
line per sung phrase, and a blank line between verses and choruses. Talk over
background music stays in paragraphs. The `.srt` keeps the timings either way.

Transcribing uses whisper.cpp's base model (148 MB, fetched on first use). For
songs and languages other than English, add `--better`, or turn on
**Better transcription** in the desktop app's Settings: a larger model (514 MB,
fetched the first time it's used) that hears far more, at about half the speed.

Make shorts needs [OpenShorts](https://github.com/mutonby/openshorts)
running on your machine (Docker; it picks the moments with Gemini or a local
LLM). Antoine uploads the video to it, shows its progress, and saves the clips
as `01 <title>.mp4`, `02 …` in a folder beside the video. Set
`ANTOINE_OPENSHORTS_URL` if it listens somewhere other than
`http://127.0.0.1:8000`. Cancel stops Antoine waiting, but OpenShorts has no
way to stop a job, so it may still finish in its own dashboard.

Read aloud needs the [Voicebox](https://voicebox.sh) app running; it speaks
with the voice bound to the `antoine` client in Voicebox, else its default
voice. Set `ANTOINE_VOICEBOX_URL` if it listens somewhere other than
`http://127.0.0.1:17493`. In the desktop app, the same actions show up as
buttons on the Saved screen, under each file they apply to.

Something failing with too little detail? `ANTOINE_DEBUG=1 antoine …` appends
yt-dlp's command line and full output to `~/.antoine/debug.log`.

Antoine takes over the terminal (full-screen, centered — and restores your
scrollback on exit). Pick a format with ↑/↓ (or j/k, or number keys) and
hit enter. `esc` goes back, `^c` quits. Or just use the mouse — the download
button, the format list and the footer hints are all clickable, and
clicking the logo takes you back home. Files are saved to `~/Downloads`,
and the file path is printed to your terminal when you're done.

The default `auto` theme uses your terminal's own foreground and background,
so it follows light and dark terminal themes without guessing. Press `^t` or
click the theme control in the footer to cycle through `auto`, `light`, and
`dark` for the current session. Use `--theme auto`, `--theme light`, or
`--theme dark` to choose the starting theme for one launch.

<img src="assets/download-options.png" alt="Antoine format picker — resolutions with estimated file sizes, plus audio-only mp3" width="100%">

## Android

The Android app does the same on a phone: share or paste a link, pick a
resolution or mp3, and the file lands in Downloads or Music. Its releases are
tagged `android-v…` on GitHub, with one APK per ABI and a `SHA256SUMS` file.

- Needs Android 10 or later on a 64-bit phone (arm64-v8a or x86_64). Phones
  with a 32-bit-only system are not supported.
- **Privacy:** it connects only to the sites you download from, to GitHub for
  yt-dlp and app updates, and to Google when you sign in to YouTube. It
  collects nothing. A crash report leaves the phone only if you share it.
- Security problems: see [SECURITY.md](SECURITY.md).

## How it works

- Powered by [yt-dlp](https://github.com/yt-dlp/yt-dlp). On first run,
  Antoine downloads the standalone yt-dlp binary to `~/.antoine/bin` —
  no Python required. If you already have yt-dlp installed, it uses yours.
- ffmpeg (needed for merging high-res streams and mp3 extraction) is found
  on your PATH, with `ffmpeg-static` as a bundled fallback.
- The UI is [Ink](https://github.com/vadimdemedes/ink) — React for the
  terminal.

## Development

```sh
npm install
npm run build        # bundle to dist/ with tsup
npm run dev          # rebuild on change
node dist/cli.js <url>
npm run typecheck
npm test
```

To try it as a global command without publishing: `npm link`, then run
`antoine` anywhere.

## Roadmap

- [x] `--best` / `--mp3` flags to skip the picker (scriptable mode)
- [x] `-o <dir>` to choose the output folder
- [x] Playlist support in scriptable mode (`--playlist`)
- [x] Playlist picker in the interactive app
- [x] Clipboard detection: launch bare and auto-suggest the url you copied
- [x] Self-update for the bundled yt-dlp binary (`yt-dlp -U`)
- [ ] Publish to npm as `antoine-dl` (the name `antoine` is taken)
- [x] `curl … | sh` installer (macOS/Linux; `install.sh`)

## A note on fair use

Antoine is a personal-archiving tool. Downloading content may violate a
platform's terms of service — only download what you have the right to
keep, and be excellent to creators. The same goes for clips from Make
shorts: cutting and reposting someone else's video needs their permission,
or a use that fair use actually covers (commentary, criticism, review), not
just a credit line.

## License

[MIT](LICENSE)

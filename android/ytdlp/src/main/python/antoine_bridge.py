"""yt-dlp in-process, for the YtDlp adapter (docs/ANDROID-PLAN.md §3.3).

Kotlin builds every argv (core's downloadArgs plus the adapter's own options); this file turns yt-dlp's hooks into
events. Only strings cross into Kotlin:
- each event is one JSON object passed to `listener.event(str)`;
- probe and download return one JSON object: {"info": ...} or {} on success, {"error": text} with yt-dlp's
  `ERROR:` lines for core's classify(), or {"cancelled": true}.
`cancel` is anything with a `get()` that turns true (an AtomicBoolean on Android); yt-dlp stops at its next hook or
log line. Only a bug in this file raises.
"""
import gc
import json
import os

import yt_dlp
from yt_dlp.postprocessor import FFmpegPostProcessor, PostProcessor
from yt_dlp.utils import DownloadCancelled, DownloadError

# never read a config file or load plugin code from a folder, whatever the argv says
SAFE = ["--ignore-config", "--no-plugin-dirs"]

# what core's VideoInfo reads; the rest of a 0.5-2 MB info never crosses into Kotlin
INFO_KEYS = ("_type", "title", "uploader", "duration", "webpage_url", "thumbnail", "extractor_key")
FORMAT_KEYS = ("format_id", "ext", "vcodec", "acodec", "height", "width", "abr", "tbr", "filesize", "filesize_approx")
ENTRY_KEYS = ("title", "duration")


def probe(argv, cookies, info_path, listener, cancel):
    """Extracts the link's info and saves all of it at info_path, for --load-info-json. Returns the trimmed info."""
    def run(ydl, parsed, log):
        if len(parsed.urls) != 1:
            raise ValueError("a probe takes exactly one link")
        info = ydl.extract_info(parsed.urls[0], download=False)
        if info is None:
            return _error(log)
        # the file is cleaned as --load-info-json cleans it; a playlist's entries go with that cleaning, so the
        # screen's list comes from the info as -J prints it, and a playlist downloads by its link (Bridge.kt)
        temp = info_path + ".tmp"
        with open(temp, "w", encoding="utf8") as f:
            json.dump(ydl.sanitize_info(info, True), f)
        os.replace(temp, info_path)
        return {"info": trim(ydl.sanitize_info(info))}

    return _run(argv, cookies, listener, cancel, run)


def download(argv, cookies, listener, cancel):
    """Downloads what argv says, from a link or from a probe's info file (--load-info-json)."""
    emit = _emitter(listener)

    def stop():
        if cancel.get():
            raise DownloadCancelled()

    def progress(d):
        stop()
        if d.get("status") != "downloading":
            return
        info = d.get("info_dict") or {}
        emit(type="progress", downloaded=d.get("downloaded_bytes") or 0,
             total=d.get("total_bytes") or d.get("total_bytes_estimate"), speed=d.get("speed"),
             item=info.get("playlist_index"), items=info.get("n_entries"))

    def processing(d):
        stop()
        if d.get("status") == "started" and d.get("postprocessor") != FilePP.NAME:
            emit(type="processing", step=d.get("postprocessor"))

    def run(ydl, parsed, log):
        ydl.add_progress_hook(progress)
        ydl.add_postprocessor_hook(processing)
        ydl.add_post_processor(FilePP(emit), when="after_move")
        stop()
        if parsed.options.load_info_filename:
            # on a failed download from the info (say an expired media link), yt-dlp tries once from the page
            code = ydl.download_with_info_file(parsed.options.load_info_filename)
        else:
            code = ydl.download(parsed.urls)
        # a playlist goes on past a failed video, so its finished files are already reported
        return _error(log) if code else {}

    return _run(argv, cookies, listener, cancel, run)


def trim(info):
    out = {k: info[k] for k in INFO_KEYS if info.get(k) is not None}
    if info.get("formats") is not None:
        out["formats"] = [{k: f[k] for k in FORMAT_KEYS if f.get(k) is not None} for f in info["formats"]]
    if info.get("entries") is not None:
        out["entries"] = [{k: e[k] for k in ENTRY_KEYS if e.get(k) is not None} for e in info["entries"] if e]
    return out


class FilePP(PostProcessor):
    """Reports each finished file, after every other step has run and the file is in its final place."""
    NAME = "AntoineFile"

    def __init__(self, emit):
        super().__init__()
        self.emit = emit

    @classmethod
    def pp_key(cls):
        return cls.NAME

    def run(self, info):
        self.emit(type="file", path=info["filepath"])
        return [], info


class Log:
    """yt-dlp's screen lines become status events (for the Probing screen); its debug lines are dropped.
    Errors are kept: yt-dlp's default, as on the command line, is to report an error and go on."""

    def __init__(self, emit, cancel):
        self.emit = emit
        self.cancel = cancel
        self.errors = []

    def debug(self, msg):
        # a probe has no progress hook; its log lines are where a cancel is seen
        if self.cancel.get():
            raise DownloadCancelled()
        if not msg.startswith("[debug] "):
            self.emit(type="status", text=msg)

    info = debug

    def warning(self, msg):
        self.emit(type="warning", text=msg)

    def error(self, msg):
        self.errors.append(msg)


def _run(argv, cookies, listener, cancel, body):
    parsed = yt_dlp.parse_options(SAFE + list(argv))
    opts = parsed.ydl_opts
    if cookies:
        opts["cookiefile"] = cookies
    if opts.get("socket_timeout") is None:
        # a stalled connection must end, or no hook runs and a cancel is never seen
        opts["socket_timeout"] = 30
    log = opts["logger"] = Log(_emitter(listener), cancel)
    # yt-dlp's main() sets this; FFmpegFD.available() reads only it, so without it a clip fails with "ffmpeg is not installed"
    location = FFmpegPostProcessor._ffmpeg_location.set(opts.get("ffmpeg_location"))
    try:
        with yt_dlp.YoutubeDL(opts) as ydl:
            result = body(ydl, parsed, log)
    except DownloadCancelled:
        result = {"cancelled": True}
    except DownloadError as e:
        result = {"error": str(e)}
    finally:
        FFmpegPostProcessor._ffmpeg_location.reset(location)
        gc.collect()
    return json.dumps(result)


def _error(log):
    return {"error": "\n".join(log.errors) or "ERROR: yt-dlp failed and said nothing"}


def _emitter(listener):
    return lambda **event: listener.event(json.dumps(event))

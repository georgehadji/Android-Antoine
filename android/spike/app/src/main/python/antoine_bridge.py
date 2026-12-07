"""Step 3 spike: yt-dlp in-process on Chaquopy, with our ffmpeg and QuickJS-NG.

Each result is one line, `SPIKE {json}`, on stdout (logcat tag python.stdout).
"""
import json
import os
import resource
import subprocess
import sys
import time


def say(**fields):
    print("SPIKE " + json.dumps(fields, default=str), flush=True)


def timed(step, fn):
    start = time.monotonic()
    try:
        result = fn()
        say(step=step, ok=True, seconds=round(time.monotonic() - start, 2), **(result or {}))
        return True
    except BaseException as error:  # a failed step must not stop the next one
        say(step=step, ok=False, seconds=round(time.monotonic() - start, 2), error=repr(error)[:500])
        return False


class TimedLog:
    """yt-dlp logger that stamps each debug line, to see where a probe spends its time."""

    def __init__(self):
        self.start = time.monotonic()

    def debug(self, msg):
        print("SPIKELOG %6.2f %s" % (time.monotonic() - self.start, msg[:160]), flush=True)

    def info(self, msg):
        self.debug(msg)

    warning = error = debug


def run_all(url, out_dir, native_dir, ytdlp_path, only="", cookies=""):
    try:
        run_steps(url, out_dir, native_dir, ytdlp_path, only, cookies)
    finally:
        # ru_maxrss is in KiB on Linux: the whole app process (ART too) over its life. Not RUSAGE_CHILDREN: a child
        # counts the parent's pages from before exec, so it says nothing about ffmpeg or QuickJS themselves
        say(step="done", app_max_rss_mb=round(resource.getrusage(resource.RUSAGE_SELF).ru_maxrss / 1024))


def run_steps(url, out_dir, native_dir, ytdlp_path, only, cookies):
    os.makedirs(out_dir, exist_ok=True)
    ffmpeg = os.path.join(native_dir, "libffmpeg.so")
    qjs = os.path.join(native_dir, "libqjs.so")
    say(step="start", python=sys.version.split()[0], native_dir=native_dir, files=sorted(os.listdir(native_dir)),
        cookies=bool(cookies))

    # can the app run the two executables at all (plan §3.2: native-library dir, not writable storage)?
    for name, path, args in (("ffmpeg", ffmpeg, ["-version"]), ("quickjs", qjs, ["-e", "console.log(6*7)"])):
        timed("exec-" + name, lambda path=path, args=args: {
            "out": subprocess.run([path] + args, capture_output=True, text=True, timeout=20).stdout.splitlines()[:1]})

    holder = {}

    def load():
        import certifi
        # ffmpeg checks certificates and has no list of its own; the build patch reads this variable
        os.environ["SSL_CERT_FILE"] = certifi.where()
        sys.path.insert(0, ytdlp_path)
        import yt_dlp
        holder["yt_dlp"] = yt_dlp
        return {"version": yt_dlp.version.__version__, "certifi": certifi.where()}

    timed("import-yt-dlp", load)
    yt_dlp = holder.get("yt_dlp")
    if yt_dlp is None:
        return

    base = {
        "quiet": True,
        "no_warnings": True,
        "noprogress": True,
        "ffmpeg_location": ffmpeg,
        "js_runtimes": {"quickjs": {"path": qjs}},
        "outtmpl": os.path.join(out_dir, "%(title).60s [%(id)s]%(height& {}p|)s.%(ext)s"),
        "noplaylist": True,
        # yt-dlp caches the solved player here; the default (~/.cache) does not exist on Android
        "cachedir": os.path.join(os.path.dirname(out_dir), "ytdlp-cache"),
    }
    if cookies:
        # the file SignIn wrote; yt-dlp also saves the cookies back to it when a YoutubeDL closes
        base["cookiefile"] = cookies

    def probe():
        with yt_dlp.YoutubeDL({**base, "quiet": False, "verbose": True, "logger": TimedLog()}) as ydl:
            info = ydl.sanitize_info(ydl.extract_info(url, download=False))
        # the plan's design: the probe's info is saved, and the download loads it instead of extracting again
        with open(info_path, "w", encoding="utf8") as f:
            json.dump(info, f)
        return {"title": info.get("title"), "formats": len(info.get("formats") or []), "duration": info.get("duration"),
                "info_kb": round(os.path.getsize(info_path) / 1024)}

    info_path = os.path.join(os.path.dirname(out_dir), "info.json")
    # an older run's info must never stand in for this link's
    if os.path.exists(info_path):
        os.remove(info_path)
    if not timed("probe", probe) or only == "probe":
        return

    def download(extra):
        def go():
            with yt_dlp.YoutubeDL({**base, **extra, "quiet": False, "logger": TimedLog()}) as ydl:
                with open(info_path, encoding="utf8") as f:
                    # what --load-info-json does first: drop the probe's own pick (requested_formats and the
                    # fields merged from it), or a different format is downloaded from a mixed-up record
                    info = ydl.process_ie_result(ydl.sanitize_info(json.load(f), True), download=True)
            files = [d["filepath"] for d in info.get("requested_downloads") or []]
            return {"files": [{"name": os.path.basename(f), "bytes": os.path.getsize(f)} for f in files]}
        return go

    if only == "matrix":
        for i, fmt in enumerate(("251", "395", "395+251", "140")):
            timed("fmt-" + fmt, download({"format": fmt, "outtmpl": os.path.join(out_dir, "m%d-%%(id)s.%%(ext)s" % i)}))
        return
    if only != "audio":
        timed("download-video", download({"format": "bv*[height<=360]+ba/b[height<=360]", "merge_output_format": "mp4"}))
    timed("download-mp3", download({
        "format": "ba/b",
        "postprocessors": [{"key": "FFmpegExtractAudio", "preferredcodec": "mp3", "preferredquality": "0"}],
    }))

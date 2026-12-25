"""The bridge on desktop Python, offline: a local HTTP server serves a file that yt-dlp's generic extractor fetches.

Run from android/ytdlp after ./fetch.sh:
    uv run --python 3.13 --with pytest pytest src/test/python
YTDLP names another yt-dlp release file to test against.
"""
import functools
import http.server
import json
import os
import shutil
import subprocess
import sys
import threading
import time
from pathlib import Path

import pytest

HERE = Path(__file__).resolve().parent
sys.path.insert(0, os.environ.get("YTDLP", str(HERE.parents[1] / "main" / "assets" / "yt-dlp")))
sys.path.insert(0, str(HERE.parents[1] / "main" / "python"))

import antoine_bridge as bridge  # noqa: E402

SIZE = 1024 * 1024
COOKIES_SEEN = []
WORDS = "1\n00:00:00,000 --> 00:00:01,000\nHello\n"


class Listener:
    def __init__(self):
        self.events = []

    def event(self, text):
        self.events.append(json.loads(text))

    def of(self, kind):
        return [e for e in self.events if e["type"] == kind]


class Cancel:
    def __init__(self, after=None):
        self.after = after  # turn true on the nth get(); None: never
        self.calls = 0

    def get(self):
        self.calls += 1
        return self.after is not None and self.calls >= self.after


class QuietHandler(http.server.SimpleHTTPRequestHandler):
    def do_GET(self):
        COOKIES_SEEN.append(self.headers.get("Cookie"))
        super().do_GET()

    def translate_path(self, path):
        # /renew/x and /slow/x are x, with a new cookie or at a trickle
        return super().translate_path(path.replace("/renew/", "/").replace("/slow/", "/"))

    def end_headers(self):
        if self.path.startswith("/renew/"):
            self.send_header("Set-Cookie", "sid=renewed; Path=/")
        super().end_headers()

    def copyfile(self, source, outputfile):
        if not self.path.startswith("/slow/"):
            return super().copyfile(source, outputfile)
        while chunk := source.read(32 * 1024):
            outputfile.write(chunk)
            time.sleep(0.1)

    def log_message(self, *args):
        pass


@pytest.fixture(scope="module")
def server(tmp_path_factory):
    root = tmp_path_factory.mktemp("site")
    (root / "clip.mp4").write_bytes(os.urandom(SIZE))
    (root / "2.mp4").write_bytes(os.urandom(SIZE))
    (root / "words.srt").write_text(WORDS)
    if shutil.which("ffmpeg"):
        subprocess.run(["ffmpeg", "-v", "error", "-f", "lavfi", "-i", "testsrc2=size=320x240:rate=25", "-t", "20", "-c:v", "mpeg4",
                        "-b:v", "600k", "-movflags", "+faststart", str(root / "video.mp4")], check=True)
    handler = functools.partial(QuietHandler, directory=str(root))
    httpd = http.server.ThreadingHTTPServer(("127.0.0.1", 0), handler)
    # yt-dlp's generic extractor reads an RSS feed as a playlist
    (root / "feed.rss").write_text(
        '<?xml version="1.0"?><rss version="2.0"><channel><title>feed</title>'
        + "".join(f"<item><title>Video {n}</title><link>http://127.0.0.1:{httpd.server_port}/{n}.mp4</link></item>" for n in (1, 2))
        + "</channel></rss>"
    )
    threading.Thread(target=httpd.serve_forever, daemon=True).start()
    yield f"http://127.0.0.1:{httpd.server_port}"
    httpd.shutdown()


@pytest.fixture(autouse=True)
def no_user_config(tmp_path, monkeypatch):
    # a config file that would turn every download into a dry run, everywhere yt-dlp looks for one
    config = "--simulate\n"
    for var in ("HOME", "APPDATA", "XDG_CONFIG_HOME", "USERPROFILE"):
        monkeypatch.setenv(var, str(tmp_path / "home"))
    for folder in ("yt-dlp", ".config/yt-dlp"):
        (tmp_path / "home" / folder).mkdir(parents=True, exist_ok=True)
        (tmp_path / "home" / folder / "config").write_text(config)
    (tmp_path / "home" / "yt-dlp.conf").write_text(config)
    monkeypatch.chdir(tmp_path)


def out(tmp_path):
    return ["-o", str(tmp_path / "out" / "%(title)s.%(ext)s")]


def test_probe_saves_the_full_info_and_returns_only_what_core_reads(server, tmp_path):
    listener = Listener()
    info_path = str(tmp_path / "info.json")
    result = json.loads(bridge.probe(["--no-playlist", "--", f"{server}/clip.mp4"], "", info_path, listener, Cancel()))
    trimmed = result["info"]

    assert trimmed["title"] == "clip"
    assert trimmed["formats"][0]["ext"] == "mp4"
    assert set(trimmed) <= set(bridge.INFO_KEYS) | {"formats", "entries"}
    full = json.loads(Path(info_path).read_text(encoding="utf8"))
    assert full["webpage_url"] == f"{server}/clip.mp4"
    assert not Path(info_path + ".tmp").exists()
    assert listener.of("status"), "the extractor's steps reach the Probing screen"


def test_a_playlist_probe_lists_its_videos(server, tmp_path):
    result = json.loads(
        bridge.probe(["--no-playlist", "--flat-playlist", "--", f"{server}/feed.rss"], "", str(tmp_path / "info.json"), Listener(), Cancel())
    )
    assert result["info"]["_type"] == "playlist"
    assert [e["title"] for e in result["info"]["entries"]] == ["Video 1", "Video 2"]


def test_the_ffmpeg_location_reaches_the_clip_check(tmp_path):
    # FFmpegFD.available(), which allows a clip, reads only what yt-dlp's main() would have set
    from yt_dlp.postprocessor import FFmpegPostProcessor

    seen = json.loads(bridge._run(["--ffmpeg-location", "/lib/libffmpeg.so"], "", Listener(), Cancel(),
                                  lambda ydl, parsed, log: {"location": FFmpegPostProcessor._ffmpeg_location.get()}))
    assert seen == {"location": "/lib/libffmpeg.so"}
    assert FFmpegPostProcessor._ffmpeg_location.get() is None


def test_download_from_a_link_reports_progress_and_the_file(server, tmp_path):
    listener = Listener()
    assert json.loads(bridge.download(out(tmp_path) + ["--", f"{server}/clip.mp4"], "", listener, Cancel())) == {}

    files = listener.of("file")
    assert [Path(f["path"]).name for f in files] == ["clip.mp4"]
    assert Path(files[0]["path"]).stat().st_size == SIZE
    progress = listener.of("progress")
    assert progress and progress[-1]["downloaded"] == SIZE and progress[-1]["total"] == SIZE


def test_a_picked_playlist_video_is_counted_among_the_picked_ones(server, tmp_path):
    listener = Listener()
    argv = ["--yes-playlist", "--playlist-items", "2"] + out(tmp_path) + ["--", f"{server}/feed.rss"]
    assert json.loads(bridge.download(argv, "", listener, Cancel())) == {}

    assert {(e["item"], e["items"]) for e in listener.of("progress")} == {(1, 1)}


def test_a_file_already_in_the_folder_is_reported_again(server, tmp_path):
    # Retry relies on this: a playlist's finished files stay in the work folder until the job is done
    argv = out(tmp_path) + ["--", f"{server}/clip.mp4"]
    bridge.download(argv, "", Listener(), Cancel())
    listener = Listener()
    assert json.loads(bridge.download(argv, "", listener, Cancel())) == {}

    assert [Path(f["path"]).name for f in listener.of("file")] == ["clip.mp4"]


def test_download_from_the_probes_info_file(server, tmp_path):
    info_path = str(tmp_path / "info.json")
    bridge.probe(["--", f"{server}/clip.mp4"], "", info_path, Listener(), Cancel())
    listener = Listener()
    assert json.loads(bridge.download(["--load-info-json", info_path] + out(tmp_path), "", listener, Cancel())) == {}

    assert [Path(f["path"]).name for f in listener.of("file")] == ["clip.mp4"]


def test_subtitles_alone_are_saved_and_reported(server, tmp_path):
    info = {"id": "x", "title": "clip", "ext": "mp4", "url": f"{server}/clip.mp4", "extractor": "generic", "extractor_key": "Generic",
            "webpage_url": f"{server}/clip.mp4", "subtitles": {"en": [{"ext": "srt", "url": f"{server}/words.srt"}]}}
    info_path = tmp_path / "info.json"
    info_path.write_text(json.dumps(info))
    listener = Listener()
    argv = ["--load-info-json", str(info_path), "--skip-download", "--write-subs", "--sub-langs", "en", "--sub-format", "srt/vtt/best"]
    assert json.loads(bridge.download(argv + out(tmp_path), "", listener, Cancel())) == {}

    assert [Path(f["path"]).name for f in listener.of("file")] == ["clip.en.srt"]
    assert Path(listener.of("file")[0]["path"]).read_text() == WORDS
    assert not (tmp_path / "out" / "clip.mp4").exists()


def test_the_probe_passes_on_tracks_without_the_machine_translations():
    tracks = [{"ext": "srt", "name": "English", "url": "https://x"}, {"ext": "vtt", "name": "English", "url": "https://x"}]
    trimmed = bridge.trim({"language": "en-US", "subtitles": {"de": [{"ext": "srt"}]},
                           "automatic_captions": {"en-orig": tracks, "en": tracks, "fr": tracks}})
    assert trimmed == {"language": "en-US", "subtitles": {"de": []},
                       "automatic_captions": {"en-orig": [{"name": "English"}], "en": [{"name": "English"}]}}


def test_a_cancel_stops_the_download_before_any_file_is_finished(server, tmp_path):
    listener = Listener()
    cancel = Cancel()
    cancel.get = lambda: bool(listener.of("progress"))  # the user taps Cancel once bytes are coming in
    result = bridge.download(out(tmp_path) + ["--", f"{server}/clip.mp4"], "", listener, cancel)
    assert json.loads(result) == {"cancelled": True}
    assert listener.of("progress"), "the cancel came mid-download"
    assert listener.of("file") == []
    assert not (tmp_path / "out" / "clip.mp4").exists()


def test_a_cancel_stops_a_probe(server, tmp_path):
    result = bridge.probe(["--", f"{server}/clip.mp4"], "", str(tmp_path / "info.json"), Listener(), Cancel(after=1))
    assert json.loads(result) == {"cancelled": True}
    assert not (tmp_path / "info.json").exists()


def test_a_missing_file_fails_with_yt_dlps_error_lines(server, tmp_path):
    result = json.loads(bridge.download(out(tmp_path) + ["--", f"{server}/gone.mp4"], "", Listener(), Cancel()))
    assert result["error"].startswith("ERROR:") and "404" in result["error"]


def test_a_failed_probe_says_why(server, tmp_path):
    result = json.loads(bridge.probe(["--", f"{server}/gone.mp4"], "", str(tmp_path / "info.json"), Listener(), Cancel()))
    assert result["error"].startswith("ERROR:") and "404" in result["error"]


def test_a_link_after_the_separator_is_never_an_option(tmp_path):
    # without "--" this would be read as yt-dlp's --version and print instead of failing
    result = json.loads(bridge.probe(["--", "--version"], "", str(tmp_path / "info.json"), Listener(), Cancel()))
    assert "--version" in result["error"]


def test_the_cookies_file_is_sent(server, tmp_path):
    cookies = tmp_path / "cookies.txt"
    cookies.write_text("# Netscape HTTP Cookie File\n127.0.0.1\tFALSE\t/\tFALSE\t0\tsid\tsecret\n")
    COOKIES_SEEN.clear()
    assert json.loads(bridge.download(out(tmp_path) + ["--", f"{server}/clip.mp4"], str(cookies), Listener(), Cancel())) == {}
    assert any(c and "sid=secret" in c for c in COOKIES_SEEN)


COOKIE_LINE = "# Netscape HTTP Cookie File\n127.0.0.1\tFALSE\t/\tFALSE\t0\tsid\t{}\n"


def test_cookies_a_sign_out_deleted_mid_download_stay_deleted(server, tmp_path):
    cookies = tmp_path / "cookies.txt"
    cookies.write_text(COOKIE_LINE.format("secret"))

    class SignOut(Listener):
        def event(self, text):
            super().event(text)
            if self.of("progress"):
                cookies.unlink(missing_ok=True)

    listener = SignOut()
    assert json.loads(bridge.download(out(tmp_path) + ["--", f"{server}/clip.mp4"], str(cookies), listener, Cancel())) == {}
    assert listener.of("progress"), "the sign-out came mid-download"
    assert not cookies.exists()


def test_a_new_sign_in_mid_download_is_not_overwritten(server, tmp_path):
    cookies = tmp_path / "cookies.txt"
    cookies.write_text(COOKIE_LINE.format("old"))

    class SignIn(Listener):
        def event(self, text):
            super().event(text)
            if self.of("progress"):
                cookies.write_text(COOKIE_LINE.format("new"))

    bridge.download(out(tmp_path) + ["--", f"{server}/clip.mp4"], str(cookies), SignIn(), Cancel())
    assert "new" in cookies.read_text() and "old" not in cookies.read_text()


def test_cookies_the_site_changes_are_kept(server, tmp_path):
    # YouTube renews its cookies as they are used
    cookies = tmp_path / "cookies.txt"
    cookies.write_text(COOKIE_LINE.format("secret"))
    bridge.download(out(tmp_path) + ["--", f"{server}/renew/clip.mp4"], str(cookies), Listener(), Cancel())
    assert "renewed" in cookies.read_text()
    assert [p.name for p in tmp_path.glob("cookies.txt*")] == ["cookies.txt"]


@pytest.mark.skipif(not shutil.which("ffmpeg"), reason="a clip is cut by ffmpeg")
def test_a_clip_reports_progress_and_can_be_cancelled(server, tmp_path):
    clip = ["--ffmpeg-location", shutil.which("ffmpeg"), "--download-sections", "*0-20"]
    argv = clip + out(tmp_path) + ["--", f"{server}/slow/video.mp4"]
    listener = Listener()
    assert json.loads(bridge.download(argv, "", listener, Cancel())) == {}
    assert len(listener.of("progress")) > 1 and listener.of("progress")[-1]["downloaded"] > 0

    listener = Listener()
    cancel = Cancel()
    cancel.get = lambda: bool(listener.of("progress"))
    assert json.loads(bridge.download(["--force-overwrites"] + argv, "", listener, cancel)) == {"cancelled": True}
    assert listener.of("file") == []

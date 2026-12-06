#!/usr/bin/env bash
# Runs the jobs yt-dlp gives ffmpeg against the host build (out/host/libffmpeg.so).
# The host build uses the same sources and the same component list as the Android
# build, so a missing demuxer or encoder shows up here, on a machine where ffmpeg can run.
# It does not prove the Android file works: that needs a phone or an emulator.
# Needs a full ffmpeg and ffprobe on PATH (to make the test files), python3 and openssl.
. "$(dirname "$0")/lib.sh"

FF=${FF:-$OUT/host/libffmpeg.so}
[ -x "$FF" ] || die "build it first: scripts/build-ffmpeg.sh host"
T=$(mktemp -d)
trap 'rm -r "$T"; kill "${SERVERS[@]}" 2>/dev/null || true' EXIT
SERVERS=()
failed=0

ok() { echo "ok   $1"; }
bad() { echo "FAIL $1" >&2; failed=1; }
# streams FILE: "codec,codec" of its streams
streams() { ffprobe -v error -show_entries stream=codec_name -of csv=p=0 "$1" | paste -sd, -; }
# check NAME FILE EXPECTED: the file's streams are the expected ones
check() { [ "$(streams "$2")" = "$3" ] && ok "$1" || bad "$1 (got: $(streams "$2" || echo unreadable), want: $3)"; }
run() { "$FF" -hide_banner -y -loglevel error "$@"; }
# a free local port, and a wait until a server listens on it (no fixed ports, no sleeps)
free_port() { python3 -c 'import socket; s = socket.socket(); s.bind(("127.0.0.1", 0)); print(s.getsockname()[1])'; }
wait_port() {
  for _ in $(seq 50); do
    (exec 3<>"/dev/tcp/127.0.0.1/$1") 2>/dev/null && return 0
    sleep 0.1
  done
  die "nothing listens on port $1"
}

cd "$T"
# test files, made with the system ffmpeg
mk() { ffmpeg -hide_banner -y -loglevel error "$@"; }
mk -f lavfi -i testsrc=size=160x120:rate=10:duration=4 -c:v libx264 -pix_fmt yuv420p v.mp4
mk -f lavfi -i sine=frequency=440:duration=4 -c:a aac a.m4a
mk -f lavfi -i testsrc=size=160x120:rate=10:duration=4 -c:v libvpx-vp9 v.webm
mk -f lavfi -i sine=frequency=440:duration=4 -c:a libopus a.webm
mk -f lavfi -i testsrc=size=160x120:rate=10:duration=4 -f lavfi -i sine=frequency=440:duration=4 \
  -c:v libx264 -pix_fmt yuv420p -c:a aac -f hls -hls_time 2 -hls_playlist_type vod -hls_segment_filename 's%d.ts' index.m3u8

# merge a video and an audio file, as yt-dlp does
run -i file:v.mp4 -i file:a.m4a -c copy -map 0:v:0 -map 1:a:0 -movflags +faststart file:merged.mp4 && check "merge h264 + aac into mp4" merged.mp4 "h264,aac" || bad "merge h264 + aac into mp4"
run -i file:v.webm -i file:a.webm -c copy -map 0:v:0 -map 1:a:0 -movflags +faststart file:merged-webm.mp4 && check "merge vp9 + opus into mp4" merged-webm.mp4 "vp9,opus" || bad "merge vp9 + opus into mp4"
# AV1 has no decoder in the build; this case shows it still goes into an mp4.
# The list goes into a variable first: with pipefail, grep -q would stop ffmpeg early and fail the pipe.
all_encoders=$(ffmpeg -hide_banner -encoders 2>/dev/null)
av1_encoder=$(awk '$2 == "libsvtav1" || $2 == "libaom-av1" {print $2}' <<<"$all_encoders" | head -n 1)
if [ -z "$av1_encoder" ]; then
  bad "no AV1 encoder in the system ffmpeg (libsvtav1 or libaom-av1), so the AV1 case cannot run"
else
  mk -f lavfi -i testsrc=size=160x120:rate=10:duration=4 -c:v "$av1_encoder" -pix_fmt yuv420p v-av1.webm
  run -i file:v-av1.webm -i file:a.webm -c copy -map 0:v:0 -map 1:a:0 -movflags +faststart file:merged-av1.mp4 && check "merge av1 + opus into mp4" merged-av1.mp4 "av1,opus" || bad "merge av1 + opus into mp4"
fi
run -i file:v.webm -i file:a.webm -c copy -map 0:v:0 -map 1:a:0 file:merged.webm && check "merge vp9 + opus into webm" merged.webm "vp9,opus" || bad "merge vp9 + opus into webm"
run -i file:merged.mp4 -c copy -f mp4 -movflags +faststart file:fixed.m4a && ok "fix up (copy through the mp4 muxer)" || bad "fix up"

# audio to mp3: aac and opus in, the best quality out
for src in a.m4a a.webm; do
  run -i "file:$src" -vn -acodec libmp3lame -q:a 0 "file:$src.mp3" && check "mp3 from $src" "$src.mp3" "mp3" || bad "mp3 from $src"
done

# an HLS playlist over http, with the fix-up yt-dlp adds for AAC in MPEG-TS
HTTP_PORT=$(free_port)
python3 -m http.server "$HTTP_PORT" --bind 127.0.0.1 >/dev/null 2>&1 &
SERVERS+=($!)
wait_port "$HTTP_PORT"
run -i "http://127.0.0.1:$HTTP_PORT/index.m3u8" -c copy -bsf:a aac_adtstoasc file:hls.mp4 && check "hls over http into mp4" hls.mp4 "h264,aac" || bad "hls over http"
# a part of a video over http (--download-sections)
run -ss 1 -t 2 -i "http://127.0.0.1:$HTTP_PORT/merged.mp4" -c copy file:cut.mp4 && check "a part of a video over http" cut.mp4 "h264,aac" || bad "part over http"

# https, through mbedTLS
openssl req -x509 -newkey rsa:2048 -nodes -keyout key.pem -out cert.pem -days 2 -subj "/CN=localhost" -addext "subjectAltName=IP:127.0.0.1" >/dev/null 2>&1
cat > https.py <<'PY'
import http.server, ssl, sys
server = http.server.HTTPServer(("127.0.0.1", int(sys.argv[1])), http.server.SimpleHTTPRequestHandler)
context = ssl.SSLContext(ssl.PROTOCOL_TLS_SERVER)
context.load_cert_chain("cert.pem", "key.pem")
server.socket = context.wrap_socket(server.socket, server_side=True)
server.serve_forever()
PY
HTTPS_PORT=$(free_port)
python3 https.py "$HTTPS_PORT" >/dev/null 2>&1 &
SERVERS+=($!)
wait_port "$HTTPS_PORT"
# ffmpeg checks the certificate by default and has no CA list of its own. yt-dlp passes no
# -ca_file, so on Android the app must hand it one (--downloader-args ffmpeg_i:...).
if run -i "https://127.0.0.1:$HTTPS_PORT/merged.mp4" -c copy file:tls0.mp4 2>/dev/null; then
  bad "https without a CA file accepted an unknown certificate"
else
  ok "https without a CA file refuses an unknown certificate"
fi
run -ca_file cert.pem -i "https://127.0.0.1:$HTTPS_PORT/merged.mp4" -c copy file:tls.mp4 && check "https with -ca_file" tls.mp4 "h264,aac" || bad "https with -ca_file"
run -ca_file cert.pem -ss 1 -t 2 -i "https://127.0.0.1:$HTTPS_PORT/merged.mp4" -c copy file:tls-cut.mp4 && check "a part of a video over https" tls-cut.mp4 "h264,aac" || bad "part over https"
# HLS does not pass -ca_file on to its segments (ffmpeg's own limit), so the app sets
# SSL_CERT_FILE instead; one local patch makes ffmpeg read it (patches/)
if run -ca_file cert.pem -i "https://127.0.0.1:$HTTPS_PORT/index.m3u8" -c copy -bsf:a aac_adtstoasc file:tls-hls0.mp4 2>/dev/null; then
  ok "(note) hls over https now passes -ca_file to its segments; the patch may no longer be needed"
fi
SSL_CERT_FILE=$T/cert.pem run -i "https://127.0.0.1:$HTTPS_PORT/index.m3u8" -c copy -bsf:a aac_adtstoasc file:tls-hls.mp4 && check "hls over https with SSL_CERT_FILE" tls-hls.mp4 "h264,aac" || bad "hls over https with SSL_CERT_FILE"
SSL_CERT_FILE=$T/cert.pem run -i "https://127.0.0.1:$HTTPS_PORT/merged.mp4" -c copy file:tls-env.mp4 && check "https with SSL_CERT_FILE" tls-env.mp4 "h264,aac" || bad "https with SSL_CERT_FILE"
if SSL_CERT_FILE=$T/missing.pem run -i "https://127.0.0.1:$HTTPS_PORT/merged.mp4" -c copy file:tls-miss.mp4 2>/dev/null; then
  bad "https accepted an unknown certificate although SSL_CERT_FILE names no file"
else
  ok "https refuses when SSL_CERT_FILE names a missing file"
fi

# what must be in the build, and what must not: only the codecs Antoine reads or writes
names() { "$FF" -hide_banner "$1" | awk '$1 ~ /^[VAS][.A-Z]{5}$/ && $2 != "=" {print $2}'; }
decoders=$(names -decoders)
encoders=$(names -encoders)
for name in h264 hevc vp9 aac opus vorbis mp3 flac; do
  grep -qx "$name" <<<"$decoders" || bad "decoder $name is missing"
done
grep -qx libmp3lame <<<"$encoders" || bad "encoder libmp3lame is missing"
extra_decoders=$(grep -vxE 'h264|hevc|vp9|aac|opus|vorbis|mp3|mp3float|flac|pcm_s16le|pcm_s16be|pcm_f32le' <<<"$decoders" || true)
extra_encoders=$(grep -vxE 'libmp3lame|pcm_s16le' <<<"$encoders" || true)
[ -z "$extra_decoders" ] && ok "no decoder beyond the planned ones" || bad "unexpected decoders: $extra_decoders"
[ -z "$extra_encoders" ] && ok "no encoder beyond mp3 and wav" || bad "unexpected encoders: $extra_encoders"

[ "$failed" = 0 ] && echo "all checks passed" || { echo "some checks failed" >&2; exit 1; }

#!/usr/bin/env bash
# Puts what the spike app needs in place: the pinned yt-dlp release (checked against the SHA-256 kept here) and
# our two natives from the build container (docs/ANDROID-PLAN.md §3.2). Run from anywhere; nothing it writes is kept in git.
set -euo pipefail
here=$(cd "$(dirname "$0")" && pwd)
app=$here/app/src/main

# the release the spike results were measured with. The hash is from its SHA2-256SUMS, kept here so a swapped
# file and sums pair on the server is still refused. Change both together, on purpose.
version=2026.12.06
want=72dc239eb5d7706361f166198753981d5353ef2d44672d0a5034a57ce595b26d

mkdir -p "$app/assets"
# download outside the repo first: on this Windows machine curl failed writing straight into the folder
tmp=$(mktemp -d)
trap 'rm -rf "$tmp"' EXIT
curl -fsSL -o "$tmp/yt-dlp" "https://github.com/yt-dlp/yt-dlp/releases/download/$version/yt-dlp"
got=$(sha256sum "$tmp/yt-dlp" | cut -d' ' -f1)
[ "$want" = "$got" ] || { echo "yt-dlp $version checksum mismatch: want '$want', got '$got'" >&2; exit 1; }
cp "$tmp/yt-dlp" "$app/assets/yt-dlp"
echo "yt-dlp $version $got"

# natives built by android/tools/scripts/build-all.sh, in the antoine-natives container
for abi in arm64-v8a x86_64; do
  mkdir -p "$app/jniLibs/$abi"
  for lib in libffmpeg.so libqjs.so; do
    # the container path must not be converted, the host path is relative so it needs no conversion
    (cd "$app/jniLibs/$abi" && MSYS_NO_PATHCONV=1 docker cp "antoine-natives:/out/$abi/$lib" "$lib")
  done
done
ls -l "$app"/jniLibs/*/

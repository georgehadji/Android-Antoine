#!/usr/bin/env bash
# Puts what the spike app needs in place: the yt-dlp release (SHA-256 checked) and our two
# natives from the build container (docs/ANDROID-PLAN.md §3.2). Run from anywhere; nothing it writes is kept in git.
set -euo pipefail
here=$(cd "$(dirname "$0")" && pwd)
app=$here/app/src/main

mkdir -p "$app/assets"
base=https://github.com/yt-dlp/yt-dlp/releases/latest/download
# download outside the repo first: on this Windows machine curl failed writing straight into the folder
tmp=$(mktemp -d)
trap 'rm -rf "$tmp"' EXIT
curl -fsSL -o "$tmp/yt-dlp" "$base/yt-dlp"
curl -fsSL -o "$tmp/SHA2-256SUMS" "$base/SHA2-256SUMS"
want=$(awk '$2 == "yt-dlp" || $2 == "*yt-dlp" {print $1}' "$tmp/SHA2-256SUMS")
got=$(sha256sum "$tmp/yt-dlp" | cut -d' ' -f1)
[ -n "$want" ] && [ "$want" = "$got" ] || { echo "yt-dlp checksum mismatch: want '$want', got '$got'" >&2; exit 1; }
cp "$tmp/yt-dlp" "$app/assets/yt-dlp"
echo "yt-dlp $got"

# natives built by android/tools/scripts/build-all.sh, in the antoine-natives container
for abi in arm64-v8a x86_64; do
  mkdir -p "$app/jniLibs/$abi"
  for lib in libffmpeg.so libqjs.so; do
    # the container path must not be converted, the host path is relative so it needs no conversion
    (cd "$app/jniLibs/$abi" && MSYS_NO_PATHCONV=1 docker cp "antoine-natives:/out/$abi/$lib" "$lib")
  done
done
ls -l "$app"/jniLibs/*/

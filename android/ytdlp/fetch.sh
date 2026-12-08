#!/usr/bin/env bash
# Puts the pinned yt-dlp release in the module's assets, checked against the SHA-256 kept here. The app bundles it;
# the bridge's tests import from it. Nothing it writes is kept in git. Run from anywhere.
set -euo pipefail
here=$(cd "$(dirname "$0")" && pwd)

# change both together, on purpose. The hash is from the release's SHA2-256SUMS, kept here so a swapped file and
# sums pair on the server is still refused.
version=2026.12.06
want=72dc239eb5d7706361f166198753981d5353ef2d44672d0a5034a57ce595b26d

mkdir -p "$here/src/main/assets"
tmp=$(mktemp -d)
trap 'rm -rf "$tmp"' EXIT
curl -fsSL -o "$tmp/yt-dlp" "https://github.com/yt-dlp/yt-dlp/releases/download/$version/yt-dlp"
got=$(sha256sum "$tmp/yt-dlp" | cut -d' ' -f1)
[ "$want" = "$got" ] || { echo "yt-dlp $version checksum mismatch: want '$want', got '$got'" >&2; exit 1; }
cp "$tmp/yt-dlp" "$here/src/main/assets/yt-dlp"
echo "yt-dlp $version $got"

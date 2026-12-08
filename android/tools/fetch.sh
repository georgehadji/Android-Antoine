#!/usr/bin/env bash
# Puts the natives in src/main/jniLibs and refuses any file whose SHA-256 is not the one pinned in SHA256SUMS.
# Nothing it writes is kept in git. For now the files come from the antoine-natives build container (README.md);
# once android-natives.yml has published a release, this downloads that release's assets instead.
set -euo pipefail
here=$(cd "$(dirname "$0")" && pwd)
libs=$here/src/main/jniLibs

for abi in arm64-v8a x86_64; do
  mkdir -p "$libs/$abi"
  for lib in libffmpeg.so libqjs.so; do
    # the container path must not be converted, the host path is relative so it needs no conversion
    (cd "$libs/$abi" && MSYS_NO_PATHCONV=1 docker cp "antoine-natives:/out/$abi/$lib" "$lib")
  done
done
# a file that fails the check is deleted, so a build never packs it
(cd "$libs" && sha256sum -c "$here/SHA256SUMS") || { rm -rf "$libs"; echo "natives checksum mismatch" >&2; exit 1; }

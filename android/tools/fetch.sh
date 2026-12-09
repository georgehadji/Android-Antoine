#!/usr/bin/env bash
# Puts the natives in src/main/jniLibs and refuses any file whose SHA-256 is not the one pinned in SHA256SUMS.
# Nothing it writes is kept in git. By default the files come from the android-natives release named below, which
# android-natives.yml built and published. `fetch.sh --container` copies them from a local antoine-natives build
# container instead (README.md), for work on the natives themselves.
set -euo pipefail
here=$(cd "$(dirname "$0")" && pwd)
libs=$here/src/main/jniLibs

# change it together with SHA256SUMS, on purpose
tag=android-natives-v1
base=https://github.com/georgehadji/Android-Antoine/releases/download/$tag

for abi in arm64-v8a x86_64; do
  mkdir -p "$libs/$abi"
  for lib in libffmpeg libqjs; do
    if [ "${1:-}" = --container ]; then
      # the container path must not be converted, the host path is relative so it needs no conversion
      (cd "$libs/$abi" && MSYS_NO_PATHCONV=1 docker cp "antoine-natives:/out/$abi/$lib.so" "$lib.so")
    else
      curl -fsSL -o "$libs/$abi/$lib.so" "$base/$lib-$abi.so"
    fi
  done
done
# a file that fails the check is deleted, so a build never packs it
(cd "$libs" && sha256sum -c "$here/SHA256SUMS") || { rm -rf "$libs"; echo "natives checksum mismatch" >&2; exit 1; }

# Native builds

Builds the two executables the Android app ships, as `libffmpeg.so` and `libqjs.so`
(see `docs/ANDROID-PLAN.md`, §3.2):

- a trimmed LGPL ffmpeg 9.1, with LAME (mp3) and mbedTLS (https);
- QuickJS-NG, which yt-dlp runs to solve YouTube's JavaScript challenges.

Both are built with NDK r28c for `arm64-v8a` and `x86_64`, with the hardening flags in
`scripts/lib.sh`. Every source is pinned by hash or commit in `scripts/versions.sh`.
Nothing built is kept in git: `.github/workflows/android-natives.yml` builds the files and
publishes them as release assets with SHA-256 sums.

## Build on Linux

```sh
sudo apt-get install build-essential cmake nasm curl xz-utils bzip2 unzip git patch zlib1g-dev
scripts/build-all.sh                 # both ABIs; or: scripts/build-all.sh arm64-v8a
```

The NDK (about 700 MB) is downloaded once into `.cache/`. The result is in `out/<abi>/`.
For files that match the CI build bit for bit, build at the CI's folders (`CACHE=/cache WORK=/work OUT=/out`)
and with the same toolchain: the CI image is pinned by digest in the workflow, but its apt packages
(gcc, cmake, nasm) are not, and the CI log prints their versions. The same sources with other
versions can give other bytes.

The docker command keeps the NDK in a named volume (`antoine-natives-cache`) and writes the
result to `android/tools/out/`, on the host.

On Windows, run it in WSL or a Linux container, for example:

```sh
docker run --rm -v "$PWD:/repo" -v "$PWD/android/tools/out:/out" -v antoine-natives-cache:/cache \
  -e CACHE=/cache -e WORK=/work -e OUT=/out ubuntu:24.04 bash -c \
  'apt-get update && apt-get install -y build-essential cmake nasm curl xz-utils bzip2 unzip git patch zlib1g-dev ca-certificates file && /repo/android/tools/scripts/build-all.sh'
```

## Scripts

| Script | Does |
|---|---|
| `build-qjs.sh <abi>` | QuickJS-NG |
| `build-ffmpeg.sh <abi>` | LAME, mbedTLS, then ffmpeg (with `patches/ffmpeg-ca-from-env.patch`) |
| `build-all.sh [abi...]` | both of the above, `check.sh`, and `out/SHA256SUMS` |
| `check.sh <abi>...` | fails on a file that is not PIE, has no RELRO or BIND_NOW, has no stack protector, has a segment not aligned to 16 KB, or needs a library outside Android |
| `test-host.sh` | runs the jobs yt-dlp gives ffmpeg (merge, mp3, HLS, a part over http and https) against `out/host/libffmpeg.so`; run `build-ffmpeg.sh host` first. Needs ffmpeg, python3 and openssl to make test files. |
| `ffmpeg-components.sh` | the list of what ffmpeg keeps |

`<abi>` is `arm64-v8a`, `x86_64`, or (for the first two scripts) `host`, a Linux build of the same sources for testing.

## What is not tested here

The host test runs the same sources and component list on Linux. It does not prove that
the Android files run: that needs a phone or an emulator (plan, step 2's last check).

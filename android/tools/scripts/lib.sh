# shellcheck shell=bash disable=SC2034
# Shared by the build scripts: pinned downloads, the NDK, the compiler flags.
# Source it; do not run it.
set -euo pipefail

TOOLS=$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)
# shellcheck source=versions.sh
. "$TOOLS/scripts/versions.sh"

CACHE=${CACHE:-$TOOLS/.cache} # downloads: kept between builds
WORK=${WORK:-$TOOLS/.work}    # build trees: thrown away
OUT=${OUT:-$TOOLS/out}        # the finished files
JOBS=${JOBS:-$(nproc)}
# one date in every file the build stamps, so two builds of the same sources match
export SOURCE_DATE_EPOCH=${SOURCE_DATE_EPOCH:-1767225600}
export TZ=UTC LC_ALL=C

die() { echo "error: $*" >&2; exit 1; }

# fetch NAME URL SHA256: download once, and refuse anything whose hash differs.
fetch() {
  local file=$CACHE/$1
  mkdir -p "$CACHE"
  [ -f "$file" ] || { curl -fsSL --retry 3 -o "$file.part" "$2" && mv "$file.part" "$file"; }
  if ! echo "$3  $file" | sha256sum -c --quiet -; then
    rm -f "$file"
    die "$1 does not match its pinned hash"
  fi
}

# unpack NAME DIR: a tarball into a fresh DIR, without its top folder.
unpack() {
  rm -rf "$2"
  mkdir -p "$2"
  tar -xf "$CACHE/$1" -C "$2" --strip-components=1
}

install_ndk() {
  NDK=$CACHE/ndk-$NDK_VERSION/android-ndk-$NDK_VERSION
  if [ ! -d "$NDK" ]; then
    fetch "ndk-$NDK_VERSION.zip" "$NDK_URL" "$NDK_SHA256"
    # unzip into a temporary folder and move it in one step: a stopped unzip must not
    # leave a half-filled folder that the next run takes for an installed NDK
    local tmp=$CACHE/ndk-$NDK_VERSION.tmp
    rm -r "$tmp" 2>/dev/null || true
    mkdir -p "$tmp"
    unzip -q "$CACHE/ndk-$NDK_VERSION.zip" -d "$tmp"
    mkdir -p "$CACHE/ndk-$NDK_VERSION"
    mv "$tmp/android-ndk-$NDK_VERSION" "$NDK"
    rm -r "$tmp"
  fi
}

# setup_target ABI: arm64-v8a, x86_64, or host (a Linux build to test the same sources).
setup_target() {
  ABI=$1
  # hardening for every native file: stack protector, fortified libc calls,
  # position-independent code, read-only relocations, 16 KB page alignment
  CFLAGS="-O2 -fPIE -fstack-protector-strong -D_FORTIFY_SOURCE=2 -ffunction-sections -fdata-sections -ffile-prefix-map=$WORK=."
  LDFLAGS="-pie -Wl,-z,relro,-z,now,-z,noexecstack -Wl,-z,max-page-size=16384 -Wl,--gc-sections -Wl,--build-id=none"
  case $ABI in
    arm64-v8a) TRIPLE=aarch64-linux-android FF_ARCH=aarch64 ;;
    x86_64) TRIPLE=x86_64-linux-android FF_ARCH=x86_64 ;;
    host) TRIPLE='' FF_ARCH='' ;;
    *) die "unknown ABI: $ABI (use arm64-v8a, x86_64 or host)" ;;
  esac
  if [ "$ABI" = host ]; then
    CC=gcc CXX=g++ AR=ar RANLIB=ranlib STRIP=strip NM=nm READELF=readelf
  else
    install_ndk
    BIN=$NDK/toolchains/llvm/prebuilt/linux-x86_64/bin
    CC=$BIN/$TRIPLE$API-clang CXX=$BIN/$TRIPLE$API-clang++
    AR=$BIN/llvm-ar RANLIB=$BIN/llvm-ranlib STRIP=$BIN/llvm-strip NM=$BIN/llvm-nm READELF=$BIN/llvm-readelf
  fi
  BUILD=$WORK/$ABI
  PREFIX=$BUILD/prefix
  mkdir -p "$BUILD" "$PREFIX" "$OUT/$ABI"
}

# cmake_target_args: the arguments that make CMake build for the chosen ABI.
cmake_target_args() {
  if [ "$ABI" != host ]; then
    echo "-DCMAKE_TOOLCHAIN_FILE=$NDK/build/cmake/android.toolchain.cmake -DANDROID_ABI=$ABI -DANDROID_PLATFORM=android-$API"
  fi
}

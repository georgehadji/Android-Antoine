# shellcheck shell=bash disable=SC2034
# Every source the native builds use, pinned. A bump is a reviewed change.
# The trust is the hash (or the commit): a download that does not match stops the build.
# Where the first download was checked against upstream, it says so beside the hash:
#   NDK: sha256 as pinned here, sha1 matches Google's published value.
#   ffmpeg: gpg signature good for key FCF986EA15E6E293A5644F10B4322F04D67658D8 (ffmpeg.org/ffmpeg-devel.asc).
#   mbedTLS: equals the release's own mbedtls-3.6.8-sha256sum.txt (a checksum, not a signature).
#   LAME: no signature or checksum found at upstream; the hash is trust on first use.
# A bump must repeat these checks.

NDK_VERSION=r28c
NDK_URL=https://dl.google.com/android/repository/android-ndk-r28c-linux.zip
NDK_SHA256=dfb20d396df28ca02a8c708314b814a4d961dc9074f9a161932746f815aa552f

# Android 10: the app's minSdk.
API=29

QJS_VERSION=v0.18.0
QJS_REPO=https://github.com/quickjs-ng/quickjs.git
QJS_COMMIT=d7215b0ad3fc2c562e8317fd9bca058fd4863804

FFMPEG_VERSION=9.1
FFMPEG_URL=https://ffmpeg.org/releases/ffmpeg-9.1.tar.xz
FFMPEG_SHA256=1a4d394ae63d190a526cd052eb4415c156b5c5e2df37efab41a7de0b8fde2433

LAME_VERSION=3.101
LAME_URL=https://downloads.sourceforge.net/project/lame/lame/3.101/lame-3.101.tar.gz
LAME_SHA256=7578af6eebd578b2bd64e468fac4ae1f03670a7e028166e67f855674b9b6aeac

# 3.6 is the long-term-support line; ffmpeg's TLS code is written against it.
MBEDTLS_VERSION=3.6.8
MBEDTLS_URL=https://github.com/Mbed-TLS/mbedtls/releases/download/mbedtls-3.6.8/mbedtls-3.6.8.tar.bz2
MBEDTLS_SHA256=bc54b818e87f49c0b3281dd85d24adaede0e63b4e822e3fbd49c005a38b9595b

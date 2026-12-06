#!/usr/bin/env bash
# The trimmed LGPL ffmpeg, as out/<abi>/libffmpeg.so (see build-qjs.sh for the name).
# Builds LAME (mp3 encoder) and mbedTLS (https) first, as static libraries.
. "$(dirname "$0")/lib.sh"
. "$(dirname "$0")/ffmpeg-components.sh"
setup_target "${1:?usage: build-ffmpeg.sh arm64-v8a|x86_64|host}"

build_lame() {
  fetch "lame-$LAME_VERSION.tar.gz" "$LAME_URL" "$LAME_SHA256"
  unpack "lame-$LAME_VERSION.tar.gz" "$BUILD/lame"
  cd "$BUILD/lame"
  local host=()
  [ "$ABI" = host ] || host=("--host=$TRIPLE")
  ./configure "${host[@]}" --prefix="$PREFIX" --disable-shared --enable-static --with-pic \
    --disable-frontend --disable-decoder --disable-gtktest --disable-analyzer-hooks \
    CC="$CC" AR="$AR" RANLIB="$RANLIB" CFLAGS="$CFLAGS" LDFLAGS="$LDFLAGS"
  make -j "$JOBS" install
}

build_mbedtls() {
  fetch "mbedtls-$MBEDTLS_VERSION.tar.bz2" "$MBEDTLS_URL" "$MBEDTLS_SHA256"
  unpack "mbedtls-$MBEDTLS_VERSION.tar.bz2" "$BUILD/mbedtls"
  # shellcheck disable=SC2046
  cmake -S "$BUILD/mbedtls" -B "$BUILD/mbedtls-build" -G "Unix Makefiles" $(cmake_target_args) \
    -DCMAKE_BUILD_TYPE=Release -DCMAKE_INSTALL_PREFIX="$PREFIX" -DCMAKE_C_FLAGS="$CFLAGS" \
    -DCMAKE_POSITION_INDEPENDENT_CODE=ON \
    -DENABLE_TESTING=OFF -DENABLE_PROGRAMS=OFF -DGEN_FILES=OFF \
    -DUSE_SHARED_MBEDTLS_LIBRARY=OFF -DUSE_STATIC_MBEDTLS_LIBRARY=ON
  cmake --build "$BUILD/mbedtls-build" -j "$JOBS" --target install
}

build_ffmpeg() {
  fetch "ffmpeg-$FFMPEG_VERSION.tar.xz" "$FFMPEG_URL" "$FFMPEG_SHA256"
  unpack "ffmpeg-$FFMPEG_VERSION.tar.xz" "$BUILD/ffmpeg"
  cd "$BUILD/ffmpeg"
  # the one local change: see the patch file for what and why
  patch -p1 --no-backup-if-mismatch < "$TOOLS/patches/ffmpeg-ca-from-env.patch" || die "the ffmpeg patch does not apply"
  local cross=()
  if [ "$ABI" != host ]; then
    cross=(--enable-cross-compile --target-os=android "--arch=$FF_ARCH" "--cxx=$CXX" "--strip=$STRIP" "--nm=$NM")
  fi
  # mbedTLS is Apache-2.0, which LGPL version 3 allows: --enable-version3, and still no GPL part.
  ./configure "${cross[@]}" --prefix="$PREFIX" "--cc=$CC" "--ar=$AR" "--ranlib=$RANLIB" \
    --pkg-config=false --disable-autodetect --disable-debug --disable-doc \
    --disable-shared --enable-static --enable-pic --enable-small \
    --disable-ffplay --disable-ffprobe --disable-avdevice \
    "${FF_COMPONENTS[@]}" \
    --enable-version3 --enable-network --enable-zlib --enable-libmp3lame --enable-mbedtls \
    "--extra-cflags=$CFLAGS -I$PREFIX/include" "--extra-ldflags=$LDFLAGS -L$PREFIX/lib" \
    --extra-libs="-lmbedx509 -lmbedcrypto" \
    || { tail -30 ffbuild/config.log >&2; die "ffmpeg configure failed"; }
  make -j "$JOBS" ffmpeg
}

build_lame
build_mbedtls
build_ffmpeg
# the configure line is part of the LGPL notice the app's About screen shows
sed -n 's/^#define FFMPEG_CONFIGURATION "\(.*\)"$/\1/p' "$BUILD/ffmpeg/config.h" > "$OUT/$ABI/ffmpeg-configuration.txt"
cp "$BUILD/ffmpeg/ffmpeg" "$OUT/$ABI/libffmpeg.so"
"$STRIP" --strip-unneeded "$OUT/$ABI/libffmpeg.so"
echo "built $OUT/$ABI/libffmpeg.so"

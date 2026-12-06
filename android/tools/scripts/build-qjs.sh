#!/usr/bin/env bash
# QuickJS-NG's command-line runner, as out/<abi>/libqjs.so (an executable: Android only
# lets an app run files that sit in its native-library folder, and they must be named lib*.so).
# yt-dlp runs it to solve YouTube's JavaScript challenges.
. "$(dirname "$0")/lib.sh"
setup_target "${1:?usage: build-qjs.sh arm64-v8a|x86_64|host}"

src=$BUILD/quickjs
rm -rf "$src"
mkdir -p "$src"
git -C "$src" init -q
git -C "$src" fetch -q --depth 1 "$QJS_REPO" "$QJS_COMMIT"
git -C "$src" checkout -q FETCH_HEAD
[ "$(git -C "$src" rev-parse HEAD)" = "$QJS_COMMIT" ] || die "QuickJS-NG is not at the pinned commit"

# shellcheck disable=SC2046
cmake -S "$src" -B "$BUILD/qjs-build" -G "Unix Makefiles" $(cmake_target_args) \
  -DCMAKE_BUILD_TYPE=Release -DCMAKE_C_FLAGS="$CFLAGS" -DCMAKE_EXE_LINKER_FLAGS="$LDFLAGS" \
  -DCMAKE_POSITION_INDEPENDENT_CODE=ON
cmake --build "$BUILD/qjs-build" --target qjs_exe -j "$JOBS"

exe=$(find "$BUILD/qjs-build" -maxdepth 1 -type f -name qjs | head -1)
[ -n "$exe" ] || die "the qjs executable was not built"
cp "$exe" "$OUT/$ABI/libqjs.so"
"$STRIP" --strip-unneeded "$OUT/$ABI/libqjs.so"
echo "built $OUT/$ABI/libqjs.so"

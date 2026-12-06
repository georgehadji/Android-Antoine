#!/usr/bin/env bash
# Checks that the finished Android files have the protections the plan asks for.
# Usage: check.sh arm64-v8a [x86_64 ...]   (reads out/<abi>/libffmpeg.so and libqjs.so)
. "$(dirname "$0")/lib.sh"
[ $# -ge 1 ] || die "usage: check.sh arm64-v8a|x86_64 ..."
failed=0

# the only libraries a native file may ask the phone for: they are all part of Android itself
ALLOWED_LIBS='libc\.so|libm\.so|libdl\.so|libz\.so'

check_file() {
  local file=$1 name
  name=$(basename "$(dirname "$file")")/$(basename "$file")
  [ -f "$file" ] || { echo "FAIL $name: not built" >&2; failed=1; return; }
  local header program dynamic syms problems=()
  header=$("$READELF" -h "$file")
  program=$("$READELF" -lW "$file")
  dynamic=$("$READELF" -dW "$file")
  syms=$("$READELF" --dyn-syms -W "$file")

  grep -q 'Type:.*DYN' <<<"$header" || problems+=("not position-independent (PIE)")
  grep -q 'GNU_RELRO' <<<"$program" || problems+=("no RELRO segment")
  grep -qE 'BIND_NOW|\(FLAGS_1\).*NOW' <<<"$dynamic" || problems+=("lazy binding (no BIND_NOW)")
  grep -E 'GNU_STACK' <<<"$program" | grep -q 'RWE' && problems+=("executable stack")
  grep -q 'TEXTREL' <<<"$dynamic" && problems+=("text relocations")
  grep -q '__stack_chk_fail' <<<"$syms" || problems+=("no stack protector")
  # _FORTIFY_SOURCE: fortified libc calls show up as imports such as __memcpy_chk, __strlen_chk
  grep -E '__[a-z0-9_]+_chk' <<<"$syms" | grep -qv '__stack_chk' || problems+=("no fortified libc calls (_FORTIFY_SOURCE not applied)")
  # every loadable segment aligned to 16 KB, for phones with 16 KB pages
  local aligns
  aligns=$(awk '$1 == "LOAD" {print $NF}' <<<"$program")
  [ -n "$aligns" ] || problems+=("no LOAD segments found in readelf output")
  while read -r align; do
    [ -z "$align" ] || [ $((align)) -ge 16384 ] || problems+=("LOAD segment aligned to $align, not 16384")
  done <<<"$aligns"
  # shellcheck disable=SC2155
  local extra=$(sed -n 's/.*(NEEDED).*\[\(.*\)\]/\1/p' <<<"$dynamic" | grep -vxE "$ALLOWED_LIBS" || true)
  [ -z "$extra" ] || problems+=("asks for libraries outside Android: $(tr '\n' ' ' <<<"$extra")")

  if [ ${#problems[@]} -eq 0 ]; then
    printf 'ok   %-24s %9d bytes\n' "$name" "$(stat -c %s "$file")"
  else
    printf 'FAIL %s\n' "$name" >&2
    printf '       %s\n' "${problems[@]}" >&2
    failed=1
  fi
}

for abi in "$@"; do
  setup_target "$abi"
  check_file "$OUT/$abi/libffmpeg.so"
  check_file "$OUT/$abi/libqjs.so"
done
[ "$failed" = 0 ] || exit 1

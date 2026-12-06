#!/usr/bin/env bash
# Builds, checks and sums everything for the given ABIs (default: both phone ABIs).
# Result: out/<abi>/libffmpeg.so, libqjs.so, ffmpeg-configuration.txt, and out/SHA256SUMS.
# For bit-for-bit repeatable files build at fixed paths, as the workflow does: CACHE=/cache WORK=/work.
. "$(dirname "$0")/lib.sh"
here=$(dirname "$0")
abis=("$@")
[ ${#abis[@]} -gt 0 ] || abis=(arm64-v8a x86_64)

for abi in "${abis[@]}"; do
  bash "$here/build-qjs.sh" "$abi"
  bash "$here/build-ffmpeg.sh" "$abi"
done
bash "$here/check.sh" "${abis[@]}"
# only the ABIs built now, not whatever else is left in OUT (an old ABI, the host test build)
sums=()
for abi in "${abis[@]}"; do sums+=("$abi/libffmpeg.so" "$abi/libqjs.so"); done
(cd "$OUT" && sha256sum -- "${sums[@]}" > SHA256SUMS && cat SHA256SUMS)

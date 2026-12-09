#!/usr/bin/env bash
# Prints each APK's size and fails when one is over the budget (docs/ANDROID-PLAN.md §7.5): IzzyOnDroid's 30 MB.
set -euo pipefail
budget=30000000
over=0
for apk in "$@"; do
  size=$(stat -c %s "$apk")
  echo "$(basename "$apk") $size bytes"
  if [ "$size" -gt "$budget" ]; then
    echo "::error::$(basename "$apk") is $size bytes, over the $budget-byte budget"
    over=1
  fi
done
exit "$over"

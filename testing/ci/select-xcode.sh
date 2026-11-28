#!/usr/bin/env bash
# Selects the newest stable Xcode installed on the runner (Kotlin/Native needs a recent one).
set -euo pipefail
newest="$(ls -d /Applications/Xcode_*.app 2>/dev/null | grep -viE 'beta|rc' | sort -V | tail -1 || true)"
if [[ -n "$newest" ]]; then
  sudo xcode-select -s "$newest/Contents/Developer"
fi
xcodebuild -version

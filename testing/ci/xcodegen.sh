#!/usr/bin/env bash
# Installs a pinned XcodeGen release (checksum-verified) and generates app/ios/Kira.xcodeproj.
set -euo pipefail
version="2.46.0"
sha256="4d9e34b62172d645eed6457cac13fc222569974098ef4ee9c3368bedf0196806"
dest="${RUNNER_TEMP:-/tmp}/xcodegen-$version"
if [[ ! -x "$dest/xcodegen/bin/xcodegen" ]]; then
  mkdir -p "$dest"
  curl -fsSL -o "$dest/xcodegen.zip" "https://github.com/yonaskolb/XcodeGen/releases/download/$version/xcodegen.zip"
  echo "$sha256  $dest/xcodegen.zip" | shasum -a 256 -c -
  unzip -q -o "$dest/xcodegen.zip" -d "$dest"
fi
"$dest/xcodegen/bin/xcodegen" generate --spec app/ios/project.yml --project app/ios

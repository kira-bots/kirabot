#!/usr/bin/env bash
# Launches the Compose Desktop distributable in the background for a ui-test-actions session.
set -euo pipefail
target="$1"
root=app/desktop/build/compose/binaries/main/app
log="${RUNNER_TEMP:-/tmp}/kira-desktop.log"
case "$target" in
  macos) open -a "$PWD/$root/Kira.app" ;;
  linux) nohup "$root/Kira/bin/Kira" >"$log" 2>&1 & ;;
  windows) nohup "$root/Kira/Kira.exe" >"$log" 2>&1 & ;;
  *) echo "unknown target $target" >&2; exit 2 ;;
esac
sleep 8

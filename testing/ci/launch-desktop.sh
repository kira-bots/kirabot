#!/usr/bin/env bash
# Launches the Compose Desktop distributable in the background for a ui-test-actions session.
set -euo pipefail
target="$1"
root=app/desktop/build/compose/binaries/main/app
log="${RUNNER_TEMP:-/tmp}/kira-desktop.log"
export KIRA_UITEST_SEED="${KIRA_UITEST_SEED:-1}"
case "$target" in
  macos)
    open -a "$PWD/$root/Kira.app" --env KIRA_UITEST_SEED=1
    sleep 4
    # Dismiss macOS Sequoia's local-network permission prompt for Python if present so screenshots stay unobstructed.
    osascript -e 'tell application "System Events" to if exists process "UserNotificationCenter" then tell process "UserNotificationCenter" to repeat with w in windows
      try
        click button "Allow" of w
      end try
    end repeat' 2>/dev/null || true
    open -a "$PWD/$root/Kira.app"
    sleep 4
    ;;
  linux)
    nohup "$root/Kira/bin/Kira" >"$log" 2>&1 &
    sleep 8
    ;;
  windows)
    nohup "$root/Kira/Kira.exe" >"$log" 2>&1 &
    sleep 8
    ;;
  *) echo "unknown target $target" >&2; exit 2 ;;
esac

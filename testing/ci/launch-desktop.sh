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
    sleep 8
    ;;
  linux)
    nohup dbus-run-session -- bash -c '
      set -euo pipefail
      printf %s ci-only-keyring | gnome-keyring-daemon --unlock --components=secrets >/dev/null
      exec "$1"
    ' _ "$root/Kira/bin/Kira" >"$log" 2>&1 &
    sleep 8
    ;;
  windows)
    nohup "$root/Kira/Kira.exe" >"$log" 2>&1 &
    sleep 8
    ;;
  *) echo "unknown target $target" >&2; exit 2 ;;
esac

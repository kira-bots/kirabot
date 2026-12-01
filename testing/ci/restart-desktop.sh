#!/usr/bin/env bash
# Restarts Kira for a workflow step. The harness runs this as an allowlisted desktop app (app.launch with ID
# kira-restart), because Kira itself was started by launch-desktop.sh and the harness can only stop what it started.
# Asks Kira to quit, waits for the process to end, forces it after 10 s, then starts it again. The log says which
# stop it took: closing the window keeps Kira in the tray, so on Windows the graceful request may not end it.
set -uo pipefail
# The harness starts this with an absolute bash path; make sure the Unix tools come first (Git Bash on Windows).
export PATH="/usr/bin:/bin:$PATH"
target="$1"
log="${RUNNER_TEMP:-/tmp}/kira-desktop.log.restart"
pidfile="${RUNNER_TEMP:-/tmp}/kira-desktop.pid"
say() { echo "$(date -u +%H:%M:%S) $*" >>"$log"; }
# One "PID name" line per Kira process, or "(none)": the workflow reads the PIDs back from the log.
processes() {
  local found
  case "$target" in
    windows) found=$(tasklist //FI "IMAGENAME eq Kira.exe" //NH 2>/dev/null | awk '/Kira.exe/ {print $2, $1}') ;;
    *) found=$(pgrep -fl 'Kira.app/Contents/MacOS|/bin/Kira' 2>/dev/null) ;;
  esac
  echo "${found:-(none)}" >>"$log"
}
running() {
  case "$target" in
    macos) pgrep -f 'Kira.app/Contents/MacOS' >/dev/null ;;
    linux) [[ -f "$pidfile" ]] && kill -0 "$(cat "$pidfile")" 2>/dev/null ;;
    windows) tasklist //FI "IMAGENAME eq Kira.exe" 2>/dev/null | grep -qi 'Kira.exe' ;;
  esac
}
wait_gone() {
  for _ in $(seq 1 "$1"); do running || return 0; sleep 1; done
  return 1
}
say "restart requested on $target; Kira processes now:"
processes
case "$target" in
  macos) osascript -e 'tell application "Kira" to quit' >>"$log" 2>&1 || true ;;
  linux) kill -TERM "$(cat "$pidfile")" 2>>"$log" || true ;;
  windows) taskkill //IM Kira.exe >>"$log" 2>&1 || true ;;
esac
if wait_gone 10; then
  say "stopped gracefully"
else
  say "still running after 10 s; forcing it"
  case "$target" in
    macos) pkill -9 -f 'Kira.app/Contents/MacOS' || true ;;
    linux) kill -KILL "$(cat "$pidfile")" 2>/dev/null || true ;;
    windows) taskkill //F //IM Kira.exe >>"$log" 2>&1 || true ;;
  esac
  if wait_gone 10; then
    say "stopped by force"
  else
    say "Kira would not stop"
    exit 1
  fi
fi
say "Kira processes after the stop:"
processes
if KIRA_START_QUICK=1 testing/ci/start-desktop-app.sh "$target" >>"$log" 2>&1; then
  say "started again; Kira processes now:"
  processes
else
  say "start failed"
  exit 1
fi

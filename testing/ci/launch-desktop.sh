#!/usr/bin/env bash
# Launches the Compose Desktop distributable in the background for a ui-test-actions session.
set -euo pipefail
target="$1"
root=app/desktop/build/compose/binaries/main/app
export KIRA_UITEST_SEED="${KIRA_UITEST_SEED:-1}"
if [[ "$target" == linux ]]; then
  # The secret store needs an unlocked Secret Service. Unlock a CI-only keyring on the session bus the harness
  # reads AT-SPI from, so the ATK experiment and the encrypted store share one bus. Done once: a restart
  # (restart-desktop.sh) keeps this keyring.
  if [[ -z "${DBUS_SESSION_BUS_ADDRESS:-}" ]]; then
    eval "$(dbus-launch --sh-syntax)"
    export DBUS_SESSION_BUS_ADDRESS
  fi
  eval "$(printf %s ci-only-keyring | gnome-keyring-daemon --replace --unlock --components=secrets)"
  export GNOME_KEYRING_CONTROL 2>/dev/null || true
fi
testing/ci/start-desktop-app.sh "$target"
if [[ "$target" == linux && -x /usr/bin/python3 ]]; then
  # Issue #36 experiment: record where AT-SPI places Kira's controls next to the X11 window geometry, so a coordinate
  # click that misses can be traced to the bridge's extents. Diagnostic only; it never fails the launch.
  atspi="${RUNNER_TEMP:-/tmp}/kira-atspi"
  mkdir -p "$atspi"
  /usr/bin/python3 testing/ci/atspi-probe.py --out "$atspi/probe.json" --timeout 30 >"$atspi/probe.log" 2>&1 || true
fi
if [[ "$target" == windows ]]; then
  # UI Automation can't see Compose content (issue #36, ui-test-actions#31), so read the window the way NVDA and
  # JAWS do, through the Java Access Bridge. It runs before the session starts, while the app is idle, and the
  # workflow checks the result after the session.
  py="$(command -v python3 || command -v python)"
  jab="${RUNNER_TEMP:-/tmp}/kira-jab"
  mkdir -p "$jab"
  set +e
  "$py" testing/ci/jab-probe.py --dll "$root/Kira/runtime/bin/WindowsAccessBridge-64.dll" --out "$jab/tree.json" \
    --timeout 45 --expect Chats --expect Memory --expect Agents \
    >"$jab/probe.log" 2>&1
  echo "$?" >"$jab/exit"
  set -e
fi

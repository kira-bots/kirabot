#!/usr/bin/env bash
# Launches the Compose Desktop distributable in the background for a ui-test-actions session.
set -euo pipefail
target="$1"
root=app/desktop/build/compose/binaries/main/app
log="${RUNNER_TEMP:-/tmp}/kira-desktop.log"
export KIRA_UITEST_SEED="${KIRA_UITEST_SEED:-1}"
alive() { kill -0 "$1" 2>/dev/null; }
case "$target" in
  macos) open -a "$PWD/$root/Kira.app" --env "KIRA_UITEST_SEED=$KIRA_UITEST_SEED" ;;
  linux)
    # The secret store needs an unlocked Secret Service. Unlock a CI-only keyring on the session bus the harness
    # reads AT-SPI from, so the ATK experiment and the encrypted store share one bus.
    if [[ -z "${DBUS_SESSION_BUS_ADDRESS:-}" ]]; then
      eval "$(dbus-launch --sh-syntax)"
      export DBUS_SESSION_BUS_ADDRESS
    fi
    eval "$(printf %s ci-only-keyring | gnome-keyring-daemon --replace --unlock --components=secrets)"
    export GNOME_KEYRING_CONTROL 2>/dev/null || true
    # Compose Desktop has no Linux accessibility support (issue #36). Experiment: the distro's Java ATK Wrapper
    # bridges javax.accessibility, which Compose implements, to AT-SPI. Used only when the workflow installed it.
    # The jpackage launcher fixes java.library.path to the bundled runtime, so the JNI library is linked there.
    atk_jar=/usr/share/java/java-atk-wrapper.jar
    atk_so="$(find /usr/lib -name 'libatk-wrapper.so*' -print -quit 2>/dev/null || true)"
    pid=""
    if [[ -f "$atk_jar" && -n "$atk_so" ]]; then
      ln -sf "$atk_so" "$root/Kira/lib/runtime/lib/libatk-wrapper.so"
      JAVA_TOOL_OPTIONS="-Xbootclasspath/a:$atk_jar -Djavax.accessibility.assistive_technologies=org.GNOME.Accessibility.AtkWrapper" \
        nohup "$root/Kira/bin/Kira" >"$log.atk" 2>&1 &
      pid=$!
      sleep 8
      if alive "$pid"; then
        echo "ATK wrapper experiment: Kira is running with $atk_jar and $atk_so" >>"$log.atk"
      else
        echo "ATK wrapper experiment: Kira exited; relaunching without the wrapper" >>"$log.atk"
        pid=""
      fi
    fi
    if [[ -z "$pid" ]]; then
      nohup "$root/Kira/bin/Kira" >"$log" 2>&1 &
      pid=$!
    fi
    ;;
  windows) nohup "$root/Kira/Kira.exe" >"$log" 2>&1 & pid=$! ;;
  *) echo "unknown target $target" >&2; exit 2 ;;
esac
sleep 8
# A screenshot-only smoke flow can't tell a running app from a crashed one, so check the process (issue #36).
if [[ "$target" != macos ]] && ! alive "$pid"; then
  echo "Kira exited during launch:" >&2
  cat "$log" >&2 || true
  exit 1
fi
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

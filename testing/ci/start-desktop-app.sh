#!/usr/bin/env bash
# Starts the Compose Desktop distributable in the background and returns. Used by launch-desktop.sh for the first
# start and by restart-desktop.sh, which a workflow runs through the harness's app.launch to restart Kira.
# Linux expects the Secret Service to be unlocked already (launch-desktop.sh does that once).
set -euo pipefail
target="$1"
root=app/desktop/build/compose/binaries/main/app
log="${RUNNER_TEMP:-/tmp}/kira-desktop.log"
pidfile="${RUNNER_TEMP:-/tmp}/kira-desktop.pid"
export KIRA_UITEST_SEED="${KIRA_UITEST_SEED:-1}"
alive() { kill -0 "$1" 2>/dev/null; }
pid=""
case "$target" in
  macos) open -a "$PWD/$root/Kira.app" --env "KIRA_UITEST_SEED=$KIRA_UITEST_SEED" ;;
  linux)
    # Compose Desktop has no Linux accessibility support (issue #36). Experiment: the distro's Java ATK Wrapper
    # bridges javax.accessibility, which Compose implements, to AT-SPI. Used only when the workflow installed it.
    # The jpackage launcher fixes java.library.path to the bundled runtime, so the JNI library is linked there.
    atk_jar=/usr/share/java/java-atk-wrapper.jar
    atk_so="$(find /usr/lib -name 'libatk-wrapper.so*' -print -quit 2>/dev/null || true)"
    if [[ -f "$atk_jar" && -n "$atk_so" ]]; then
      ln -sf "$atk_so" "$root/Kira/lib/runtime/lib/libatk-wrapper.so"
      JAVA_TOOL_OPTIONS="-Xbootclasspath/a:$atk_jar -Djavax.accessibility.assistive_technologies=org.GNOME.Accessibility.AtkWrapper" \
        nohup "$root/Kira/bin/Kira" >>"$log.atk" 2>&1 &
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
      nohup "$root/Kira/bin/Kira" >>"$log" 2>&1 &
      pid=$!
    fi
    ;;
  windows) nohup "$root/Kira/Kira.exe" >>"$log" 2>&1 & pid=$! ;;
  *) echo "unknown target $target" >&2; exit 2 ;;
esac
[[ -n "$pid" ]] && echo "$pid" >"$pidfile"
sleep 8
# A screenshot-only smoke flow can't tell a running app from a crashed one, so check the process (issue #36).
if [[ "$target" != macos ]] && ! alive "$pid"; then
  status=0
  wait "$pid" || status=$?
  echo "Kira (pid $pid) exited during launch with status $status:" >&2
  cat "$log" "$log.atk" >&2 2>/dev/null || true
  exit 1
fi
echo "Kira is running (pid ${pid:-from open -a})"

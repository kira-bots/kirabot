#!/usr/bin/env bash
# Launches the Compose Desktop distributable in the background for a ui-test-actions session.
set -euo pipefail
target="$1"
root=app/desktop/build/compose/binaries/main/app
log="${RUNNER_TEMP:-/tmp}/kira-desktop.log"
case "$target" in
  macos) open -a "$PWD/$root/Kira.app" ;;
  linux)
    # Compose Desktop has no Linux accessibility support (issue #36). Experiment: the distro's Java ATK Wrapper
    # bridges javax.accessibility, which Compose implements, to AT-SPI. Used only when the workflow installed it.
    atk_jar=/usr/share/java/java-atk-wrapper.jar
    if [[ -f "$atk_jar" ]]; then
      atk_jni="$(dirname "$(find /usr/lib -name 'libatk-wrapper.so*' -print -quit 2>/dev/null || true)")"
      export JAVA_TOOL_OPTIONS="-Xbootclasspath/a:$atk_jar -Djava.library.path=$atk_jni -Djavax.accessibility.assistive_technologies=org.GNOME.Accessibility.AtkWrapper"
      echo "ATK wrapper: $atk_jar, JNI in $atk_jni" >"$log.atk"
    fi
    nohup "$root/Kira/bin/Kira" >"$log" 2>&1 &
    ;;
  windows) nohup "$root/Kira/Kira.exe" >"$log" 2>&1 & ;;
  *) echo "unknown target $target" >&2; exit 2 ;;
esac
sleep 8
if [[ "$target" == windows ]]; then
  # UI Automation can't see Compose content (issue #36, ui-test-actions#31), so read the window the way NVDA and
  # JAWS do, through the Java Access Bridge. It runs before the session starts, while the app is idle, and the
  # workflow checks the result after the session.
  py="$(command -v python3 || command -v python)"
  jab="${RUNNER_TEMP:-/tmp}/kira-jab"
  mkdir -p "$jab"
  set +e
  "$py" testing/ci/jab-probe.py --dll "$root/Kira/runtime/bin/WindowsAccessBridge-64.dll" --out "$jab/tree.json" \
    --timeout 45 --expect Chats --expect Memory --expect Machines --expect Send >"$jab/probe.log" 2>&1
  echo "$?" >"$jab/exit"
  set -e
fi

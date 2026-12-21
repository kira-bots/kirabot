#!/usr/bin/env bash
# Starts a headless Android emulator on a GitHub-hosted Linux runner and waits for boot (T-R1-CI-01/CI-02).
# Follows the ui-test-actions Android example (pinned v4.0.0), with a bounded boot wait.
# Usage: testing/ci/android-emulator.sh [api-level] [serial-port]
set -euo pipefail
api="${1:-36}"
port="${2:-5554}"
serial="emulator-$port"
image="system-images;android-${api};google_apis;x86_64"
sdk="${ANDROID_HOME:?ANDROID_HOME is not set}"
tools="$sdk/cmdline-tools/latest/bin"
log="${RUNNER_TEMP:-/tmp}/emulator.log"

sudo chmod a+rw /dev/kvm
yes | "$tools/sdkmanager" --licenses >/dev/null || true
if [[ ! -x "$sdk/emulator/emulator" ]]; then
  "$tools/sdkmanager" emulator >/dev/null
fi
if [[ ! -x "$sdk/platform-tools/adb" ]]; then
  "$tools/sdkmanager" platform-tools >/dev/null
fi
"$tools/sdkmanager" "$image" >/dev/null
export PATH="$sdk/platform-tools:$PATH"
echo "$sdk/platform-tools" >> "${GITHUB_PATH:-/dev/null}"
export ANDROID_USER_HOME="$HOME/.android"
export ANDROID_AVD_HOME="${RUNNER_TEMP:-/tmp}/kira-avds"
echo "ANDROID_AVD_HOME=$ANDROID_AVD_HOME" >> "${GITHUB_ENV:-/dev/null}"
mkdir -p "$ANDROID_USER_HOME" "$ANDROID_AVD_HOME"
adb start-server
echo no | "$tools/avdmanager" create avd --force --name kira-ci --package "$image" --device pixel_6 \
  --path "$ANDROID_AVD_HOME/kira-ci.avd" >/dev/null

grep -E '^Pkg\.Revision=' "$sdk/emulator/source.properties" "$sdk/system-images/android-${api}/google_apis/x86_64/source.properties" 2>/dev/null || true
free -h || true
# Disable host SwiftShader Vulkan (Subzero JIT in emulator 37.x gfxstream silently terminates qemu under
# Compose/Skia headless rendering on GitHub Actions); OpenGL ES SwiftShader remains stable across UI suites.
(
  set +e
  trap '' HUP
  "$sdk/emulator/emulator" -avd kira-ci -port "$port" -no-window -no-audio -no-snapshot -no-snapshot-save -no-boot-anim \
    -no-metrics -memory 3072 -cores 2 -gpu swiftshader_indirect -feature -Vulkan -camera-back none -camera-front none
  rc=$?
  echo "EMULATOR_EXITED rc=$rc at=$(date -u +%FT%TZ)"
) </dev/null >"$log" 2>&1 &
emulator_pid=$!

if ! timeout 420 bash -c '
  until [[ "$(adb -s "$1" shell getprop sys.boot_completed 2>/dev/null | tr -d "\r")" == 1 ]]; do
    kill -0 "$2" || exit 1
    sleep 2
  done' bash "$serial" "$emulator_pid"; then
  echo "emulator did not boot" >&2
  tail -80 "$log" >&2
  exit 1
fi

adb -s "$serial" shell input keyevent KEYCODE_WAKEUP
adb -s "$serial" shell wm dismiss-keyguard || true
for setting in window_animation_scale transition_animation_scale animator_duration_scale; do
  adb -s "$serial" shell settings put global "$setting" 0
done
echo "booted $serial: Android $(adb -s "$serial" shell getprop ro.build.version.release | tr -d '\r')"

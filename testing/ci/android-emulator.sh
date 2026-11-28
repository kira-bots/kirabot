#!/usr/bin/env bash
# Starts a headless Android emulator on a GitHub-hosted Linux runner and waits for boot (T-R1-CI-01/CI-02).
# Usage: testing/ci/android-emulator.sh [api-level]
set -euo pipefail
api="${1:-36}"
image="system-images;android-${api};google_apis;x86_64"
sdk="${ANDROID_HOME:?ANDROID_HOME is not set}"
bin="$sdk/cmdline-tools/latest/bin"

# KVM access for the runner user.
echo 'KERNEL=="kvm", GROUP="kvm", MODE="0666", OPTIONS+="static_node=kvm"' | sudo tee /etc/udev/rules.d/99-kvm4all.rules >/dev/null
sudo udevadm control --reload-rules
sudo udevadm trigger --name-match=kvm

yes | "$bin/sdkmanager" --licenses >/dev/null || true
"$bin/sdkmanager" --install "emulator" "platform-tools" "$image" >/dev/null
echo no | "$bin/avdmanager" create avd --force -n kira-ci -k "$image" -d pixel_6 >/dev/null

nohup "$sdk/emulator/emulator" -avd kira-ci -no-window -no-audio -no-boot-anim -no-snapshot \
  -gpu swiftshader_indirect -camera-back none -camera-front none >"${RUNNER_TEMP:-/tmp}/emulator.log" 2>&1 &

adb="$sdk/platform-tools/adb"
"$adb" wait-for-device
for _ in $(seq 1 180); do
  if [[ "$("$adb" shell getprop sys.boot_completed 2>/dev/null | tr -d '\r')" == "1" ]]; then
    "$adb" shell settings put global window_animation_scale 0
    "$adb" shell settings put global transition_animation_scale 0
    "$adb" shell settings put global animator_duration_scale 0
    "$adb" shell getprop ro.build.version.release
    exit 0
  fi
  sleep 2
done
echo "emulator did not boot" >&2
tail -50 "${RUNNER_TEMP:-/tmp}/emulator.log" >&2
exit 1

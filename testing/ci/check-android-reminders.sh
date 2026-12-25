#!/usr/bin/env bash
# Device checks after testing/ui-workflows/android/reminders.yaml (T-R1-NOTIF-01/02, AT-NOTIFY-01/02).
# The workflow scheduled two reminders through the real UI and killed Kira. This script then checks, with Kira not
# running, that:
#   1. both alarms are armed;
#   2. the first reminder is posted while the device is held in deep Doze;
#   3. after a reboot (which clears every alarm), with the phone still locked, Kira's boot receiver arms the second one
#      again, it is posted, and the first one is not posted a second time;
#   4. tapping the real notification opens Kira on the Inbox.
# Earlier flows leave reminders of their own (workspace.yaml's is due an hour later), so alarm counts are compared with
# the count before Doze rather than taken as absolute. Due times come from the provider fixture's log. Evidence goes to
# $RUNNER_TEMP/kira-ui/evidence/android-reminders.log.
# Usage: check-android-reminders.sh FIXTURE_LOG...
set -uo pipefail
APP=dev.kira.app.uitest
DEV="${ANDROID_SERIAL:-emulator-5554}"
out="${RUNNER_TEMP:-/tmp}/kira-ui/evidence"
mkdir -p "$out"
log="$out/android-reminders.log"
: >"$log"
say() { echo "$(date -u +%H:%M:%S) $*" | tee -a "$log"; }
fail() { say "FAIL: $*"; echo "::error::$*"; exit 1; }
sh() { adb -s "$DEV" shell "$@"; }
posted() { sh dumpsys notification --noredact 2>/dev/null | grep -c "NotificationRecord(.*pkg=$APP" || true; }
armed() { sh dumpsys alarm 2>/dev/null | grep -cE "^\s+(RTC_WAKEUP|RTC) #[0-9]+: Alarm\{.* $APP\}" || true; }
deep() { sh dumpsys deviceidle get deep 2>/dev/null | tr -d '\r'; }

due_of() {
  python3 - "$1" "${@:2}" <<'PY'
import json, sys
title, logs = sys.argv[1], sys.argv[2:]
dues = []
for path in logs:
    try:
        for line in open(path, encoding="utf-8"):
            row = json.loads(line)
            if row.get("reminder") == title and row.get("due"):
                dues.append(int(row["due"]))
    except FileNotFoundError:
        pass
print(max(dues) if dues else "")
PY
}

first=$(due_of "Stretch break" "$@")
second=$(due_of "Drink water" "$@")
[[ -n "$first" && -n "$second" ]] || fail "the fixture log has no due time for both reminders (first='$first', second='$second')"
say "reminders due at $(date -u -d "@$first" +%H:%M:%S) and $(date -u -d "@$second" +%H:%M:%S) (UTC)"

# 1. Kira is not running, and both alarms are armed.
if sh pidof "$APP" >/dev/null 2>&1; then fail "Kira is still running after the workflow killed it"; fi
say "Kira is not running"
n=$(armed)
say "alarms armed for $APP: $n"
sh dumpsys alarm | grep -B1 -A3 "$APP" >>"$log" 2>&1 || true
[[ "$n" -ge 2 ]] || fail "expected at least the flow's 2 reminder alarms armed, found $n"
armed_before=$n
say "exact alarms allowed: $(sh appops get "$APP" SCHEDULE_EXACT_ALARM | tr -d '\r')"

# 2. Deep Doze until the first reminder is posted.
sh dumpsys battery unplug
sh dumpsys deviceidle force-idle deep >>"$log" 2>&1
say "deep idle state: $(deep)"
[[ "$(deep)" == IDLE ]] || fail "the emulator did not enter deep Doze"
before=$(posted)
deadline=$((first + 150))
while [[ $(date +%s) -lt $deadline ]]; do
  now=$(posted)
  if [[ "$now" -gt "$before" ]]; then
    state=$(deep)
    say "first reminder posted $(( $(date +%s) - first )) s after it was due; deep idle state then: $state"
    [[ "$state" == IDLE ]] || fail "the device left Doze before the reminder was posted ($state), so this run does not show delivery in Doze"
    break
  fi
  sleep 3
done
[[ "$(posted)" -gt "$before" ]] || fail "the first reminder was not posted within 150 s of its due time while Kira was killed and the device was in Doze"
sh dumpsys deviceidle unforce >>"$log" 2>&1
sh dumpsys battery reset

# 3. Reboot: every alarm is gone until Kira's boot receiver arms the pending one again.
say "rebooting the emulator"
adb -s "$DEV" reboot
adb -s "$DEV" wait-for-device
for _ in $(seq 1 120); do [[ "$(sh getprop sys.boot_completed | tr -d '\r')" == 1 ]] && break; sleep 2; done
[[ "$(sh getprop sys.boot_completed | tr -d '\r')" == 1 ]] || fail "the emulator did not finish booting"
say "boot completed"
for _ in $(seq 1 30); do [[ "$(armed)" -ge $((armed_before - 1)) ]] && break; sleep 2; done
n=$(armed)
# ui.yml sets a PIN, so the phone is still locked here, as after a real reboot: the alarms must come from Kira's
# LOCKED_BOOT_COMPLETED receiver and device-protected storage, not from BOOT_COMPLETED, which waits for the unlock.
say "user 0 after the reboot: $(sh dumpsys user 2>/dev/null | grep -m1 -oE 'RUNNING_[A-Z_]+' || echo unknown)"
say "alarms armed for $APP after the reboot: $n"
sh dumpsys alarm | grep -B1 -A3 "$APP" >>"$log" 2>&1 || true
if [[ $(date +%s) -lt $second ]]; then
  [[ "$n" -eq $((armed_before - 1)) ]] || fail "expected $((armed_before - 1)) alarms armed after the reboot (all of them but the first reminder, which fired), found $n"
fi
deadline=$((second + 180))
while [[ $(date +%s) -lt $deadline && "$(posted)" -lt 1 ]]; do sleep 3; done
count=$(posted)
[[ "$count" -ge 1 ]] || fail "the second reminder was not posted within 180 s of its due time after the reboot"
say "second reminder posted $(( $(date +%s) - second )) s after it was due"
sleep 10
count=$(posted)
sh dumpsys notification --noredact | grep -A12 "NotificationRecord(.*pkg=$APP" >>"$log" 2>&1 || true
[[ "$count" -eq 1 ]] || fail "expected exactly one Kira notification after the reboot (the second reminder), found $count"
say "exactly one Kira notification after the reboot"

# 4. Tap the real notification: Kira opens on the Inbox.
locked() { grep -qE '(mKeyguardShowing|isKeyguardShowing)=true' <<<"$(sh 'dumpsys window; dumpsys activity activities')"; }
sh input keyevent KEYCODE_WAKEUP
sh wm dismiss-keyguard || true
sleep 1
for attempt in 1 2 3 4; do
  locked || break
  say "keyguard showing; unlock attempt $attempt"
  sh input keyevent KEYCODE_WAKEUP
  sh input swipe 540 1900 540 500 300
  sleep 2
  for _ in 1 2 3 4 5 6; do sh input keyevent KEYCODE_DEL; done
  sh input text 1234
  sh input keyevent KEYCODE_ENTER
  sleep 3
done
if locked; then
  adb -s "$DEV" exec-out screencap -p > "$out/android-reminders-locked.png" 2>/dev/null || true
  fail "the emulator is still locked after reboot"
fi
sh cmd statusbar expand-notifications
sleep 2
# uiautomator cannot dump while the shade is still animating ("could not get idle state") or right after
# unlocking keyguard when it returns an empty hierarchy. Re-expand the shade and retry until the reminder
# notification appears in a valid parsed hierarchy.
dumped=""
bounds=""
for attempt in 1 2 3 4 5 6; do
  if [[ "$attempt" -gt 1 ]]; then
    sh input keyevent KEYCODE_WAKEUP
    sh wm dismiss-keyguard || true
    sh cmd statusbar expand-notifications
    sleep 2
  fi
  rm -f "$out/android-shade.xml"
  sh rm -f /sdcard/kira-shade.xml
  why=$(sh uiautomator dump /sdcard/kira-shade.xml 2>&1 || true)
  if adb -s "$DEV" pull /sdcard/kira-shade.xml "$out/android-shade.xml" >/dev/null 2>&1 &&
    python3 -c 'import sys, xml.etree.ElementTree as ET; ET.parse(sys.argv[1])' "$out/android-shade.xml" 2>/dev/null; then
    dumped=1
    bounds=$(python3 - "$out/android-shade.xml" <<'PY'
import re, sys, xml.etree.ElementTree as ET
root = ET.parse(sys.argv[1]).getroot()
for node in root.iter("node"):
    txt = (node.get("text") or "").strip()
    if txt == "Kira reminder" or "After reboot" in txt or "Open Kira to view details" in txt:
        x1, y1, x2, y2 = map(int, re.findall(r"\d+", node.get("bounds", "")))
        print((x1 + x2) // 2, (y1 + y2) // 2)
        break
PY
)
    if [[ -n "$bounds" ]]; then
      break
    fi
    say "shade capture $attempt parsed but did not contain the reminder notification yet"
  else
    say "shade capture $attempt produced no hierarchy: ${why//$'\n'/ }"
  fi
  sleep 2
done
[[ -n "$dumped" ]] || fail "could not capture the notification shade's UI hierarchy"
[[ -n "$bounds" ]] || fail "no 'Kira reminder' notification in the shade"
say "tapping the notification at $bounds"
# shellcheck disable=SC2086
sh input tap $bounds
opened=""
for _ in $(seq 1 15); do
  sleep 2
  sh uiautomator dump /sdcard/kira-after-tap.xml >/dev/null 2>&1
  if grep -q 'resource-id="inbox.root"' <<<"$(sh cat /sdcard/kira-after-tap.xml 2>/dev/null)"; then opened=1; break; fi
done
adb -s "$DEV" pull /sdcard/kira-after-tap.xml "$out/android-after-tap.xml" >/dev/null 2>&1
[[ -n "$opened" ]] || fail "tapping the reminder notification did not open Kira's Inbox"
say "the notification opened Kira on the Inbox"
say "PASS"

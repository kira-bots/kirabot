#!/usr/bin/env bash
set -euo pipefail
out="$RUNNER_TEMP/kira-ui/evidence/send-timing"
jq -e '.status == "passed"' "$RUNNER_TEMP/kira-ui/evidence/timing-setup/report.json" >/dev/null
mkdir -p "$out"
KIRA_DIAG_PID=$(xcrun simctl spawn "$UI_DEVICE" launchctl list | awk '$3 ~ /^UIKitApplication:dev\.kira\.app\.uitest\[/ {print $1}')
[[ "$KIRA_DIAG_PID" =~ ^[0-9]+$ ]]
export KIRA_DIAG_PID
nohup xcrun lldb --no-lldbinit --batch -o "command script import $PWD/testing/ci/send-timing/entry_timing.py" \
  -o 'script entry_timing.measure(lldb.debugger)' </dev/null >/dev/null 2>&1 &
debugger_pid=$!
for ((i=0; i<300; i++)); do
  if [[ -e "$out/armed" ]]; then exit 0; fi
  kill -0 "$debugger_pid" 2>/dev/null || break
  sleep 0.2
done
echo 'Timing breakpoint did not arm' >&2
exit 1

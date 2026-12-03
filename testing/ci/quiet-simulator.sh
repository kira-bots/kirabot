#!/usr/bin/env bash
# Quiets simulator system daemons that swamp the macOS runner during iOS UI runs.
# Usage: testing/ci/quiet-simulator.sh <simulator udid>
#
# Measured in ui 47040096408 (iOS 26.2 simulator): apsd wrote 776,818 of 1,021,955 log lines in five minutes
# (Kira 4,060), the host and simulator diagnosticd processes averaged 33% and 43% CPU carrying them,
# modelcatalogd averaged 72%, and the load average reached 486. UI driver reads then timed out across flows.
#
# apsd keeps running (the notification flows deliver pushes); only its log output is turned off. modelcatalogd
# (on-device model catalog) is unused by Kira and is stopped. Best effort: every step reports what it did, and
# nothing here fails the job. The CPU sampler and the log-volume step show whether it helped.
set -uo pipefail
udid=${1:?usage: quiet-simulator.sh <udid>}
sim() { xcrun simctl spawn "$udid" "$@"; }

for subsystem in com.apple.apsd com.apple.ApplePushService; do
  if out=$(sim log config --subsystem "$subsystem" --mode "level:off" 2>&1); then
    echo "log level off for $subsystem"
  else
    echo "could not turn off logging for $subsystem: ${out//$'\n'/ }"
  fi
done

labels=$(sim launchctl list 2>/dev/null | awk 'NR > 1 && $3 ~ /modelcatalog/ {print $3}')
if [[ -z "$labels" ]]; then
  echo "no modelcatalog service is loaded"
fi
for label in $labels; do
  if out=$(sim launchctl remove "$label" 2>&1); then
    echo "stopped $label"
  else
    echo "could not stop $label: ${out//$'\n'/ }"
  fi
done
exit 0

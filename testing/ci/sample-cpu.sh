#!/usr/bin/env bash
# Evidence only: every 5 s, the host load and the busiest processes, for at most ~33 minutes.
# Usage: testing/ci/sample-cpu.sh <output file>   (start it in the background)
set -u
out="$1"
for _ in $(seq 1 400); do
  {
    echo "== $(date -u +%H:%M:%S) $(uptime | sed 's/.*load/load/')"
    ps -A -o pid=,%cpu=,rss=,comm= | sort -k2 -nr | head -8
  } >> "$out" 2>&1
  sleep 5
done

#!/usr/bin/env bash
# Evidence only: every 5 s, the host load, the CPU used by all processes, Kira's own CPU (always, not only when it is
# among the busiest) and the busiest processes, for at most ~70 minutes.
# Usage: testing/ci/sample-cpu.sh <output file>   (start it in the background)
set -u
out="$1"
for _ in $(seq 1 800); do
  {
    echo "== $(date -u +%H:%M:%S) $(uptime | sed 's/.*load/load/')"
    ps -A -o pid=,%cpu=,rss=,comm= | awk '
      { total += $2 }
      /\/Containers\/Bundle\/Application\// { kira += $2 }
      { line[NR] = $0; cpu[NR] = $2 }
      END {
        printf "total %.1f kira %.1f\n", total, kira
        for (k = 1; k <= 8; k++) {
          best = 0
          for (i = 1; i <= NR; i++) if (!(i in used) && (best == 0 || cpu[i] > cpu[best])) best = i
          if (best) { used[best] = 1; print line[best] }
        }
      }'
  } >> "$out" 2>&1
  sleep 5
done

#!/usr/bin/env python3
"""Diagnostic branch only. Forward AXe inputs verbatim and timestamp just the first armed tap."""
import os
import subprocess
import sys
import time
from pathlib import Path

real = os.environ["KIRA_REAL_AXE"]
evidence = Path(os.environ["RUNNER_TEMP"]) / "kira-ui/evidence/send-timing"

def stamp():
    if (evidence / "armed").exists():
        try:
            with (evidence / "tap-ns").open("x") as output:
                output.write(str(time.time_ns()))
        except FileExistsError:
            pass

if sys.argv[1:2] != ["serve"]:
    if sys.argv[1:2] == ["tap"]:
        stamp()
    os.execv(real, [real, *sys.argv[1:]])

# AXe writes responses directly to the driver's stdout. The relay only observes tap dispatch.
with subprocess.Popen([real, *sys.argv[1:]], stdin=subprocess.PIPE, bufsize=0) as axe:
    for line in sys.stdin.buffer:
        if line.startswith(b"tap "):
            stamp()
        axe.stdin.write(line)
    axe.stdin.close()
sys.exit(axe.returncode)

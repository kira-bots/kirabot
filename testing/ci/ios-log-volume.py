#!/usr/bin/env python3
"""Evidence only: how many system-log lines each simulator process wrote. Reads `log show --style compact` on stdin.

Prints counts by process, and by subsystem for Kira. Message text is never printed or kept.
"""
import collections
import re
import sys

LINE = re.compile(r"^\d{4}-\d\d-\d\d \d\d:\d\d:\d\d\.\d+ +\S+ +(.+?)\[\d+:[0-9a-f]+\](?: \([^)]*\))?(?: \[([^\]:]*):)?")


def count(lines):
    by_process, kira = collections.Counter(), collections.Counter()
    for line in lines:
        match = LINE.match(line)
        if not match:
            continue
        process, subsystem = match.group(1), match.group(2) or "(none)"
        by_process[process] += 1
        if process.lower().startswith("kira"):
            kira[subsystem] += 1
    return by_process, kira


if __name__ == "__main__":
    processes, kira = count(sys.stdin)
    print(f"total {sum(processes.values())} lines")
    for name, n in processes.most_common(15):
        print(f"{n:8d}  {name}")
    print("Kira by subsystem:")
    for name, n in kira.most_common(10):
        print(f"{n:8d}  {name}")

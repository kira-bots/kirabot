#!/usr/bin/env python3
"""Checks a fixture request log after a recovery workflow: every fault in fixture_faults.py was answered exactly
twice, once with the fault and once on the user's retry. One request means the retry never reached the provider;
three or more mean Kira resent on its own or the retry was sent twice. Usage: check-recovery-log.py LOG"""

import json
import sys

import fixture_faults


def main(path: str) -> int:
    try:
        rows = [json.loads(line) for line in open(path, encoding="utf-8") if line.strip()]
    except FileNotFoundError:
        print(f"::error::no fixture request log at {path}")
        return 1
    failed = False
    for fault in sorted(set(fixture_faults.PROMPTS.values())):
        attempts = [row.get("attempt") for row in rows if row.get("fault") == fault and not row.get("planner")]
        print(f"{fault}: attempts {attempts}")
        if attempts != [1, 2]:
            print(f"::error::expected the {fault} prompt to reach the provider exactly twice (fault, then retry), saw {attempts}")
            failed = True
    return 1 if failed else 0


if __name__ == "__main__":
    sys.exit(main(sys.argv[1]))

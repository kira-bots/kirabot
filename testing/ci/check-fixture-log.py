#!/usr/bin/env python3
"""Checks the provider fixture's request log after the picker workflow: the manual model must have served the chat
turn sent while it was selected. Prints a per-model summary for the evidence record."""

import collections
import json
import sys


def main(path: str, expected_model: str) -> int:
    try:
        rows = [json.loads(line) for line in open(path, encoding="utf-8") if line.strip()]
        rows = [row for row in rows if row.get("kind", "chat") == "chat"]
    except FileNotFoundError:
        print(f"::error::no fixture request log at {path}: the app never called the picker fixture")
        return 1
    summary = collections.Counter((row["model"], "planner" if row["planner"] else "answer") for row in rows)
    for (model, kind), count in sorted(summary.items()):
        print(f"{model}\t{kind}\t{count}")
    answers = [row for row in rows if not row["planner"]]
    if not any(row["model"] == expected_model for row in answers):
        print(f"::error::no answer request reached {expected_model}; the manual choice was not used")
        return 1
    print(f"{expected_model} served {sum(row['model'] == expected_model for row in answers)} answer request(s)")
    return 0


if __name__ == "__main__":
    sys.exit(main(sys.argv[1], sys.argv[2]))

#!/usr/bin/env python3
"""Checks the streaming fixture's request log after a chat workflow: the prompt reached the expected model as
exactly one answer request (no duplicate send, and nothing re-sent after the app restarted). Planner requests are
listed but not counted. Usage: check-chat-log.py LOG PROMPT MODEL"""

import json
import sys


def main(path: str, prompt: str, model: str) -> int:
    try:
        rows = [json.loads(line) for line in open(path, encoding="utf-8") if line.strip()]
    except FileNotFoundError:
        print(f"::error::no fixture request log at {path}: the app never called the streaming fixture")
        return 1
    for row in rows:
        print(f"{row['model']}\t{'planner' if row['planner'] else 'answer'}\t{row['last_user'][:80]}")
    answers = [row for row in rows if not row["planner"] and prompt in row["last_user"]]
    if len(answers) != 1:
        print(f"::error::expected exactly one answer request for {prompt!r}, found {len(answers)}")
        return 1
    if answers[0]["model"] != model:
        print(f"::error::the answer request went to {answers[0]['model']!r}, not {model!r}")
        return 1
    print(f"{model} answered {prompt!r} once")
    return 0


if __name__ == "__main__":
    sys.exit(main(*sys.argv[1:4]))

#!/usr/bin/env python3
"""Checks the provider fixture's request log after the attachment workflow (AT-CHAT-02, #58): at least one answer
request must carry the marker written into the picked document, so the file went from the system picker through the
encrypted attachment store to the provider. Only the marker flag is logged, never the content."""

import json
import sys


def main(path: str) -> int:
    try:
        rows = [json.loads(line) for line in open(path, encoding="utf-8") if line.strip()]
    except FileNotFoundError:
        print(f"::error::no fixture request log at {path}")
        return 1
    carried = [row for row in rows if not row.get("planner") and row.get("attachment")]
    if not carried:
        print("::error::no answer request carried the picked document's contents")
        return 1
    print(f"{len(carried)} answer request(s) carried the attached document (model {carried[-1]['model']})")
    return 0


if __name__ == "__main__":
    sys.exit(main(sys.argv[1]))

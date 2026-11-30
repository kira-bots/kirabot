#!/usr/bin/env python3
"""Checks the provider fixture's request log after the voice message workflow (AT-VMSG-01, #61): the recording went to
the transcription endpoint as a WAV for the configured model, the reviewed transcript reached the chat model, and no
chat request carried the audio itself. Only flags and sizes are logged, never content."""

import json
import sys


def main(path: str) -> int:
    try:
        rows = [json.loads(line) for line in open(path, encoding="utf-8") if line.strip()]
    except FileNotFoundError:
        print(f"::error::no fixture request log at {path}")
        return 1
    uploads = [row for row in rows if row.get("kind") == "transcription"]
    good = [row for row in uploads if row.get("wav") and row.get("model")]
    if not good:
        print(f"::error::no WAV upload reached the transcription model ({len(uploads)} transcription request(s))")
        return 1
    chats = [row for row in rows if row.get("kind", "chat") == "chat"]
    answers = [row for row in chats if not row.get("planner") and row.get("voice")]
    if not answers:
        print("::error::no answer request carried the voice message transcript")
        return 1
    leaked = [row for row in chats if row.get("audio")]
    if leaked:
        print(f"::error::{len(leaked)} chat request(s) carried the recording itself")
        return 1
    print(f"{len(good)} WAV upload(s) of {good[-1]['bytes']} bytes transcribed; "
          f"{len(answers)} answer request(s) carried the transcript (model {answers[-1]['model']}); no audio in chat requests")
    return 0


if __name__ == "__main__":
    sys.exit(main(sys.argv[1]))

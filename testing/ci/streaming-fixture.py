#!/usr/bin/env python3
"""Local OpenAI-compatible endpoint for the real-app streaming workflows (Android and desktop).

With KIRA_FIXTURE_LOG set, every chat request is appended there as one JSON line (model, planner or answer, and
the last user message), so a workflow can check which model answered and that a prompt was sent exactly once.
Prompts named in fixture_faults.py get a provider fault on their first attempt (recovery workflows).

KIRA_FIXTURE_STREAM_TAIL_SECONDS (default 5) is how long the reply keeps streaming after its second paragraph. The iOS
job sets it longer: on a loaded simulator host, reading the first chunk alone took about 9 s of a 7 s stream (ui run
47016068713), so Stop had gone before the check that it is offered while the reply streams."""

import json
import os
import threading
import time
from pathlib import Path
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer

import fixture_faults
import fixture_reminders


class FixtureHandler(BaseHTTPRequestHandler):
    def do_GET(self):
        if self.path != "/health":
            self.send_error(404)
            return
        self.send_response(204)
        self.end_headers()

    def do_POST(self):
        if self.path != "/v1/chat/completions":
            self.send_error(404)
            return
        length = int(self.headers.get("Content-Length", "0"))
        if not 0 < length <= 65_536:
            self.send_error(400)
            return
        request = json.loads(self.rfile.read(length))
        fault, attempt = fixture_faults.classify(request)
        reminder, phase = fixture_reminders.classify(request)
        if reminder and request.get("model") == "kira-ui-fixture" and request.get("stream"):
            self.request_json = request
            fields = fixture_reminders.serve(self, "kira-ui-fixture", reminder, phase, self.write_chunk)
            log_request(request, extra=fields)
            return
        log_request(request, fault, attempt)
        if request.get("model") != "kira-ui-fixture" or not request.get("stream"):
            self.send_error(400)
            return
        if fault:
            fixture_faults.serve(self, fault, attempt, self.write_chunk)
            return

        self.send_response(200)
        self.send_header("Content-Type", "text/event-stream")
        self.end_headers()
        if request.get("response_format"):
            self.write_chunk(json.dumps({
                "retrieveMemory": False, "retrieveHistory": False, "memoryQueries": [],
                "historyQueries": [], "t3Machines": [], "mcpServers": [],
                "enableWeb": False, "enableCalendar": False,
            }))
        else:
            self.write_chunk("## Release notes\n\nThe response is arriving in chunks. ")
            time.sleep(2)
            self.write_chunk("This paragraph came from the local provider.\n\n")
            if RELEASE_FILE and fixture_faults.last_user_text(request) == "Summarize the release notes.":
                deadline = time.monotonic() + 180
                while not Path(RELEASE_FILE).is_file():
                    if time.monotonic() >= deadline:
                        raise TimeoutError("iOS streaming phase did not release the final chunk within 180 seconds")
                    time.sleep(0.1)
            else:
                time.sleep(STREAM_TAIL_SECONDS)
            self.write_chunk("Streaming complete.\n\n```kotlin\nval releaseReady = true\n```")
        self.write_chunk("", finish_reason="stop")
        self.wfile.write(b"data: [DONE]\n\n")
        self.wfile.flush()

    def write_chunk(self, text, finish_reason=None):
        chunk = {"choices": [{"delta": {"content": text}, "finish_reason": finish_reason}]}
        self.wfile.write(f"data: {json.dumps(chunk)}\n\n".encode())
        self.wfile.flush()


RELEASE_FILE = os.environ.get("KIRA_FIXTURE_STREAM_RELEASE_FILE")
LOG_LOCK = threading.Lock()
STREAM_TAIL_SECONDS = float(os.environ.get("KIRA_FIXTURE_STREAM_TAIL_SECONDS", "5"))


def log_request(request, fault=None, attempt=0, extra=None):
    path = os.environ.get("KIRA_FIXTURE_LOG")
    if not path:
        return
    row = {
        "kind": "chat",
        "model": request.get("model"),
        "planner": bool(request.get("response_format")),
        "last_user": fixture_faults.last_user_text(request)[:500],
        "fault": fault,
        "attempt": attempt,
        "at": time.time(),
        **(extra or {}),
    }
    with LOG_LOCK, open(path, "a", encoding="utf-8") as log:
        log.write(json.dumps(row, ensure_ascii=False) + "\n")


if __name__ == "__main__":
    ThreadingHTTPServer(("127.0.0.1", 8765), FixtureHandler).serve_forever()

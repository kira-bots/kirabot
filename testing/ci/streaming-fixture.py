#!/usr/bin/env python3
"""Local OpenAI-compatible endpoint for the real-app streaming workflows (Android and desktop).

With KIRA_FIXTURE_LOG set, every chat request is appended there as one JSON line (model, planner or answer, and
the last user message), so a workflow can check which model answered and that a prompt was sent exactly once."""

import json
import os
import threading
import time
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer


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
        log_request(request)
        if request.get("model") != "kira-ui-fixture" or not request.get("stream"):
            self.send_error(400)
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
            time.sleep(5)
            self.write_chunk("Streaming complete.\n\n```kotlin\nval releaseReady = true\n```")
        self.write_chunk("", finish_reason="stop")
        self.wfile.write(b"data: [DONE]\n\n")
        self.wfile.flush()

    def write_chunk(self, text, finish_reason=None):
        chunk = {"choices": [{"delta": {"content": text}, "finish_reason": finish_reason}]}
        self.wfile.write(f"data: {json.dumps(chunk)}\n\n".encode())
        self.wfile.flush()


LOG_LOCK = threading.Lock()


def log_request(request):
    path = os.environ.get("KIRA_FIXTURE_LOG")
    if not path:
        return
    users = [m for m in request.get("messages", []) if m.get("role") == "user"]
    content = users[-1].get("content") if users else None
    if isinstance(content, list):
        content = " ".join(part.get("text", "") for part in content if isinstance(part, dict))
    row = {
        "kind": "chat",
        "model": request.get("model"),
        "planner": bool(request.get("response_format")),
        "last_user": (content or "")[:500],
        "at": time.time(),
    }
    with LOG_LOCK, open(path, "a", encoding="utf-8") as log:
        log.write(json.dumps(row, ensure_ascii=False) + "\n")


if __name__ == "__main__":
    ThreadingHTTPServer(("127.0.0.1", 8765), FixtureHandler).serve_forever()

#!/usr/bin/env python3
"""Local OpenAI-compatible provider for the model-picker workflows.

It lists two chat models and one embedding model, answers with the model ID it was asked for, and appends one JSON
line per chat request (model, streaming, planner, attachment marker seen) to the log named by KIRA_FIXTURE_LOG, so a workflow can check which
model Kira actually called. No credentials are read or logged.
"""

import json
import os
import time
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer

PORT = int(os.environ.get("KIRA_FIXTURE_PORT", "8766"))
LOG = os.environ.get("KIRA_FIXTURE_LOG")
CHAT_MODELS = ("kira-fixture-alpha", "kira-fixture-beta")
ALL_MODELS = CHAT_MODELS + ("text-embedding-fixture",)
# Written into the document the attachment workflow picks (ui.yml); its presence proves the file reached the model.
ATTACHMENT_MARKER = "kira-attach-marker-5150"


class FixtureHandler(BaseHTTPRequestHandler):
    def log_message(self, fmt, *args):  # keep stdout for the request log only
        pass

    def send_json(self, status, payload):
        body = json.dumps(payload).encode()
        self.send_response(status)
        self.send_header("Content-Type", "application/json")
        self.send_header("Content-Length", str(len(body)))
        self.end_headers()
        self.wfile.write(body)

    def do_GET(self):
        if self.path == "/health":
            self.send_response(204)
            self.end_headers()
        elif self.path == "/v1/models":
            self.send_json(200, {"object": "list", "data": [{"id": m, "object": "model"} for m in ALL_MODELS]})
        else:
            self.send_error(404)

    def do_POST(self):
        if self.path != "/v1/chat/completions":
            self.send_error(404)
            return
        length = int(self.headers.get("Content-Length", "0"))
        if not 0 < length <= 262_144:
            self.send_error(400)
            return
        raw = self.rfile.read(length)
        request = json.loads(raw)
        model = request.get("model")
        # Only whether the attachment workflow's marker reached the provider is logged, never the request content.
        attachment = ATTACHMENT_MARKER in raw.decode("utf-8", "replace")
        planner = bool(request.get("response_format"))
        stream = bool(request.get("stream"))
        if LOG:
            with open(LOG, "a", encoding="utf-8") as log:
                log.write(json.dumps({"t": round(time.time(), 3), "model": model, "stream": stream, "planner": planner, "attachment": attachment}) + "\n")
        if model not in CHAT_MODELS:
            self.send_json(404, {"error": {"message": f"model {model} not found", "type": "invalid_request_error", "code": "model_not_found"}})
            return
        if planner:
            text = json.dumps({
                "retrieveMemory": False, "retrieveHistory": False, "memoryQueries": [],
                "historyQueries": [], "t3Machines": [], "mcpServers": [],
                "enableWeb": False, "enableCalendar": False,
            })
        else:
            text = f"Reply from {model}. The fixture answered this turn."
        if not stream:
            self.send_json(200, {"id": "fx", "object": "chat.completion", "model": model, "choices": [
                {"index": 0, "message": {"role": "assistant", "content": text}, "finish_reason": "stop"}]})
            return
        self.send_response(200)
        self.send_header("Content-Type", "text/event-stream")
        self.end_headers()
        self.write_chunk(model, text)
        self.write_chunk(model, "", finish_reason="stop")
        self.wfile.write(b"data: [DONE]\n\n")
        self.wfile.flush()

    def write_chunk(self, model, text, finish_reason=None):
        chunk = {"model": model, "choices": [{"index": 0, "delta": {"content": text}, "finish_reason": finish_reason}]}
        self.wfile.write(f"data: {json.dumps(chunk)}\n\n".encode())
        self.wfile.flush()


if __name__ == "__main__":
    ThreadingHTTPServer(("127.0.0.1", PORT), FixtureHandler).serve_forever()

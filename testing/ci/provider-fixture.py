#!/usr/bin/env python3
"""Local OpenAI-compatible provider for the model-picker workflows.

It lists two chat models and one embedding model, answers with the model ID it was asked for, and appends one JSON
line per chat request (model, streaming, planner, attachment marker seen, voice transcript seen, audio seen) to the log
named by KIRA_FIXTURE_LOG, so a workflow can check which model Kira actually called. `/v1/audio/transcriptions` turns any
WAV upload into a fixed transcript for the voice message workflow and logs a `transcription` row. No credentials or
request content are read into the log. Prompts named in fixture_faults.py get a provider fault on their first attempt
(recovery workflows); the log records the fault and attempt number only.
"""

import json
import os
import threading
import time
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer

import fixture_faults
import fixture_reminders

PORT = int(os.environ.get("KIRA_FIXTURE_PORT", "8766"))
LOG = os.environ.get("KIRA_FIXTURE_LOG")
LOG_LOCK = threading.Lock()
CHAT_MODELS = ("kira-fixture-alpha", "kira-fixture-beta")
ALL_MODELS = CHAT_MODELS + ("text-embedding-fixture",)
# Written into the document the attachment workflow picks (ui.yml); its presence proves the file reached the model.
ATTACHMENT_MARKER = "kira-attach-marker-5150"
TRANSCRIPTION_MODEL = "kira-fixture-transcribe"
# The voice workflow sends this transcript; seeing it in a chat request proves the reviewed text reached the model.
TRANSCRIPT = "Remind me to water the plants"
MAX_AUDIO_BYTES = 12 * 1024 * 1024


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

    def log_row(self, row):
        if LOG:
            with LOG_LOCK, open(LOG, "a", encoding="utf-8") as log:
                log.write(json.dumps({"t": round(time.time(), 3), **row}) + "\n")

    def read_body(self, limit):
        """The request body, chunked or with a length; None when missing or over the limit."""
        if "chunked" in self.headers.get("Transfer-Encoding", "").lower():
            body = bytearray()
            while True:
                size = int(self.rfile.readline().split(b";")[0].strip() or b"0", 16)
                if size == 0:
                    self.rfile.readline()
                    break
                body += self.rfile.read(size)
                self.rfile.readline()
                if len(body) > limit:
                    return None
            return bytes(body) or None
        length = int(self.headers.get("Content-Length", "0"))
        return self.rfile.read(length) if 0 < length <= limit else None

    def transcribe(self):
        raw = self.read_body(MAX_AUDIO_BYTES)
        if raw is None:
            self.send_error(400)
            return
        length = len(raw)
        # Multipart form: only whether a WAV and the model name are present is logged.
        model = TRANSCRIPTION_MODEL if TRANSCRIPTION_MODEL.encode() in raw else None
        wav = b"RIFF" in raw and b"WAVE" in raw
        self.log_row({"kind": "transcription", "model": model, "wav": wav, "bytes": length})
        if model is None or not wav:
            self.send_json(400, {"error": {"message": "expected a WAV for the fixture model", "type": "invalid_request_error"}})
            return
        self.send_json(200, {"text": TRANSCRIPT})

    def do_POST(self):
        if self.path == "/v1/audio/transcriptions":
            self.transcribe()
            return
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
        decoded = raw.decode("utf-8", "replace")
        attachment = ATTACHMENT_MARKER in decoded
        voice = TRANSCRIPT in decoded
        # A voice message sends its transcript; the recording itself must never reach the chat model.
        audio = "RIFF" in decoded or "audio/wav" in decoded
        planner = bool(request.get("response_format"))
        stream = bool(request.get("stream"))
        fault, attempt = fixture_faults.classify(request) if stream else (None, 0)
        reminder, phase = fixture_reminders.classify(request) if stream else (None, None)
        if reminder and model in CHAT_MODELS:
            self.request_json = request
            fields = fixture_reminders.serve(self, model, reminder, phase, lambda text, finish_reason=None: self.write_chunk(model, text, finish_reason))
            self.log_row({"kind": "chat", "model": model, "stream": stream, "planner": planner, **fields})
            return
        self.log_row({"kind": "chat", "model": model, "stream": stream, "planner": planner, "attachment": attachment,
                      "voice": voice, "audio": audio, "fault": fault, "attempt": attempt})
        if model not in CHAT_MODELS:
            self.send_json(404, {"error": {"message": f"model {model} not found", "type": "invalid_request_error", "code": "model_not_found"}})
            return
        if fault:
            fixture_faults.serve(self, fault, attempt, lambda text, finish_reason=None: self.write_chunk(model, text, finish_reason))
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

#!/usr/bin/env python3
"""Loopback relay from Kira's OpenAI-compatible provider to the real OpenCode Go and Gemini APIs, for live UI workflows.

The app under test is set up through its own UI with an OpenAI-compatible provider at
http://127.0.0.1:8767/opencode/v1 or /gemini/v1 and a placeholder key. This relay replaces that key with the real one
from the job's environment (KIRA_RELAY_OPENCODE_KEY, KIRA_RELAY_GEMINI_KEY) and forwards the request to
OpenCode Go (opencode.ai/inference/go/openai/v1) or Gemini's OpenAI-compatible endpoint, streaming the answer back as
it arrives. So the app talks to real models, and the key never enters the app, the workflow files or the uploaded
evidence.

Only `GET .../models` and `POST .../chat/completions` are forwarded. One JSON line per call goes to KIRA_RELAY_LOG:
provider, path, the model Kira asked for, the model the provider says answered, whether it streamed, status, time to
first byte and total time, whether the app closed the stream early (Stop), the structured-output schema name (planner and
memory extraction calls; none for a chat turn), and the first 60 characters of the last user message (workflow prompts are synthetic).
For tool calling it also logs structure only: the tool calls each streamed answer made (name, whether it had an id, its
index, whether it carried a Gemini thought signature) and, for a refused request, an outline of the messages sent (role,
and per tool call whether it had an id and a signature and whether its arguments were valid JSON).
Keys, headers and message text beyond that prefix are never logged.
"""

import http.client
import json
import os
import re
import ssl
import threading
import time
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from urllib.parse import parse_qsl, urlencode, urlsplit

PORT = int(os.environ.get("KIRA_RELAY_PORT", "8767"))
LOG = os.environ.get("KIRA_RELAY_LOG")
LOG_LOCK = threading.Lock()
OPENCODE_BASE_PATH = os.environ.get("KIRA_RELAY_OPENCODE_PATH", "/inference/go/openai/v1").rstrip("/")
UPSTREAMS = {
    "opencode": ("opencode.ai", OPENCODE_BASE_PATH, "KIRA_RELAY_OPENCODE_KEY"),
    "gemini": ("generativelanguage.googleapis.com", "/v1beta/openai", "KIRA_RELAY_GEMINI_KEY"),
    "gemini-native": ("generativelanguage.googleapis.com", "/v1beta", "KIRA_RELAY_GEMINI_KEY"),
}
GEMINI_NATIVE_POST_RE = re.compile(
    r"^/(?:models/[A-Za-z0-9._-]+:(?:streamGenerateContent|generateContent|predict|batchEmbedContents|embedContent)|decisions)$"
)
GEMINI_NATIVE_GET_RE = re.compile(r"^/models(?:/[A-Za-z0-9._-]+)?$")
MAX_BODY = 32 * 1024 * 1024
CONTEXT = ssl.create_default_context()


def last_user_text(payload):
    for message in reversed(payload.get("messages") or []):
        if message.get("role") != "user":
            continue
        content = message.get("content")
        if isinstance(content, str):
            return content[:60]
        if isinstance(content, list):
            return " ".join(p.get("text", "") for p in content if isinstance(p, dict) and p.get("type") == "text")[:60]
    return ""


def schema_name(payload):
    """The structured-output schema's name (the planner's retrieval_plan, memory extraction), or None for a chat turn."""
    fmt = payload.get("response_format")
    if not isinstance(fmt, dict):
        return None
    return (fmt.get("json_schema") or {}).get("name") or fmt.get("type")


def outline(payload):
    """The messages' structure, without their text: enough to see why a provider refused a tool follow-up."""
    out = []
    for message in payload.get("messages") or []:
        item = {"role": message.get("role")}
        if message.get("tool_call_id") is not None:
            item["tool_call_id"] = bool(message.get("tool_call_id"))
        calls = message.get("tool_calls")
        if calls:
            item["tool_calls"] = []
            for call in calls:
                args = (call.get("function") or {}).get("arguments")
                try:
                    json.loads(args) if isinstance(args, str) else None
                    args_ok = isinstance(args, str)
                except ValueError:
                    args_ok = False
                sig = ((call.get("extra_content") or {}).get("google") or {}).get("thought_signature")
                item["tool_calls"].append({"name": (call.get("function") or {}).get("name"), "id": bool(call.get("id")),
                                           "signature": bool(sig), "args_json": args_ok})
        out.append(item)
    return out


class ToolCallScan:
    """Reads a streamed answer's SSE lines and keeps the structure of each tool call delta it carried."""

    def __init__(self):
        self.pending = b""
        self.calls = []

    def feed(self, chunk):
        self.pending += chunk
        *lines, self.pending = self.pending.split(b"\n")
        for line in lines:
            line = line.strip()
            if not line.startswith(b"data:"):
                continue
            try:
                event = json.loads(line[5:])
            except ValueError:
                continue
            for choice in event.get("choices") or [] if isinstance(event, dict) else []:
                for call in (choice.get("delta") or {}).get("tool_calls") or []:
                    sig = ((call.get("extra_content") or {}).get("google") or {}).get("thought_signature")
                    if len(self.calls) < 50:
                        self.calls.append({"index": call.get("index"), "id": bool(call.get("id")),
                                           "name": (call.get("function") or {}).get("name"), "signature": bool(sig)})


class RelayHandler(BaseHTTPRequestHandler):
    def log_message(self, fmt, *args):
        pass

    def log_row(self, row):
        if LOG:
            with LOG_LOCK, open(LOG, "a", encoding="utf-8") as log:
                log.write(json.dumps({"t": round(time.time(), 3), **row}, ensure_ascii=False) + "\n")

    def route(self, method):
        """(provider, upstream path + safe query) for an allowed call, or None."""
        split = urlsplit(self.path)
        raw_path = split.path
        if raw_path.startswith("/gemini-native/v1beta/"):
            sub = raw_path[len("/gemini-native/v1beta"):]
            allowed = (method == "GET" and GEMINI_NATIVE_GET_RE.match(sub)) or (
                method == "POST" and GEMINI_NATIVE_POST_RE.match(sub)
            )
            if not allowed:
                return None
            safe_q = [(k, v) for (k, v) in parse_qsl(split.query, keep_blank_values=True) if k.lower() != "key"]
            q_str = ("?" + urlencode(safe_q)) if safe_q else ""
            return "gemini-native", "/v1beta" + sub + q_str
        parts = raw_path.split("/", 3)  # "", provider, "v1", rest
        if len(parts) != 4 or parts[1] not in ("opencode", "gemini") or parts[2] != "v1":
            return None
        rest = parts[3]
        if (method, rest) not in {("GET", "models"), ("POST", "chat/completions"), ("POST", "embeddings")}:
            return None
        return parts[1], UPSTREAMS[parts[1]][1] + "/" + rest

    def forward(self, method, body=None):
        if self.path == "/health":
            self.send_response(204)
            self.end_headers()
            return
        target = self.route(method)
        if target is None:
            self.send_error(404)
            return
        provider, upstream_path = target
        host, _, key_env = UPSTREAMS[provider]
        key = os.environ.get(key_env, "")
        if not key:
            self.send_error(503, f"no key for {provider}")
            return
        payload = {}
        if body:
            try:
                payload = json.loads(body)
            except ValueError:
                self.send_error(400)
                return
        started = time.monotonic()
        is_native_gemini = provider == "gemini-native"
        requested_model = payload.get("model")
        if is_native_gemini and not requested_model and "/models/" in upstream_path:
            requested_model = upstream_path.split("/models/", 1)[1].split(":", 1)[0].split("?", 1)[0]
        row = {
            "provider": provider,
            "path": upstream_path,
            "requested": requested_model,
            "stream": bool(payload.get("stream")) or ("streamGenerateContent" in upstream_path),
            "schema": schema_name(payload),
            "prompt": last_user_text(payload),
        }
        conn = http.client.HTTPSConnection(host, timeout=120, context=CONTEXT)
        try:
            req_headers = {
                "Content-Type": "application/json",
                "Accept": self.headers.get("Accept", "*/*"),
            }
            if is_native_gemini:
                req_headers["x-goog-api-key"] = key
            else:
                req_headers["Authorization"] = f"Bearer {key}"
            if provider == "opencode":
                incoming_ua = self.headers.get("User-Agent", "")
                req_headers["User-Agent"] = incoming_ua if incoming_ua.startswith("Kira/") else "Kira/1.0"
                req_headers["x-opencode-session"] = self.headers.get("x-opencode-session") or "kira-live-relay"
            conn.request(method, upstream_path, body=body, headers=req_headers)
            upstream = conn.getresponse()
            self.send_response(upstream.status)
            self.send_header("Content-Type", upstream.getheader("Content-Type", "application/json"))
            self.send_header("Connection", "close")
            self.end_headers()
            first = None
            answered = None
            buffered = b""
            scan = ToolCallScan()
            while True:
                chunk = upstream.read1(65536) if hasattr(upstream, "read1") else upstream.read(65536)
                if not chunk:
                    break
                if first is None:
                    first = round((time.monotonic() - started) * 1000)
                scan.feed(chunk)
                if answered is None and len(buffered) < 65536:
                    buffered += chunk
                    answered = self.answered_model(buffered)
                try:
                    self.wfile.write(chunk)
                    self.wfile.flush()
                except OSError:
                    # The app closed the stream (the user pressed Stop): the provider's answer was fine.
                    row["client_closed"] = True
                    break
            row.update(status=upstream.status, answered=answered, first_byte_ms=first, total_ms=round((time.monotonic() - started) * 1000))
            if scan.calls:
                row["tool_call_deltas"] = scan.calls
            if any(m.get("tool_calls") or m.get("role") == "tool" for m in payload.get("messages") or []):
                row["request_outline"] = outline(payload)
            if upstream.status != 200:
                # The provider's error message, which names the field it refused. Provider error bodies carry no key.
                row["error_body"] = buffered.decode("utf-8", "ignore")[:600]
        except (OSError, http.client.HTTPException) as e:
            row.update(status=0, error=type(e).__name__)
            try:
                self.send_error(502)
            except OSError:
                pass
        finally:
            conn.close()
            if method == "POST":
                self.log_row(row)

    @staticmethod
    def answered_model(buffered):
        """The `model` the provider reports, from a JSON body or the first SSE data line that has one."""
        text = buffered.decode("utf-8", "ignore")
        candidates = [line[5:].strip() for line in text.splitlines() if line.startswith("data:")] or [text]
        for candidate in candidates:
            try:
                model = json.loads(candidate).get("model")
            except (ValueError, AttributeError):
                continue
            if model:
                return model
        return None

    def do_GET(self):
        self.forward("GET")

    def read_body(self):
        """The request body, chunked or with a length; None when missing or over MAX_BODY."""
        if "chunked" in self.headers.get("Transfer-Encoding", "").lower():
            body = bytearray()
            while True:
                size = int(self.rfile.readline().split(b";")[0].strip() or b"0", 16)
                if size == 0:
                    self.rfile.readline()
                    break
                body += self.rfile.read(size)
                self.rfile.readline()
                if len(body) > MAX_BODY:
                    return None
            return bytes(body) or None
        length = int(self.headers.get("Content-Length", "0") or 0)
        return self.rfile.read(length) if 0 < length <= MAX_BODY else None

    def do_POST(self):
        body = self.read_body()
        if body is None:
            self.send_error(413)
            return
        self.forward("POST", body)


if __name__ == "__main__":
    ThreadingHTTPServer(("127.0.0.1", PORT), RelayHandler).serve_forever()

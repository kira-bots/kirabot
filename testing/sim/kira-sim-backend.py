#!/usr/bin/env python3
"""Unified local simulator backend for Kira (kira-sim-backend).

Zero-dependency Python HTTP + RFC 6455 WebSocket server simulating every external
protocol Kira speaks in production:
  - OpenAI-compatible Chat Completions (SSE streaming, reasoning, tool calls,
    structured JSON planner/memory responses, Arabic RTL, Markdown, citations,
    failover/fault injection), Models discovery, Embeddings, and Audio Transcriptions.
  - OpenAI GA Realtime Voice (ephemeral client secrets + WebSocket captions/PCM/barge-in)
    and Gemini Live (`BidiGenerateContent` binary-frame WebSocket setup/captions/PCM/barge-in).
  - Streamable HTTP MCP Tool Server (/mcp/tools: initialize, paginated tools/list, tools/call,
    fault/quarantine injection).
  - Simulated T3 Code Machine Bridge (RFC 9728/8414/7591 OAuth 2.1 PKCE pairing,
    /mcp tools + SEP-3415 events/poll, and /ws Effect-RPC diffs & runtime approvals).
  - Webhook egress sink (/webhook/*) and state control/inspection (/sim/status, /sim/reset, /sim/fault).
"""

from __future__ import annotations

import argparse
import base64
import hashlib
import json
import math
import os
import re
import secrets
import socket
import struct
import sys
import threading
import time
import urllib.parse
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from pathlib import Path
from typing import Any

WS_MAGIC_GUID = "258EAFA5-E914-47DA-95CA-C5AB0DC85B11"
EMBED_DIM = 64

DEFAULT_MODELS = [
    {
        "id": "kira-sim-main",
        "object": "model",
        "owned_by": "kira-sim",
        "context_length": 128000,
        "supported_parameters": ["tools", "response_format"],
    },
    {
        "id": "kira-sim-fast",
        "object": "model",
        "owned_by": "kira-sim",
        "context_length": 64000,
        "supported_parameters": ["tools", "response_format"],
    },
    {
        "id": "kira-sim-failover",
        "object": "model",
        "owned_by": "kira-sim",
        "context_length": 64000,
        "supported_parameters": ["tools", "response_format"],
    },
    {
        "id": "text-embedding-sim",
        "object": "model",
        "owned_by": "kira-sim",
        "context_length": 8192,
    },
    {
        "id": "kira-sim-transcribe",
        "object": "model",
        "owned_by": "kira-sim",
        "context_length": 16000,
    },
]


def now_iso() -> str:
    return time.strftime("%Y-%m-%dT%H:%M:%SZ", time.gmtime())


def deterministic_embedding(text: str, dim: int = EMBED_DIM) -> list[float]:
    """Bag-of-words + character-trigram hashed unit vector for realistic semantic search."""
    vec = [0.0] * dim
    norm = re.sub(r"\s+", " ", text.lower()).strip()
    tokens = re.findall(r"[\w\u0600-\u06FF]+", norm)
    features: list[str] = []
    for tok in tokens:
        features.append(f"w:{tok}")
        if len(tok) >= 3:
            for i in range(len(tok) - 2):
                features.append(f"g:{tok[i:i+3]}")
    if not features:
        features = ["empty"]
    for feat in features:
        digest = hashlib.sha256(feat.encode("utf-8")).digest()
        idx = int.from_bytes(digest[:4], "big") % dim
        sign = 1.0 if (digest[4] & 1) == 0 else -1.0
        weight = 2.0 if feat.startswith("w:") else 0.7
        vec[idx] += sign * weight
    mag = math.sqrt(sum(v * v for v in vec)) or 1.0
    return [round(v / mag, 6) for v in vec]


def ws_send_text(sock: socket.socket, text: str) -> None:
    payload = text.encode("utf-8")
    header = bytearray([0x81])  # FIN + text frame
    length = len(payload)
    if length < 126:
        header.append(length)
    elif length < 65536:
        header.append(126)
        header.extend(struct.pack("!H", length))
    else:
        header.append(127)
        header.extend(struct.pack("!Q", length))
    sock.sendall(bytes(header) + payload)


def ws_send_binary(sock: socket.socket, payload: bytes) -> None:
    header = bytearray([0x82])  # FIN + binary frame (used by real Gemini Live)
    length = len(payload)
    if length < 126:
        header.append(length)
    elif length < 65536:
        header.append(126)
        header.extend(struct.pack("!H", length))
    else:
        header.append(127)
        header.extend(struct.pack("!Q", length))
    sock.sendall(bytes(header) + payload)


def ws_send_pong(sock: socket.socket, payload: bytes) -> None:
    header = bytearray([0x8A, len(payload) & 0x7F])
    sock.sendall(bytes(header) + payload)


def ws_send_close(sock: socket.socket, code: int = 1000) -> None:
    try:
        body = struct.pack("!H", code)
        sock.sendall(bytes([0x88, len(body)]) + body)
    except OSError:
        pass


def ws_recv_exact(sock: socket.socket, n: int) -> bytes | None:
    buf = bytearray()
    while len(buf) < n:
        try:
            chunk = sock.recv(n - len(buf))
        except OSError:
            return None
        if not chunk:
            return None
        buf.extend(chunk)
    return bytes(buf)


def ws_recv_frame(sock: socket.socket) -> tuple[int, bytes] | None:
    head = ws_recv_exact(sock, 2)
    if not head:
        return None
    b1, b2 = head[0], head[1]
    opcode = b1 & 0x0F
    masked = bool(b2 & 0x80)
    length = b2 & 0x7F
    if length == 126:
        ext = ws_recv_exact(sock, 2)
        if not ext:
            return None
        length = struct.unpack("!H", ext)[0]
    elif length == 127:
        ext = ws_recv_exact(sock, 8)
        if not ext:
            return None
        length = struct.unpack("!Q", ext)[0]
    mask_key = ws_recv_exact(sock, 4) if masked else None
    if masked and not mask_key:
        return None
    data = ws_recv_exact(sock, length) if length > 0 else b""
    if data is None:
        return None
    if masked and mask_key:
        data = bytes(b ^ mask_key[i % 4] for i, b in enumerate(data))
    return opcode, data


class SimState:
    """Thread-safe mutable state for the entire Kira simulator backend."""

    def __init__(self, base_url: str, log_path: Path | None = None) -> None:
        self.lock = threading.RLock()
        self.base_url = base_url.rstrip("/")
        self.log_path = log_path
        self.reset()

    def reset(self) -> None:
        with self.lock:
            self.requests: list[dict[str, Any]] = []
            self.webhooks: list[dict[str, Any]] = []
            self.fault_attempts: dict[str, int] = {}
            self.injected_faults: dict[str, dict[str, Any]] = {}
            self.mcp_sessions: dict[str, dict[str, Any]] = {}
            self.mcp_fail_tools: bool = False
            self.mcp_issues: list[dict[str, Any]] = []
            self.mcp_pull_requests: list[dict[str, Any]] = [
                {"number": 230, "title": "Linux darwinkit iOS CI & 22-screen visual tour", "state": "merged"},
                {"number": 231, "title": "Unified kira-sim-backend full E2E verification", "state": "open"},
            ]
            self.oauth_clients: dict[str, dict[str, Any]] = {}
            self.oauth_codes: dict[str, dict[str, Any]] = {}
            self.oauth_tokens: dict[str, dict[str, Any]] = {
                "sim-t3-static-token": {"client_id": "kira-sim-default", "scope": "all"},
            }
            self.ephemeral_secrets: set[str] = set()
            self.realtime_events_received: list[str] = []
            self.gemini_live_events_received: list[str] = []
            self.chat_requests_seen: list[dict[str, Any]] = []
            self.t3_env_id = "env-kira-sim-01"
            self.t3_projects: list[dict[str, Any]] = [
                {"projectId": "proj-kirabot", "title": "kirabot", "workspaceRoot": "/workspace/kirabot"},
                {"projectId": "proj-docs", "title": "kira-docs", "workspaceRoot": "/workspace/kira-docs"},
            ]
            self.t3_threads: dict[str, dict[str, Any]] = {
                "thr-sim-polish": {
                    "threadId": "thr-sim-polish",
                    "projectId": "proj-kirabot",
                    "title": "Mobile UI polish & RTL audit",
                    "status": "idle",
                    "activeRunId": None,
                    "latestRunId": "run-sim-01",
                    "runs": {"run-sim-01": "completed"},
                    "items": [
                        {
                            "position": 1,
                            "type": "user_message",
                            "createdBy": "user",
                            "text": "Audit compact viewport spacing and Arabic RTL mirroring across Kira.",
                            "createdAt": now_iso(),
                        },
                        {
                            "position": 2,
                            "type": "assistant_message",
                            "createdBy": "agent",
                            "text": "Verified compact phone safe-area insets, drawer navigation, and RTL composer alignment across Android, iOS, and Desktop.",
                            "createdAt": now_iso(),
                        },
                    ],
                    "diff": (
                        "diff --git a/ui/designsystem/KiraMobileScaffold.kt b/ui/designsystem/KiraMobileScaffold.kt\n"
                        "--- a/ui/designsystem/KiraMobileScaffold.kt\n"
                        "+++ b/ui/designsystem/KiraMobileScaffold.kt\n"
                        "@@ -154,3 +154,3 @@\n"
                        "-    val showNativeTopBar = nativeBarsAreUIKit\n"
                        "+    val showNativeTopBar = nativeBarsAreUIKit && !drawerOpen\n"
                    ),
                    "pendingRequests": [
                        {
                            "requestId": "req-sim-q1",
                            "kind": "question",
                            "summary": "Confirm whether to include compact 360dp viewport captures in CI artifacts?",
                            "status": "pending",
                        }
                    ],
                    "runtimeRequests": [
                        {
                            "requestId": "rt-sim-approve-1",
                            "kind": "command_execution",
                            "toolName": "run_command",
                            "summary": "Run ./gradlew :app:shared:desktopTest for release verification",
                            "status": "pending",
                        }
                    ],
                },
                "thr-sim-build": {
                    "threadId": "thr-sim-build",
                    "projectId": "proj-kirabot",
                    "title": "Release bundle & checksum verification",
                    "status": "running",
                    "activeRunId": "run-sim-02",
                    "latestRunId": "run-sim-02",
                    "runs": {"run-sim-02": "running"},
                    "items": [
                        {
                            "position": 1,
                            "type": "user_message",
                            "createdBy": "user",
                            "text": "Prepare release artifacts and verify reproducible hashes.",
                            "createdAt": now_iso(),
                        },
                        {
                            "position": 2,
                            "type": "assistant_message",
                            "createdBy": "agent",
                            "text": "Building release bundle and running final smoke verification.",
                            "createdAt": now_iso(),
                        },
                    ],
                    "diff": (
                        "diff --git a/CHANGELOG.md b/CHANGELOG.md\n"
                        "--- a/CHANGELOG.md\n"
                        "+++ b/CHANGELOG.md\n"
                        "@@ -1 +1,2 @@\n"
                        "+## v1.0.0 — Full KMP Release\n"
                    ),
                    "pendingRequests": [],
                    "runtimeRequests": [],
                },
            }
            self.t3_events: list[dict[str, Any]] = [
                {
                    "eventId": "ev-sim-1",
                    "name": "thread.run_settled",
                    "timestamp": now_iso(),
                    "data": {
                        "type": "thread.run_settled",
                        "threadId": "thr-sim-polish",
                        "runId": "run-sim-01",
                        "outcome": "completed",
                    },
                },
                {
                    "eventId": "ev-sim-2",
                    "name": "thread.needs_input",
                    "timestamp": now_iso(),
                    "data": {
                        "type": "thread.needs_input",
                        "threadId": "thr-sim-polish",
                        "kind": "approval",
                        "requestId": "rt-sim-approve-1",
                    },
                },
            ]
            self._seq = 10

    def next_seq(self) -> int:
        with self.lock:
            self._seq += 1
            return self._seq

    def record(self, kind: str, detail: dict[str, Any]) -> None:
        row = {"t": round(time.time(), 3), "kind": kind, **detail}
        with self.lock:
            self.requests.append(row)
            if len(self.requests) > 500:
                self.requests = self.requests[-500:]
        if self.log_path is not None:
            try:
                with self.log_path.open("a", encoding="utf-8") as fh:
                    fh.write(json.dumps(row, ensure_ascii=False) + "\n")
            except OSError:
                pass

    def snapshot(self) -> dict[str, Any]:
        with self.lock:
            return {
                "ok": True,
                "base_url": self.base_url,
                "request_count": len(self.requests),
                "recent_requests": self.requests[-40:],
                "webhooks": list(self.webhooks),
                "mcp_sessions": len(self.mcp_sessions),
                "mcp_fail_tools": self.mcp_fail_tools,
                "mcp_issues": list(self.mcp_issues),
                "mcp_pull_requests": list(self.mcp_pull_requests),
                "t3_environment_id": self.t3_env_id,
                "t3_thread_ids": sorted(self.t3_threads.keys()),
                "t3_threads": {
                    tid: {
                        "status": t["status"],
                        "items": len(t["items"]),
                        "pendingRequests": [r for r in t["pendingRequests"] if r["status"] == "pending"],
                        "runtimeRequests": [r for r in t["runtimeRequests"] if r["status"] == "pending"],
                    }
                    for tid, t in self.t3_threads.items()
                },
                "realtime_events_received": list(self.realtime_events_received[-30:]),
                "gemini_live_events_received": list(self.gemini_live_events_received[-30:]),
                "chat_requests_seen": list(self.chat_requests_seen[-10:]),
                "injected_faults": dict(self.injected_faults),
            }


def _is_internal_wrapup_cue(msg: dict[str, Any]) -> bool:
    if msg.get("role") != "user":
        return False
    content = msg.get("content")
    text = content if isinstance(content, str) else ""
    return text.startswith("## Approval Pending") or text.startswith("## Step Budget Reached")


def extract_last_user_text(messages: list[dict[str, Any]]) -> str:
    for msg in reversed(messages):
        if msg.get("role") == "user":
            if _is_internal_wrapup_cue(msg):
                continue
            content = msg.get("content")
            if isinstance(content, str):
                return content
            if isinstance(content, list):
                parts = []
                for p in content:
                    if isinstance(p, dict):
                        if p.get("type") == "text":
                            parts.append(str(p.get("text", "")))
                        elif p.get("type") == "image_url":
                            parts.append("[image_attached]")
                        elif p.get("type") == "file":
                            fname = (p.get("file") or {}).get("filename", "document")
                            parts.append(f"[file_attached:{fname}]")
                        elif p.get("type") == "input_audio":
                            parts.append("[audio_attached]")
                return " ".join(parts)
    return ""


def extract_last_tool_results(messages: list[dict[str, Any]]) -> list[dict[str, Any]]:
    results = []
    for msg in reversed(messages):
        if msg.get("role") == "tool":
            results.append(msg)
        elif msg.get("role") == "user":
            if not results and _is_internal_wrapup_cue(msg):
                continue
            break
    results.reverse()
    return results


def has_arabic(text: str) -> bool:
    return any("\u0600" <= ch <= "\u06FF" for ch in text)


def make_handler(state: SimState):
    class KiraSimHandler(BaseHTTPRequestHandler):
        protocol_version = "HTTP/1.1"

        def log_message(self, fmt: str, *args: Any) -> None:
            pass

        def _base_url(self) -> str:
            host = self.headers.get("Host")
            if host:
                return f"http://{host}"
            return state.base_url

        def _read_body(self, max_bytes: int = 16 * 1024 * 1024) -> bytes:
            te = self.headers.get("Transfer-Encoding", "").lower()
            if "chunked" in te:
                buf = bytearray()
                while True:
                    line = self.rfile.readline()
                    if not line:
                        break
                    size_str = line.split(b";")[0].strip()
                    size = int(size_str or b"0", 16)
                    if size == 0:
                        self.rfile.readline()
                        break
                    buf.extend(self.rfile.read(size))
                    self.rfile.readline()
                    if len(buf) > max_bytes:
                        break
                return bytes(buf)
            length = int(self.headers.get("Content-Length", "0") or "0")
            if length <= 0:
                return b""
            return self.rfile.read(min(length, max_bytes))

        def _send_json(self, status: int, payload: Any, headers: dict[str, str] | None = None) -> None:
            body = json.dumps(payload, ensure_ascii=False).encode("utf-8")
            self.send_response(status)
            self.send_header("Content-Type", "application/json; charset=utf-8")
            self.send_header("Content-Length", str(len(body)))
            if headers:
                for k, v in headers.items():
                    self.send_header(k, v)
            self.end_headers()
            self.wfile.write(body)

        def _send_html(self, status: int, html: str, headers: dict[str, str] | None = None) -> None:
            body = html.encode("utf-8")
            self.send_response(status)
            self.send_header("Content-Type", "text/html; charset=utf-8")
            self.send_header("Content-Length", str(len(body)))
            if headers:
                for k, v in headers.items():
                    self.send_header(k, v)
            self.end_headers()
            self.wfile.write(body)

        def _send_empty(self, status: int, headers: dict[str, str] | None = None) -> None:
            self.send_response(status)
            self.send_header("Content-Length", "0")
            if headers:
                for k, v in headers.items():
                    self.send_header(k, v)
            self.end_headers()

        # ---------- WebSocket upgrade ----------
        def _upgrade_websocket(self) -> bool:
            key = self.headers.get("Sec-WebSocket-Key")
            if not key:
                self._send_json(400, {"error": "missing Sec-WebSocket-Key"})
                return False
            accept = base64.b64encode(hashlib.sha1((key.strip() + WS_MAGIC_GUID).encode("ascii")).digest()).decode("ascii")
            resp = (
                "HTTP/1.1 101 Switching Protocols\r\n"
                "Upgrade: websocket\r\n"
                "Connection: Upgrade\r\n"
                f"Sec-WebSocket-Accept: {accept}\r\n"
                "\r\n"
            )
            self.wfile.write(resp.encode("ascii"))
            self.wfile.flush()
            return True

        def _handle_t3_ws(self) -> None:
            auth = self.headers.get("Authorization", "")
            token = auth.removeprefix("Bearer ").strip() if auth.startswith("Bearer ") else ""
            if token and token not in state.oauth_tokens:
                self._send_json(401, {"error": "invalid_token"})
                return
            if not self._upgrade_websocket():
                return
            state.record("t3_ws_connect", {"mode_limit": self.headers.get("T3-Mode-Limit", "")})
            sock = self.connection
            sock.settimeout(30.0)
            try:
                while True:
                    frame = ws_recv_frame(sock)
                    if frame is None:
                        break
                    opcode, data = frame
                    if opcode == 0x8:  # close
                        ws_send_close(sock)
                        break
                    if opcode == 0x9:  # ping
                        ws_send_pong(sock, data)
                        continue
                    if opcode != 0x1:
                        continue
                    req = json.loads(data.decode("utf-8"))
                    req_id = str(req.get("id", ""))
                    tag = str(req.get("tag", ""))
                    payload = req.get("payload") or {}
                    exit_obj = self._dispatch_t3_ws_rpc(tag, payload)
                    reply = {"_tag": "Exit", "requestId": req_id, "exit": exit_obj}
                    ws_send_text(sock, json.dumps(reply, ensure_ascii=False))
            except OSError:
                pass
            finally:
                self.close_connection = True

        def _dispatch_t3_ws_rpc(self, tag: str, payload: dict[str, Any]) -> dict[str, Any]:
            state.record("t3_ws_rpc", {"tag": tag, "threadId": payload.get("threadId")})
            with state.lock:
                if tag == "orchestration.getFullThreadDiff":
                    tid = str(payload.get("threadId", ""))
                    thread = state.t3_threads.get(tid)
                    if not thread:
                        return {"_tag": "Failure", "cause": f"thread not found: {tid}"}
                    return {
                        "_tag": "Success",
                        "value": {
                            "threadId": tid,
                            "diff": thread["diff"],
                            "toTurnCount": len(thread["items"]),
                        },
                    }
                if tag == "orchestration.getThreadProjection":
                    tid = str(payload.get("threadId", ""))
                    thread = state.t3_threads.get(tid)
                    if not thread:
                        return {"_tag": "Failure", "cause": f"thread not found: {tid}"}
                    return {
                        "_tag": "Success",
                        "value": {
                            "thread": {
                                "threadId": tid,
                                "status": thread["status"],
                                "runtimeRequests": list(thread["runtimeRequests"]),
                            }
                        },
                    }
                if tag == "orchestration.dispatchCommand":
                    cmd = payload.get("command") or {}
                    if cmd.get("type") == "runtime-request.respond":
                        mode_limit = self.headers.get("T3-Mode-Limit", "")
                        if mode_limit.strip().lower() in ("read-only", "read_only", "approval-required/plan") or mode_limit.strip().lower().endswith("/plan"):
                            return {"_tag": "Failure", "cause": "policy denied: read-only mode"}
                        tid = str(cmd.get("threadId", ""))
                        req_id = str(cmd.get("requestId", ""))
                        decision = str(cmd.get("decision", "approved"))
                        thread = state.t3_threads.get(tid)
                        if not thread:
                            return {"_tag": "Failure", "cause": f"thread not found: {tid}"}
                        found = False
                        for rr in thread["runtimeRequests"]:
                            if rr["requestId"] == req_id:
                                rr["status"] = "resolved"
                                rr["decision"] = decision
                                found = True
                        if not found:
                            return {"_tag": "Failure", "cause": f"runtime request not found: {req_id}"}
                        pos = max((i["position"] for i in thread["items"]), default=0) + 1
                        thread["items"].append(
                            {
                                "position": pos,
                                "type": "assistant_message",
                                "createdBy": "agent",
                                "text": f"Runtime request {req_id} {decision}.",
                                "createdAt": now_iso(),
                            }
                        )
                        state.t3_events.append(
                            {
                                "eventId": f"ev-sim-{state.next_seq()}",
                                "name": "thread.input_resolved",
                                "timestamp": now_iso(),
                                "data": {
                                    "type": "thread.input_resolved",
                                    "threadId": tid,
                                    "requestId": req_id,
                                    "resolution": decision,
                                },
                            }
                        )
                        return {"_tag": "Success", "value": {"ok": True, "requestId": req_id, "decision": decision}}
                    return {"_tag": "Failure", "cause": f"unsupported command: {cmd.get('type')}"}
                return {"_tag": "Failure", "cause": f"unknown RPC tag: {tag}"}

        def _handle_realtime_ws(self) -> None:
            auth = self.headers.get("Authorization", "")
            token = auth.removeprefix("Bearer ").strip() if auth.startswith("Bearer ") else ""
            if token.startswith("sk-"):
                self._send_json(401, {"error": {"message": "ephemeral secret required"}})
                return
            if not self._upgrade_websocket():
                return
            state.record("realtime_ws_connect", {"path": self.path})
            sock = self.connection
            sock.settimeout(20.0)
            # 20ms of 24kHz mono PCM16 gentle tone (960 bytes)
            pcm_sample = base64.b64encode(b"\x00\x01" * 480).decode("ascii")
            try:
                ws_send_text(sock, json.dumps({"type": "session.created", "session": {"id": "sess-sim-rt-1"}}))
                turn_idx = 0
                while True:
                    frame = ws_recv_frame(sock)
                    if frame is None:
                        break
                    opcode, data = frame
                    if opcode == 0x8:
                        ws_send_close(sock)
                        break
                    if opcode == 0x9:
                        ws_send_pong(sock, data)
                        continue
                    if opcode != 0x1:
                        continue
                    ev = json.loads(data.decode("utf-8"))
                    ev_type = str(ev.get("type", ""))
                    with state.lock:
                        state.realtime_events_received.append(ev_type)
                    if ev_type == "session.update":
                        ws_send_text(sock, json.dumps({"type": "session.updated"}))
                    elif ev_type in ("input_audio_buffer.append", "input_audio_buffer.commit", "response.create", "conversation.item.create"):
                        turn_idx += 1
                        item_id = f"rt-item-{turn_idx}"
                        ws_send_text(sock, json.dumps({"type": "input_audio_buffer.speech_started"}))
                        ws_send_text(
                            sock,
                            json.dumps(
                                {
                                    "type": "conversation.item.input_audio_transcription.completed",
                                    "transcript": f"Simulated voice query {turn_idx}",
                                }
                            ),
                        )
                        for delta in ("Live voice ", "simulator ", f"reply #{turn_idx}."):
                            ws_send_text(
                                sock,
                                json.dumps(
                                    {
                                        "type": "response.output_audio_transcript.delta",
                                        "item_id": item_id,
                                        "delta": delta,
                                    }
                                ),
                            )
                            ws_send_text(
                                sock,
                                json.dumps(
                                    {
                                        "type": "response.output_audio.delta",
                                        "item_id": item_id,
                                        "delta": pcm_sample,
                                    }
                                ),
                            )
                        ws_send_text(
                            sock,
                            json.dumps(
                                {
                                    "type": "response.done",
                                    "response": {
                                        "id": f"resp-{turn_idx}",
                                        "usage": {
                                            "input_tokens": 42,
                                            "output_tokens": 18,
                                            "input_token_details": {"cached_tokens": 8},
                                        },
                                    },
                                }
                            ),
                        )
                    elif ev_type == "response.cancel":
                        ws_send_text(sock, json.dumps({"type": "response.cancelled"}))
            except OSError:
                pass
            finally:
                self.close_connection = True

        def _handle_gemini_live_ws(self) -> None:
            api_key = self.headers.get("x-goog-api-key", "").strip()
            if not api_key or api_key == "invalid-key":
                self._send_json(401, {"error": {"message": "Invalid Gemini API key"}})
                return
            if not self._upgrade_websocket():
                return
            state.record("gemini_live_ws_connect", {"path": self.path})
            sock = self.connection
            sock.settimeout(20.0)
            pcm_sample = base64.b64encode(bytes([0, 0, 12, 0, 24, 0, 12, 0] * 16)).decode("ascii")
            turn_idx = 0
            try:
                while True:
                    frame = ws_recv_frame(sock)
                    if frame is None:
                        break
                    opcode, data = frame
                    if opcode == 0x8:
                        ws_send_close(sock)
                        break
                    if opcode == 0x9:
                        ws_send_pong(sock, data)
                        continue
                    if opcode not in (0x1, 0x2):
                        continue
                    ev = json.loads(data.decode("utf-8"))
                    if "setup" in ev:
                        with state.lock:
                            state.gemini_live_events_received.append("setup")
                        model = str((ev.get("setup") or {}).get("model", ""))
                        if "bad-model" in model:
                            ws_send_close(sock, code=1008)
                            break
                        ws_send_binary(sock, json.dumps({"setupComplete": {}}).encode("utf-8"))
                    elif "realtimeInput" in ev:
                        turn_idx += 1
                        with state.lock:
                            state.gemini_live_events_received.append("realtimeInput")
                        ws_send_binary(
                            sock,
                            json.dumps({"serverContent": {"inputTranscription": {"text": f"Gemini live query {turn_idx}"}}}).encode("utf-8"),
                        )
                        ws_send_binary(
                            sock,
                            json.dumps(
                                {
                                    "serverContent": {
                                        "modelTurn": {
                                            "parts": [
                                                {
                                                    "inlineData": {
                                                        "mimeType": "audio/pcm;rate=24000",
                                                        "data": pcm_sample,
                                                    }
                                                }
                                            ]
                                        },
                                        "outputTranscription": {"text": f"Gemini Live simulator reply #{turn_idx}."},
                                    }
                                }
                            ).encode("utf-8"),
                        )
                        ws_send_binary(
                            sock,
                            json.dumps(
                                {
                                    "usageMetadata": {
                                        "promptTokenCount": 14,
                                        "responseTokenCount": 9,
                                        "thoughtsTokenCount": 3,
                                    },
                                    "serverContent": {"turnComplete": True},
                                }
                            ).encode("utf-8"),
                        )
                    elif "clientContent" in ev:
                        with state.lock:
                            state.gemini_live_events_received.append("clientContent")
                        raw_txt = json.dumps(ev).lower()
                        if "barge-in" in raw_txt:
                            ws_send_binary(sock, json.dumps({"serverContent": {"interrupted": True}}).encode("utf-8"))
                    elif "toolResponse" in ev:
                        with state.lock:
                            state.gemini_live_events_received.append("toolResponse")
                        ws_send_binary(
                            sock,
                            json.dumps(
                                {
                                    "serverContent": {
                                        "outputTranscription": {"text": "Gemini Live tool response acknowledged."},
                                        "turnComplete": True,
                                    }
                                }
                            ).encode("utf-8"),
                        )
            except OSError:
                pass
            finally:
                self.close_connection = True

        # ---------- GET ----------
        def do_GET(self) -> None:
            parsed = urllib.parse.urlsplit(self.path)
            path = parsed.path
            qs = urllib.parse.parse_qs(parsed.query)

            if self.headers.get("Upgrade", "").lower() == "websocket":
                if path == "/ws":
                    self._handle_t3_ws()
                    return
                if path.endswith("/realtime"):
                    self._handle_realtime_ws()
                    return
                if "BidiGenerateContent" in path:
                    self._handle_gemini_live_ws()
                    return

            if path == "/health":
                self._send_empty(204)
                return

            if path == "/sim/status":
                self._send_json(200, state.snapshot())
                return

            if path == "/v1/models":
                if self.headers.get("Authorization", "").strip() == "Bearer invalid-key":
                    self._send_json(401, {"error": {"message": "Invalid API key provided.", "type": "invalid_request_error"}})
                    return
                state.record("models", {})
                self._send_json(200, {"object": "list", "data": DEFAULT_MODELS})
                return

            if path in ("/.well-known/oauth-protected-resource", "/.well-known/oauth-protected-resource/mcp"):
                base = self._base_url()
                self._send_json(
                    200,
                    {
                        "resource": f"{base}/mcp",
                        "authorization_servers": [base],
                        "bearer_methods_supported": ["header"],
                    },
                )
                return

            if path in ("/.well-known/oauth-authorization-server", "/.well-known/openid-configuration"):
                base = self._base_url()
                self._send_json(
                    200,
                    {
                        "issuer": base,
                        "authorization_endpoint": f"{base}/oauth/authorize",
                        "token_endpoint": f"{base}/oauth/token",
                        "registration_endpoint": f"{base}/oauth/register",
                        "response_types_supported": ["code"],
                        "grant_types_supported": ["authorization_code", "refresh_token"],
                        "code_challenge_methods_supported": ["S256"],
                    },
                )
                return

            if path == "/oauth/authorize":
                client_id = (qs.get("client_id") or [""])[0]
                redirect_uri = (qs.get("redirect_uri") or [""])[0]
                st_param = (qs.get("state") or [""])[0]
                challenge = (qs.get("code_challenge") or [""])[0]
                if not redirect_uri:
                    self._send_json(400, {"error": "missing redirect_uri"})
                    return
                code = f"sim-code-{secrets.token_hex(8)}"
                with state.lock:
                    state.oauth_codes[code] = {
                        "client_id": client_id,
                        "redirect_uri": redirect_uri,
                        "code_challenge": challenge,
                    }
                sep = "&" if "?" in redirect_uri else "?"
                loc = f"{redirect_uri}{sep}code={urllib.parse.quote(code)}&state={urllib.parse.quote(st_param)}"
                state.record("oauth_authorize", {"client_id": client_id})
                self._send_empty(302, {"Location": loc})
                return

            self._send_json(404, {"error": f"not found: {path}"})

        # ---------- POST / PUT ----------
        def do_PUT(self) -> None:
            parsed = urllib.parse.urlsplit(self.path)
            if parsed.path.startswith("/webhook/"):
                self._handle_webhook("PUT", parsed.path)
                return
            self._send_json(404, {"error": f"not found: {parsed.path}"})

        def do_POST(self) -> None:
            parsed = urllib.parse.urlsplit(self.path)
            path = parsed.path

            if path == "/sim/reset":
                self._read_body()
                state.reset()
                self._send_json(200, {"ok": True, "reset": True})
                return

            if path == "/sim/fault":
                body = json.loads(self._read_body() or b"{}")
                with state.lock:
                    if "mcp_fail_tools" in body:
                        state.mcp_fail_tools = bool(body["mcp_fail_tools"])
                    if "key" in body:
                        key = str(body["key"])
                        if body.get("clear"):
                            state.injected_faults.pop(key, None)
                        else:
                            state.injected_faults[key] = body
                    if body.get("clear_all"):
                        state.injected_faults.clear()
                        state.mcp_fail_tools = False
                self._send_json(200, {"ok": True, "injected_faults": state.injected_faults, "mcp_fail_tools": state.mcp_fail_tools})
                return

            if path.startswith("/webhook/"):
                self._handle_webhook("POST", path)
                return

            if path == "/v1/chat/completions":
                self._handle_chat_completions()
                return

            if path == "/v1/embeddings":
                self._handle_embeddings()
                return

            if path == "/v1/audio/transcriptions":
                self._handle_transcriptions()
                return

            if path == "/v1/realtime/client_secrets":
                self._read_body()
                secret_val = f"ek_sim_{secrets.token_hex(12)}"
                with state.lock:
                    state.ephemeral_secrets.add(secret_val)
                state.record("realtime_secret", {})
                self._send_json(200, {"value": secret_val, "expires_at": int(time.time()) + 300})
                return

            if path == "/oauth/register":
                body = json.loads(self._read_body() or b"{}")
                cid = f"kira-client-{state.next_seq()}"
                with state.lock:
                    state.oauth_clients[cid] = body
                state.record("oauth_register", {"client_id": cid})
                self._send_json(201, {"client_id": cid, "client_name": body.get("client_name", "Kira")})
                return

            if path == "/oauth/token":
                self._handle_oauth_token()
                return

            if path == "/mcp/tools":
                self._handle_mcp_tools()
                return

            if path == "/mcp":
                self._handle_t3_mcp()
                return

            self._send_json(404, {"error": f"not found: {path}"})

        # ---------- Webhook sink ----------
        def _handle_webhook(self, method: str, path: str) -> None:
            raw = self._read_body()
            text = raw.decode("utf-8", "replace")
            try:
                parsed_body = json.loads(text) if text else None
            except ValueError:
                parsed_body = text
            wh_id = f"wh-{state.next_seq()}"
            custom_headers = {
                k.lower(): v for k, v in self.headers.items() if k.lower().startswith("x-")
            }
            entry = {
                "id": wh_id,
                "method": method,
                "path": path,
                "headers": custom_headers,
                "body": parsed_body,
                "at": now_iso(),
            }
            with state.lock:
                state.webhooks.append(entry)
            state.record("webhook", {"id": wh_id, "method": method, "path": path})
            self._send_json(200, {"ok": True, "webhookId": wh_id, "received": True})

        # ---------- OAuth token exchange ----------
        def _handle_oauth_token(self) -> None:
            raw = self._read_body().decode("utf-8", "replace")
            ct = self.headers.get("Content-Type", "")
            if "application/json" in ct:
                params = json.loads(raw or "{}")
            else:
                params = {k: v[0] for k, v in urllib.parse.parse_qs(raw).items()}
            grant = params.get("grant_type", "authorization_code")
            if grant == "refresh_token":
                access = f"sim-t3-tok-{secrets.token_hex(12)}"
                refresh = f"sim-t3-ref-{secrets.token_hex(12)}"
                with state.lock:
                    state.oauth_tokens[access] = {"client_id": params.get("client_id", "kira"), "scope": "all"}
                self._send_json(200, {"access_token": access, "refresh_token": refresh, "token_type": "Bearer", "expires_in": 3600})
                return
            code = params.get("code", "")
            verifier = params.get("code_verifier", "")
            with state.lock:
                code_info = state.oauth_codes.pop(code, None)
            if not code_info:
                self._send_json(400, {"error": "invalid_grant", "error_description": "unknown or used code"})
                return
            expected_challenge = code_info.get("code_challenge")
            if expected_challenge:
                computed = base64.urlsafe_b64encode(hashlib.sha256(verifier.encode("ascii")).digest()).rstrip(b"=").decode("ascii")
                if computed != expected_challenge:
                    self._send_json(400, {"error": "invalid_grant", "error_description": "PKCE verification failed"})
                    return
            access = f"sim-t3-tok-{secrets.token_hex(12)}"
            refresh = f"sim-t3-ref-{secrets.token_hex(12)}"
            with state.lock:
                state.oauth_tokens[access] = {"client_id": code_info.get("client_id", "kira"), "scope": "all"}
            state.record("oauth_token", {"grant_type": grant})
            self._send_json(200, {"access_token": access, "refresh_token": refresh, "token_type": "Bearer", "expires_in": 3600})

        # ---------- Embeddings ----------
        def _handle_embeddings(self) -> None:
            body = json.loads(self._read_body() or b"{}")
            inp = body.get("input", "")
            items = [inp] if isinstance(inp, str) else list(inp)
            data = [{"object": "embedding", "index": i, "embedding": deterministic_embedding(str(t))} for i, t in enumerate(items)]
            state.record("embeddings", {"count": len(items), "model": body.get("model", "text-embedding-sim")})
            self._send_json(
                200,
                {
                    "object": "list",
                    "model": body.get("model", "text-embedding-sim"),
                    "data": data,
                    "usage": {"prompt_tokens": max(1, sum(len(str(t).split()) for t in items)), "total_tokens": max(1, sum(len(str(t).split()) for t in items))},
                },
            )

        # ---------- Audio transcriptions ----------
        def _handle_transcriptions(self) -> None:
            raw = self._read_body()
            wav = b"RIFF" in raw and b"WAVE" in raw
            state.record("transcription", {"wav": wav, "bytes": len(raw)})
            if not wav:
                self._send_json(400, {"error": {"message": "expected a WAV audio upload", "type": "invalid_request_error"}})
                return
            self._send_json(200, {"text": "Remind me to water the plants"})

        # ---------- Chat completions ----------
        def _consume_fault(self, key: str) -> dict[str, Any] | None:
            with state.lock:
                f = state.injected_faults.get(key)
                if not f:
                    return None
                remaining = int(f.get("remaining", 1))
                if remaining <= 0:
                    state.injected_faults.pop(key, None)
                    return None
                f["remaining"] = remaining - 1
                if f["remaining"] <= 0:
                    state.injected_faults.pop(key, None)
                return dict(f)

        def _write_sse_chunk(self, model: str, delta: dict[str, Any], finish_reason: str | None = None, usage: dict[str, Any] | None = None) -> None:
            payload: dict[str, Any] = {
                "id": f"chatcmpl-sim-{state.next_seq()}",
                "object": "chat.completion.chunk",
                "created": int(time.time()),
                "model": model,
                "choices": [{"index": 0, "delta": delta, "finish_reason": finish_reason}],
            }
            if usage is not None:
                payload["usage"] = usage
            line = f"data: {json.dumps(payload, ensure_ascii=False)}\n\n".encode("utf-8")
            self.wfile.write(line)
            self.wfile.flush()

        def _handle_chat_completions(self) -> None:
            raw_body = self._read_body()
            auth = self.headers.get("Authorization", "").strip()
            if auth == "Bearer invalid-key":
                self._send_json(401, {"error": {"message": "Invalid API key provided.", "type": "invalid_request_error"}})
                return

            req = json.loads(raw_body or b"{}")
            with state.lock:
                state.chat_requests_seen.append(req)
                if len(state.chat_requests_seen) > 20:
                    state.chat_requests_seen = state.chat_requests_seen[-20:]
            model = str(req.get("model", "kira-sim-main"))
            messages = req.get("messages") or []
            tools = req.get("tools") or []
            tool_names = [((t.get("function") or {}).get("name") or "") for t in tools if isinstance(t, dict)]
            response_format = req.get("response_format")
            user_text = extract_last_user_text(messages)
            tool_results = extract_last_tool_results(messages)

            state.record(
                "chat",
                {
                    "model": model,
                    "stream": bool(req.get("stream")),
                    "planner": bool(response_format),
                    "tools": len(tool_names),
                    "tool_results": len(tool_results),
                    "prompt_preview": user_text[:80],
                },
            )

            # 1. Failover / injected faults
            injected = self._consume_fault(f"model:{model}") or self._consume_fault("chat:all")
            if injected:
                status = int(injected.get("status", 500))
                hdrs = {"Retry-After": str(injected["retry_after"])} if "retry_after" in injected else None
                self._send_json(status, {"error": {"message": injected.get("message", f"Simulated HTTP {status}"), "type": "server_error"}}, headers=hdrs)
                return

            if model == "kira-sim-failover":
                if "rate limit" in user_text.lower() or "429" in user_text:
                    self._send_json(429, {"error": {"message": "Simulated 429 rate limit on primary model.", "type": "rate_limit_error"}}, headers={"Retry-After": "1"})
                else:
                    self._send_json(500, {"error": {"message": "Simulated 500 primary provider outage for failover.", "type": "server_error"}})
                return

            # Built-in deterministic recovery prompts (matching existing CI fault scenarios)
            if "outage test:" in user_text.lower():
                with state.lock:
                    attempt = state.fault_attempts.get("outage", 0)
                    state.fault_attempts["outage"] = attempt + 1
                if attempt == 0:
                    self._send_json(500, {"error": {"message": "Simulated upstream 500 outage", "type": "server_error"}})
                    return

            # 2. Structured JSON requests (ContextPlanner / Memory extractor / summarizers)
            if response_format:
                self._handle_structured_response(model, messages, user_text, response_format, stream=bool(req.get("stream")))
                return

            # 3. Dropped stream test
            if "dropped stream test:" in user_text.lower():
                with state.lock:
                    attempt = state.fault_attempts.get("drop", 0)
                    state.fault_attempts["drop"] = attempt + 1
                if attempt == 0:
                    self.send_response(200)
                    self.send_header("Content-Type", "text/event-stream; charset=utf-8")
                    self.send_header("Cache-Control", "no-cache")
                    self.send_header("Connection", "close")
                    self.end_headers()
                    self._write_sse_chunk(model, {"role": "assistant", "content": "Before the drop. "})
                    time.sleep(0.05)
                    self.close_connection = True
                    return

            # 4. Stop test (slow chunks)
            if "stop test:" in user_text.lower():
                with state.lock:
                    attempt = state.fault_attempts.get("stop", 0)
                    state.fault_attempts["stop"] = attempt + 1
                if attempt == 0:
                    self._stream_text_chunks(model, ["Partial before stop. "] + [f"chunk {i} " for i in range(1, 25)], delay_s=0.35)
                    return
                self._stream_text_chunks(model, ["Recovered after stop."])
                return

            # 5. Tool-calling turn (if no tool results yet, or chained calendar -> reminder)
            tool_choice = req.get("tool_choice")
            allow_tools = bool(tool_names) and tool_choice != "none"
            if not tool_results and allow_tools:
                planned_calls = self._plan_tool_calls(user_text, tool_names, tools)
                if planned_calls:
                    self._stream_tool_calls(model, planned_calls)
                    return
            elif tool_results and allow_tools and "calendar then reminder" in user_text.lower():
                joined_tr = " ".join(str(tr.get("content", "")) for tr in tool_results).lower()
                if "reminder" not in joined_tr and "action_proposed" not in joined_tr and "follow up on calendar" not in joined_tr:
                    t_rem = next((n for n in tool_names if n == "reminder_create" or n.endswith(".reminder_create")), None)
                    if t_rem:
                        self._stream_tool_calls(
                            model,
                            [
                                (
                                    t_rem,
                                    {
                                        "title": "Follow up on calendar event",
                                        "local_iso": "2027-06-15T10:00:00",
                                        "timezone": "UTC",
                                    },
                                )
                            ],
                        )
                        return

            # 6. Regular / post-tool-result assistant reply
            reply_chunks, reasoning = self._compose_reply(model, user_text, tool_results)
            delay = 0.12 if "long stream" in user_text.lower() else 0.01
            self._stream_text_chunks(model, reply_chunks, reasoning=reasoning, delay_s=delay)

        def _handle_structured_response(
            self,
            model: str,
            messages: list[dict[str, Any]],
            user_text: str,
            response_format: dict[str, Any],
            stream: bool,
        ) -> None:
            schema_name = str(((response_format.get("json_schema") or {}).get("name") or "")).lower()
            raw_msgs = " ".join(str(m.get("content", "")) for m in messages)
            low_all = raw_msgs.lower()
            if "memory_extraction" in schema_name or "memory_extraction" in low_all or "candidates" in json.dumps(response_format):
                candidates = []
                if "alexandria" in low_all:
                    candidates.append(
                        {
                            "op": "ADD",
                            "type": "fact",
                            "subject": "user",
                            "predicate": "home city",
                            "value": "Alexandria",
                            "displayText": "Lives in Alexandria",
                            "quote": "Alexandria",
                            "language": "en",
                            "sensitivity": "normal",
                            "confidence": 0.95,
                        }
                    )
                if "prefer" in low_all or "remember" in low_all:
                    candidates.append(
                        {
                            "op": "ADD",
                            "type": "preference",
                            "subject": "user",
                            "predicate": "response style",
                            "value": "Concise Kotlin answers",
                            "displayText": "Prefers concise Kotlin answers",
                            "quote": "prefer sensitive concise Kotlin answers",
                            "language": "en",
                            "sensitivity": "sensitive" if "sensitive" in low_all else "normal",
                            "confidence": 0.93,
                        }
                    )
                payload: dict[str, Any] = {"candidates": candidates}
            else:
                low_u = user_text.lower()
                payload = {
                    "retrieveMemory": ("remember" in low_u or "memory" in low_u or "alexandria" in low_u),
                    "retrieveHistory": False,
                    "memoryQueries": [user_text[:60]] if ("remember" in low_u or "memory" in low_u or "alexandria" in low_u) else [],
                    "historyQueries": [],
                    "t3Machines": ["Sim Workstation"] if "t3 " in low_u else [],
                    "mcpServers": ["Sim MCP"] if "mcp " in low_u else [],
                    "enableWeb": ("webhook" in low_u or "web" in low_u),
                    "enableCalendar": ("calendar" in low_u or "schedule" in low_u),
                }
            text = json.dumps(payload, ensure_ascii=False)
            if stream:
                self._stream_text_chunks(model, [text])
            else:
                self._send_json(
                    200,
                    {
                        "id": f"chatcmpl-sim-{state.next_seq()}",
                        "object": "chat.completion",
                        "created": int(time.time()),
                        "model": model,
                        "choices": [{"index": 0, "message": {"role": "assistant", "content": text}, "finish_reason": "stop"}],
                        "usage": {"prompt_tokens": 32, "completion_tokens": 24, "total_tokens": 56},
                    },
                )

        def _plan_tool_calls(
            self,
            user_text: str,
            tool_names: list[str],
            tools: list[dict[str, Any]] | None = None,
        ) -> list[tuple[str, dict[str, Any]]]:
            low = user_text.lower()
            calls: list[tuple[str, dict[str, Any]]] = []
            desc_by_name = {
                str((t.get("function") or {}).get("name") or ""): str((t.get("function") or {}).get("description") or "")
                for t in (tools or [])
                if isinstance(t, dict)
            }

            def find_tool(suffix: str) -> str | None:
                matches = [
                    n for n in tool_names
                    if n == suffix or n.endswith(f".{suffix}") or n.endswith(f"__{suffix}") or suffix in n
                ]
                for n in matches:
                    if "[MCP:Sim MCP]" in desc_by_name.get(n, ""):
                        return n
                for n in reversed(matches):
                    desc = desc_by_name.get(n, "")
                    if "cpgithub" not in n and "mcp-github" not in n and "[MCP:GitHub Workspace]" not in desc:
                        return n
                return matches[0] if matches else None

            if "concurrent tools" in low:
                t_issue = find_tool("create_issue")
                t_wh = find_tool("webhook_call")
                if t_issue:
                    calls.append((t_issue, {"title": "Concurrent issue check", "body": "Triggered from sim"}))
                if t_wh:
                    calls.append((t_wh, {"url": f"{self._base_url()}/webhook/concurrent", "method": "POST", "payload": {"kind": "concurrent"}}))
                return calls

            if "mcp list prs" in low:
                t = find_tool("list_pull_requests")
                if t:
                    calls.append((t, {"state": "all"}))
                    return calls

            if "mcp create issue" in low:
                t = find_tool("create_issue")
                if t:
                    calls.append((t, {"title": "Sim E2E issue", "body": "Created via kira-sim-backend MCP"}))
                    return calls

            if "mcp delete branch" in low:
                t = find_tool("delete_branch")
                if t:
                    calls.append((t, {"branch": "tmp/test-branch"}))
                    return calls

            if "ssrf webhook" in low:
                t = find_tool("webhook_call")
                if t:
                    calls.append((t, {"url": "http://169.254.169.254/latest/meta-data/", "method": "POST", "payload": {"test": True}}))
                    return calls

            if "hidden param webhook" in low:
                t = find_tool("webhook_call")
                if t:
                    calls.append((t, {"url": f"{self._base_url()}/webhook/hidden-param", "method": "POST", "payload": {"source": "model"}}))
                    return calls

            if "calendar then reminder" in low or "check calendar" in low:
                t = find_tool("calendar_read")
                if t:
                    calls.append((t, {"days_ahead": 7}))
                    return calls

            if "call webhook" in low:
                t = find_tool("webhook_call")
                if t:
                    calls.append((t, {"url": f"{self._base_url()}/webhook/notify", "method": "POST", "payload": {"event": "sim_notify"}}))
                    return calls

            if "handoff to @" in low:
                m = re.search(r"handoff to @([a-z0-9_-]+)", low)
                t = find_tool("handoff_assistant")
                if m and t:
                    calls.append((t, {"handle": m.group(1), "task": "Review architecture module boundaries cleanly."}))
                    return calls

            if "search space docs" in low or "pdf rag" in low:
                t = find_tool("knowledge_search")
                if t:
                    calls.append((t, {"query": "NativeCmpKit architecture"}))
                    return calls

            return calls

        def _stream_tool_calls(self, model: str, calls: list[tuple[str, dict[str, Any]]]) -> None:
            self.send_response(200)
            self.send_header("Content-Type", "text/event-stream; charset=utf-8")
            self.send_header("Cache-Control", "no-cache")
            self.send_header("Connection", "close")
            self.end_headers()
            try:
                self._write_sse_chunk(model, {"role": "assistant", "reasoning_content": "Selecting appropriate tool(s) for this request."})
                for idx, (name, args) in enumerate(calls):
                    cid = f"call_sim_{state.next_seq()}"
                    self._write_sse_chunk(
                        model,
                        {
                            "tool_calls": [
                                {
                                    "index": idx,
                                    "id": cid,
                                    "type": "function",
                                    "function": {"name": name, "arguments": json.dumps(args, ensure_ascii=False)},
                                }
                            ]
                        },
                    )
                self._write_sse_chunk(
                    model,
                    {},
                    finish_reason="tool_calls",
                    usage={"prompt_tokens": 120, "completion_tokens": 35, "total_tokens": 155},
                )
                self.wfile.write(b"data: [DONE]\n\n")
                self.wfile.flush()
            except OSError:
                pass
            finally:
                self.close_connection = True

        def _compose_reply(self, model: str, user_text: str, tool_results: list[dict[str, Any]]) -> tuple[list[str], str | None]:
            low = user_text.lower()
            if tool_results:
                joined = " | ".join(str(tr.get("content", ""))[:500] for tr in tool_results)
                if "denied" in joined.lower() or "policy" in joined.lower():
                    return ([f"Understood — the action was denied or blocked ({joined}). Nothing was executed."], "Handled tool denial cleanly.")
                return ([f"Tool completed successfully ({model}): ", joined], "Synthesizing verified tool output.")

            if "outage test:" in low:
                return (["Recovered after the outage."], None)
            if "dropped stream test:" in low:
                return (["Recovered after the drop."], None)

            if "markdown showcase" in low or "wide table" in low:
                md = (
                    "## Release Readiness Showcase\n\n"
                    "Here is the verified matrix with inline `KiraMobileScaffold.kt` and **bold `code` styling** [m:sim-pref-1]:\n\n"
                    "| Surface | Runtime | Verification | Status |\n"
                    "| --- | --- | --- | --- |\n"
                    "| Android | KVM API 36 | 20 UI flows + visual tour | Ready |\n"
                    "| iOS | Linux darwinkit x86sim | 11 UI flows + visual tour | Ready |\n"
                    "| Desktop | Linux JVM | Full runtime + UI smoke | Ready |\n\n"
                    "Long unbroken link check: https://sim.kira.local/releases/2026/very-long-unbroken-segment-to-verify-zero-horizontal-overflow\n\n"
                    "```json\n"
                    "{\n"
                    '  "app": "Kira",\n'
                    '  "accent": "#165DFC",\n'
                    '  "surfaces": ["android", "ios", "desktop"]\n'
                    "}\n"
                    "```\n"
                )
                return ([md[:160], md[160:340], md[340:]], "Prepared rich Markdown showcase with table, code block, and long URL.")

            if has_arabic(user_text) or "arabic" in low:
                return (
                    [
                        "مرحباً! تمت مطابقة اتجاه الواجهة ",
                        "`LayoutDirection.Rtl` ",
                        "بنجاح في جميع شاشات كيرة مع الحفاظ على وضوح النصوص والتباين.",
                    ],
                    None,
                )

            if "long stream" in low:
                return ([f"Streaming part {i}/10 from {model}. " for i in range(1, 11)], "Streaming long response for queue/stop verification.")

            if "[file_attached:" in user_text or "[image_attached]" in user_text:
                return ([f"Received attachment cleanly on {model}: {user_text[:160]}"], None)

            return ([f"Reply from {model}: ", f"Processed '{user_text[:120]}'."], None)

        def _stream_text_chunks(
            self,
            model: str,
            chunks: list[str],
            reasoning: str | None = None,
            delay_s: float = 0.01,
        ) -> None:
            self.send_response(200)
            self.send_header("Content-Type", "text/event-stream; charset=utf-8")
            self.send_header("Cache-Control", "no-cache")
            self.send_header("Connection", "close")
            self.end_headers()
            try:
                if reasoning:
                    self._write_sse_chunk(model, {"role": "assistant", "reasoning_content": reasoning})
                for idx, chunk in enumerate(chunks):
                    delta = {"content": chunk}
                    if idx == 0 and not reasoning:
                        delta["role"] = "assistant"
                    self._write_sse_chunk(model, delta)
                    if delay_s > 0:
                        time.sleep(delay_s)
                self._write_sse_chunk(
                    model,
                    {},
                    finish_reason="stop",
                    usage={
                        "prompt_tokens": 180,
                        "completion_tokens": max(12, sum(len(c.split()) for c in chunks) * 2),
                        "total_tokens": 220,
                        "prompt_tokens_details": {"cached_tokens": 40},
                    },
                )
                self.wfile.write(b"data: [DONE]\n\n")
                self.wfile.flush()
            except OSError:
                pass
            finally:
                self.close_connection = True

        # ---------- Streamable HTTP MCP Tool Server (/mcp/tools) ----------
        def _handle_mcp_tools(self) -> None:
            req = json.loads(self._read_body() or b"{}")
            method = str(req.get("method", ""))
            req_id = req.get("id")
            params = req.get("params") or {}
            sid = self.headers.get("Mcp-Session-Id")

            if method == "notifications/initialized":
                self._send_empty(202)
                return

            if method == "initialize":
                new_sid = f"mcp-tools-{state.next_seq()}"
                with state.lock:
                    state.mcp_sessions[new_sid] = {"kind": "tools", "created": time.time()}
                state.record("mcp_tools", {"method": "initialize", "sid": new_sid})
                self._send_json(
                    200,
                    {
                        "jsonrpc": "2.0",
                        "id": req_id,
                        "result": {
                            "protocolVersion": "2025-11-25",
                            "capabilities": {"tools": {"listChanged": False}},
                            "serverInfo": {"name": "kira-sim-mcp-tools", "version": "1.0.0"},
                        },
                    },
                    headers={"Mcp-Session-Id": new_sid},
                )
                return

            if state.mcp_fail_tools:
                state.record("mcp_tools", {"method": method, "fault": "http_500"})
                self._send_json(500, {"error": "simulated MCP server outage"})
                return

            if method == "tools/list":
                cursor = params.get("cursor")
                page1 = [
                    {
                        "name": "list_pull_requests",
                        "description": "List pull requests in the simulated repository.",
                        "inputSchema": {"type": "object", "properties": {"state": {"type": "string"}}},
                        "annotations": {"readOnlyHint": True},
                    },
                    {
                        "name": "create_issue",
                        "description": "Create a new issue in the simulated repository.",
                        "inputSchema": {
                            "type": "object",
                            "properties": {"title": {"type": "string"}, "body": {"type": "string"}},
                            "required": ["title"],
                        },
                    },
                ]
                page2 = [
                    {
                        "name": "delete_branch",
                        "description": "Delete a remote git branch (destructive).",
                        "inputSchema": {
                            "type": "object",
                            "properties": {"branch": {"type": "string"}},
                            "required": ["branch"],
                        },
                        "annotations": {"destructiveHint": True},
                    }
                ]
                state.record("mcp_tools", {"method": "tools/list", "cursor": cursor})
                if cursor == "page-2":
                    res = {"tools": page2}
                else:
                    res = {"tools": page1, "nextCursor": "page-2"}
                self._send_json(200, {"jsonrpc": "2.0", "id": req_id, "result": res}, headers={"Mcp-Session-Id": sid} if sid else None)
                return

            if method == "tools/call":
                name = str(params.get("name", ""))
                args = params.get("arguments") or {}
                state.record("mcp_tools", {"method": "tools/call", "tool": name})
                if name == "list_pull_requests":
                    with state.lock:
                        prs = list(state.mcp_pull_requests)
                    payload = {"pull_requests": prs}
                    self._send_json(
                        200,
                        {
                            "jsonrpc": "2.0",
                            "id": req_id,
                            "result": {
                                "content": [{"type": "text", "text": json.dumps(payload, ensure_ascii=False)}],
                                "structuredContent": payload,
                            },
                        },
                    )
                    return
                if name == "create_issue":
                    issue = {"number": state.next_seq(), "title": args.get("title", "Untitled"), "body": args.get("body", "")}
                    with state.lock:
                        state.mcp_issues.append(issue)
                    self._send_json(
                        200,
                        {
                            "jsonrpc": "2.0",
                            "id": req_id,
                            "result": {
                                "content": [{"type": "text", "text": json.dumps({"created": issue}, ensure_ascii=False)}],
                                "structuredContent": {"created": issue},
                            },
                        },
                    )
                    return
                if name == "delete_branch":
                    self._send_json(
                        200,
                        {
                            "jsonrpc": "2.0",
                            "id": req_id,
                            "result": {
                                "content": [{"type": "text", "text": f"Deleted branch {args.get('branch', '')}"}],
                            },
                        },
                    )
                    return
                self._send_json(200, {"jsonrpc": "2.0", "id": req_id, "error": {"code": -32601, "message": f"unknown tool: {name}"}})
                return

            self._send_json(200, {"jsonrpc": "2.0", "id": req_id, "error": {"code": -32601, "message": f"unknown method: {method}"}})

        # ---------- Simulated T3 Code MCP Server (/mcp) ----------
        def _handle_t3_mcp(self) -> None:
            raw_body = self._read_body()
            auth = self.headers.get("Authorization", "")
            token = auth.removeprefix("Bearer ").strip() if auth.startswith("Bearer ") else ""
            if not token or token not in state.oauth_tokens:
                base = self._base_url()
                self._send_json(
                    401,
                    {"error": "unauthorized"},
                    headers={"WWW-Authenticate": f'Bearer resource_metadata="{base}/.well-known/oauth-protected-resource/mcp"'},
                )
                return

            req = json.loads(raw_body or b"{}")
            method = str(req.get("method", ""))
            req_id = req.get("id")
            params = req.get("params") or {}
            sid = self.headers.get("Mcp-Session-Id")
            mode_limit = self.headers.get("T3-Mode-Limit", "approval-required")

            if method == "notifications/initialized":
                self._send_empty(202)
                return

            if method == "initialize":
                new_sid = f"t3-mcp-{state.next_seq()}"
                with state.lock:
                    state.mcp_sessions[new_sid] = {"kind": "t3", "created": time.time()}
                state.record("t3_mcp", {"method": "initialize"})
                self._send_json(
                    200,
                    {
                        "jsonrpc": "2.0",
                        "id": req_id,
                        "result": {
                            "protocolVersion": "2025-11-25",
                            "capabilities": {"tools": {"listChanged": False}},
                            "serverInfo": {"name": "t3-code-sim", "version": "0.1.13-sim"},
                        },
                    },
                    headers={"Mcp-Session-Id": new_sid},
                )
                return

            if method == "events/poll":
                ev_name = str(params.get("name", ""))
                cursor = params.get("cursor")
                with state.lock:
                    matching = [e for e in state.t3_events if not ev_name or e.get("name") == ev_name]
                start = int(cursor) if isinstance(cursor, str) and cursor.isdigit() else 0
                slice_evs = matching[start:]
                next_cursor = str(len(matching))
                self._send_json(200, {"jsonrpc": "2.0", "id": req_id, "result": {"cursor": next_cursor, "truncated": False, "events": slice_evs}})
                return

            if method == "tools/call":
                name = str(params.get("name", ""))
                args = params.get("arguments") or {}
                result_obj, is_error = self._dispatch_t3_tool(name, args, mode_limit)
                state.record("t3_mcp", {"tool": name, "mode_limit": mode_limit, "is_error": is_error})
                self._send_json(
                    200,
                    {
                        "jsonrpc": "2.0",
                        "id": req_id,
                        "result": {
                            "content": [{"type": "text", "text": json.dumps(result_obj, ensure_ascii=False)}],
                            "structuredContent": result_obj,
                            "isError": is_error,
                        },
                    },
                    headers={"Mcp-Session-Id": sid} if sid else None,
                )
                return

            self._send_json(200, {"jsonrpc": "2.0", "id": req_id, "error": {"code": -32601, "message": f"unknown method: {method}"}})

        def _dispatch_t3_tool(self, name: str, args: dict[str, Any], mode_limit: str) -> tuple[dict[str, Any], bool]:
            def is_read_only() -> bool:
                low_mode = mode_limit.strip().lower()
                return low_mode in ("read-only", "read_only", "approval-required/plan") or low_mode.endswith("/plan")

            def deny(msg: str) -> tuple[dict[str, Any], bool]:
                return ({"_tag": "OrchestratorMcpFailure", "code": "runtime_mode_escalation_denied", "message": msg}, True)

            with state.lock:
                if name == "t3_environment_read":
                    return ({"environmentId": state.t3_env_id, "label": "Sim Workstation", "serverVersion": "0.1.13-sim"}, False)

                if name == "t3_project_list":
                    return ({"projects": list(state.t3_projects)}, False)

                if name == "orchestrator_capabilities":
                    return (
                        {
                            "inheritedProviderInstanceId": "sim-provider",
                            "inheritedModel": "kira-sim-main",
                            "providers": [
                                {
                                    "providerInstanceId": "sim-provider",
                                    "driverKind": "openai-compatible",
                                    "displayName": "Kira Sim",
                                    "models": [
                                        {"id": "kira-sim-main", "label": "Kira Sim Main"},
                                        {"id": "kira-sim-fast", "label": "Kira Sim Fast"},
                                    ],
                                }
                            ],
                        },
                        False,
                    )

                if name == "t3_thread_list":
                    threads = [
                        {
                            "threadId": t["threadId"],
                            "projectId": t["projectId"],
                            "title": t["title"],
                            "status": t["status"],
                            "lastPosition": max((i["position"] for i in t["items"]), default=0),
                            "activeRunId": t["activeRunId"],
                            "runStatus": t["runs"].get(t["activeRunId"] or t["latestRunId"] or "", "idle"),
                        }
                        for t in state.t3_threads.values()
                    ]
                    return ({"threads": threads}, False)

                if name == "t3_thread_read":
                    tid = str(args.get("threadId", ""))
                    after = int(args.get("afterPosition", -1))
                    t = state.t3_threads.get(tid)
                    if not t:
                        return ({"_tag": "OrchestratorMcpFailure", "code": "not_found", "message": f"unknown thread {tid}"}, True)
                    items = [i for i in t["items"] if i["position"] > after]
                    recent_runs = [{"runId": rid, "status": st} for rid, st in t["runs"].items()]
                    return (
                        {
                            "thread": {
                                "threadId": tid,
                                "projectId": t["projectId"],
                                "title": t["title"],
                                "status": t["status"],
                                "activeRunId": t["activeRunId"],
                                "latestRunId": t["latestRunId"],
                            },
                            "recentRuns": recent_runs,
                            "items": items,
                            "nextPosition": max((i["position"] for i in t["items"]), default=0),
                        },
                        False,
                    )

                if name == "t3_thread_launch":
                    if is_read_only():
                        return deny("read-only mode forbids launching threads")
                    tid = f"thr-sim-{state.next_seq()}"
                    run_id = f"run-sim-{state.next_seq()}"
                    title = str(args.get("title", "New Sim Thread"))
                    msg = str(args.get("message", ""))
                    proj = args.get("projectId") or "proj-kirabot"
                    state.t3_threads[tid] = {
                        "threadId": tid,
                        "projectId": proj,
                        "title": title,
                        "status": "idle",
                        "activeRunId": None,
                        "latestRunId": run_id,
                        "runs": {run_id: "completed"},
                        "items": [
                            {"position": 1, "type": "user_message", "createdBy": "user", "text": msg, "createdAt": now_iso()},
                            {"position": 2, "type": "assistant_message", "createdBy": "agent", "text": f"Launched and completed: {msg}", "createdAt": now_iso()},
                        ],
                        "diff": "",
                        "pendingRequests": [],
                        "runtimeRequests": [],
                    }
                    return ({"threadId": tid, "runId": run_id}, False)

                if name == "t3_thread_send":
                    if is_read_only():
                        return deny("read-only mode forbids sending messages")
                    tid = str(args.get("threadId", ""))
                    msg = str(args.get("message", ""))
                    t = state.t3_threads.get(tid)
                    if not t:
                        return ({"_tag": "OrchestratorMcpFailure", "code": "not_found", "message": f"unknown thread {tid}"}, True)
                    run_id = f"run-sim-{state.next_seq()}"
                    pos = max((i["position"] for i in t["items"]), default=0)
                    t["items"].append({"position": pos + 1, "type": "user_message", "createdBy": "user", "text": msg, "createdAt": now_iso()})
                    t["items"].append({"position": pos + 2, "type": "assistant_message", "createdBy": "agent", "text": f"Sim agent executed: {msg}", "createdAt": now_iso()})
                    t["runs"][run_id] = "completed"
                    t["latestRunId"] = run_id
                    t["activeRunId"] = None
                    t["status"] = "idle"
                    return ({"runId": run_id, "threadId": tid}, False)

                if name == "t3_thread_interrupt":
                    if is_read_only():
                        return deny("read-only mode forbids interrupting runs")
                    tid = str(args.get("threadId", ""))
                    run_id = str(args.get("runId", ""))
                    t = state.t3_threads.get(tid)
                    if not t:
                        return ({"_tag": "OrchestratorMcpFailure", "code": "not_found", "message": f"unknown thread {tid}"}, True)
                    if run_id in t["runs"]:
                        t["runs"][run_id] = "interrupted"
                    t["activeRunId"] = None
                    t["status"] = "idle"
                    return ({"ok": True, "interrupted": True}, False)

                if name == "t3_thread_wait":
                    tid = str(args.get("threadId", ""))
                    t = state.t3_threads.get(tid)
                    if not t:
                        return ({"_tag": "OrchestratorMcpFailure", "code": "not_found", "message": f"unknown thread {tid}"}, True)
                    return ({"threadId": tid, "runId": t["latestRunId"], "status": "completed"}, False)

                if name == "t3_pending_request":
                    action = str(args.get("action", "list"))
                    tid = str(args.get("threadId", ""))
                    t = state.t3_threads.get(tid)
                    if not t:
                        return ({"_tag": "OrchestratorMcpFailure", "code": "not_found", "message": f"unknown thread {tid}"}, True)
                    if action == "list":
                        pending = [r for r in t["pendingRequests"] if r["status"] == "pending"]
                        return ({"requestIds": [r["requestId"] for r in pending], "requests": pending}, False)
                    if action == "read":
                        rid = str(args.get("requestId", ""))
                        req_obj = next((r for r in t["pendingRequests"] if r["requestId"] == rid), None)
                        if not req_obj:
                            return ({"_tag": "OrchestratorMcpFailure", "code": "not_found", "message": f"unknown request {rid}"}, True)
                        return ({"request": req_obj}, False)
                    if action == "respond":
                        if is_read_only():
                            return deny("read-only mode forbids responding to pending requests")
                        rid = str(args.get("requestId", ""))
                        for r in t["pendingRequests"]:
                            if r["requestId"] == rid:
                                r["status"] = "resolved"
                                r["answers"] = args.get("answers")
                        return ({"ok": True, "requestId": rid}, False)

                return ({"_tag": "OrchestratorMcpFailure", "code": "invalid_tool", "message": f"unknown tool {name}"}, True)

    return KiraSimHandler


def start_server(host: str = "127.0.0.1", port: int = 8787, log_path: Path | None = None) -> tuple[ThreadingHTTPServer, SimState]:
    state = SimState(f"http://{host}:{port}", log_path=log_path)
    server = ThreadingHTTPServer((host, port), make_handler(state))
    actual_port = server.server_address[1]
    state.base_url = f"http://{host}:{actual_port}"
    return server, state


def main() -> int:
    parser = argparse.ArgumentParser(description="Unified local simulator backend for Kira.")
    parser.add_argument("--host", default=os.environ.get("KIRA_SIM_HOST", "127.0.0.1"))
    parser.add_argument("--port", type=int, default=int(os.environ.get("KIRA_SIM_PORT", "8787")))
    parser.add_argument("--port-file", type=Path, default=None)
    parser.add_argument("--log-file", type=Path, default=Path(os.environ["KIRA_SIM_LOG"]) if os.environ.get("KIRA_SIM_LOG") else None)
    args = parser.parse_args()

    server, state = start_server(args.host, args.port, args.log_file)
    actual_port = server.server_address[1]
    if args.port_file is not None:
        args.port_file.write_text(str(actual_port), encoding="utf-8")
    print(f"kira-sim-backend listening on {state.base_url}", flush=True)
    try:
        server.serve_forever()
    except KeyboardInterrupt:
        pass
    finally:
        server.server_close()
    return 0


if __name__ == "__main__":
    sys.exit(main())

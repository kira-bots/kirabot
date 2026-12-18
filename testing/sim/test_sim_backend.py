#!/usr/bin/env python3
"""Self-test suite for testing/sim/kira-sim-backend.py covering every simulated protocol."""

from __future__ import annotations

import base64
import hashlib
import importlib.util
import json
import os
import secrets
import socket
import struct
import threading
import urllib.error
import urllib.parse
import urllib.request
from pathlib import Path

SIM_PATH = Path(__file__).resolve().parent / "kira-sim-backend.py"
spec = importlib.util.spec_from_file_location("kira_sim_backend", SIM_PATH)
assert spec and spec.loader
sim = importlib.util.module_from_spec(spec)
spec.loader.exec_module(sim)


def http_req(url: str, method: str = "GET", body: bytes | dict | None = None, headers: dict[str, str] | None = None, follow_redirects: bool = True):
    hdrs = dict(headers or {})
    data = None
    if isinstance(body, dict):
        data = json.dumps(body).encode("utf-8")
        hdrs.setdefault("Content-Type", "application/json")
    elif isinstance(body, bytes):
        data = body

    class NoRedirect(urllib.request.HTTPRedirectHandler):
        def redirect_request(self, req, fp, code, msg, headers, newurl):
            return None

    opener = urllib.request.build_opener() if follow_redirects else urllib.request.build_opener(NoRedirect())
    req = urllib.request.Request(url, data=data, headers=hdrs, method=method)
    try:
        with opener.open(req, timeout=10) as resp:
            return resp.status, dict(resp.headers), resp.read()
    except urllib.error.HTTPError as err:
        return err.code, dict(err.headers), err.read()


def ws_connect(host: str, port: int, path: str, headers: dict[str, str] | None = None) -> tuple[socket.socket, bytes]:
    sock = socket.create_connection((host, port), timeout=10)
    key = base64.b64encode(secrets.token_bytes(16)).decode("ascii")
    lines = [
        f"GET {path} HTTP/1.1",
        f"Host: {host}:{port}",
        "Upgrade: websocket",
        "Connection: Upgrade",
        f"Sec-WebSocket-Key: {key}",
        "Sec-WebSocket-Version: 13",
    ]
    for k, v in (headers or {}).items():
        lines.append(f"{k}: {v}")
    sock.sendall(("\r\n".join(lines) + "\r\n\r\n").encode("ascii"))
    buf = b""
    while b"\r\n\r\n" not in buf:
        buf += sock.recv(4096)
    head, leftover = buf.split(b"\r\n\r\n", 1)
    assert b"101 Switching Protocols" in head, f"WS upgrade failed: {head!r}"
    return sock, leftover


def ws_recv_from_buf(sock: socket.socket, pending: bytearray) -> tuple[int, bytes]:
    def need(n: int) -> bytes:
        while len(pending) < n:
            chunk = sock.recv(4096)
            assert chunk, "unexpected EOF on WebSocket"
            pending.extend(chunk)
        out = bytes(pending[:n])
        del pending[:n]
        return out

    b1, b2 = need(2)
    opcode = b1 & 0x0F
    length = b2 & 0x7F
    if length == 126:
        length = struct.unpack("!H", need(2))[0]
    elif length == 127:
        length = struct.unpack("!Q", need(8))[0]
    return opcode, need(length) if length else b""


def ws_client_send_text(sock: socket.socket, text: str) -> None:
    payload = text.encode("utf-8")
    mask = os.urandom(4)
    header = bytearray([0x81])
    n = len(payload)
    if n < 126:
        header.append(0x80 | n)
    elif n < 65536:
        header.append(0x80 | 126)
        header.extend(struct.pack("!H", n))
    else:
        header.append(0x80 | 127)
        header.extend(struct.pack("!Q", n))
    masked = bytes(b ^ mask[i % 4] for i, b in enumerate(payload))
    sock.sendall(bytes(header) + mask + masked)


def run_all() -> None:
    server, state = sim.start_server("127.0.0.1", 0)
    port = server.server_address[1]
    base = f"http://127.0.0.1:{port}"
    t = threading.Thread(target=server.serve_forever, daemon=True)
    t.start()
    try:
        # 1. Health & models
        st, _, _ = http_req(f"{base}/health")
        assert st == 204
        st, _, raw = http_req(f"{base}/v1/models")
        assert st == 200
        model_ids = [m["id"] for m in json.loads(raw)["data"]]
        assert {"kira-sim-main", "kira-sim-fast", "kira-sim-failover", "text-embedding-sim"}.issubset(model_ids)

        # Invalid API key check
        st, _, _ = http_req(f"{base}/v1/models", headers={"Authorization": "Bearer invalid-key"})
        assert st == 401

        # 2. SSE streaming, Markdown, Arabic RTL, Failover 500/429
        st, _, raw = http_req(
            f"{base}/v1/chat/completions",
            method="POST",
            body={"model": "kira-sim-main", "stream": True, "messages": [{"role": "user", "content": "Markdown showcase"}]},
        )
        assert st == 200 and b"Release Readiness Showcase" in raw and b"[DONE]" in raw

        st, _, raw = http_req(
            f"{base}/v1/chat/completions",
            method="POST",
            body={"model": "kira-sim-failover", "stream": True, "messages": [{"role": "user", "content": "hi"}]},
        )
        assert st == 500

        st, _, raw = http_req(
            f"{base}/v1/chat/completions",
            method="POST",
            body={"model": "kira-sim-failover", "stream": True, "messages": [{"role": "user", "content": "rate limit"}]},
        )
        assert st == 429

        # 3. Embeddings (semantic similarity check)
        st, _, raw = http_req(
            f"{base}/v1/embeddings",
            method="POST",
            body={"model": "text-embedding-sim", "input": ["Kotlin Multiplatform architecture", "Kotlin Multiplatform design", "bananas and oranges"]},
        )
        assert st == 200
        vecs = [d["embedding"] for d in json.loads(raw)["data"]]
        sim_close = sum(a * b for a, b in zip(vecs[0], vecs[1]))
        sim_far = sum(a * b for a, b in zip(vecs[0], vecs[2]))
        assert sim_close > sim_far, f"expected semantic similarity {sim_close} > {sim_far}"

        # 4. Audio transcription
        st, _, raw = http_req(f"{base}/v1/audio/transcriptions", method="POST", body=b"RIFF\x24\x00\x00\x00WAVEfmt ")
        assert st == 200 and "water the plants" in json.loads(raw)["text"]

        # 5. Realtime Voice ephemeral secret + WebSocket
        st, _, raw = http_req(f"{base}/v1/realtime/client_secrets", method="POST", body={})
        ek = json.loads(raw)["value"]
        assert st == 200 and ek.startswith("ek_sim_")
        rt_sock, rt_left = ws_connect("127.0.0.1", port, "/v1/realtime?model=gpt-realtime", headers={"Authorization": f"Bearer {ek}"})
        rt_buf = bytearray(rt_left)
        try:
            op, data = ws_recv_from_buf(rt_sock, rt_buf)
            assert json.loads(data)["type"] == "session.created"
            ws_client_send_text(rt_sock, json.dumps({"type": "session.update", "session": {}}))
            op, data = ws_recv_from_buf(rt_sock, rt_buf)
            assert json.loads(data)["type"] == "session.updated"
            ws_client_send_text(rt_sock, json.dumps({"type": "input_audio_buffer.commit"}))
            seen = []
            for _ in range(12):
                _, d = ws_recv_from_buf(rt_sock, rt_buf)
                ev = json.loads(d)
                seen.append(ev["type"])
                if ev["type"] == "response.done":
                    break
            assert "response.output_audio_transcript.delta" in seen and "response.done" in seen
        finally:
            rt_sock.close()

        # 5b. Gemini Live WebSocket (BidiGenerateContent binary JSON frames + setupComplete + barge-in)
        gem_sock, gem_left = ws_connect(
            "127.0.0.1",
            port,
            "/ws/google.ai.generativelanguage.v1beta.GenerativeService.BidiGenerateContent",
            headers={"x-goog-api-key": "sim-gem-key"},
        )
        gem_buf = bytearray(gem_left)
        try:
            ws_client_send_text(gem_sock, json.dumps({"setup": {"model": "models/gemini-2.5-flash-live"}}))
            op, data = ws_recv_from_buf(gem_sock, gem_buf)
            assert op == 0x2 and "setupComplete" in json.loads(data)
            ws_client_send_text(
                gem_sock,
                json.dumps(
                    {
                        "realtimeInput": {
                            "audio": {
                                "mimeType": "audio/pcm;rate=16000",
                                "data": base64.b64encode(b"\x00\x01" * 16).decode("ascii"),
                            }
                        }
                    }
                ),
            )
            gem_seen = []
            for _ in range(6):
                op, d = ws_recv_from_buf(gem_sock, gem_buf)
                assert op == 0x2
                ev = json.loads(d)
                gem_seen.append(ev)
                if (ev.get("serverContent") or {}).get("turnComplete"):
                    break
            assert any((e.get("serverContent") or {}).get("outputTranscription") for e in gem_seen)
            assert any("usageMetadata" in e for e in gem_seen)
            ws_client_send_text(gem_sock, json.dumps({"clientContent": {"turns": [{"role": "user", "parts": [{"text": "barge-in"}]}]}}))
            _, d = ws_recv_from_buf(gem_sock, gem_buf)
            assert (json.loads(d).get("serverContent") or {}).get("interrupted") is True
        finally:
            gem_sock.close()

        # 6. Streamable HTTP MCP Tool Server (/mcp/tools) + pagination + quarantine fault
        st, hdrs, raw = http_req(f"{base}/mcp/tools", method="POST", body={"jsonrpc": "2.0", "id": 1, "method": "initialize", "params": {}})
        assert st == 200
        sid = hdrs.get("Mcp-Session-Id") or hdrs.get("mcp-session-id")
        assert sid
        st, _, raw = http_req(f"{base}/mcp/tools", method="POST", body={"jsonrpc": "2.0", "id": 2, "method": "tools/list", "params": {}}, headers={"Mcp-Session-Id": sid})
        p1 = json.loads(raw)["result"]
        assert len(p1["tools"]) == 2 and p1["nextCursor"] == "page-2"
        st, _, raw = http_req(f"{base}/mcp/tools", method="POST", body={"jsonrpc": "2.0", "id": 3, "method": "tools/list", "params": {"cursor": "page-2"}}, headers={"Mcp-Session-Id": sid})
        p2 = json.loads(raw)["result"]
        assert p2["tools"][0]["name"] == "delete_branch"
        st, _, raw = http_req(
            f"{base}/mcp/tools",
            method="POST",
            body={"jsonrpc": "2.0", "id": 4, "method": "tools/call", "params": {"name": "create_issue", "arguments": {"title": "Test issue"}}},
            headers={"Mcp-Session-Id": sid},
        )
        assert st == 200 and "Test issue" in raw.decode("utf-8")

        # 7. T3 OAuth 2.1 PKCE Pairing + /mcp + /ws Effect-RPC
        st, hdrs, _ = http_req(f"{base}/mcp", method="POST", body={"jsonrpc": "2.0", "id": 1, "method": "initialize", "params": {}})
        assert st == 401 and "resource_metadata=" in (hdrs.get("WWW-Authenticate") or hdrs.get("www-authenticate") or "")
        st, _, raw = http_req(f"{base}/.well-known/oauth-authorization-server")
        assert st == 200 and json.loads(raw)["token_endpoint"].endswith("/oauth/token")
        st, _, raw = http_req(f"{base}/oauth/register", method="POST", body={"client_name": "Kira"})
        cid = json.loads(raw)["client_id"]
        verifier = "sim-pkce-verifier-0123456789abcdef0123456789"
        challenge = base64.urlsafe_b64encode(hashlib.sha256(verifier.encode("ascii")).digest()).rstrip(b"=").decode("ascii")
        st, hdrs, _ = http_req(
            f"{base}/oauth/authorize?client_id={cid}&redirect_uri=http://127.0.0.1:9999/cb&state=xyz&code_challenge={challenge}&code_challenge_method=S256",
            follow_redirects=False,
        )
        assert st == 302
        loc = hdrs.get("Location") or hdrs.get("location")
        code = urllib.parse.parse_qs(urllib.parse.urlsplit(loc).query)["code"][0]
        st, _, raw = http_req(
            f"{base}/oauth/token",
            method="POST",
            body={"grant_type": "authorization_code", "code": code, "code_verifier": verifier, "client_id": cid},
        )
        token = json.loads(raw)["access_token"]
        assert st == 200 and token.startswith("sim-t3-tok-")

        # T3 read-only enforcement on write
        st, _, raw = http_req(
            f"{base}/mcp",
            method="POST",
            body={"jsonrpc": "2.0", "id": 5, "method": "tools/call", "params": {"name": "t3_thread_send", "arguments": {"threadId": "thr-sim-polish", "message": "hi"}}},
            headers={"Authorization": f"Bearer {token}", "T3-Mode-Limit": "read-only"},
        )
        assert json.loads(raw)["result"]["isError"] is True

        # T3 WS Effect-RPC diff + runtime approval respond
        t3_sock, t3_left = ws_connect("127.0.0.1", port, "/ws", headers={"Authorization": f"Bearer {token}", "T3-Mode-Limit": "approval-required"})
        t3_buf = bytearray(t3_left)
        try:
            ws_client_send_text(t3_sock, json.dumps({"_tag": "Request", "id": "r1", "tag": "orchestration.getFullThreadDiff", "payload": {"threadId": "thr-sim-polish"}, "headers": []}))
            _, d = ws_recv_from_buf(t3_sock, t3_buf)
            diff_exit = json.loads(d)
            assert diff_exit["exit"]["_tag"] == "Success" and "KiraMobileScaffold" in diff_exit["exit"]["value"]["diff"]
            ws_client_send_text(
                t3_sock,
                json.dumps(
                    {
                        "_tag": "Request",
                        "id": "r2",
                        "tag": "orchestration.dispatchCommand",
                        "payload": {"command": {"type": "runtime-request.respond", "threadId": "thr-sim-polish", "requestId": "rt-sim-approve-1", "decision": "approved"}},
                        "headers": [],
                    }
                ),
            )
            _, d = ws_recv_from_buf(t3_sock, t3_buf)
            assert json.loads(d)["exit"]["_tag"] == "Success"
        finally:
            t3_sock.close()

        # 8. Webhook + /sim/status + /sim/reset
        st, _, raw = http_req(f"{base}/webhook/notify", method="POST", body={"release": "v1.0.0"})
        assert st == 200 and json.loads(raw)["ok"] is True
        st, _, raw = http_req(f"{base}/sim/status")
        snap = json.loads(raw)
        assert len(snap["webhooks"]) == 1 and len(snap["mcp_issues"]) == 1
        st, _, _ = http_req(f"{base}/sim/reset", method="POST", body={})
        assert st == 200
        st, _, raw = http_req(f"{base}/sim/status")
        assert len(json.loads(raw)["webhooks"]) == 0
        print("kira-sim-backend self-test: ALL 8 protocol suites PASSED.")
    finally:
        server.shutdown()
        server.server_close()


if __name__ == "__main__":
    run_all()

#!/usr/bin/env python3
"""Zero-dependency HTTP/HTTPS debug log receiver for Kira clients (`POST /v1/debug-logs`, `GET /health`)."""

import argparse
import hmac
import json
import os
import re
import ssl
import sys
import threading
from datetime import datetime, timezone
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from pathlib import Path
from typing import Dict, Optional, Set, Tuple
from urllib.parse import urlsplit

MAX_BODY_BYTES = 1024 * 1024  # 1 MiB
MAX_LINE_BYTES = 8 * 1024  # 8 KiB
MAX_FILE_BYTES = 20 * 1024 * 1024  # 2 x 20 MB per device
DEVICE_ID_RE = re.compile(r"^[A-Za-z0-9._-]{1,160}$")

LEVEL_RANK: Dict[str, int] = {
    "TRACE": 0,
    "VERBOSE": 0,
    "DEBUG": 1,
    "INFO": 2,
    "WARN": 3,
    "WARNING": 3,
    "ERROR": 4,
    "FATAL": 5,
}

ANSI_RESET = "\033[0m"
ANSI_DIM = "\033[2m"
LEVEL_COLORS: Dict[str, str] = {
    "TRACE": "\033[90m",
    "VERBOSE": "\033[90m",
    "DEBUG": "\033[36m",
    "INFO": "\033[32m",
    "WARN": "\033[33m",
    "WARNING": "\033[33m",
    "ERROR": "\033[1;31m",
    "FATAL": "\033[1;31m",
}


def sanitize_device_id(raw: Optional[str]) -> Optional[str]:
    if raw is None or not raw.strip():
        return "unknown"
    seg = raw.strip()
    if seg in (".", "..") or ".." in seg or "/" in seg or "\\" in seg:
        return None
    if not DEVICE_ID_RE.match(seg):
        return None
    return seg


def parse_level_filter(raw: Optional[str]) -> Tuple[Optional[int], Optional[Set[str]]]:
    if not raw or not raw.strip():
        return None, None
    parts = [p.strip().upper() for p in raw.split(",") if p.strip()]
    if len(parts) == 1 and parts[0] in LEVEL_RANK:
        return LEVEL_RANK[parts[0]], None
    return None, set(parts)


class DebugSinkState:
    def __init__(
        self,
        out_dir: Path,
        token: Optional[str],
        allow_unauth: bool,
        min_level: Optional[int],
        allowed_levels: Optional[Set[str]],
        allowed_cats: Optional[Set[str]],
        use_color: bool,
    ) -> None:
        self.out_dir = out_dir
        self.token = token
        self.allow_unauth = allow_unauth
        self.min_level = min_level
        self.allowed_levels = allowed_levels
        self.allowed_cats = allowed_cats
        self.use_color = use_color
        self.lock = threading.Lock()
        self.out_dir.mkdir(parents=True, exist_ok=True)
        try:
            os.chmod(self.out_dir, 0o700)
        except OSError:
            pass

    def verify_bearer(self, auth_header: Optional[str]) -> bool:
        if self.allow_unauth:
            return True
        if not self.token or not auth_header:
            return False
        parts = auth_header.strip().split(" ", 1)
        if len(parts) != 2 or parts[0].lower() != "bearer":
            return False
        provided = parts[1].strip()
        if not provided:
            return False
        return hmac.compare_digest(provided.encode("utf-8"), self.token.encode("utf-8"))

    def append_and_tail(self, device_id: str, lines: list[Tuple[str, object]]) -> None:
        payload = "".join(f"{line}\n" for line, _ in lines).encode("utf-8")
        active = self.out_dir / f"{device_id}.jsonl"
        backup = self.out_dir / f"{device_id}.jsonl.1"
        with self.lock:
            if active.exists():
                cur_size = active.stat().st_size
                if cur_size > 0 and cur_size + len(payload) > MAX_FILE_BYTES:
                    os.replace(active, backup)
            fd = os.open(str(active), os.O_WRONLY | os.O_CREAT | os.O_APPEND, 0o600)
            try:
                os.write(fd, payload)
            finally:
                os.close(fd)
            try:
                os.chmod(active, 0o600)
            except OSError:
                pass
            for _, parsed in lines:
                self._print_line(device_id, parsed)

    def _matches_filters(self, level: str, cat: str) -> bool:
        lvl_upper = level.upper()
        if self.min_level is not None:
            if LEVEL_RANK.get(lvl_upper, 2) < self.min_level:
                return False
        if self.allowed_levels is not None and lvl_upper not in self.allowed_levels:
            return False
        if self.allowed_cats is not None and cat.lower() not in self.allowed_cats:
            return False
        return True

    def _print_line(self, device_id: str, parsed: object) -> None:
        if isinstance(parsed, dict):
            ts = str(
                parsed.get("ts")
                or parsed.get("timestamp")
                or parsed.get("time")
                or datetime.now(timezone.utc).strftime("%H:%M:%S.%f")[:-3]
            )
            level = str(parsed.get("level") or parsed.get("lvl") or "INFO").upper()
            cat = str(parsed.get("cat") or parsed.get("category") or parsed.get("tag") or "-")
            msg = str(parsed.get("msg") or parsed.get("message") or "")
            extras = {
                k: v
                for k, v in parsed.items()
                if k not in {"ts", "timestamp", "time", "level", "lvl", "cat", "category", "tag", "msg", "message"}
            }
            extra_str = f" {json.dumps(extras, separators=(',', ':'))}" if extras else ""
        else:
            ts = datetime.now(timezone.utc).strftime("%H:%M:%S.%f")[:-3]
            level = "INFO"
            cat = "-"
            msg = json.dumps(parsed, separators=(",", ":"))
            extra_str = ""

        if not self._matches_filters(level, cat):
            return

        if self.use_color:
            color = LEVEL_COLORS.get(level, "")
            line = f"{ANSI_DIM}{ts}{ANSI_RESET} [{device_id}] {color}{level:<5}{ANSI_RESET} [{cat}] {msg}{extra_str}"
        else:
            line = f"{ts} [{device_id}] {level:<5} [{cat}] {msg}{extra_str}"
        print(line, flush=True)


def make_handler(state: DebugSinkState):
    class Handler(BaseHTTPRequestHandler):
        def log_message(self, format: str, *args) -> None:
            return

        def _send_json(self, status: int, body: dict) -> None:
            raw = json.dumps(body).encode("utf-8")
            self.send_response(status)
            self.send_header("Content-Type", "application/json")
            self.send_header("Content-Length", str(len(raw)))
            self.end_headers()
            self.wfile.write(raw)

        def do_GET(self) -> None:
            path = urlsplit(self.path).path
            if path == "/health":
                self._send_json(200, {"status": "ok"})
            else:
                self._send_json(404, {"error": "not found"})

        def do_POST(self) -> None:
            path = urlsplit(self.path).path
            if path != "/v1/debug-logs":
                self._send_json(404, {"error": "not found"})
                return

            if not state.verify_bearer(self.headers.get("Authorization")):
                self._send_json(401, {"error": "unauthorized"})
                return

            content_len_raw = self.headers.get("Content-Length")
            if content_len_raw is None:
                self._send_json(411, {"error": "Content-Length required"})
                return
            try:
                content_len = int(content_len_raw)
            except ValueError:
                self._send_json(400, {"error": "invalid Content-Length"})
                return
            if content_len < 0 or content_len > MAX_BODY_BYTES:
                self._send_json(413, {"error": "payload exceeds 1 MiB limit"})
                return

            body = self.rfile.read(content_len) if content_len > 0 else b""
            device_id = sanitize_device_id(self.headers.get("X-Kira-Device-Id"))
            if device_id is None:
                self._send_json(400, {"error": "invalid X-Kira-Device-Id"})
                return

            try:
                text = body.decode("utf-8")
            except UnicodeDecodeError:
                self._send_json(400, {"error": "body must be valid UTF-8"})
                return

            records: list[Tuple[str, object]] = []
            for raw_line in text.split("\n"):
                line = raw_line.rstrip("\r").strip()
                if not line:
                    continue
                if len(line.encode("utf-8")) > MAX_LINE_BYTES:
                    self._send_json(400, {"error": "NDJSON line exceeds 8 KiB limit"})
                    return
                try:
                    parsed = json.loads(line)
                except json.JSONDecodeError:
                    self._send_json(400, {"error": "invalid NDJSON line"})
                    return
                records.append((line, parsed))

            if records:
                try:
                    state.append_and_tail(device_id, records)
                except OSError as exc:
                    self._send_json(500, {"error": f"write failed: {exc}"})
                    return

            self._send_json(202, {"accepted": len(records)})

    return Handler


def build_arg_parser() -> argparse.ArgumentParser:
    parser = argparse.ArgumentParser(description="Kira debug log sink receiver (HTTP/HTTPS NDJSON)")
    parser.add_argument("--host", default=os.environ.get("KIRA_DEBUG_SINK_HOST", "127.0.0.1"))
    parser.add_argument("--port", type=int, default=int(os.environ.get("KIRA_DEBUG_SINK_PORT", "8787")))
    parser.add_argument("--token", default=os.environ.get("KIRA_DEBUG_SINK_TOKEN"))
    parser.add_argument(
        "--allow-unauth",
        action="store_true",
        help="Disable bearer auth (strictly restricted to loopback --host 127.0.0.1)",
    )
    parser.add_argument("--out-dir", default="./debug-logs", help="Directory for per-device rotating JSONL files")
    parser.add_argument("--level", default=None, help="Minimum log level or comma-separated levels (e.g. WARN)")
    parser.add_argument("--cat", action="append", default=None, help="Category filter (repeatable or comma-separated)")
    parser.add_argument("--tls-cert", default=None, help="Optional PEM certificate file for HTTPS")
    parser.add_argument("--tls-key", default=None, help="Optional PEM private key file for HTTPS")
    parser.add_argument("--no-color", action="store_true", help="Disable ANSI color output")
    return parser


def main(argv: Optional[list[str]] = None) -> int:
    args = build_arg_parser().parse_args(argv)
    token = args.token.strip() if args.token else None
    if args.allow_unauth:
        if args.host not in ("127.0.0.1", "localhost", "::1"):
            print("Error: --allow-unauth is only permitted on loopback (--host 127.0.0.1)", file=sys.stderr)
            return 2
    elif not token:
        print(
            "Error: --token or KIRA_DEBUG_SINK_TOKEN is required (or pass --allow-unauth on 127.0.0.1)",
            file=sys.stderr,
        )
        return 2

    if bool(args.tls_cert) != bool(args.tls_key):
        print("Error: --tls-cert and --tls-key must be provided together", file=sys.stderr)
        return 2

    min_level, allowed_levels = parse_level_filter(args.level)
    allowed_cats: Optional[Set[str]] = None
    if args.cat:
        cats: Set[str] = set()
        for entry in args.cat:
            for item in entry.split(","):
                cleaned = item.strip().lower()
                if cleaned:
                    cats.add(cleaned)
        if cats:
            allowed_cats = cats

    use_color = not args.no_color and not os.environ.get("NO_COLOR")
    state = DebugSinkState(
        out_dir=Path(args.out_dir),
        token=token,
        allow_unauth=args.allow_unauth,
        min_level=min_level,
        allowed_levels=allowed_levels,
        allowed_cats=allowed_cats,
        use_color=use_color,
    )

    server = ThreadingHTTPServer((args.host, args.port), make_handler(state))
    scheme = "http"
    if args.tls_cert and args.tls_key:
        ctx = ssl.SSLContext(ssl.PROTOCOL_TLS_SERVER)
        ctx.load_cert_chain(certfile=args.tls_cert, keyfile=args.tls_key)
        server.socket = ctx.wrap_socket(server.socket, server_side=True)
        scheme = "https"

    auth_desc = "UNAUTH (loopback only)" if args.allow_unauth else "Bearer token"
    print(
        f"Kira debug sink listening on {scheme}://{args.host}:{args.port} "
        f"(auth: {auth_desc}, out: {state.out_dir})",
        flush=True,
    )
    try:
        server.serve_forever()
    except KeyboardInterrupt:
        pass
    finally:
        server.server_close()
    return 0


if __name__ == "__main__":
    raise SystemExit(main())

"""Provider faults for the recovery workflows, shared by streaming-fixture.py and provider-fixture.py.

A chat answer request whose last user message starts with one of the PROMPTS below gets that fault on its first
attempt and a normal answer after it, so a workflow can check that the app shows the failure, keeps what arrived,
and recovers when the user retries. Planner requests are never faulted. Attempts are counted per prompt for the life
of the fixture process; the request log records the fault and attempt, so a workflow can check that each prompt was
sent exactly twice (no automatic resend, no duplicate on retry).
"""

import threading
import time

# Prompt prefix -> fault on the first attempt.
PROMPTS = {
    "Stop test": "slow",  # one chunk, then a trickle for a minute: the user presses Stop
    "Outage test": "outage",  # HTTP 500 before any data
    "Dropped stream test": "drop",  # one chunk, then the connection closes without finishing
}
PARTIAL = {
    "slow": "Partial before stop. ",
    "drop": "Before the drop. ",
}
RECOVERED = {
    "slow": "Recovered after stop.",
    "outage": "Recovered after the outage.",
    "drop": "Recovered after the drop.",
}

_lock = threading.Lock()
_attempts = {}


def last_user_text(request):
    users = [m for m in request.get("messages", []) if m.get("role") == "user"]
    content = users[-1].get("content") if users else None
    if isinstance(content, list):
        content = " ".join(part.get("text", "") for part in content if isinstance(part, dict))
    return content or ""


def classify(request):
    """(fault, attempt) for an answer request with a fault prompt; (None, 0) otherwise."""
    if request.get("response_format"):
        return None, 0
    text = last_user_text(request).strip()
    for prefix, fault in PROMPTS.items():
        if text.startswith(prefix):
            with _lock:
                _attempts[prefix] = _attempts.get(prefix, 0) + 1
                return fault, _attempts[prefix]
    return None, 0


def serve(handler, fault, attempt, write_chunk):
    """Answers a fault prompt. write_chunk(text, finish_reason=None) writes one SSE chunk on the handler."""
    if attempt == 1 and fault == "outage":
        body = b'{"error":{"message":"The fixture is having an outage","type":"server_error"}}'
        handler.send_response(500)
        handler.send_header("Content-Type", "application/json")
        handler.send_header("Content-Length", str(len(body)))
        handler.end_headers()
        handler.wfile.write(body)
        return
    handler.send_response(200)
    handler.send_header("Content-Type", "text/event-stream")
    handler.end_headers()
    if attempt == 1 and fault == "drop":
        write_chunk(PARTIAL["drop"])
        time.sleep(1)
        # No finish_reason and no [DONE]: the client sees the stream end mid-reply.
        handler.close_connection = True
        return
    if attempt == 1 and fault == "slow":
        write_chunk(PARTIAL["slow"])
        try:
            for _ in range(60):
                time.sleep(1)
                write_chunk(".")
        except (BrokenPipeError, ConnectionResetError):
            return  # the user pressed Stop
        write_chunk("", finish_reason="stop")
        handler.wfile.write(b"data: [DONE]\n\n")
        handler.wfile.flush()
        return
    write_chunk(RECOVERED[fault])
    write_chunk("", finish_reason="stop")
    handler.wfile.write(b"data: [DONE]\n\n")
    handler.wfile.flush()

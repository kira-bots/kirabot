"""Reminder tool calls for the Android reminder workflow, shared by streaming-fixture.py and provider-fixture.py.

A chat answer request whose last user message starts with one of the PROMPTS below is answered with a
reminder_create tool call due a fixed number of seconds after the request, in UTC so the device's time zone does not
matter. Once the request carries the tool's result, the fixture confirms in text. The request log records the due
time (epoch seconds) of each reminder it asked for, so the workflow's device checks know when each one must fire.
"""

import datetime
import json

# Prompt prefix -> (title, seconds until due). The first fires while Kira is killed and the device is in Doze; the
# second fires after the emulator reboots, so it needs Kira's boot receiver to arm it again.
PROMPTS = {
    "Reminder test: stretch": ("Stretch break", 150),
    "Reminder test: water": ("Drink water", 420),
}
CONFIRMATION = "Reminder set."


def classify(request):
    """(prefix, phase) for an answer request with a reminder prompt: phase "call" or "confirm"; (None, None) otherwise."""
    if request.get("response_format"):
        return None, None
    messages = request.get("messages", [])
    users = [i for i, m in enumerate(messages) if m.get("role") == "user"]
    if not users:
        return None, None
    content = messages[users[-1]].get("content")
    if isinstance(content, list):
        content = " ".join(part.get("text", "") for part in content if isinstance(part, dict))
    text = (content or "").strip()
    for prefix in PROMPTS:
        if text.startswith(prefix):
            answered = any(m.get("role") == "tool" for m in messages[users[-1] + 1:])
            return prefix, "confirm" if answered else "call"
    return None, None


def offers_reminder_tool(request):
    return any(t.get("function", {}).get("name") == "reminder_create" for t in request.get("tools") or [])


def serve(handler, model, prefix, phase, write_chunk):
    """Answers a reminder prompt and returns the log fields. write_chunk(text, finish_reason=None) writes one SSE chunk."""
    handler.send_response(200)
    handler.send_header("Content-Type", "text/event-stream")
    handler.end_headers()
    fields = {"reminder": PROMPTS[prefix][0], "phase": phase}
    if phase == "confirm":
        write_chunk(CONFIRMATION)
    elif not offers_reminder_tool(handler.request_json):
        # The workflow fails on this text: the app did not offer the tool the turn needs.
        write_chunk("The reminder tool was not offered.")
        fields["offered"] = False
    else:
        title, seconds = PROMPTS[prefix]
        due = datetime.datetime.now(datetime.timezone.utc).replace(microsecond=0) + datetime.timedelta(seconds=seconds)
        arguments = {"title": title, "local_iso": due.strftime("%Y-%m-%dT%H:%M:%S"), "timezone": "UTC"}
        chunk = {"model": model, "choices": [{"index": 0, "delta": {"role": "assistant", "tool_calls": [{
            "index": 0, "id": "call_" + title.split()[0].lower(), "type": "function",
            "function": {"name": "reminder_create", "arguments": json.dumps(arguments)}}]}, "finish_reason": None}]}
        handler.wfile.write(f"data: {json.dumps(chunk)}\n\n".encode())
        handler.wfile.flush()
        handler.wfile.write(f"data: {json.dumps({'model': model, 'choices': [{'index': 0, 'delta': {}, 'finish_reason': 'tool_calls'}]})}\n\n".encode())
        handler.wfile.write(b"data: [DONE]\n\n")
        handler.wfile.flush()
        fields.update({"offered": True, "due": int(due.timestamp())})
        return fields
    write_chunk("", finish_reason="stop")
    handler.wfile.write(b"data: [DONE]\n\n")
    handler.wfile.flush()
    return fields

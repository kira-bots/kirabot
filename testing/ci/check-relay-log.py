#!/usr/bin/env python3
"""Checks the live relay log (testing/ci/live-relay.py) after the live UI workflow.

A green workflow only shows the screen looked right. This checks the other side: each workflow prompt reached the
provider and model the workflow chose, as a streamed chat call that the provider answered with HTTP 200, and the
provider's own `model` field names that model. Arguments are the log and one or more
`provider:model:min_calls:prompt text` expectations; the prompt text is matched as a substring of the logged prefix.
`--stopped=<prompt text>` also requires a streamed call with that prompt that the app closed early (Stop).
Planner and memory-extraction calls carry a structured-output schema and the same user text; only plain streamed
chat calls count toward min_calls and the wrong-model check.

Writes a table of every call to $GITHUB_STEP_SUMMARY when set. Run with --self-test to check the checker.
"""
import json
import os
import re
import sys


SNAPSHOT_SUFFIX_RE = re.compile(
    r"-(?:\d{4}-?\d{2}-?\d{2}|\d{3}|latest|preview(?:-\d{2}-\d{2})?)$"
)


def load(path):
    rows = []
    with open(path, encoding="utf-8") as f:
        for line in f:
            line = line.strip()
            if line:
                rows.append(json.loads(line))
    return rows


def answered_matches(model, answered):
    """Providers may answer with a dated/versioned snapshot, a provider prefix (e.g. deepseek/), or Gemini's models/."""
    if not answered or not model:
        return False
    normalized = answered.removeprefix("models/")
    if "/" in normalized and "/" not in model:
        normalized = normalized.rsplit("/", 1)[1]
    if normalized == model:
        return True
    if normalized.startswith(model + "-"):
        suffix = normalized[len(model):]
        return bool(SNAPSHOT_SUFFIX_RE.fullmatch(suffix))
    return False


def check(rows, expectations, stopped=()):
    errors = []
    for prompt in stopped:
        if not any(prompt in (r.get("prompt") or "") and r.get("stream") and not r.get("schema") and r.get("client_closed") for r in rows):
            errors.append(f"{prompt!r}: no streamed call was closed early by the app, so Stop did not cut a live reply")
    for exp in expectations:
        provider, model, min_calls, prompt = exp.split(":", 3)
        matching = [r for r in rows if prompt in (r.get("prompt") or "")]
        streamed = [r for r in matching if r.get("stream") and not r.get("schema")]
        good = [r for r in streamed if r.get("provider") == provider and r.get("requested") == model
                and r.get("status") == 200 and answered_matches(model, r.get("answered"))]
        if len(good) < int(min_calls):
            seen = [(r.get("provider"), r.get("requested"), r.get("answered"), r.get("status"), r.get("stream")) for r in matching]
            errors.append(f"{prompt!r}: wanted {min_calls} streamed {provider}:{model} call(s) answered by that model with 200, "
                          f"got {len(good)}; calls with this prompt: {seen}")
        wrong = [r for r in streamed if r.get("provider") != provider or r.get("requested") != model]
        if wrong:
            errors.append(f"{prompt!r}: a streamed chat call went to another model: "
                          f"{[(r.get('provider'), r.get('requested')) for r in wrong]}")
    failed = [r for r in rows if r.get("status") != 200]
    for r in failed:
        errors.append(f"call failed: {r.get('provider')} {r.get('path')} {r.get('requested')} status {r.get('status')} "
                      f"{r.get('error', '')} {(r.get('error_body') or '')[:300]} "
                      f"request outline: {json.dumps(r.get('request_outline'))} ")
    return errors


def summary(rows):
    out = ["| provider | requested | answered | schema | stream | status | stopped by app | first byte ms | total ms | prompt |",
           "| --- | --- | --- | --- | --- | --- | --- | --- | --- | --- |"]
    for r in rows:
        prompt = (r.get("prompt") or "").replace("|", "/").replace("\n", " ")
        out.append(f"| {r.get('provider')} | {r.get('requested')} | {r.get('answered')} | {r.get('schema') or '-'} | {r.get('stream')} | {r.get('status')} "
                   f"| {bool(r.get('client_closed'))} | {r.get('first_byte_ms')} | {r.get('total_ms')} | {prompt} |")
    return "\n".join(out)


def self_test():
    ok = {"provider": "opencode", "requested": "deepseek-v4.1-flash", "answered": "deepseek-v4.1-flash", "stream": True, "status": 200, "prompt": "What is 17 times 3? Reply"}
    planner = {**ok, "stream": False, "requested": "gemini-3.5-flash-lite", "provider": "gemini", "answered": "gemini-3.5-flash-lite"}
    gem = {"provider": "gemini", "requested": "gemini-3.5-flash-lite", "answered": "models/gemini-3.5-flash-lite", "stream": True, "status": 200, "prompt": "capital of Japan"}
    planner_streamed = {**planner, "stream": True, "provider": "opencode", "requested": "deepseek-v4.1-flash", "schema": "retrieval_plan", "prompt": "capital of Japan"}
    assert check([ok, planner_streamed, gem], ["gemini:gemini-3.5-flash-lite:1:Japan"]) == [], "planner calls are not chat turns"
    assert check([ok, planner, gem], ["opencode:deepseek-v4.1-flash:1:17 times 3", "gemini:gemini-3.5-flash-lite:1:Japan"]) == []
    assert check([{**ok, "answered": "deepseek/deepseek-v4.1-flash"}], ["opencode:deepseek-v4.1-flash:1:17 times 3"]) == []
    assert answered_matches("gpt-4o", "gpt-4o-2024-08-06"), "dated snapshot should match"
    assert answered_matches("claude-sonnet-4-5", "claude-sonnet-4-5-20250929"), "compact dated snapshot should match"
    assert answered_matches("gemini-2.5-flash", "models/gemini-2.5-flash-001"), "versioned snapshot should match"
    assert answered_matches("gemini-2.5-flash", "gemini-2.5-flash-preview-05-20"), "preview snapshot should match"
    assert not answered_matches("gpt-4o", "gpt-4o-mini"), "must reject downgrade gpt-4o-mini for gpt-4o"
    assert not answered_matches("gemini-3.5-flash", "gemini-3.5-flash-lite"), "must reject downgrade flash-lite for flash"
    assert check([ok], ["opencode:deepseek-v4.1-flash:2:17 times 3"]), "too few calls"
    assert check([{**ok, "answered": "deepseek-v4-pro"}], ["opencode:deepseek-v4.1-flash:1:17 times 3"]), "answered by another model"
    assert check([{**gem, "prompt": "17 times 3"}], ["opencode:deepseek-v4.1-flash:1:17 times 3"]), "wrong provider"
    assert check([ok, {**ok, "status": 500}], ["opencode:deepseek-v4.1-flash:1:17 times 3"]), "failed call"
    assert check([], ["opencode:deepseek-v4.1-flash:1:17 times 3"]), "missing"
    assert check([ok], [], stopped=["17 times"]), "not stopped"
    assert check([{**ok, "client_closed": True}], [], stopped=["17 times"]) == []
    print("self-test ok")


def main(argv):
    if argv[1:] == ["--self-test"]:
        self_test()
        return 0
    if len(argv) < 3:
        print(__doc__, file=sys.stderr)
        return 2
    rows = load(argv[1])
    if os.environ.get("GITHUB_STEP_SUMMARY"):
        with open(os.environ["GITHUB_STEP_SUMMARY"], "a", encoding="utf-8") as f:
            f.write("### Live relay calls\n\n" + summary(rows) + "\n\n")
    stopped = [a.removeprefix("--stopped=") for a in argv[2:] if a.startswith("--stopped=")]
    expectations = [a for a in argv[2:] if not a.startswith("--stopped=")]
    errors = check(rows, expectations, stopped)
    for e in errors:
        print(f"::error::{e}")
    print(f"{len(rows)} relay call(s), {len(expectations) + len(stopped)} expectation(s), {len(errors)} problem(s)")
    return 1 if errors else 0


if __name__ == "__main__":
    sys.exit(main(sys.argv))

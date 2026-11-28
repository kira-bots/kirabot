#!/usr/bin/env python3
"""Same-runner observer for ui-test-actions sessions (T-R1-PLAT-02, T-R1-CI-02).

Starts before the blocking ui-test-actions step, waits for the session's connection.json under
$RUNNER_TEMP/ui-session-*/, then:

1. records capabilities, health and a first screenshot,
2. replays each workflow with the harness's workflow.py (semantic selectors, before/expect assertions),
3. saves a semantic tree snapshot (`tree.snapshot`) at the start and after each workflow, so selector gaps
   can be investigated from the artifact (T-R1-UI-01 test-tag propagation),
4. takes a final screenshot, closes the session and writes the exit code.

The harness is the ui-test-actions repository checked out at the same pinned commit as the action. The
bearer token stays in a private file; it is never printed or written to the evidence directory.
"""

import argparse
import json
import os
import subprocess
import sys
import time
from pathlib import Path


def wait_for_connection(runner_temp: Path, timeout_s: int) -> Path:
    deadline = time.monotonic() + timeout_s
    while time.monotonic() < deadline:
        for candidate in sorted(runner_temp.glob("ui-session-*/connection.json")):
            try:
                json.loads(candidate.read_text(encoding="utf-8"))
                return candidate
            except (OSError, ValueError):
                pass  # still being written
        time.sleep(2)
    raise SystemExit(f"no ui-test-actions connection.json within {timeout_s}s")


def save_tree(client, path: Path) -> None:
    """Best-effort semantic tree dump; a target without a tree records the error instead of failing the run."""
    try:
        result = client.command("tree.snapshot", {})
    except Exception as error:  # the dump is evidence, not an assertion
        result = {"ok": False, "error": f"{type(error).__name__}: {error}"}
    path.write_text(json.dumps(result, indent=2, ensure_ascii=False), encoding="utf-8")


def main() -> int:
    parser = argparse.ArgumentParser()
    parser.add_argument("--harness", type=Path, required=True)
    parser.add_argument("--token-file", type=Path, required=True)
    parser.add_argument("--evidence", type=Path, required=True)
    parser.add_argument("--workflow", type=Path, action="append", default=[])
    parser.add_argument("--inputs", type=Path)
    parser.add_argument("--wait-seconds", type=int, default=1500)
    args = parser.parse_args()

    args.evidence.mkdir(parents=True, exist_ok=True)
    runner_temp = Path(os.environ.get("RUNNER_TEMP", "/tmp"))
    connection_path = wait_for_connection(runner_temp, args.wait_seconds)
    sys.path.insert(0, str(args.harness))
    from agent import Client  # noqa: E402  (pinned harness, imported after the path is known)

    connection = json.loads(connection_path.read_text(encoding="utf-8"))
    client = Client(connection, args.token_file)
    client.identify()
    summary = {"target": connection.get("target"), "transport": connection.get("transport"), "workflows": []}
    failures = 0
    try:
        (args.evidence / "capabilities.json").write_text(client.fetch("/v2/capabilities").decode("utf-8"), encoding="utf-8")
        summary["health"] = client.health()
        (args.evidence / "initial.png").write_bytes(client.fetch("/v1/screenshot"))
        save_tree(client, args.evidence / "initial.tree.json")
        for workflow in args.workflow:
            out = args.evidence / workflow.stem
            command = [
                sys.executable, str(args.harness / "workflow.py"), "run", str(workflow), str(connection_path),
                "--token-file", str(args.token_file), "--output", str(out), "--screenshots",
            ]
            if args.inputs:
                command += ["--inputs", str(args.inputs)]
            result = subprocess.run(command, capture_output=True, text=True, timeout=1200)
            (args.evidence / f"{workflow.stem}.log").write_text(result.stdout + result.stderr, encoding="utf-8")
            summary["workflows"].append({"workflow": workflow.name, "exit": result.returncode})
            save_tree(client, args.evidence / f"{workflow.stem}.tree.json")
            if result.returncode != 0:
                failures += 1
        (args.evidence / "final.png").write_bytes(client.fetch("/v1/screenshot"))
    except Exception as error:  # record the failure, then still close the session
        summary["error"] = f"{type(error).__name__}: {error}"
        failures += 1
    finally:
        try:
            client.close_session()
        except Exception as error:
            summary["close_error"] = f"{type(error).__name__}: {error}"
    summary["failures"] = failures
    (args.evidence / "summary.json").write_text(json.dumps(summary, indent=2, ensure_ascii=False), encoding="utf-8")
    print(json.dumps(summary, indent=2, ensure_ascii=False))
    return 1 if failures else 0


if __name__ == "__main__":
    sys.exit(main())

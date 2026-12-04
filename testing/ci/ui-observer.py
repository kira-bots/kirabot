#!/usr/bin/env python3
"""Same-runner observer for ui-test-actions v4.1.0+ sessions (T-R1-PLAT-02, T-R1-CI-02).

Starts before the blocking ui-test-actions step, waits for the session's connection.json under
$RUNNER_TEMP/ui-session-*/, then:

1. records capabilities, health, automatic UI settle, a compact initial snapshot and a first screenshot,
2. replays each workflow with the harness's workflow.py (semantic selectors, before/expect assertions),
3. captures a compact structural snapshot diff (`tree.diff`, falling back to compact `tree.snapshot`) after
   each workflow so selector gaps and state transitions are recorded without bloated full-tree dumps,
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


def best_effort_command(client, command: str, params: dict) -> dict:
    try:
        return client.command(command, params)
    except Exception as error:  # evidence/settle helper; never fails the run by itself
        return {"ok": False, "command": command, "error": f"{type(error).__name__}: {error}"}


def dismiss_macos_runner_prompt(client, target: str, harness: Path) -> None:
    if sys.platform != "darwin" or target not in {"macos", "ios"}:
        return
    # The host prompt can appear after the action's startup check. Isolate the native accessibility
    # probe so a crash inside it cannot end the observer or leave the driver session open.
    command = [
        sys.executable, "-X", "faulthandler", "-c",
        "import sys; sys.path.insert(0, sys.argv[1]); "
        "from desktop_driver import dismiss_macos_host_network_prompt; "
        "print('dismissed' if dismiss_macos_host_network_prompt() else 'no prompt')",
        str(harness.resolve()),
    ]
    try:
        probe = subprocess.run(command, capture_output=True, text=True, timeout=15)
        if probe.returncode == 0 and probe.stdout.strip() == "dismissed":
            print("Dismissed the runner's Python local-network prompt.", flush=True)
            return
        if probe.returncode != 0:
            print(f"macOS network prompt probe exited {probe.returncode}: {probe.stderr}", flush=True)
    except subprocess.TimeoutExpired:
        print("macOS network prompt probe timed out.", flush=True)
    if target == "macos":
        result = best_effort_command(client, "alert.present", {}).get("result", {})
        prompt = " ".join(str(result.get(key) or "") for key in ("title", "message", "text")).lower()
        if "python" in prompt and "find devices on local networks" in prompt:
            client.command("alert.deny", {"label": "Don’t Allow"})


def save_json(path: Path, payload: object) -> None:
    path.write_text(json.dumps(payload, indent=2, ensure_ascii=False), encoding="utf-8")


def exercise_desktop_resize(client, evidence: Path) -> None:
    def find_kira_window(window_id: str | None = None) -> dict:
        windows = client.command("windows.list", {})["result"]["windows"]
        for window in windows:
            if window["title"] == "Kira" and (window_id is None or window["id"] == window_id):
                return window
        raise RuntimeError("Kira's desktop window was not found")

    window = find_kira_window()
    window_id = window["id"]
    bounds = window["bounds"]
    initial = {key: int(bounds[key]) for key in ("x", "y", "width", "height")}
    client.command("windows.focus", {"id": window_id})
    try:
        narrow = {**initial, "id": window_id, "width": min(640, initial["width"] - 150)}
        client.command("windows.move_resize", narrow)
        best_effort_command(client, "ui.settle", {"mode": "fast"})
        after = find_kira_window(window_id)["bounds"]
        save_json(evidence / "desktop-resize.json", {"before": initial, "after": after})
        if int(after["width"]) >= initial["width"] - 100:
            raise RuntimeError("Kira's desktop window did not become narrower")
        (evidence / "desktop-compact.png").write_bytes(client.fetch("/v1/screenshot"))
    finally:
        client.command("windows.move_resize", {**initial, "id": window_id})
        best_effort_command(client, "ui.settle", {"mode": "fast"})


def save_compact_tree(client, path: Path) -> str | None:
    """Captures a v4.1 compact semantic snapshot (token-efficient) and returns its snapshot_id if present."""
    result = best_effort_command(client, "tree.snapshot", {"format": "compact"})
    if not result.get("ok", True):
        # Fall back to default snapshot if driver rejected format param
        result = best_effort_command(client, "tree.snapshot", {})
    save_json(path, result)
    data = result.get("result") if isinstance(result, dict) else None
    if isinstance(data, dict):
        return data.get("snapshot_id") or data.get("id")
    return result.get("snapshot_id") if isinstance(result, dict) else None


def save_tree_diff(client, path: Path, from_snapshot_id: str | None) -> str | None:
    """Captures a v4.1 structural snapshot diff from the previous snapshot, falling back to compact snapshot."""
    params = {"from_snapshot_id": from_snapshot_id} if from_snapshot_id else {}
    result = best_effort_command(client, "tree.diff", params)
    if result.get("ok", True) and "error" not in result:
        save_json(path, result)
        data = result.get("result") if isinstance(result, dict) else None
        if isinstance(data, dict):
            return data.get("to_snapshot_id") or data.get("snapshot_id")
        return from_snapshot_id
    return save_compact_tree(client, path)


def main() -> int:
    parser = argparse.ArgumentParser()
    parser.add_argument("--harness", type=Path, required=True)
    parser.add_argument("--token-file", type=Path, required=True)
    parser.add_argument("--evidence", type=Path, required=True)
    parser.add_argument("--workflow", type=Path, action="append", default=[])
    parser.add_argument("--inputs", type=Path)
    # A device step the replay cannot express (such as revoking a permission), run just before one workflow.
    parser.add_argument("--prepare", action="append", default=[], metavar="STEM=COMMAND")
    parser.add_argument("--wait-seconds", type=int, default=1500)
    args = parser.parse_args()
    prepare = dict(item.split("=", 1) for item in args.prepare)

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
        best_effort_command(client, "ui.settle", {"mode": "fast"})
        dismiss_macos_runner_prompt(client, summary["target"], args.harness)
        (args.evidence / "initial.png").write_bytes(client.fetch("/v1/screenshot"))
        last_snapshot_id = save_compact_tree(client, args.evidence / "initial.tree.json")
        if summary["target"] in {"macos", "linux", "windows"}:
            exercise_desktop_resize(client, args.evidence)
        for workflow in args.workflow:
            out = args.evidence / workflow.stem
            if workflow.stem in prepare:
                prep = subprocess.run(["bash", "-c", prepare[workflow.stem]], capture_output=True, text=True, timeout=120)
                (args.evidence / f"{workflow.stem}.prepare.log").write_text(prep.stdout + prep.stderr, encoding="utf-8")
                if prep.returncode != 0:
                    summary["workflows"].append({"workflow": workflow.name, "exit": prep.returncode, "stage": "prepare"})
                    failures += 1
                    continue
            command = [
                sys.executable, str(args.harness / "workflow.py"), "run", str(workflow), str(connection_path),
                "--token-file", str(args.token_file), "--output", str(out), "--screenshots",
            ]
            # A prepare hook can supply per-flow capture data such as coordinates measured in the live tree.
            measured_inputs = args.evidence / f"{workflow.stem}.inputs.json"
            inputs = measured_inputs if measured_inputs.is_file() else args.inputs
            if inputs:
                command += ["--inputs", str(inputs)]
            result = subprocess.run(command, capture_output=True, text=True, timeout=1200)
            (args.evidence / f"{workflow.stem}.log").write_text(result.stdout + result.stderr, encoding="utf-8")
            workflow_result = {"workflow": workflow.name, "exit": result.returncode}
            if result.returncode != 0:
                try:
                    report = json.loads((out / "report.json").read_text(encoding="utf-8"))
                    steps = report.get("steps") or []
                    if steps:
                        workflow_result["last_step"] = steps[-1].get("step")
                        workflow_result["stage"] = steps[-1].get("stage")
                    workflow_result["driver_error"] = report.get("driver_error")
                except (OSError, ValueError):
                    pass
                failures += 1
            summary["workflows"].append(workflow_result)
            last_snapshot_id = save_tree_diff(client, args.evidence / f"{workflow.stem}.diff.json", last_snapshot_id)
        best_effort_command(client, "ui.settle", {"mode": "fast"})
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
    save_json(args.evidence / "summary.json", summary)
    print(json.dumps(summary, indent=2, ensure_ascii=False))
    return 1 if failures else 0


if __name__ == "__main__":
    sys.exit(main())

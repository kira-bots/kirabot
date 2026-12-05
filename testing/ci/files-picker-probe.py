"""Diagnostic replay client timing for Files Cancel. The driver remains unmodified."""
import json
import os
from pathlib import Path
import shutil
import time


def install(ui):
    original_call = ui.call

    def timed_call(self, command, params):
        if command == "element.find" and params.get("selector") == {"label": "Cancel", "enabled": True, "visible": True}:
            start = time.monotonic_ns()
            result = original_call(self, command, params)
            self._files_find = (result["snapshot_id"], start, time.monotonic_ns())
            return result
        found = getattr(self, "_files_find", None)
        if command != "element.click" or not found or params.get("snapshot_id") != found[0]:
            return original_call(self, command, params)
        self._files_find = None
        click_start = time.monotonic_ns()
        try:
            return original_call(self, command, params)
        finally:
            click_end = time.monotonic_ns()
            # Snapshot creation happened sometime during find. These are client-side bounds at dispatch.
            row = {
                "snapshot_id": found[0],
                "find_start_ns": found[1], "find_end_ns": found[2],
                "click_start_ns": click_start, "click_end_ns": click_end,
                "age_lower_bound_at_dispatch_ms": (click_start - found[2]) / 1e6,
                "age_upper_bound_at_dispatch_ms": (click_start - found[1]) / 1e6,
            }
            directory = Path(os.environ["RUNNER_TEMP"]) / "kira-ui/evidence/files-picker-diagnostic"
            directory.mkdir(parents=True, exist_ok=True)
            (directory / f"{click_start}.json").write_text(json.dumps(row, indent=2) + "\n")

    ui.call = timed_call


if __name__ == "__main__":
    client = Path(".ui-harness")
    shutil.copyfile(__file__, client / "kira_files_probe.py")
    with (client / "explore.py").open("a") as module:
        module.write("\nfrom kira_files_probe import install as install_files_probe\ninstall_files_probe(UI)\n")

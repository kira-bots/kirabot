"""CI-only instrumentation of the pinned driver's existing Cancel observations."""
import json
import os
from pathlib import Path
import shutil
import time


def filtered_snapshot(snapshot):
    if snapshot is None:
        return None
    rows = []
    for node in snapshot["nodes"]:
        row = {key: node[key] for key in ("id", "parent_id", "resource_id", "window_id", "bounds") if node.get(key)}
        if any(node.get(key) == "Cancel" for key in ("name", "label", "text")):
            row["label"] = "Cancel"
        rows.append(row)
    return {"snapshot_id": snapshot["snapshot_id"], "nodes": rows}


def install(automation):
    find = automation.find_element
    click = automation.click_element

    def observe_find(self, name, params):
        if name != "element.find" or params.get("selector") != {"label": "Cancel", "enabled": True, "visible": True}:
            return find(self, name, params)
        record = {"find_request_id": self.active_action_id, "find_start_ns": time.monotonic_ns()}
        self._files_read = record
        try:
            result = find(self, name, params)
        finally:
            self._files_read = None
        record["find_end_ns"] = time.monotonic_ns()
        self._files_found = record if result.get("matched") == 1 else None
        return result

    def observe_click(self, params, **kwargs):
        found = getattr(self, "_files_found", None)
        if not found or params.get("snapshot_id") != found["tree"]["snapshot_id"]:
            return click(self, params, **kwargs)
        self._files_found = None
        observed = {}
        self._files_read = observed
        resident = self.snapshot
        start = time.monotonic_ns()
        utc = time.time_ns()
        reason = "accepted"
        try:
            return click(self, params, **kwargs)
        except Exception as error:
            reason = (getattr(error, "details", None) or {}).get("reason") or getattr(error, "code", "error")
            raise
        finally:
            end = time.monotonic_ns()
            self._files_read = None
            item = {
                "find_request_id": found["find_request_id"], "click_request_id": self.active_action_id,
                "id": params["id"], "snapshot_id": params["snapshot_id"], "validation": reason,
                "find_start_ns": found["find_start_ns"], "find_end_ns": found["find_end_ns"],
                "snapshot_created_ns": found["created_ns"], "click_start_ns": start,
                "click_end_ns": end, "click_start_epoch_ns": utc,
                "snapshot_age_at_click_request_ms": (start - found["created_ns"]) / 1e6,
                "resident_snapshot_id": resident["snapshot_id"] if resident else None,
                "preclick_snapshot_created_ns": observed.get("created_ns"),
                "find_tree": filtered_snapshot(found["tree"]),
                "validation_tree": filtered_snapshot(observed.get("tree")),
            }
            folder = Path(os.environ["RUNNER_TEMP"]) / "kira-ui/evidence/files-picker-diagnostic"
            folder.mkdir(exist_ok=True, parents=True)
            (folder / f"{utc}.json").write_text(json.dumps(item, indent=2) + "\n")

    automation.find_element = observe_find
    automation.click_element = observe_click


if __name__ == "__main__":
    ref = os.environ["UI_HARNESS_REF"]
    runner_action = Path(os.environ["RUNNER_WORKSPACE"]).parent / "_actions/ui-test-actions/ui-test-actions" / ref
    module = runner_action / "automation.py"
    source = module.read_text()
    if source != Path(".ui-harness/automation.py").read_text():
        raise RuntimeError("Runner action differs from pinned harness checkout")
    anchor = "        self.snapshot = snapshot\n"
    assert source.count(anchor) == 1
    # Only retain the two existing raw snapshots. Filter and serialize after click validation.
    source = source.replace(anchor, anchor + """        record = getattr(self, "_files_read", None)
        if record is not None and "tree" not in record:
            record.update(tree=snapshot, created_ns=time.monotonic_ns())
""")
    shutil.copyfile(__file__, runner_action / "kira_files_probe.py")
    module.write_text(source + "\nfrom kira_files_probe import install as install_files_probe\ninstall_files_probe(Automation)\n")

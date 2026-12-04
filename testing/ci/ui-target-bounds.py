#!/usr/bin/env python3
"""Measure compact Search and Record in the live runner and supply native-coordinate edge taps to workflow.py."""
import argparse
import json
import os
from pathlib import Path
import re
import subprocess
import sys


FLOW = "audit-01-search-target"
APP = "dev.kira.app.uitest"
CONTROLS = {
    "search": ("nav.search", "Search"),
    "more": ("shell.more", "More options"),
    "record": ("chat.composer.record", "Record a voice message"),
    "voice": ("chat.composer.voice", "Voice"),
}


def save(path, data):
    path.write_text(json.dumps(data, indent=2, ensure_ascii=False) + "\n", encoding="utf-8")


def ios_buttons(roots):
    for node in roots:
        if node.get("type") == "Button" and node.get("enabled", True):
            yield node
        yield from ios_buttons(node.get("children", []))


def native_geometry(target, client, evidence):
    if target == "ios":
        raw = json.loads(subprocess.check_output([
            os.environ["UI_AXE"], "describe-ui", "--udid", os.environ["UI_DEVICE"],
        ]))
        candidates = [(node.get("AXUniqueId"), node.get("AXLabel"), node["frame"]) for node in ios_buttons(raw)]
        scale, minimum, unit = 1, 44, "pt"
    else:
        raw = client.command("tree.snapshot", {"format": "full", "force_refresh": True})
        candidates = [(node.get("resource_id"), node.get("label"), node["bounds"])
                      for node in raw["result"]["nodes"] if node.get("enabled") and node.get("visible")]
        density = subprocess.check_output(["adb", "-s", "emulator-5554", "shell", "wm", "density"], text=True)
        dpi = re.findall(r"(?:Physical|Override) density:\s*(\d+)", density)
        if not dpi:
            raise ValueError("Android display density missing from wm density")
        scale, minimum, unit = int(dpi[-1]) / 160, 48, "dp"
        (evidence / "audit-density.txt").write_text(density, encoding="utf-8")
    save(evidence / "audit-shell.json", raw)
    frames = {}
    for key, (tag, label) in CONTROLS.items():
        # The UIKit navigation bar uses named UIBarButtonItems. Compose controls have stable identifiers.
        by_id = [frame for identifier, _, frame in candidates if identifier == tag]
        matches = by_id or [frame for _, name, frame in candidates if target == "ios" and name == label]
        if len(matches) != 1:
            raise ValueError(f"{key}: expected one visible control, found {len(matches)}")
        frames[key] = matches[0]
    return frames, scale, minimum, unit


def overlaps(a, b):
    return (min(a["x"] + a["width"], b["x"] + b["width"]) > max(a["x"], b["x"])
            and min(a["y"] + a["height"], b["y"] + b["height"]) > max(a["y"], b["y"]))


def run(target, evidence):
    sys.path.insert(0, str(Path(".ui-harness").resolve()))
    from agent import Client  # runner checkout of the workflow's pinned ui-test-actions revision

    connections = list(Path(os.environ["RUNNER_TEMP"]).glob("ui-session-*/connection.json"))
    if len(connections) != 1:
        raise ValueError(f"Expected one runner session, found {len(connections)}")
    client = Client(json.loads(connections[0].read_text()), evidence.parent / "token")
    client.identify()
    client.command("app.restart", {"id": APP, "wait_ready": True})
    client.command("element.wait", {
        "selector": {"resource_id": "chat.composer.record", "visible": True},
        "state": "present", "timeout_ms": 15000,
    })
    client.command("ui.settle", {"mode": "normal"})
    frames, scale, minimum, unit = native_geometry(target, client, evidence)
    errors = []
    for name, frame in frames.items():
        # Android exports integer pixel bounds; allow the single-pixel rounding at its active density.
        rounding = 0.99 if target == "android" else 0.01
        if min(frame["width"], frame["height"]) + rounding < minimum * scale:
            errors.append(f'{name} measures {frame["width"] / scale:.1f} × {frame["height"] / scale:.1f} {unit}')
    for first, second in [("search", "more"), ("record", "voice")]:
        if overlaps(frames[first], frames[second]):
            errors.append(f"{first} and {second} accessibility frames intersect")
    search, more = frames["search"], frames["more"]
    x, y, width, height = (search[k] for k in ("x", "y", "width", "height"))
    # Sample two interior edges, two platform units inside the measured Search target.
    inset = max(1, round(2 * scale))
    center_x, center_y = x + width / 2, y + height / 2
    side_x = x + width - inset if more["x"] + more["width"] / 2 > center_x else x + inset
    inputs = {
        "bottom": {"x": round(center_x), "y": round(y + height - inset)},
        "adjacent": {"x": round(side_x), "y": round(center_y)},
    }
    save(evidence / "target-bounds.json", {
        "platform": target, "unit": unit, "minimum": minimum, "native_units_per_layout_unit": scale,
        "native_frames": frames, "search_probes": inputs, "errors": errors,
    })
    save(evidence / f"{FLOW}.inputs.json", inputs)
    for name, frame in frames.items():
        print(f'{name}: {frame["width"] / scale:.1f} × {frame["height"] / scale:.1f} {unit}')
    # Even when a frame is too small, replay the actual taps. A subsequent gate checks the geometry report.


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("mode", choices=["android", "ios", "verify"])
    args = parser.parse_args()
    evidence = Path(os.environ["RUNNER_TEMP"]) / "kira-ui" / "evidence"
    if args.mode == "verify":
        errors = json.loads((evidence / "target-bounds.json").read_text())["errors"]
        if errors:
            raise SystemExit("; ".join(errors))
    else:
        run(args.mode, evidence)


if __name__ == "__main__":
    main()

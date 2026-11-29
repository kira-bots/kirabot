#!/usr/bin/env python3
"""Reports where AT-SPI says Kira's controls are on Linux (issue #36 experiment, Java ATK Wrapper).

ui-test-actions clicks a Linux element at the centre of its AT-SPI extents in desktop coordinates. On CI a click on
the model chip was reported as done but nothing opened, so this probe prints, for a few known controls, the state
set and the extents in desktop and window coordinates next to the X11 geometry of the Kira window. If the desktop
extents don't fall inside the real window, the bridge reports wrong coordinates and coordinate clicks can't work.

Run with the system Python that has pyatspi: /usr/bin/python3 testing/ci/atspi-probe.py --out probe.json
It writes UI labels and geometry only; the CI store has no user data.
"""
import argparse
import json
import shutil
import subprocess
import sys
import time

LABELS = ("Change model", "Settings", "New chat", "Chat options")


def x11_geometry():
    tool = shutil.which("xwininfo")
    if not tool:
        return "xwininfo not installed"
    try:
        out = subprocess.run([tool, "-root", "-tree"], capture_output=True, text=True, timeout=10).stdout
        return [line.strip() for line in out.splitlines() if '"Kira"' in line][:6]
    except Exception as exc:  # noqa: BLE001 - diagnostic only
        return f"xwininfo failed: {type(exc).__name__}"


def extents(item, kind):
    try:
        r = item.queryComponent().getExtents(kind)
        return {"x": r.x, "y": r.y, "width": r.width, "height": r.height}
    except Exception as exc:  # noqa: BLE001 - diagnostic only
        return f"unavailable: {type(exc).__name__}"


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("--out", required=True)
    parser.add_argument("--timeout", type=float, default=30)
    args = parser.parse_args()
    try:
        import pyatspi
    except ImportError:
        print("pyatspi is not available")
        return 1

    deadline = time.monotonic() + args.timeout
    app = None
    while time.monotonic() < deadline and app is None:
        desktop = pyatspi.Registry.getDesktop(0)
        for i in range(desktop.childCount):
            candidate = desktop[i]
            try:
                frames = [candidate[j] for j in range(min(candidate.childCount, 10))]
            except Exception:  # noqa: BLE001 - applications can exit while listing
                continue
            if any(f is not None and f.getRoleName() == "frame" and f.name == "Kira" for f in frames):
                app = candidate
                break
        if app is None:
            time.sleep(1)
    if app is None:
        print("Kira is not on the AT-SPI desktop")
        return 1

    report = {"application": app.name, "x11": x11_geometry(), "frames": [], "controls": []}
    queue = [(app, 0)]
    seen = 0
    while queue and seen < 4000:
        item, depth = queue.pop(0)
        seen += 1
        try:
            role = item.getRoleName()
            name = item.name or ""
            states = sorted(pyatspi.stateToString(s) for s in item.getState().getStates())
        except Exception:  # noqa: BLE001 - nodes can disappear while walking
            continue
        if role == "frame":
            report["frames"].append({
                "name": name, "states": states,
                "desktop": extents(item, pyatspi.DESKTOP_COORDS), "window": extents(item, pyatspi.WINDOW_COORDS),
            })
        if any(label in name for label in LABELS):
            actions = []
            try:
                action = item.queryAction()
                actions = [action.getName(i) for i in range(action.nActions)]
            except Exception:  # noqa: BLE001 - not every node has actions
                pass
            report["controls"].append({
                "name": name[:120], "role": role, "depth": depth, "states": states, "actions": actions,
                "desktop": extents(item, pyatspi.DESKTOP_COORDS), "window": extents(item, pyatspi.WINDOW_COORDS),
            })
        try:
            queue.extend((item[i], depth + 1) for i in range(item.childCount))
        except Exception:  # noqa: BLE001
            pass
    report["nodes_walked"] = seen
    with open(args.out, "w", encoding="utf-8") as fh:
        json.dump(report, fh, indent=2, ensure_ascii=False)
    print(json.dumps(report, indent=2, ensure_ascii=False))
    return 0 if report["controls"] else 1


if __name__ == "__main__":
    sys.exit(main())

#!/usr/bin/env python3
"""Capture the installed Kira icon on the CI emulator or simulator after app workflows finish."""
import argparse
import json
import os
from pathlib import Path
import re
import subprocess
import time
import xml.etree.ElementTree as ET


APP = "dev.kira.app.uitest"
NAME = "Kira"


def output(*command, timeout=20):
    return subprocess.check_output(command, timeout=timeout)


def android_capture(folder):
    adb = ["adb", "-s", "emulator-5554"]
    shell = [*adb, "shell"]
    def resolve(category, package=None):
        args = ["cmd", "package", "resolve-activity", "--brief", "-a", "android.intent.action.MAIN", "-c", category]
        if package:
            args.extend(["-p", package])
        component = output(*shell, *args).decode().strip().splitlines()[-1]
        if "/" not in component:
            raise RuntimeError(f"Could not resolve {category}")
        return component.split("/")[0]

    if resolve("android.intent.category.LAUNCHER", APP) != APP:
        raise RuntimeError("The test package has no launcher activity")
    launcher = resolve("android.intent.category.HOME")
    sizes = re.findall(r"(\d+)x(\d+)", output(*shell, "wm", "size").decode())
    width, height = map(int, sizes[-1])
    for appearance, setting in (("light", "no"), ("dark", "yes")):
        output(*shell, "cmd", "uimode", "night", setting)
        output(*shell, "input", "keyevent", "KEYCODE_HOME")
        time.sleep(1)
        output(*shell, "input", "swipe", str(width//2), str(height*4//5), str(width//2), str(height//4), "350")
        xml = "/data/local/tmp/kira-launcher.xml"
        for _ in range(3):
            time.sleep(1)
            output(*shell, "uiautomator", "dump", xml)
            tree = ET.fromstring(output(*shell, "cat", xml))
            icon = next((n for n in tree.iter("node") if n.get("package") == launcher
                         and NAME in (n.get("text"), n.get("content-desc")) and n.get("bounds")), None)
            if icon is not None:
                break
        if icon is None:
            raise RuntimeError(f"{NAME} is missing from the {appearance} {launcher} app drawer")
        filename = folder / f"android-{appearance}"
        filename.with_suffix(".png").write_bytes(output(*adb, "exec-out", "screencap", "-p"))
        filename.with_suffix(".json").write_text(json.dumps({
            "launcher": launcher, "package": APP, "label": NAME, "bounds": icon.get("bounds"),
        }, indent=2) + "\n")


def ios_capture(folder):
    udid = os.environ["UI_DEVICE"]
    axe = os.environ["UI_AXE"]
    output("xcrun", "simctl", "get_app_container", udid, APP, "app")
    output(axe, "button", "home", "--udid", udid)
    time.sleep(2)
    for appearance in ("light", "dark"):
        output("xcrun", "simctl", "ui", udid, "appearance", appearance)
        for page in range(4):
            time.sleep(1)
            roots = json.loads(output(axe, "describe-ui", "--minimal-keys", "--udid", udid))
            # An app screen can also have the title Kira. SpringBoard's launcher elements have type Icon.
            pending = list(roots)
            home = any(r.get("AXLabel") in ("SpringBoard", "Home", "Home Screen") for r in roots)
            screens = [r["frame"] for r in roots if (r.get("frame") or {}).get("width", 0) > 0]
            icon = None
            while pending:
                node = pending.pop()
                frame = node.get("frame") or {}
                is_icon = node.get("type") == "Icon" or (home and node.get("type") == "Button")
                if (is_icon and (node.get("AXLabel") or "").split(",")[0] == NAME
                        and frame.get("width", 0) > 0 and frame.get("height", 0) > 0):
                    # SpringBoard can export adjacent pages. A centre-point read verifies actual visibility.
                    x, y = frame["x"] + frame["width"]/2, frame["y"] + frame["height"]/2
                    if any(s["x"] <= x < s["x"] + s["width"] and s["y"] <= y < s["y"] + s["height"] for s in screens):
                        hit = json.loads(output(axe, "describe-ui", "--point", f"{x:.0f},{y:.0f}", "--udid", udid))
                        if any((n.get("AXLabel") or "").split(",")[0] == NAME for n in (hit if isinstance(hit, list) else [hit])):
                            icon = node
                            break
                pending.extend(node.get("children") or [])
            if icon is not None:
                break
            if page < 3:
                output(axe, "gesture", "scroll-left", "--distance", "0.7", "--udid", udid)
        if icon is None:
            raise RuntimeError(f"{NAME} was missing from four {appearance} SpringBoard pages")
        filename = folder / f"ios-{appearance}"
        output("xcrun", "simctl", "io", udid, "screenshot", str(filename.with_suffix(".png")))
        filename.with_suffix(".json").write_text(json.dumps({
            "launcher": "SpringBoard", "package": APP, "label": icon["AXLabel"], "frame": icon["frame"],
        }, indent=2) + "\n")


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("target", choices=["android", "ios"])
    args = parser.parse_args()
    evidence = Path(os.environ["RUNNER_TEMP"]) / "kira-ui/evidence/launcher"
    evidence.mkdir(parents=True, exist_ok=True)
    (android_capture if args.target == "android" else ios_capture)(evidence)

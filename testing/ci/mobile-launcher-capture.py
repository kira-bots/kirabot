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
    output(*shell, "input", "keyevent", "KEYCODE_HOME")
    xml = "/data/local/tmp/kira-launcher.xml"
    for appearance, setting in (("light", "no"), ("dark", "yes")):
        output(*shell, "cmd", "uimode", "night", setting)
        for attempt in range(6):
            time.sleep(1)
            output(*shell, "uiautomator", "dump", xml)
            tree = ET.fromstring(output(*shell, "cat", xml))
            nodes = [n for n in tree.iter("node") if n.get("package") == launcher]
            icon = next((n for n in nodes if NAME in (n.get("text"), n.get("content-desc"))
                         and n.get("bounds") and n.get("enabled") == "true"), None)
            if icon is not None:
                break
            if attempt == 0:
                # Pixel Launcher may keep the previous drawer open across an appearance change.
                # Open All Apps only after a settled tree proves Kira is not already visible.
                output(*shell, "input", "keyevent", "KEYCODE_ALL_APPS")
            elif nodes:
                # Tablet launchers can rotate on returning Home. Use the visible launcher bounds
                # for opening or scrolling its drawer, independent of the emulator's natural size.
                bounds = [list(map(int, re.findall(r"-?\d+", n.get("bounds", "")))) for n in nodes]
                left, top, right, bottom = max((b for b in bounds if len(b) == 4),
                                               key=lambda b: (b[2]-b[0]) * (b[3]-b[1]))
                mid = str((left + right) // 2)
                output(*shell, "input", "swipe", mid, str(top + (bottom-top)*4//5),
                       mid, str(top + (bottom-top)//3), "350")
            else:
                output(*shell, "input", "keyevent", "KEYCODE_HOME")
        if icon is None:
            # Preserve the actual native launcher state when no verified icon can be captured.
            (folder / f"android-{appearance}-unresolved.xml").write_bytes(ET.tostring(tree))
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
    def write_failure():
        (folder / f"ios-{appearance}-failed-launch.json").write_text(
            json.dumps(failure, ensure_ascii=False, indent=2) + "\n")

    def read_screen(stage):
        try:
            return json.loads(output(axe, "describe-ui", "--minimal-keys", "--udid", udid))
        except (subprocess.SubprocessError, ValueError) as error:
            failure.update(stage=stage, error=str(error))
            write_failure()
            raise

    def home():
        output(axe, "button", "home", "--udid", udid)
        time.sleep(1)

    def installed_icon(roots):
        # SpringBoard changes AX types and role descriptions across releases. Use the installed
        # name or bundle identifier, a visible frame, and a real launch to identify its icon.
        screen = roots[0].get("frame") or {}
        pending = list(roots[0].get("children") or [])
        while pending:
            node = pending.pop()
            pending.extend(node.get("children") or [])
            label = (node.get("AXLabel") or "").split(",")[0].strip()
            if label.casefold() != NAME.casefold() and node.get("AXUniqueId") != APP:
                continue
            frame = node.get("frame") or {}
            x = frame.get("x", 0) + frame.get("width", 0) / 2
            y = frame.get("y", 0) + frame.get("height", 0) / 2
            if frame.get("width", 0) > 0 and frame.get("height", 0) > 0 and 0 < x < screen["width"] and 0 < y < screen["height"]:
                return node, x, y
        return None

    for appearance in ("light", "dark"):
        failure = {"expected_app": NAME}
        output("xcrun", "simctl", "ui", udid, "appearance", appearance)
        # Termination makes the final launch assertion meaningful, including when a prior test left a sheet open.
        subprocess.run(["xcrun", "simctl", "terminate", udid, APP], capture_output=True, timeout=15)
        home()
        for page in range(5):
            roots = read_screen(f"read SpringBoard page {page + 1}")
            candidate = installed_icon(roots)
            if candidate is not None:
                icon, x, y = candidate
                filename = folder / f"ios-{appearance}"
                # The success capture is published only after the named app opens.
                capture = folder / f"ios-{appearance}-failed-before-tap.png"
                output("xcrun", "simctl", "io", udid, "screenshot", str(capture))
                failure.update(icon_label=icon.get("AXLabel"), icon_id=icon.get("AXUniqueId"),
                               icon_frame=icon["frame"], tap={"x": round(x), "y": round(y)})
                try:
                    output(axe, "tap", "-x", str(round(x)), "-y", str(round(y)), "--udid", udid)
                except subprocess.SubprocessError as error:
                    failure.update(stage="send tap", error=str(error))
                    write_failure()
                    raise
                for attempt in range(4):
                    time.sleep(1)
                    opened = read_screen(f"read foreground after tap, observation {attempt + 1}")
                    failure.update(post_tap_tree=opened, foreground_applications=[
                        {"label": root.get("AXLabel"), "id": root.get("AXUniqueId")}
                        for root in opened if root.get("type") == "Application"
                    ])
                    if any(r.get("type") == "Application" and r.get("AXLabel") == NAME for r in opened):
                        capture.replace(filename.with_suffix(".png"))
                        filename.with_suffix(".json").write_text(json.dumps({
                            "launcher": "SpringBoard", "package": APP, "label": icon.get("AXLabel"),
                            "type": icon.get("type"), "frame": icon["frame"], "opened_app": NAME,
                        }, indent=2) + "\n")
                        break
                else:
                    failure.update(stage="verify foreground", error="Kira absent from four foreground observations")
                    write_failure()
                    raise RuntimeError(f"The {appearance} SpringBoard target did not open {NAME}")
                break
            if page < 4:
                bounds = roots[0]["frame"]
                width, height = bounds["width"], bounds["height"]
                # Move the finger right-to-left on SpringBoard to advance to the next Home Screen.
                output(axe, "swipe", "--start-x", str(round(width*.85)), "--start-y", str(round(height*.5)),
                       "--end-x", str(round(width*.15)), "--end-y", str(round(height*.5)), "--udid", udid)
                time.sleep(1)
        else:
            (folder / f"ios-{appearance}-unresolved.json").write_text(json.dumps(roots, ensure_ascii=False))
            raise RuntimeError(f"{NAME} was missing from five {appearance} SpringBoard pages")


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("target", choices=["android", "ios"])
    args = parser.parse_args()
    evidence = Path(os.environ["RUNNER_TEMP"]) / "kira-ui/evidence/launcher"
    evidence.mkdir(parents=True, exist_ok=True)
    (android_capture if args.target == "android" else ios_capture)(evidence)

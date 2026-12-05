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

from ios_launcher import unobstructed_icon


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
    services = output("xcrun", "simctl", "spawn", udid, "launchctl", "list").decode().splitlines()
    pids = [int(fields[0]) for line in services if len(fields := line.split()) == 3
            and fields[0].isdigit() and fields[2].casefold() == "com.apple.springboard"]
    if len(pids) != 1:
        raise RuntimeError(f"Expected one running SpringBoard service; found {len(pids)}")
    springboard_pid = pids[0]

    def write_failure():
        (folder / f"ios-{appearance}-failed-launch.json").write_text(
            json.dumps(failure, ensure_ascii=False, indent=2) + "\n")

    def read_screen(stage, *, timeout=20, minimal=False):
        options = ["--minimal-keys"] if minimal else []
        try:
            return json.loads(output(axe, "describe-ui", *options, "--udid", udid, timeout=timeout))
        except (subprocess.SubprocessError, ValueError) as error:
            failure.update(stage=stage, error=str(error))
            write_failure()
            raise

    def hit_test(x, y, timeout):
        return json.loads(output(axe, "describe-ui", "--point", f"{x},{y}", "--udid", udid, timeout=timeout))

    def home():
        output(axe, "button", "home", "--udid", udid)
        time.sleep(1)

    for appearance in ("light", "dark"):
        failure = {"expected_app": NAME}
        output("xcrun", "simctl", "ui", udid, "appearance", appearance)
        # Termination makes the final launch assertion meaningful, including when a prior test left a sheet open.
        subprocess.run(["xcrun", "simctl", "terminate", udid, APP], capture_output=True, timeout=15)
        home()
        for page in range(5):
            roots = read_screen(f"read SpringBoard page {page + 1}")
            capture = folder / f"ios-{appearance}-failed-before-tap.png"
            try:
                candidate = unobstructed_icon(
                    roots, NAME, springboard_pid,
                    lambda timeout: read_screen("refresh SpringBoard icon grid", timeout=timeout),
                    hit_test,
                    lambda timeout: output("xcrun", "simctl", "io", udid, "screenshot", str(capture), timeout=timeout),
                )
            except (RuntimeError, subprocess.SubprocessError, ValueError) as error:
                failure.setdefault("stage", "verify SpringBoard icon before tap")
                failure.setdefault("error", str(error))
                write_failure()
                raise
            if candidate is not None:
                icon, x, y = candidate
                filename = folder / f"ios-{appearance}"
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
                    opened = read_screen(f"read foreground after tap, observation {attempt + 1}", minimal=True)
                    failure.update(post_tap_tree=opened, foreground_applications=[
                        {"label": root.get("AXLabel"), "id": root.get("AXUniqueId")}
                        for root in opened if root.get("type") == "Application"
                    ])
                    if any(r.get("type") == "Application" and r.get("AXLabel") == NAME for r in opened):
                        capture.replace(filename.with_suffix(".png"))
                        filename.with_suffix(".json").write_text(json.dumps({
                            "launcher": "SpringBoard", "package": APP, "label": icon.get("AXLabel"),
                            "type": icon.get("type"), "frame": icon["frame"], "opened_app": NAME,
                            "owner_pid": springboard_pid, "grid": "Home screen icons", "point_checked": [x, y],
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

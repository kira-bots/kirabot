#!/usr/bin/env python3
"""Reads the running Kira window through the Java Access Bridge on Windows (issue #36).

ui-test-actions reads Windows through UI Automation, which cannot see Compose content: Compose Desktop exposes
it only through the Java Access Bridge (ui-test-actions#31). This probe is the same path NVDA and JAWS use. It
loads WindowsAccessBridge-64.dll from Kira's packaged runtime, finds the top-level "Kira" window, walks its
accessible tree, writes the tree as JSON and checks that the expected labels are present.

Usage: jab-probe.py --dll <WindowsAccessBridge-64.dll> --out <tree.json> --expect Chats --expect Send
Exit code 0 when every expected label was found, 1 otherwise. The tree holds UI labels only; the CI store has
no user data.
"""
import argparse
import ctypes
import ctypes.wintypes as wt
import json
import sys
import time

MAX_STRING = 1024
SHORT_STRING = 256
MAX_NODES = 3000
MAX_DEPTH = 60

JOBJECT64 = ctypes.c_int64  # AccessibleContext on 64-bit bridges (ACCESSBRIDGE_ARCH_64)


class AccessibleContextInfo(ctypes.Structure):
    _fields_ = [
        ("name", ctypes.c_wchar * MAX_STRING),
        ("description", ctypes.c_wchar * MAX_STRING),
        ("role", ctypes.c_wchar * SHORT_STRING),
        ("role_en_US", ctypes.c_wchar * SHORT_STRING),
        ("states", ctypes.c_wchar * SHORT_STRING),
        ("states_en_US", ctypes.c_wchar * SHORT_STRING),
        ("indexInParent", ctypes.c_int),
        ("childrenCount", ctypes.c_int),
        ("x", ctypes.c_int),
        ("y", ctypes.c_int),
        ("width", ctypes.c_int),
        ("height", ctypes.c_int),
        ("accessibleComponent", wt.BOOL),
        ("accessibleAction", wt.BOOL),
        ("accessibleSelection", wt.BOOL),
        ("accessibleText", wt.BOOL),
        ("accessibleInterfaces", wt.BOOL),
    ]


def pump(user32, seconds):
    """The bridge talks to the JVM through window messages, so this thread must dispatch them."""
    msg = wt.MSG()
    end = time.monotonic() + seconds
    while time.monotonic() < end:
        while user32.PeekMessageW(ctypes.byref(msg), None, 0, 0, 1):
            user32.TranslateMessage(ctypes.byref(msg))
            user32.DispatchMessageW(ctypes.byref(msg))
        time.sleep(0.02)


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("--dll", required=True)
    parser.add_argument("--out", required=True)
    parser.add_argument("--title", default="Kira")
    parser.add_argument("--expect", action="append", default=[])
    parser.add_argument("--expect-disabled", action="append", default=[],
                        help="label of a control that must be present without the 'enabled' state")
    parser.add_argument("--timeout", type=float, default=60.0)
    args = parser.parse_args()

    user32 = ctypes.windll.user32
    bridge = ctypes.CDLL(args.dll)
    bridge.Windows_run.restype = None
    bridge.isJavaWindow.argtypes = [wt.HWND]
    bridge.isJavaWindow.restype = wt.BOOL
    bridge.getAccessibleContextFromHWND.argtypes = [wt.HWND, ctypes.POINTER(ctypes.c_long), ctypes.POINTER(JOBJECT64)]
    bridge.getAccessibleContextFromHWND.restype = wt.BOOL
    bridge.getAccessibleContextInfo.argtypes = [ctypes.c_long, JOBJECT64, ctypes.POINTER(AccessibleContextInfo)]
    bridge.getAccessibleContextInfo.restype = wt.BOOL
    bridge.getAccessibleChildFromContext.argtypes = [ctypes.c_long, JOBJECT64, ctypes.c_int]
    bridge.getAccessibleChildFromContext.restype = JOBJECT64
    bridge.releaseJavaObject.argtypes = [ctypes.c_long, JOBJECT64]
    bridge.releaseJavaObject.restype = None

    bridge.Windows_run()
    pump(user32, 2.0)

    enum_proc = ctypes.WINFUNCTYPE(wt.BOOL, wt.HWND, wt.LPARAM)

    def find_windows():
        found = []

        def callback(hwnd, _):
            length = user32.GetWindowTextLengthW(hwnd)
            buf = ctypes.create_unicode_buffer(length + 1)
            user32.GetWindowTextW(hwnd, buf, length + 1)
            if buf.value == args.title and user32.IsWindowVisible(hwnd):
                found.append(hwnd)
            return True

        user32.EnumWindows(enum_proc(callback), 0)
        return found

    report = {"title": args.title, "windows": 0, "java_windows": 0, "nodes": [], "expected": args.expect, "missing": []}
    vm_id = ctypes.c_long()
    root = JOBJECT64()
    deadline = time.monotonic() + args.timeout
    got_root = False
    while time.monotonic() < deadline and not got_root:
        windows = find_windows()
        report["windows"] = len(windows)
        java = [h for h in windows if bridge.isJavaWindow(h)]
        report["java_windows"] = len(java)
        for hwnd in java:
            if bridge.getAccessibleContextFromHWND(hwnd, ctypes.byref(vm_id), ctypes.byref(root)):
                got_root = True
                break
        if not got_root:
            pump(user32, 1.0)

    def walk(ctx, depth):
        if len(report["nodes"]) >= MAX_NODES or depth > MAX_DEPTH:
            return
        info = AccessibleContextInfo()
        if not bridge.getAccessibleContextInfo(vm_id.value, ctx, ctypes.byref(info)):
            return
        report["nodes"].append({
            "depth": depth,
            "role": info.role_en_US,
            "name": info.name,
            "description": info.description,
            "states": info.states_en_US,
            "children": info.childrenCount,
        })
        for i in range(max(0, info.childrenCount)):
            child = bridge.getAccessibleChildFromContext(vm_id.value, ctx, i)
            if child:
                walk(child, depth + 1)
                bridge.releaseJavaObject(vm_id.value, child)

    if got_root:
        # Compose updates its accessibility tree lazily; read it twice and keep the fuller walk.
        best = []
        for _ in range(3):
            report["nodes"] = []
            walk(root.value, 0)
            if len(report["nodes"]) > len(best):
                best = report["nodes"]
            pump(user32, 2.0)
        report["nodes"] = best
        bridge.releaseJavaObject(vm_id.value, root.value)

    labels = {n["name"] for n in report["nodes"]} | {n["description"] for n in report["nodes"]}
    report["missing"] = [label for label in args.expect if label not in labels]
    for label in args.expect_disabled:
        states = [n["states"].split(",") for n in report["nodes"] if label in (n["name"], n["description"])]
        if not states or any("enabled" in s for s in states):
            report["missing"].append(f"{label} (disabled)")
    report["ok"] = got_root and not report["missing"]
    # The Windows console is cp1252; labels such as "New chat, \u2318N" must not crash the report.
    sys.stdout.reconfigure(encoding="utf-8", errors="backslashreplace")
    with open(args.out, "w", encoding="utf-8") as handle:
        json.dump(report, handle, ensure_ascii=False, indent=1)

    print(f"jab-probe: windows={report['windows']} java_windows={report['java_windows']} "
          f"nodes={len(report['nodes'])} missing={report['missing']}")
    for node in report["nodes"][:200]:
        print(f"{'  ' * min(node['depth'], 30)}{node['role']} {node['name']!r} {node['states']}")
    return 0 if report["ok"] else 1


if __name__ == "__main__":
    sys.exit(main())

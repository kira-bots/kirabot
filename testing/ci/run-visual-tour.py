#!/usr/bin/env python3
"""Comprehensive Visual Screenshot Tour for Kira (Android KVM & iOS x86sim via ui-test-actions).

Connects to an active ui-test-actions session, navigates through every major screen, sheet,
drawer, popover, and theme state in Kira, and writes numbered high-resolution PNG screenshots
plus a manifest.json report into `--output` (e.g. visual-tour/android/ or visual-tour/ios/).
"""

from __future__ import annotations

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
                pass
        time.sleep(2)
    raise SystemExit(f"no ui-test-actions connection.json within {timeout_s}s")


class TourDriver:
    def __init__(self, client, target: str, output_dir: Path, device: str | None) -> None:
        self.client = client
        self.target = target
        self.output_dir = output_dir
        self.device = device
        self.output_dir.mkdir(parents=True, exist_ok=True)
        self.records: list[dict] = []

    def cmd(self, command: str, params: dict | None = None) -> dict:
        try:
            return self.client.command(command, params or {})
        except Exception as exc:
            return {"ok": False, "command": command, "error": f"{type(exc).__name__}: {exc}"}

    def settle(self, ms: int = 450) -> None:
        self.cmd("ui.settle", {"mode": "fast"})
        if ms > 0:
            time.sleep(ms / 1000.0)

    def wait_for(self, selector: dict, timeout_ms: int = 8000) -> bool:
        res = self.cmd("element.wait", {"selector": selector, "state": "present", "timeout_ms": timeout_ms})
        return bool(res.get("ok", False))

    def click(self, selector: dict, timeout_ms: int = 6000) -> bool:
        if not self.wait_for(selector, timeout_ms=timeout_ms):
            return False
        res = self.cmd("element.perform_action", {"action": "click", "selector": selector})
        return bool(res.get("ok", False))

    def click_any(self, selectors: list[dict], timeout_ms: int = 5000) -> bool:
        for sel in selectors:
            if self.click(sel, timeout_ms=timeout_ms):
                return True
        return False

    def set_text(self, selector: dict, text: str) -> bool:
        if not self.wait_for(selector, timeout_ms=6000):
            return False
        res = self.cmd("element.perform_action", {"action": "set_text", "selector": selector, "text": text})
        if res.get("ok", False):
            return True
        self.click(selector, timeout_ms=3000)
        res2 = self.cmd("input.type", {"text": text})
        return bool(res2.get("ok", False))

    def scroll_down(self, container: dict | None = None, repeats: int = 1) -> None:
        for _ in range(repeats):
            if container:
                res = self.cmd("element.perform_action", {"action": "scroll_forward", "selector": container})
                if res.get("ok", False):
                    self.settle(300)
                    continue
            self.cmd("input.swipe", {"from_x": 0.5, "from_y": 0.78, "to_x": 0.5, "to_y": 0.25, "duration_ms": 350})
            self.settle(300)

    def open_deep_link(self, uri: str) -> bool:
        if self.target == "android" and self.device:
            proc = subprocess.run(
                [
                    "adb", "-s", self.device, "shell", "am", "start", "-W",
                    "-f", "0x20000000",
                    "-n", "dev.kira.app.uitest/dev.kira.app.MainActivity",
                    "--es", "kira.notif.deep_link", uri,
                ],
                capture_output=True,
                text=True,
                timeout=20,
            )
            self.settle(700)
            return proc.returncode == 0
        return False

    def open_drawer(self) -> bool:
        ok = self.click_any([
            {"resource_id": "shell.drawer.open", "visible": True},
            {"label": "Open menu", "visible": True},
        ], timeout_ms=6000)
        if ok:
            self.wait_for({"label": "Close menu"}, timeout_ms=5000)
            self.settle(350)
        return ok

    def close_drawer(self) -> None:
        self.click_any([
            {"resource_id": "shell.drawer.close", "visible": True},
            {"label": "Close menu", "visible": True},
        ], timeout_ms=3000)
        self.settle(250)

    def navigate_via_drawer(self, nav_id: str, label: str, root_id: str) -> bool:
        if not self.open_drawer():
            return False
        ok = self.click_any([
            {"resource_id": nav_id, "visible": True},
            {"label": label, "visible": True},
        ], timeout_ms=5000)
        if ok:
            self.wait_for({"resource_id": root_id}, timeout_ms=8000)
            self.settle(500)
        return ok

    def capture(self, filename: str, title: str, note: str = "") -> None:
        self.settle(450)
        raw = self.client.fetch("/v1/screenshot")
        path = self.output_dir / filename
        path.write_bytes(raw)
        entry = {
            "file": filename,
            "title": title,
            "bytes": len(raw),
            "note": note,
        }
        self.records.append(entry)
        print(f"[visual-tour:{self.target}] captured {filename} ({len(raw)} bytes) — {title} {note}".strip(), flush=True)


def run_tour(tour: TourDriver) -> None:
    # Ensure app is settled on Chat home with seeded visual tour data.
    tour.wait_for({"resource_id": "chat.composer.input"}, timeout_ms=20000)
    tour.settle(1000)

    # 1. Chat Active Dark + Inline HITL Approval Card + Collapsed Work Log
    tour.capture("01-chat-active-hitl-approval-dark.png", "Active Chat (Dark) + Inline HITL Approval Card + Work Log")

    # 2. Expand Work Log Accordion
    if tour.click_any([
        {"label_contains": "Work log", "visible": True},
        {"label_contains": "2 tools", "visible": True},
    ], timeout_ms=4000):
        tour.capture("02-chat-worklog-expanded.png", "Expanded Work Log Accordion (Reasoning + Tool Calls)")
        # Collapse again to keep chat clean
        tour.click_any([
            {"label_contains": "Work log", "visible": True},
            {"label_contains": "2 tools", "visible": True},
        ], timeout_ms=2500)
    else:
        tour.capture("02-chat-worklog-expanded.png", "Chat Work Log View", note="accordion selector fallback")

    # 3. Dismiss HITL approval card to reveal inline Memory Confirmation card above composer
    if tour.click_any([
        {"label": "Deny", "visible": True},
        {"label_contains": "Deny", "visible": True},
    ], timeout_ms=4000):
        tour.settle(600)
    tour.capture("03-chat-memory-confirm-card.png", "Inline Memory Confirmation Card Above Composer")

    # 4. Open Citation Sheet
    if tour.click_any([
        {"resource_id": "chat.citation.0", "visible": True},
        {"label_contains": "ADR-020", "visible": True},
    ], timeout_ms=4000):
        tour.wait_for({"resource_id": "chat.citation.sheet"}, timeout_ms=4000)
        tour.capture("04-chat-citation-sheet.png", "Citation Sheet Overlay")
        tour.click_any([
            {"resource_id": "chat.citation.close", "visible": True},
            {"label": "Close", "visible": True},
        ], timeout_ms=3000)
        tour.settle(300)

    # 5. Open Code Artifact Preview Sheet
    if tour.click_any([
        {"resource_id": "code.preview.0", "visible": True},
        {"label": "Preview", "visible": True},
        {"label_contains": "Preview", "visible": True},
    ], timeout_ms=4000):
        tour.wait_for({"resource_id": "artifact.sheet"}, timeout_ms=4000)
        tour.capture("05-chat-artifact-sheet.png", "KiraArtifactSheet Code Preview")
        tour.click_any([
            {"resource_id": "artifact.close", "visible": True},
            {"label": "Close", "visible": True},
        ], timeout_ms=3000)
        tour.settle(300)

    # 6. Slash Command Popover
    if tour.set_text({"resource_id": "chat.composer.input"}, "/"):
        tour.wait_for({"resource_id": "chat.slash.menu"}, timeout_ms=4000)
        tour.capture("06-chat-slash-popover.png", "Slash Command Quick-Trigger Popover")

    # 7. @assistant Mention Popover
    if tour.set_text({"resource_id": "chat.composer.input"}, "@"):
        tour.wait_for({"resource_id": "chat.mention.menu"}, timeout_ms=4000)
        tour.capture("07-chat-mention-popover.png", "@assistant Mention Quick-Insert Popover")

    # 8. Open Assistants & Routines Studio via `/assistants` or slash action
    if tour.set_text({"resource_id": "chat.composer.input"}, "/assist"):
        if tour.click_any([
            {"resource_id": "chat.slash.assistants", "visible": True},
            {"label_contains": "/assistants", "visible": True},
        ], timeout_ms=4000):
            tour.wait_for({"resource_id": "assistants.sheet"}, timeout_ms=5000)
            tour.capture("08-assistants-routines-studio.png", "Assistants & Routines Studio Sheet")
            tour.scroll_down({"resource_id": "assistants.sheet"}, repeats=1)
            tour.capture("09-assistants-routines-builder.png", "Routines List & Multi-Step Builder")
            tour.click_any([
                {"label": "Close", "visible": True},
                {"label": "Done", "visible": True},
            ], timeout_ms=3000)
            # Dismiss sheet by tapping scrim top area if needed
            if tour.wait_for({"resource_id": "assistants.sheet"}, timeout_ms=1000):
                tour.cmd("input.tap", {"x": 0.5, "y": 0.08})
                tour.settle(400)
    tour.set_text({"resource_id": "chat.composer.input"}, "")

    # 9. Slide-Over Navigation Drawer
    if tour.open_drawer():
        tour.capture("10-navigation-drawer-dark.png", "Slide-Over Navigation Drawer (Dark)")
        tour.close_drawer()

    # 10. Private / Ephemeral Chat via `/private`
    if tour.set_text({"resource_id": "chat.composer.input"}, "/priv"):
        if tour.click_any([
            {"resource_id": "chat.slash.private", "visible": True},
            {"label_contains": "/private", "visible": True},
        ], timeout_ms=4000):
            tour.settle(500)
            tour.capture("11-chat-private-ephemeral.png", "Ephemeral / Private Chat Mode")

    # 11. Memory & Brain (Top: Search, Filters, Pending & Active Memories)
    if tour.navigate_via_drawer("nav.memory", "Memory", "memory.root"):
        tour.capture("12-memory-brain-list.png", "Memory & Brain (Search, Filters, Active & Pending)")
        tour.scroll_down({"resource_id": "memory.list"}, repeats=2)
        tour.capture("13-memory-notes-pdf-rag.png", "Memory Notes & Lists + Space PDF/Document RAG")

    # 12. Inbox / Activity Feed (Today, Reminders, Inbox Alerts, Recent Actions)
    if tour.navigate_via_drawer("nav.inbox", "Inbox", "inbox.root"):
        tour.capture("14-inbox-today-reminders.png", "Inbox (Today Schedule & Reminders)")
        tour.scroll_down(repeats=2)
        tour.capture("15-inbox-activity-feed.png", "Inbox Activity Feed & Recent Actions")

    # 13. Connections & T3 Code Bridge (MachinesScreen)
    if tour.navigate_via_drawer("nav.machines", "Agents", "machines.root"):
        tour.capture("16-machines-t3-bridge.png", "Connected T3 Code Machines & Threads")

    # 14. Live Voice Screen (with captions)
    if tour.navigate_via_drawer("nav.voice", "Voice", "voice.root"):
        tour.capture("17-live-voice-session.png", "Live Voice Session & Captions UI")

    # 15. Settings (Dark) + MCP Hub + Usage/Budget + Onboarding
    if tour.open_drawer():
        if tour.click_any([
            {"resource_id": "drawer.settings", "visible": True},
            {"label": "Settings", "visible": True},
        ], timeout_ms=5000):
            tour.wait_for({"resource_id": "settings.root"}, timeout_ms=8000)
            tour.capture("18-settings-dark.png", "Settings (Dark Theme, Models, Security & Quiet Hours)")

            # Open Onboarding / Quick Connect from Settings
            if tour.click_any([
                {"resource_id": "settings.onboarding", "visible": True},
                {"label_contains": "Setup guide", "visible": True},
            ], timeout_ms=4000):
                tour.settle(600)
                tour.capture("19-onboarding-quick-connect.png", "Onboarding & 1-Step Provider Quick Connect")
                tour.navigate_via_drawer("drawer.settings", "Settings", "settings.root")
                if not tour.wait_for({"resource_id": "settings.root"}, timeout_ms=3000):
                    # Back/skip onboarding if drawer is hidden on onboarding
                    tour.click_any([
                        {"label": "Skip", "visible": True},
                        {"label": "Skip for now", "visible": True},
                        {"label": "Done", "visible": True},
                    ], timeout_ms=3000)
                    tour.settle(400)
                    if tour.open_drawer():
                        tour.click_any([
                            {"resource_id": "drawer.settings", "visible": True},
                            {"label": "Settings", "visible": True},
                        ], timeout_ms=5000)
                        tour.wait_for({"resource_id": "settings.root"}, timeout_ms=6000)

            # Open MCP Hub from Settings
            tour.scroll_down({"resource_id": "settings.list"}, repeats=1)
            if tour.click_any([
                {"resource_id": "settings.mcp", "visible": True},
                {"label_contains": "MCP", "visible": True},
            ], timeout_ms=4000):
                tour.wait_for({"resource_id": "mcp.root"}, timeout_ms=6000)
                tour.capture("20-mcp-hub.png", "MCP Hub (Healthy & Quarantined Servers)")
                tour.click_any([
                    {"label": "Back", "visible": True},
                    {"label": "Navigate up", "visible": True},
                ], timeout_ms=3000)
                if not tour.wait_for({"resource_id": "settings.root"}, timeout_ms=4000):
                    if tour.open_drawer():
                        tour.click_any([
                            {"resource_id": "drawer.settings", "visible": True},
                            {"label": "Settings", "visible": True},
                        ], timeout_ms=5000)
                        tour.wait_for({"resource_id": "settings.root"}, timeout_ms=6000)

            # Usage & Spending / Budget Cap dashboard
            tour.scroll_down({"resource_id": "settings.list"}, repeats=2)
            tour.capture("21-settings-usage-budget.png", "Usage & Spending + Monthly Budget Cap Dashboard")

    # 16. Switch to Light Mode via Drawer Theme Toggle & Capture Light Chat + Light Settings
    if tour.open_drawer():
        if tour.click_any([
            {"resource_id": "drawer.theme", "visible": True},
            {"label_contains": "Light", "visible": True},
            {"label_contains": "Theme", "visible": True},
        ], timeout_ms=4000):
            tour.settle(500)
        tour.click_any([
            {"resource_id": "nav.chat", "visible": True},
            {"label": "Chat", "visible": True},
        ], timeout_ms=4000)
        tour.settle(500)
        # Switch back to KMP Architecture Review chat if on Private chat
        if tour.open_drawer():
            tour.click_any([
                {"label_contains": "KMP Architecture Review", "visible": True},
            ], timeout_ms=3000)
            tour.settle(500)
        tour.capture("22-chat-active-light.png", "Active Chat (Light Theme)")


def main() -> int:
    parser = argparse.ArgumentParser()
    parser.add_argument("--harness", type=Path, required=True)
    parser.add_argument("--token-file", type=Path, required=True)
    parser.add_argument("--target", choices=["android", "ios"], required=True)
    parser.add_argument("--output", type=Path, required=True)
    parser.add_argument("--device", default=None)
    parser.add_argument("--wait-seconds", type=int, default=900)
    args = parser.parse_args()

    runner_temp = Path(os.environ.get("RUNNER_TEMP", "/tmp"))
    connection_path = wait_for_connection(runner_temp, args.wait_seconds)
    sys.path.insert(0, str(args.harness))
    from agent import Client  # noqa: E402

    connection = json.loads(connection_path.read_text(encoding="utf-8"))
    client = Client(connection, args.token_file)
    client.identify()
    tour = TourDriver(client, args.target, args.output, args.device)
    exit_code = 0
    error_text = None
    try:
        run_tour(tour)
        if len(tour.records) < 12:
            error_text = f"too few screenshots captured ({len(tour.records)})"
            exit_code = 1
    except Exception as exc:
        error_text = f"{type(exc).__name__}: {exc}"
        exit_code = 1
    finally:
        try:
            client.close_session()
        except Exception:
            pass
    manifest = {
        "target": args.target,
        "count": len(tour.records),
        "error": error_text,
        "screenshots": tour.records,
    }
    (args.output / "manifest.json").write_text(json.dumps(manifest, indent=2), encoding="utf-8")
    print(json.dumps(manifest, indent=2), flush=True)
    return exit_code


if __name__ == "__main__":
    sys.exit(main())

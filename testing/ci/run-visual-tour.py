#!/usr/bin/env python3
"""Comprehensive Visual Screenshot Tour for Kira (Android KVM & iOS x86sim via ui-test-actions).

Connects to an active ui-test-actions session, navigates through every major native tab,
grouped Settings section, sheet, popover, and theme/RTL state in Kira, validates that no
rendered text column is crushed vertically (narrow-column bounds guard), and writes numbered
high-resolution PNG screenshots plus a manifest.json report into `--output`.
"""

from __future__ import annotations

import argparse
import importlib.util
import json
import os
import sys
import time
from pathlib import Path


def _load_bounds_checker():
    bounds_path = Path(__file__).resolve().with_name("ui-target-bounds.py")
    spec = importlib.util.spec_from_file_location("ui_target_bounds", bounds_path)
    if spec is None or spec.loader is None:
        return None
    mod = importlib.util.module_from_spec(spec)
    spec.loader.exec_module(mod)
    return getattr(mod, "check_text_column_bounds", None)


CHECK_TEXT_COLUMN_BOUNDS = _load_bounds_checker()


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
        self.warnings: list[str] = []
        self.layout_violations: list[str] = []

    def warn(self, msg: str) -> None:
        self.warnings.append(msg)
        print(f"[visual-tour:{self.target}] WARN: {msg}", flush=True)

    def cmd(self, command: str, params: dict | None = None) -> dict:
        try:
            return self.client.command(command, params or {})
        except Exception as exc:
            return {"ok": False, "command": command, "error": f"{type(exc).__name__}: {exc}"}

    def settle(self, ms: int = 450) -> None:
        self.cmd(
            "screenshot.capture",
            {"wait_stable_ms": max(300, ms), "timeout_ms": 8000, "bind_snapshot": False},
        )

    def wait_for(self, selector: dict, timeout_ms: int = 8000, state: str = "present") -> bool:
        res = self.cmd("element.wait", {"selector": selector, "state": state, "timeout_ms": timeout_ms})
        return bool(res.get("ok", False))

    def click(self, selector: dict, timeout_ms: int = 6000) -> bool:
        if not self.wait_for(selector, timeout_ms=timeout_ms):
            return False
        res = self.cmd("element.perform_action", {"action": "click", "selector": selector})
        return bool(res.get("ok", False))

    def click_any(self, selectors: list[dict], timeout_ms: int = 5000, step: str = "") -> bool:
        per_sel = max(1500, timeout_ms // max(1, len(selectors)))
        for sel in selectors:
            if self.click(sel, timeout_ms=per_sel):
                return True
        if step:
            self.warn(f"{step}: none of {len(selectors)} selectors matched ({selectors[0]})")
        return False

    def dismiss_keyboard(self) -> None:
        if self.target == "ios":
            chevron = {"accessibility_id": "chat.composer.dismiss-keyboard", "visible": True}
            if self.wait_for(chevron, timeout_ms=400):
                self.cmd("element.perform_action", {"action": "click", "selector": chevron})
                self.wait_for(chevron, timeout_ms=3000, state="absent")
                self.settle(300)
                return
        self.cmd("keyboard.dismiss", {})

    def insert_text(self, selectors: list[dict], text: str, clear_first: bool = True) -> bool:
        chosen = None
        for sel in selectors:
            if self.wait_for(sel, timeout_ms=3500):
                chosen = sel
                break
        if chosen is None:
            self.warn(f"insert_text({text!r}): none of selectors present ({selectors[0]})")
            return False
        if clear_first:
            self.cmd("text.clear", {"selector": chosen})
        if text == "":
            self.dismiss_keyboard()
            return True
        res = self.cmd(
            "text.insert",
            {"text": text, "replace": False, "selector": chosen, "method": "native"},
        )
        if not res.get("ok", False):
            self.dismiss_keyboard()
            self.warn(f"text.insert({text!r}) failed: {res.get('error')}")
            return False
        return True

    def clear_text(self, selectors: list[dict]) -> None:
        for sel in selectors:
            if self.wait_for(sel, timeout_ms=1500):
                self.cmd("text.clear", {"selector": sel})
                break
        self.dismiss_keyboard()

    def scroll_any(self, selectors: list[dict], direction: str = "down", distance: float = 0.65, repeats: int = 1) -> bool:
        for sel in selectors:
            if not self.wait_for(sel, timeout_ms=1500):
                continue
            ok_any = False
            for _ in range(repeats):
                res = self.cmd(
                    "element.scroll",
                    {"selector": sel, "direction": direction, "distance": distance},
                )
                if res.get("ok", False):
                    ok_any = True
                    time.sleep(0.35)
                else:
                    break
            if ok_any:
                return True
        for _ in range(repeats):
            if direction == "down":
                res = self.cmd("pointer.swipe", {"x": 200, "y": 620, "end_x": 200, "end_y": 240, "duration_ms": 380})
            else:
                res = self.cmd("pointer.swipe", {"x": 200, "y": 260, "end_x": 200, "end_y": 640, "duration_ms": 380})
            if not res.get("ok", False):
                return False
            time.sleep(0.4)
        return True

    def scroll_into_view(self, selector: dict, direction: str = "down") -> bool:
        params: dict = {"selector": selector, "direction": direction}
        if self.target == "ios":
            params["step_distance"] = 0.35
            params["max_scrolls"] = 14
        res = self.cmd("element.scroll_into_view", params)
        return bool(res.get("ok", False))

    def dismiss_sheet(self, sheet_id: str, close_selectors: list[dict]) -> None:
        self.dismiss_keyboard()
        self.click_any(close_selectors, timeout_ms=4500)
        if self.wait_for({"accessibility_id": sheet_id}, timeout_ms=2500, state="absent"):
            self.settle(400)
            return
        self.cmd("pointer.click", {"x": 200, "y": 90})
        if self.wait_for({"accessibility_id": sheet_id}, timeout_ms=2000, state="absent"):
            self.settle(400)
            return
        if self.target != "ios":
            self.cmd("keyboard.press", {"keys": ["escape"]})
        self.wait_for({"accessibility_id": sheet_id}, timeout_ms=2000, state="absent")
        self.settle(400)

    def dismiss_system_alerts(self) -> None:
        if self.target == "ios":
            if self.wait_for({"label": "Allow", "visible": True}, timeout_ms=1200):
                self.click({"label": "Allow", "visible": True}, timeout_ms=2000)
                time.sleep(0.5)

    def go_back(self, expected_id: str | None = None, step: str = "go_back") -> bool:
        self.dismiss_keyboard()
        ok = self.click_any(
            [
                {"accessibility_id": "shell.back", "visible": True},
                {"role": "button", "label": "Back", "visible": True},
                {"role": "button", "label": "رجوع", "visible": True},
                {"label": "Back", "visible": True},
                {"label": "رجوع", "visible": True},
            ],
            timeout_ms=5000,
            step=step,
        )
        if ok and expected_id:
            self.wait_for({"accessibility_id": expected_id}, timeout_ms=8000)
        self.settle(400)
        return ok

    def tap_tab(self, nav_id: str, en_label: str, ar_label: str, root_id: str) -> bool:
        self.dismiss_keyboard()
        if self.target == "ios":
            selectors = [
                {"role": "button", "label": en_label, "visible": True},
                {"role": "button", "label": ar_label, "visible": True},
                {"role": "radio", "label": en_label, "visible": True},
                {"role": "radio", "label": ar_label, "visible": True},
                {"accessibility_id": nav_id, "visible": True},
            ]
        else:
            selectors = [
                {"accessibility_id": nav_id, "visible": True},
                {"label": en_label, "visible": True},
                {"label": ar_label, "visible": True},
            ]
        ok = self.click_any(selectors, timeout_ms=4500)
        if not ok:
            # If on a secondary sub-screen (Settings group, Inbox, etc.), step back to expose the native bottom tab bar.
            for _ in range(2):
                if not self.go_back(step=f"unwind_for_{nav_id}"):
                    break
                if self.click_any(selectors, timeout_ms=3500):
                    ok = True
                    break
        if not ok:
            self.warn(f"tap_tab({nav_id}): none of tab selectors matched")
            return False
        self.wait_for({"accessibility_id": root_id}, timeout_ms=8000)
        self.settle(400)
        return True

    def open_inbox(self, arabic: bool = False) -> bool:
        self.dismiss_keyboard()
        more_selectors = (
            [
                {"role": "button", "label": "المزيد" if arabic else "More options", "visible": True},
                {"accessibility_id": "shell.more", "visible": True},
            ]
            if self.target == "ios"
            else [{"accessibility_id": "shell.more", "visible": True}]
        )
        if not self.click_any(more_selectors, timeout_ms=3000):
            # Scrolled sub-tabs (such as Memory after scrolling down) may collapse the top bar on iOS;
            # switch back to Home where More options is always visible.
            self.tap_tab("nav.chat", "Home", "الرئيسية", "chat.composer.input")
            if not self.click_any(more_selectors, timeout_ms=5000, step="open_more_for_inbox"):
                return False
        self.settle(350)
        item_selectors = (
            [
                {"label": "الوارد" if arabic else "Inbox", "visible": True},
                {"accessibility_id": "nav.inbox", "visible": True},
            ]
            if self.target == "ios"
            else [
                {"accessibility_id": "nav.inbox", "visible": True},
                {"label": "الوارد" if arabic else "Inbox", "visible": True},
            ]
        )
        ok = self.click_any(item_selectors, timeout_ms=5000, step="open_inbox")
        if ok:
            self.wait_for({"accessibility_id": "inbox.root"}, timeout_ms=8000)
            self.settle(400)
        return ok

    def open_settings_group(self, group_tag: str, expected_tag: str) -> bool:
        self.scroll_into_view({"accessibility_id": group_tag}, direction="down")
        if not self.wait_for({"accessibility_id": group_tag, "visible": True}, timeout_ms=2000):
            self.scroll_into_view({"accessibility_id": group_tag}, direction="up")
        ok = self.click_any([{"accessibility_id": group_tag, "visible": True}], timeout_ms=5000, step=f"open_{group_tag}")
        if ok:
            self.wait_for({"accessibility_id": expected_tag}, timeout_ms=8000)
            self.settle(400)
        return ok

    def toggle_theme_via_settings(self, arabic: bool = False) -> bool:
        if not self.tap_tab("nav.settings", "Settings", "الإعدادات", "settings.group.appearance"):
            return False
        if not self.open_settings_group("settings.group.appearance", "settings.dark"):
            return False
        ok = self.click_any([{"accessibility_id": "settings.dark", "visible": True}], timeout_ms=5000, step="toggle_theme")
        self.settle(500)
        self.go_back("settings.group.models", step="back_from_appearance")
        return ok

    def check_narrow_columns(self, filename: str) -> None:
        if CHECK_TEXT_COLUMN_BOUNDS is None:
            return
        res = self.cmd("tree.snapshot", {"format": "full", "force_refresh": True})
        nodes = res.get("nodes") or (res.get("result") or {}).get("nodes") or []
        if not nodes:
            return
        scale = 1.0 if self.target == "ios" else 2.625
        unit = "pt" if self.target == "ios" else "dp"
        violations = CHECK_TEXT_COLUMN_BOUNDS(nodes, scale, unit)
        for v in violations:
            msg = f"{filename}: {v}"
            self.layout_violations.append(msg)
            self.warn(f"BOUNDS: {msg}")

    def capture(self, filename: str, title: str, note: str = "") -> None:
        self.settle(450)
        raw = self.client.fetch("/v1/screenshot")
        path = self.output_dir / filename
        path.write_bytes(raw)
        self.check_narrow_columns(filename)
        entry = {
            "file": filename,
            "title": title,
            "bytes": len(raw),
            "note": note,
        }
        self.records.append(entry)
        print(f"[visual-tour:{self.target}] captured {filename} ({len(raw)} bytes) — {title} {note}".strip(), flush=True)


COMPOSER_SELECTORS = [
    {"accessibility_id": "chat.composer.input"},
    {"label_contains": "Message Kira"},
]


def run_tour(tour: TourDriver) -> None:
    # Wait until Kira finishes seeding the full visual tour workspace (including HITL card).
    tour.wait_for({"accessibility_id": "chat.composer.input"}, timeout_ms=25000)
    tour.dismiss_system_alerts()
    if not tour.wait_for({"label": "Deny", "visible": True}, timeout_ms=20000):
        tour.wait_for({"label_contains": "webhook.call"}, timeout_ms=8000)
    tour.dismiss_system_alerts()
    time.sleep(0.6)

    # 1. Active Chat (Dark) + Native 5-Tab Bottom Bar + Inline HITL Approval Card
    tour.capture("01-chat-active-hitl-approval-dark.png", "Active Chat (Dark) + Native Tab Bar + HITL Approval")

    # 2. Dismiss HITL approval card to reveal inline Memory Confirmation card above composer
    if tour.click_any(
        [
            {"label": "Deny", "visible": True},
            {"label_contains": "Deny", "visible": True},
        ],
        timeout_ms=4000,
        step="dismiss HITL card",
    ):
        tour.wait_for({"label": "Remember this?"}, timeout_ms=5000)
    tour.capture("02-chat-memory-confirm-card.png", "Inline Memory Confirmation Card Above Composer")

    # 3. Open Citation Sheet (tap ADR-020 citation chip -> resolved excerpt)
    if tour.click_any(
        [
            {"accessibility_id": "chat.citation.0", "visible": True},
            {"label_contains": "ADR-020", "visible": True},
        ],
        timeout_ms=5000,
        step="open citation sheet",
    ):
        tour.wait_for({"accessibility_id": "chat.citation.close"}, timeout_ms=5000)
        tour.capture("03-chat-citation-sheet.png", "Citation Sheet Overlay (Resolved Excerpt)")
        tour.dismiss_sheet(
            "chat.citation.close",
            [
                {"accessibility_id": "chat.citation.close", "visible": True},
                {"label": "Dismiss", "visible": True},
            ],
        )

    # 4. Scroll UP to reveal Work-Log Accordion (2 tools + Reasoning) & Rich Markdown Table
    if not tour.wait_for({"label_contains": "Reasoning", "visible": True}, timeout_ms=1500):
        tour.scroll_into_view({"label_contains": "2 tools"}, direction="up")
    if not tour.wait_for({"label_contains": "Reasoning", "visible": True}, timeout_ms=1500):
        tour.scroll_any(
            [{"accessibility_id": "chat.messages"}, {"accessibility_id": "chat.root"}],
            direction="up",
            distance=0.75,
            repeats=3,
        )
    if tour.click_any(
        [
            {"label_contains": "2 tools", "visible": True},
            {"label_contains": "Reasoning", "visible": True},
            {"label_contains": "Work log", "visible": True},
        ],
        timeout_ms=4000,
        step="expand worklog accordion",
    ):
        tour.capture("04-chat-worklog-markdown-table.png", "Expanded Work Log Accordion & Markdown Table")
    else:
        tour.capture("04-chat-worklog-markdown-table.png", "Rich Markdown & Work Log View", note="accordion fallback")

    # 5. Open Code Artifact Preview Sheet (KiraArtifactSheet on JSON snippet)
    if not tour.wait_for({"label_contains": "Preview", "visible": True}, timeout_ms=1500):
        tour.scroll_into_view({"label_contains": "Preview"}, direction="down")
    if not tour.wait_for({"label_contains": "Preview", "visible": True}, timeout_ms=1500):
        tour.click_any([{"accessibility_id": "chat.jump-bottom", "visible": True}], timeout_ms=1800)
        time.sleep(0.35)
        tour.scroll_any([{"accessibility_id": "chat.messages"}], direction="up", distance=0.55, repeats=1)
    if tour.click_any(
        [
            {"label": "Preview", "visible": True},
            {"label_contains": "Preview", "visible": True},
        ],
        timeout_ms=5000,
        step="open artifact preview",
    ):
        tour.wait_for({"accessibility_id": "artifact.close"}, timeout_ms=5000)
        tour.capture("05-chat-artifact-sheet.png", "KiraArtifactSheet Code Preview")
        tour.dismiss_sheet(
            "artifact.close",
            [
                {"accessibility_id": "artifact.close", "visible": True},
                {"label": "Dismiss", "visible": True},
            ],
        )

    # 6. Dedicated Native Chats Directory Tab (Dark)
    if tour.tap_tab("nav.threads", "Chats", "المحادثات", "chats.directory.root"):
        tour.capture("06-chats-directory-dark.png", "Dedicated Chats Directory Tab (Dark)")

    # 7 & 8. Memory & Brain (Search, Filters, Pending & Active Memories + Notes & PDF RAG)
    if tour.tap_tab("nav.memory", "Memory", "الذاكرة", "memory.filter.preferences"):
        tour.capture("07-memory-brain-list.png", "Memory & Brain (Search, Filters, Active & Pending)")
        if not tour.scroll_into_view({"label_contains": "Kira-Architecture-Spec.pdf"}, direction="down"):
            tour.scroll_any([{"accessibility_id": "memory.list"}, {"accessibility_id": "memory.root"}], direction="down", distance=0.75, repeats=2)
        tour.capture("08-memory-notes-pdf-rag.png", "Memory Notes & Lists + Space PDF/Document RAG")

    # 9 & 10. Inbox / Activity Feed (via More menu -> Inbox -> Back)
    if tour.open_inbox(arabic=False):
        tour.capture("09-inbox-today-reminders.png", "Inbox (Today Schedule & Reminders)")
        if not tour.scroll_into_view({"label_contains": "t3.launch"}, direction="down"):
            tour.scroll_any([{"accessibility_id": "inbox.root"}], direction="down", distance=0.75, repeats=2)
        tour.capture("10-inbox-activity-feed.png", "Inbox Activity Feed & Recent Actions")
        tour.go_back(step="back_from_inbox")

    # 11. Workspaces & T3 Code Bridge (header layout verified against crushed-column regression)
    if tour.tap_tab("nav.machines", "Workspaces", "المساحات", "machines.add"):
        tour.capture("11-workspaces-t3-bridge.png", "Workspaces Header & Connected T3 Machines")

    # 12. Live Voice Screen (from Home composer -> Voice -> Close)
    if tour.tap_tab("nav.chat", "Home", "الرئيسية", "chat.composer.input"):
        if tour.click_any([{"accessibility_id": "chat.composer.voice", "visible": True}], timeout_ms=5000, step="open_live_voice"):
            tour.wait_for({"accessibility_id": "voice.start"}, timeout_ms=8000)
            tour.capture("12-live-voice-session.png", "Live Voice Session & Captions UI")
            tour.click_any(
                [
                    {"accessibility_id": "voice.close", "visible": True},
                    {"label": "Back", "visible": True},
                    {"label": "Close", "visible": True},
                ],
                timeout_ms=4000,
                step="exit live voice",
            )
            tour.wait_for({"accessibility_id": "chat.composer.input"}, timeout_ms=6000)

    # 13, 14, 15, 16, 17. Grouped Settings (Dark) + Models/Context + MCP Hub + Diagnostics/Debug + Onboarding
    if tour.tap_tab("nav.settings", "Settings", "الإعدادات", "settings.group.models"):
        tour.capture("13-settings-grouped-root-dark.png", "Grouped Settings Root (Dark)")

        # 14. Models & Context (Chat Context Size + Usage & Budget)
        if tour.open_settings_group("settings.group.models", "settings.models"):
            tour.scroll_into_view({"accessibility_id": "settings.usage.card"}, direction="down")
            tour.capture("14-settings-models-context.png", "Settings -> Models, Context Size & Usage Budget")
            tour.go_back("settings.group.models", step="back_from_models")

        # 15. Servers, Daemon & MCP -> MCP Hub (Healthy & Quarantined Servers)
        if tour.open_settings_group("settings.group.servers", "settings.mcp"):
            if tour.click_any([{"accessibility_id": "settings.mcp", "visible": True}], timeout_ms=5000, step="open_mcp_hub"):
                tour.wait_for({"accessibility_id": "mcp.add"}, timeout_ms=8000)
                tour.capture("15-mcp-hub.png", "MCP Hub (Top-of-Card Controls & Collapsible Tools)")
                tour.go_back("settings.mcp", step="back_from_mcp")
            tour.go_back("settings.group.models", step="back_from_servers")

        # 16 & 17. Diagnostics & About (Deep Debugging Mode + Live Log Sink) + Onboarding Quick Connect
        if tour.open_settings_group("settings.group.diagnostics", "settings.diagnostics"):
            tour.capture("16-settings-diagnostics-debug.png", "Settings -> Diagnostics, Deep Debug Mode & Live Log Sink")
            tour.scroll_into_view({"accessibility_id": "settings.onboarding"}, direction="down")
            if tour.click_any(
                [
                    {"accessibility_id": "settings.onboarding", "visible": True},
                    {"label_contains": "Setup guide", "visible": True},
                ],
                timeout_ms=5000,
                step="open_onboarding",
            ):
                tour.wait_for({"accessibility_id": "onboarding.next"}, timeout_ms=6000)
                tour.click_any([{"accessibility_id": "onboarding.next", "visible": True}], timeout_ms=4000)
                time.sleep(0.35)
                tour.capture("17-onboarding-quick-connect.png", "Onboarding & Privacy / Quick Connect")
                tour.click_any(
                    [
                        {"accessibility_id": "onboarding.skip", "visible": True},
                        {"accessibility_id": "onboarding.back", "visible": True},
                    ],
                    timeout_ms=4000,
                    step="leave_onboarding",
                )
            tour.go_back("settings.group.models", step="back_from_diagnostics")

    # 18. Switch to Light Mode via Settings -> Appearance & Capture Active Chat (Light Theme)
    if tour.toggle_theme_via_settings(arabic=False):
        if tour.tap_tab("nav.chat", "Home", "الرئيسية", "chat.composer.input"):
            tour.capture("18-chat-active-light.png", "Active Chat (Light Theme) + Native Tab Bar")
        # Restore Dark Mode for composer popovers & Assistants Studio
        tour.toggle_theme_via_settings(arabic=False)
        tour.tap_tab("nav.chat", "Home", "الرئيسية", "chat.composer.input")

    # 19. Slash Command Popover (`/` showing `/browser`, `/assistants`, etc.)
    if tour.insert_text(COMPOSER_SELECTORS, "/", clear_first=True):
        tour.wait_for({"accessibility_id": "chat.slash.assistants"}, timeout_ms=5000)
        tour.dismiss_keyboard()
        tour.capture("19-chat-slash-popover.png", "Slash Command Quick-Trigger Popover (with /browser)")

    # 20. @assistant Mention Popover (`@`)
    if tour.insert_text(COMPOSER_SELECTORS, "@", clear_first=True):
        tour.wait_for({"label_contains": "Research"}, timeout_ms=5000)
        tour.dismiss_keyboard()
        tour.capture("20-chat-mention-popover.png", "@assistant Mention Quick-Insert Popover")

    # 21. Assistants & Routines Studio via `/assistants`
    if tour.insert_text(COMPOSER_SELECTORS, "/assist", clear_first=True):
        tour.dismiss_keyboard()
        if tour.click_any(
            [
                {"accessibility_id": "chat.slash.assistants", "visible": True},
                {"label_contains": "/assistants", "visible": True},
            ],
            timeout_ms=5000,
            step="open_assistants_studio",
        ):
            tour.wait_for({"accessibility_id": "assistants.close"}, timeout_ms=6000)
            tour.dismiss_keyboard()
            tour.capture("21-assistants-routines-studio.png", "Assistants & Routines Studio Sheet")
            tour.dismiss_sheet(
                "assistants.close",
                [
                    {"accessibility_id": "assistants.close", "visible": True},
                    {"label": "Dismiss", "visible": True},
                    {"label": "Done", "visible": True},
                ],
            )
    tour.clear_text(COMPOSER_SELECTORS)

    # 22. Private / Ephemeral Chat via `/private`
    if tour.insert_text(COMPOSER_SELECTORS, "/priv", clear_first=True):
        tour.dismiss_keyboard()
        if tour.click_any(
            [
                {"accessibility_id": "chat.slash.private", "visible": True},
                {"label_contains": "/private", "visible": True},
            ],
            timeout_ms=5000,
            step="open_private_chat",
        ):
            tour.dismiss_keyboard()
            tour.wait_for({"label_contains": "Private"}, timeout_ms=5000)
            tour.capture("22-chat-private-ephemeral.png", "Ephemeral / Private Chat Mode")


def run_arabic_rtl_tour(tour: TourDriver) -> None:
    """Switch Kira to Arabic RTL in Settings -> Appearance and capture every major surface in RTL layout."""
    tour.wait_for({"accessibility_id": "chat.composer.input"}, timeout_ms=25000)
    tour.dismiss_system_alerts()
    time.sleep(0.5)

    # Open Settings -> Appearance & Language -> Arabic
    if tour.tap_tab("nav.settings", "Settings", "الإعدادات", "settings.group.appearance"):
        if tour.open_settings_group("settings.group.appearance", "settings.lang.1"):
            tour.click_any(
                [
                    {"accessibility_id": "settings.lang.1", "visible": True},
                    {"label": "العربية", "visible": True},
                ],
                timeout_ms=6000,
                step="rtl->arabic",
            )
            tour.settle(600)
            tour.go_back("settings.group.models", step="rtl->back_settings_root")

    # 1. Grouped Settings Root (Arabic RTL, Dark)
    tour.capture("ar-01-settings-grouped-rtl-dark.png", "Grouped Settings Root (Arabic RTL, Dark)")

    # 2. Settings Models & Context (Arabic RTL)
    if tour.open_settings_group("settings.group.models", "settings.models"):
        tour.scroll_into_view({"accessibility_id": "settings.usage.card"}, direction="down")
        tour.capture("ar-02-settings-models-context-rtl.png", "Settings Models, Context & Budget (Arabic RTL)")
        tour.go_back("settings.group.models", step="rtl->back_from_models")

    # 3. MCP Tools Hub (Arabic RTL)
    if tour.open_settings_group("settings.group.servers", "settings.mcp"):
        if tour.click_any([{"accessibility_id": "settings.mcp", "visible": True}], timeout_ms=5000, step="rtl->mcp"):
            tour.wait_for({"accessibility_id": "mcp.root"}, timeout_ms=8000)
            tour.capture("ar-03-mcp-hub-rtl.png", "MCP Hub (Arabic RTL)")
            tour.go_back("settings.mcp", step="rtl->back_from_mcp")
        tour.go_back("settings.group.models", step="rtl->back_from_servers")

    # 4. Dedicated Chats Directory Tab (Arabic RTL)
    if tour.tap_tab("nav.threads", "Chats", "المحادثات", "chats.directory.root"):
        tour.capture("ar-04-chats-directory-rtl-dark.png", "Chats Directory Tab (Arabic RTL)")

    # 5. Active Chat + Native Mirrored Tab Bar + HITL Card (Arabic RTL, Dark)
    if tour.tap_tab("nav.chat", "Home", "الرئيسية", "chat.composer.input"):
        tour.capture("ar-05-chat-hitl-rtl-dark.png", "Active Chat + Native Tab Bar (Arabic RTL, Dark)")

    # 6. Memory Brain (Arabic RTL)
    if tour.tap_tab("nav.memory", "Memory", "الذاكرة", "memory.root"):
        tour.capture("ar-06-memory-brain-rtl.png", "Memory Brain & Confirmations (Arabic RTL)")

    # 7. Inbox & Reminders (Arabic RTL via More menu)
    if tour.open_inbox(arabic=True):
        tour.capture("ar-07-inbox-reminders-rtl.png", "Inbox & Reminders (Arabic RTL)")
        tour.go_back("memory.root", step="rtl->back_from_inbox")

    # 8. Workspaces / T3 Bridge (Arabic RTL — verified zero crushed header column)
    if tour.tap_tab("nav.machines", "Workspaces", "المساحات", "machines.root"):
        tour.capture("ar-08-workspaces-t3-rtl.png", "Workspaces & T3 Bridge (Arabic RTL)")

    # 9. Live Voice (Arabic RTL)
    if tour.tap_tab("nav.chat", "Home", "الرئيسية", "chat.composer.input"):
        if tour.click_any([{"accessibility_id": "chat.composer.voice", "visible": True}], timeout_ms=5000, step="rtl->voice"):
            tour.wait_for({"accessibility_id": "voice.root"}, timeout_ms=8000)
            tour.capture("ar-09-live-voice-rtl.png", "Live Voice Session (Arabic RTL)")
            tour.click_any([{"accessibility_id": "voice.close", "visible": True}], timeout_ms=4000)
            tour.wait_for({"accessibility_id": "chat.composer.input"}, timeout_ms=6000)

    # 10. Active Chat (Arabic RTL, Light Theme)
    if tour.toggle_theme_via_settings(arabic=True):
        if tour.tap_tab("nav.chat", "Home", "الرئيسية", "chat.composer.input"):
            tour.capture("ar-10-chat-rtl-light.png", "Active Chat (Arabic RTL, Light Theme)")
        tour.toggle_theme_via_settings(arabic=True)
        tour.tap_tab("nav.chat", "Home", "الرئيسية", "chat.composer.input")

    # 11. Assistants & Routines Studio (Arabic RTL)
    if tour.insert_text(COMPOSER_SELECTORS, "/assist", clear_first=True):
        tour.dismiss_keyboard()
        if tour.click_any([{"accessibility_id": "chat.slash.assistants", "visible": True}], timeout_ms=5000, step="rtl->assistants"):
            tour.wait_for({"accessibility_id": "assistants.close"}, timeout_ms=6000)
            tour.dismiss_keyboard()
            tour.capture("ar-11-assistants-routines-rtl.png", "Assistants & Routines Studio (Arabic RTL)")
            tour.dismiss_sheet("assistants.close", [{"accessibility_id": "assistants.close", "visible": True}])
    tour.clear_text(COMPOSER_SELECTORS)

    # 12. Private Chat (Arabic RTL)
    if tour.insert_text(COMPOSER_SELECTORS, "/priv", clear_first=True):
        tour.dismiss_keyboard()
        if tour.click_any([{"accessibility_id": "chat.slash.private", "visible": True}], timeout_ms=5000, step="rtl->private"):
            tour.dismiss_keyboard()
            tour.settle(500)
            tour.capture("ar-12-chat-private-rtl.png", "Private / Ephemeral Chat (Arabic RTL)")


def main() -> int:
    parser = argparse.ArgumentParser()
    parser.add_argument("--harness", type=Path, required=True)
    parser.add_argument("--token-file", type=Path, required=True)
    parser.add_argument("--target", choices=["android", "ios"], required=True)
    parser.add_argument("--output", type=Path, required=True)
    parser.add_argument("--device", default=None)
    parser.add_argument("--locale", choices=["en", "ar", "both"], default="en")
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
        if args.locale == "both":
            run_tour(tour)
            run_arabic_rtl_tour(tour)
            min_shots = 28
        elif args.locale == "ar":
            run_arabic_rtl_tour(tour)
            min_shots = 10
        else:
            run_tour(tour)
            min_shots = 18
        if len(tour.records) < min_shots:
            error_text = f"too few screenshots captured ({len(tour.records)}/{min_shots})"
            exit_code = 1
        if tour.layout_violations:
            error_text = f"{len(tour.layout_violations)} narrow-text-column layout violation(s)"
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
        "warnings": tour.warnings,
        "layout_violations": tour.layout_violations,
        "error": error_text,
        "screenshots": tour.records,
    }
    (args.output / "manifest.json").write_text(json.dumps(manifest, indent=2), encoding="utf-8")
    print(json.dumps(manifest, indent=2), flush=True)
    return exit_code


if __name__ == "__main__":
    sys.exit(main())

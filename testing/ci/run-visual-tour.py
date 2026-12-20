#!/usr/bin/env python3
"""Comprehensive Visual Screenshot Tour for Kira (Android KVM & iOS x86sim via ui-test-actions).

Connects to an active ui-test-actions session, navigates through every major screen, sheet,
drawer, popover, and theme state in Kira using verified ui-test-actions commands, and writes
numbered high-resolution PNG screenshots plus a manifest.json report into `--output`.
"""

from __future__ import annotations

import argparse
import json
import os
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
        self.warnings: list[str] = []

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
        # ui-test-actions on iOS (x86sim) works reliably with clear_first + replace=False.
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
        # On iOS x86sim, non-leaf scroll containers are omitted from the flat accessibility tree;
        # fall back to a viewport swipe in the requested scroll direction.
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

    def open_drawer(self) -> bool:
        # If the slide-over drawer is already open (its top bar is hidden on iOS while open), reuse it directly.
        if self.wait_for({"label": "Close menu", "visible": True}, timeout_ms=700):
            return True
        if self.wait_for({"label": "إغلاق القائمة", "visible": True}, timeout_ms=500):
            return True
        if self.wait_for({"accessibility_id": "shell.drawer.close", "visible": True}, timeout_ms=500):
            return True
        self.dismiss_keyboard()
        drawer_selectors = [
            {"accessibility_id": "shell.drawer", "visible": True},
            {"label": "Open menu", "visible": True},
            {"label": "فتح القائمة", "visible": True},
        ]
        ok = self.click_any(drawer_selectors, timeout_ms=3000)
        if not ok:
            # Top chrome collapses while scrolled down on primary tabs (Memory/Inbox/Machines/Chat);
            # scroll up to reveal the top bar before retrying.
            self.scroll_any(
                [
                    {"accessibility_id": "memory.list"},
                    {"accessibility_id": "inbox.root"},
                    {"accessibility_id": "machines.list"},
                    {"accessibility_id": "settings.list"},
                    {"accessibility_id": "chat.messages"},
                ],
                direction="up",
                distance=0.65,
                repeats=2,
            )
            self.settle(350)
            ok = self.click_any(drawer_selectors, timeout_ms=3500)
        if not ok:
            # Chat uses reverseScrollCollapse (newest at bottom), so scrolling down reveals top chrome there.
            self.scroll_any(
                [{"accessibility_id": "chat.messages"}, {"accessibility_id": "chat.root"}],
                direction="down",
                distance=0.65,
                repeats=2,
            )
            self.settle(350)
            ok = self.click_any(drawer_selectors, timeout_ms=3500)
        if not ok:
            # If currently on a sub-screen (Settings / MCP Hub), step back once to expose the drawer button.
            if self.click_any(
                [
                    {"accessibility_id": "shell.back", "visible": True},
                    {"label": "Back", "visible": True},
                ],
                timeout_ms=2500,
            ):
                self.settle(400)
                ok = self.click_any(drawer_selectors, timeout_ms=4000, step="open_drawer")
            else:
                self.warn(f"open_drawer: none of {len(drawer_selectors)} selectors matched ({drawer_selectors[0]})")
        if ok:
            if not self.wait_for({"accessibility_id": "shell.drawer.close"}, timeout_ms=2500):
                if not self.wait_for({"label": "Close menu"}, timeout_ms=1500):
                    self.wait_for({"label": "إغلاق القائمة"}, timeout_ms=1500)
            self.settle(400)
        return ok

    def close_drawer(self) -> None:
        self.click_any(
            [
                {"accessibility_id": "shell.drawer.close", "visible": True},
                {"label": "Close menu", "visible": True},
                {"label": "إغلاق القائمة", "visible": True},
                {"accessibility_id": "shell.drawer.scrim", "visible": True},
            ],
            timeout_ms=3500,
        )
        if self.wait_for({"label": "Close menu", "visible": True}, timeout_ms=800) or self.wait_for(
            {"label": "إغلاق القائمة", "visible": True}, timeout_ms=600
        ):
            self.cmd("pointer.click", {"x": 360, "y": 400})
        self.settle(400)

    def navigate_via_drawer(self, nav_id: str, label_contains: str, root_id: str) -> bool:
        if not self.open_drawer():
            return False
        ok = self.click_any(
            [
                {"accessibility_id": nav_id, "visible": True},
                {"label_contains": label_contains, "visible": True},
            ],
            timeout_ms=6000,
            step=f"drawer->{nav_id}",
        )
        if ok:
            self.wait_for({"accessibility_id": root_id}, timeout_ms=8000)
            self.settle(400)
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

    # 1. Active Chat (Dark) + Inline HITL Approval Card
    tour.capture("01-chat-active-hitl-approval-dark.png", "Active Chat (Dark) + Inline HITL Approval Card")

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
    if not tour.wait_for({"label_contains": "Reasoning", "visible": True}, timeout_ms=1500):
        tour.scroll_any(
            [{"accessibility_id": "chat.messages"}, {"accessibility_id": "chat.root"}],
            direction="down",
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
        tour.capture("04-chat-worklog-markdown-table.png", "Expanded Work Log Accordion (2 Tools + Reasoning) & Markdown Table")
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

    # 6. Slide-Over Navigation Drawer (Dark) — leave open so Step 7 navigates straight to Memory
    if tour.open_drawer():
        tour.capture("06-navigation-drawer-dark.png", "Slide-Over Navigation Drawer (Dark)")

    # 7 & 8. Memory & Brain (Search, Filters, Pending & Active Memories + Notes & PDF RAG)
    if tour.navigate_via_drawer("nav.memory", "Memory", "memory.filter.preferences"):
        tour.capture("07-memory-brain-list.png", "Memory & Brain (Search, Filters, Active & Pending)")
        if not tour.scroll_into_view({"label_contains": "Kira-Architecture-Spec.pdf"}, direction="down"):
            tour.scroll_any([{"accessibility_id": "memory.list"}, {"accessibility_id": "memory.root"}], direction="down", distance=0.75, repeats=2)
        tour.capture("08-memory-notes-pdf-rag.png", "Memory Notes & Lists + Space PDF/Document RAG")

    # 9 & 10. Inbox / Activity Feed (Today, Reminders, Inbox Alerts, Recent Actions)
    if tour.navigate_via_drawer("nav.inbox", "Inbox", "inbox.reminder.add"):
        tour.capture("09-inbox-today-reminders.png", "Inbox (Today Schedule & Reminders)")
        if not tour.scroll_into_view({"label_contains": "t3.launch"}, direction="down"):
            tour.scroll_any([{"accessibility_id": "inbox.root"}], direction="down", distance=0.75, repeats=2)
        tour.capture("10-inbox-activity-feed.png", "Inbox Activity Feed & Recent Actions")

    # 11. Connections & T3 Code Bridge (MachinesScreen)
    if tour.navigate_via_drawer("nav.machines", "Agents", "machines.add"):
        tour.capture("11-machines-t3-bridge.png", "Connected T3 Code Machines & Threads")

    # 12. Live Voice Screen (with captions), then exit back via voice.close
    if tour.navigate_via_drawer("nav.voice", "Voice", "voice.start"):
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
        time.sleep(0.45)

    # 13, 14, 15, 16. Settings (Dark) + Onboarding + MCP Hub + Usage/Budget
    if tour.open_drawer():
        if tour.click_any(
            [
                {"accessibility_id": "drawer.settings", "visible": True},
                {"label_contains": "Settings", "visible": True},
            ],
            timeout_ms=6000,
            step="open settings",
        ):
            tour.wait_for({"accessibility_id": "settings.models"}, timeout_ms=8000)
            tour.capture("13-settings-dark.png", "Settings (Dark Theme, Models, Security & Quiet Hours)")

            # 14. Onboarding & 1-Step Provider Quick Connect (Step 2)
            if tour.click_any(
                [
                    {"accessibility_id": "settings.onboarding", "visible": True},
                    {"label_contains": "Setup guide", "visible": True},
                ],
                timeout_ms=5000,
                step="open onboarding",
            ):
                tour.wait_for({"accessibility_id": "onboarding.next"}, timeout_ms=6000)
                tour.click_any(
                    [
                        {"accessibility_id": "onboarding.next", "visible": True},
                        {"label": "Continue", "visible": True},
                    ],
                    timeout_ms=4000,
                )
                time.sleep(0.35)
                tour.capture("14-onboarding-quick-connect.png", "Onboarding & Privacy / Quick Connect")
                tour.click_any(
                    [
                        {"accessibility_id": "onboarding.skip", "visible": True},
                        {"label_contains": "Skip", "visible": True},
                    ],
                    timeout_ms=4000,
                    step="skip onboarding",
                )
                time.sleep(0.45)
                if not tour.wait_for({"accessibility_id": "settings.models"}, timeout_ms=3000):
                    if tour.open_drawer():
                        tour.click_any(
                            [
                                {"accessibility_id": "drawer.settings", "visible": True},
                                {"label_contains": "Settings", "visible": True},
                            ],
                            timeout_ms=5000,
                        )
                        tour.wait_for({"accessibility_id": "settings.models"}, timeout_ms=6000)

            # 15. MCP Hub (Healthy & Quarantined Servers)
            tour.scroll_into_view({"accessibility_id": "settings.mcp"}, direction="down")
            if not tour.wait_for({"accessibility_id": "settings.mcp", "visible": True}, timeout_ms=1500):
                tour.scroll_any([{"accessibility_id": "settings.list"}], direction="down", distance=0.65, repeats=2)
            if tour.click_any(
                [
                    {"accessibility_id": "settings.mcp", "visible": True},
                    {"label_contains": "Tools", "visible": True},
                    {"label_contains": "MCP", "visible": True},
                ],
                timeout_ms=5000,
                step="open mcp hub",
            ):
                tour.wait_for({"accessibility_id": "mcp.add"}, timeout_ms=6000)
                tour.capture("15-mcp-hub.png", "MCP Hub (Healthy & Quarantined Servers)")
                tour.click_any(
                    [
                        {"accessibility_id": "shell.back", "visible": True},
                        {"label": "Back", "visible": True},
                    ],
                    timeout_ms=4000,
                )
                if not (
                    tour.wait_for({"accessibility_id": "settings.mcp"}, timeout_ms=3000)
                    or tour.wait_for({"accessibility_id": "settings.models"}, timeout_ms=1500)
                ):
                    if tour.open_drawer():
                        tour.click_any(
                            [
                                {"accessibility_id": "drawer.settings", "visible": True},
                                {"label_contains": "Settings", "visible": True},
                            ],
                            timeout_ms=5000,
                        )
                        tour.wait_for({"accessibility_id": "settings.models"}, timeout_ms=6000)

            # 16. Usage & Spending + Monthly Budget Cap Dashboard
            tour.scroll_into_view({"label_contains": "Monthly budget"}, direction="down")
            tour.scroll_any([{"accessibility_id": "settings.list"}, {"accessibility_id": "settings.root"}], direction="down", distance=0.5, repeats=1)
            tour.capture("16-settings-usage-budget.png", "Usage & Spending + Monthly Budget Cap Dashboard")

            # Exit Settings back to main shell so drawer button is visible
            tour.click_any(
                [
                    {"accessibility_id": "shell.back", "visible": True},
                    {"label": "Back", "visible": True},
                ],
                timeout_ms=4000,
                step="exit settings",
            )
            time.sleep(0.45)

    # 17. Switch to Light Mode via Drawer Theme Toggle & Capture Active Chat (Light Theme)
    if tour.open_drawer():
        tour.click_any(
            [
                {"accessibility_id": "drawer.theme", "visible": True},
                {"label_contains": "Light", "visible": True},
                {"label_contains": "Theme", "visible": True},
            ],
            timeout_ms=4000,
            step="toggle light theme",
        )
        time.sleep(0.45)
        if not tour.click_any(
            [
                {"label_contains": "KMP Architecture Review", "visible": True},
                {"accessibility_id": "nav.chat", "visible": True},
                {"label_contains": "Chat", "visible": True},
            ],
            timeout_ms=5000,
            step="return to chat in light theme",
        ):
            tour.close_drawer()
        tour.wait_for({"accessibility_id": "chat.composer.input"}, timeout_ms=6000)
        tour.capture("17-chat-active-light.png", "Active Chat (Light Theme)")

        # Switch back to Dark Mode for composer popovers & Assistants Studio
        if tour.open_drawer():
            tour.click_any(
                [
                    {"accessibility_id": "drawer.theme", "visible": True},
                    {"label_contains": "Dark", "visible": True},
                    {"label_contains": "Theme", "visible": True},
                ],
                timeout_ms=4000,
            )
            time.sleep(0.35)
            tour.close_drawer()

    # 18. Slash Command Popover (`/`)
    if tour.insert_text(COMPOSER_SELECTORS, "/", clear_first=True):
        tour.wait_for({"accessibility_id": "chat.slash.assistants"}, timeout_ms=5000)
        tour.dismiss_keyboard()
        tour.capture("18-chat-slash-popover.png", "Slash Command Quick-Trigger Popover")

    # 19. @assistant Mention Popover (`@`)
    if tour.insert_text(COMPOSER_SELECTORS, "@", clear_first=True):
        tour.wait_for({"label_contains": "Research"}, timeout_ms=5000)
        tour.dismiss_keyboard()
        tour.capture("19-chat-mention-popover.png", "@assistant Mention Quick-Insert Popover")

    # 20 & 21. Assistants & Routines Studio via `/assistants`
    if tour.insert_text(COMPOSER_SELECTORS, "/assist", clear_first=True):
        tour.dismiss_keyboard()
        if tour.click_any(
            [
                {"accessibility_id": "chat.slash.assistants", "visible": True},
                {"label_contains": "/assistants", "visible": True},
            ],
            timeout_ms=5000,
            step="open assistants studio",
        ):
            tour.wait_for({"accessibility_id": "assistants.close"}, timeout_ms=6000)
            tour.dismiss_keyboard()
            tour.capture("20-assistants-routines-studio.png", "Assistants & Routines Studio Sheet")
            if not tour.scroll_into_view({"accessibility_id": "routine.save"}, direction="down"):
                tour.scroll_any([{"accessibility_id": "assistants.sheet"}], direction="down", distance=0.75, repeats=2)
            tour.capture("21-assistants-routines-builder.png", "Routines List & Multi-Step Builder")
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
            step="open private chat",
        ):
            tour.dismiss_keyboard()
            tour.wait_for({"label_contains": "Private"}, timeout_ms=5000)
            tour.capture("22-chat-private-ephemeral.png", "Ephemeral / Private Chat Mode")


def run_arabic_rtl_tour(tour: TourDriver) -> None:
    """Switch Kira to Arabic RTL in Settings and capture every major surface in RTL layout."""
    tour.wait_for({"accessibility_id": "chat.composer.input"}, timeout_ms=25000)
    tour.dismiss_system_alerts()
    time.sleep(0.5)

    # Open Settings and switch interface language to Arabic (settings.lang.1)
    if tour.open_drawer():
        tour.click_any(
            [
                {"accessibility_id": "drawer.settings", "visible": True},
                {"label": "Settings", "visible": True},
            ],
            timeout_ms=6000,
            step="rtl->settings",
        )
        tour.wait_for({"accessibility_id": "settings.root"}, timeout_ms=8000)
        tour.settle(400)
        tour.scroll_into_view({"accessibility_id": "settings.lang.1"}, direction="down")
        tour.click_any(
            [
                {"accessibility_id": "settings.lang.1", "visible": True},
                {"label": "العربية", "visible": True},
            ],
            timeout_ms=6000,
            step="rtl->arabic",
        )
        tour.settle(600)

    # 1. Settings (Arabic RTL, Dark)
    tour.capture("ar-01-settings-rtl-dark.png", "Settings (Arabic RTL, Dark)")

    # 2. Settings Usage & Monthly Spending Cap (Arabic RTL)
    if not tour.scroll_into_view({"accessibility_id": "settings.usage.card"}, direction="down"):
        tour.scroll_any([{"accessibility_id": "settings.list"}, {"accessibility_id": "settings.root"}], direction="down", distance=0.7, repeats=2)
    tour.capture("ar-02-settings-usage-budget-rtl.png", "Settings Usage & Spending Cap (Arabic RTL)")

    # 3. MCP Tools Hub (Arabic RTL)
    tour.scroll_into_view({"accessibility_id": "settings.mcp"}, direction="up")
    if tour.click_any([{"accessibility_id": "settings.mcp", "visible": True}], timeout_ms=5000, step="rtl->mcp"):
        tour.wait_for({"accessibility_id": "mcp.root"}, timeout_ms=8000)
        tour.capture("ar-03-mcp-hub-rtl.png", "MCP Hub (Arabic RTL)")

    # 4. Navigation Drawer (Arabic RTL — right-aligned drawer & mirrored icons)
    if tour.open_drawer():
        tour.capture("ar-04-navigation-drawer-rtl-dark.png", "Slide-Over Navigation Drawer (Arabic RTL)")
        tour.click_any(
            [{"accessibility_id": "nav.chat", "visible": True}, {"label": "المحادثات", "visible": True}],
            timeout_ms=6000,
            step="rtl->chat",
        )
        tour.wait_for({"accessibility_id": "chat.composer.input"}, timeout_ms=8000)

    # 5. Active Chat + Inline HITL Approval Card (Arabic RTL, Dark)
    tour.capture("ar-05-chat-hitl-rtl-dark.png", "Active Chat + Inline HITL Card (Arabic RTL, Dark)")

    # 6. Memory Brain (Arabic RTL)
    if tour.navigate_via_drawer("nav.memory", "الذاكرة", "memory.root"):
        tour.capture("ar-06-memory-brain-rtl.png", "Memory Brain & Confirmations (Arabic RTL)")

    # 7. Inbox & Reminders (Arabic RTL)
    if tour.navigate_via_drawer("nav.inbox", "الوارد", "inbox.root"):
        tour.capture("ar-07-inbox-reminders-rtl.png", "Inbox & Reminders (Arabic RTL)")

    # 8. Workspaces / T3 Bridge (Arabic RTL)
    if tour.navigate_via_drawer("nav.machines", "الوكلاء", "machines.root"):
        tour.capture("ar-08-workspaces-t3-rtl.png", "Workspaces & T3 Bridge (Arabic RTL)")

    # 9. Live Voice (Arabic RTL)
    if tour.open_drawer():
        if tour.click_any(
            [{"accessibility_id": "nav.voice", "visible": True}, {"label": "الصوت", "visible": True}],
            timeout_ms=5000,
            step="rtl->voice",
        ):
            tour.wait_for({"accessibility_id": "voice.root"}, timeout_ms=8000)
            tour.capture("ar-09-live-voice-rtl.png", "Live Voice Session (Arabic RTL)")
            tour.click_any([{"accessibility_id": "voice.close", "visible": True}], timeout_ms=4000)

    # 10. Active Chat (Arabic RTL, Light Theme)
    if tour.open_drawer():
        tour.click_any([{"accessibility_id": "drawer.theme", "visible": True}], timeout_ms=4000, step="rtl->light")
        time.sleep(0.45)
        if not tour.click_any([{"accessibility_id": "nav.chat", "visible": True}, {"label": "المحادثات", "visible": True}], timeout_ms=5000):
            tour.close_drawer()
        tour.wait_for({"accessibility_id": "chat.composer.input"}, timeout_ms=6000)
        tour.capture("ar-10-chat-rtl-light.png", "Active Chat (Arabic RTL, Light Theme)")
        if tour.open_drawer():
            tour.click_any([{"accessibility_id": "drawer.theme", "visible": True}], timeout_ms=4000)
            time.sleep(0.35)
            tour.close_drawer()

    # 11. Assistants & Routines Studio (Arabic RTL)
    if tour.insert_text(COMPOSER_SELECTORS, "/assist", clear_first=True):
        tour.dismiss_keyboard()
        if tour.click_any([{"accessibility_id": "chat.slash.assistants", "visible": True}], timeout_ms=5000, step="rtl->assistants"):
            tour.wait_for({"accessibility_id": "assistants.close"}, timeout_ms=6000)
            tour.dismiss_keyboard()
            tour.capture("ar-11-assistants-routines-rtl.png", "Assistants & Routines Studio (Arabic RTL)")
            tour.dismiss_sheet("assistants.close", [{"accessibility_id": "assistants.close", "visible": True}])
    tour.clear_text(COMPOSER_SELECTORS)

    # 12. Private Chat (Arabic RTL — verifying no pending memory confirm card leaks)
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
    parser.add_argument("--locale", choices=["en", "ar"], default="en")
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
        if args.locale == "ar":
            run_arabic_rtl_tour(tour)
            min_shots = 10
        else:
            run_tour(tour)
            min_shots = 18
        if len(tour.records) < min_shots:
            error_text = f"too few screenshots captured ({len(tour.records)}/{min_shots})"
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
        "error": error_text,
        "screenshots": tour.records,
    }
    (args.output / "manifest.json").write_text(json.dumps(manifest, indent=2), encoding="utf-8")
    print(json.dumps(manifest, indent=2), flush=True)
    return exit_code


if __name__ == "__main__":
    sys.exit(main())

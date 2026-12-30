#!/usr/bin/env python3
"""Comprehensive Visual Screenshot Tour for Kira (Android KVM & iOS x86sim via ui-test-actions).

Connects to an active ui-test-actions session, navigates through every major native tab,
Memory Hub sub-tab, grouped Settings section, modal sheet, dialog, popover, onboarding step,
and theme/RTL state in Kira, validates that no rendered text column is crushed vertically
(narrow-column bounds guard), and writes numbered high-resolution PNG screenshots plus a
manifest.json report into `--output`.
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

    def settle(self, ms: int = 350) -> None:
        self.cmd(
            "screenshot.capture",
            {"wait_stable_ms": max(300, ms), "timeout_ms": 8000, "bind_snapshot": False},
        )

    def wait_for(self, selector: dict, timeout_ms: int = 8000, state: str = "present") -> bool:
        res = self.cmd("element.wait", {"selector": selector, "state": state, "timeout_ms": timeout_ms})
        return bool(res.get("ok", False))

    def click(self, selector: dict, timeout_ms: int = 5000) -> bool:
        if not self.wait_for(selector, timeout_ms=timeout_ms):
            return False
        res = self.cmd("element.perform_action", {"action": "click", "selector": selector})
        return bool(res.get("ok", False))

    def click_any(self, selectors: list[dict], timeout_ms: int = 4500, step: str = "") -> bool:
        per_sel = max(1400, timeout_ms // max(1, len(selectors)))
        for sel in selectors:
            if self.click(sel, timeout_ms=per_sel):
                return True
        if step:
            self.warn(f"{step}: none of {len(selectors)} selectors matched ({selectors[0]})")
        return False

    def dismiss_keyboard(self) -> None:
        if self.target == "ios":
            chevron = {"accessibility_id": "chat.composer.dismiss-keyboard", "visible": True}
            if self.wait_for(chevron, timeout_ms=350):
                self.cmd("element.perform_action", {"action": "click", "selector": chevron})
                self.wait_for(chevron, timeout_ms=2500, state="absent")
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
                    time.sleep(0.3)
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
            time.sleep(0.35)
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
        expanded = list(close_selectors)
        for fallback in (
            {"label": "Close", "visible": True},
            {"label": "Dismiss", "visible": True},
            {"label": "Cancel", "visible": True},
            {"label": "إغلاق", "visible": True},
        ):
            if fallback not in expanded:
                expanded.append(fallback)
        self.click_any(expanded, timeout_ms=4500)
        if self.wait_for({"accessibility_id": sheet_id}, timeout_ms=2200, state="absent"):
            self.settle(350)
            return
        if self.target == "android":
            self.cmd("keyboard.press", {"keys": ["back"]})
            if self.wait_for({"accessibility_id": sheet_id}, timeout_ms=2200, state="absent"):
                self.settle(350)
                return
            self.cmd("pointer.click", {"x": 540, "y": 320})
        else:
            self.cmd("pointer.click", {"x": 200, "y": 90})
            if not self.wait_for({"accessibility_id": sheet_id}, timeout_ms=1800, state="absent"):
                self.cmd("pointer.swipe", {"x": 200, "y": 340, "end_x": 200, "end_y": 780, "duration_ms": 350})
        self.wait_for({"accessibility_id": sheet_id}, timeout_ms=2000, state="absent")
        self.settle(350)

    def dismiss_popover(self) -> None:
        if self.target == "ios":
            self.cmd("pointer.click", {"x": 24, "y": 240})
        else:
            self.cmd("keyboard.press", {"keys": ["back"]})
        self.settle(350)

    def dismiss_system_alerts(self) -> None:
        if self.target == "ios":
            if self.wait_for({"label": "Allow", "visible": True}, timeout_ms=1200):
                self.click({"label": "Allow", "visible": True}, timeout_ms=2000)
                time.sleep(0.4)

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
            timeout_ms=4500,
            step=step,
        )
        if ok and expected_id:
            self.wait_for({"accessibility_id": expected_id}, timeout_ms=7000)
        self.settle(350)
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
        ok = self.click_any(selectors, timeout_ms=4000)
        if not ok:
            for _ in range(3):
                if not self.go_back(step=f"unwind_for_{nav_id}"):
                    break
                if self.click_any(selectors, timeout_ms=3000):
                    ok = True
                    break
        if not ok:
            self.warn(f"tap_tab({nav_id}): none of tab selectors matched")
            return False
        self.wait_for({"accessibility_id": root_id}, timeout_ms=7000)
        self.settle(350)
        return True

    def select_seeded_chat(self) -> bool:
        """Select the seeded populated `KMP Architecture Review` chat so captures never land on an empty/private chat."""
        if not self.tap_tab("nav.threads", "Chats", "المحادثات", "chats.directory.root"):
            return False
        if self.click_any(
            [{"label_contains": "KMP Architecture Review", "visible": True}],
            timeout_ms=5000,
            step="select_seeded_chat",
        ):
            self.wait_for({"accessibility_id": "chat.composer.input"}, timeout_ms=8000)
            self.settle(350)
            return True
        return self.tap_tab("nav.chat", "Home", "الرئيسية", "chat.composer.input")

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
        if not self.click_any(more_selectors, timeout_ms=2800):
            self.tap_tab("nav.chat", "Home", "الرئيسية", "chat.composer.input")
            if not self.click_any(more_selectors, timeout_ms=5000, step="open_more_for_inbox"):
                return False
        self.settle(300)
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
            self.settle(350)
        return ok

    def reveal_gallery_report(self) -> bool:
        # Android may omit offscreen Compose nodes from the accessibility snapshot.
        if self.scroll_into_view({"accessibility_id": "rich.report.export"}):
            return True
        self.scroll_any([{"accessibility_id": "gallery.root"}], distance=0.85, repeats=9)
        return any(self.wait_for(selector, timeout_ms=900) for selector in (
            {"accessibility_id": "rich.report.export", "visible": True},
            {"label_contains": "Markdown", "visible": True},
        ))

    def open_gallery(self, arabic: bool = False) -> bool:
        self.dismiss_keyboard()
        more_selectors = (
            [
                {"role": "button", "label": "المزيد" if arabic else "More options", "visible": True},
                {"accessibility_id": "shell.more", "visible": True},
            ]
            if self.target == "ios"
            else [{"accessibility_id": "shell.more", "visible": True}]
        )
        if not self.click_any(more_selectors, timeout_ms=2800):
            self.tap_tab("nav.chat", "Home", "الرئيسية", "chat.composer.input")
            if not self.click_any(more_selectors, timeout_ms=5000, step="open_more_for_gallery"):
                return False
        self.settle(300)
        item_selectors = [
            {"label": "معرض المكوّنات" if arabic else "Component gallery", "visible": True},
            {"label": "Component gallery", "visible": True},
            {"label_contains": "المكوّنات" if arabic else "gallery", "visible": True},
        ]
        ok = self.click_any(item_selectors, timeout_ms=5000, step="open_gallery")
        if ok:
            self.wait_for({"accessibility_id": "gallery.root"}, timeout_ms=8000)
            self.settle(350)
        return ok

    def open_settings_group(self, group_tag: str, expected_tag: str) -> bool:
        self.scroll_into_view({"accessibility_id": group_tag}, direction="down")
        if not self.wait_for({"accessibility_id": group_tag, "visible": True}, timeout_ms=1800):
            self.scroll_into_view({"accessibility_id": group_tag}, direction="up")
        ok = self.click_any([{"accessibility_id": group_tag, "visible": True}], timeout_ms=5000, step=f"open_{group_tag}")
        if ok:
            self.wait_for({"accessibility_id": expected_tag}, timeout_ms=7000)
            self.settle(350)
        return ok

    def toggle_theme_via_settings(self, arabic: bool = False) -> bool:
        if not self.tap_tab("nav.settings", "Settings", "الإعدادات", "settings.group.appearance"):
            return False
        if not self.open_settings_group("settings.group.appearance", "settings.dark"):
            return False
        ok = self.click_any([{"accessibility_id": "settings.dark", "visible": True}], timeout_ms=5000, step="toggle_theme")
        self.settle(450)
        self.go_back("settings.group.models", step="back_from_appearance")
        return ok

    def select_memory_subtab(self, tab_id: str, en_label: str, ar_label: str = "") -> bool:
        selectors = [
            {"accessibility_id": tab_id, "visible": True},
            {"label": en_label, "visible": True},
        ]
        if ar_label:
            selectors.append({"label": ar_label, "visible": True})
        if self.click_any(selectors, timeout_ms=2200):
            self.settle(350)
            return True
        # Scroll memory tab strip horizontally if the sub-tab is off-screen to the right.
        for attempt in range(4):
            self.cmd(
                "element.scroll",
                {"selector": {"accessibility_id": "memory.tabs"}, "direction": "right", "distance": 0.75},
            )
            if self.target == "ios" and attempt >= 1:
                self.cmd(
                    "pointer.swipe",
                    {"x": 350, "y": 175, "end_x": 40, "end_y": 175, "duration_ms": 320},
                )
            time.sleep(0.25)
            if self.click_any(selectors, timeout_ms=1800):
                self.settle(350)
                return True
        self.warn(f"select_memory_subtab({tab_id}): not found after horizontal scroll")
        return False

    def find_id_by_prefix(self, prefix: str, suffix: str = "") -> str | None:
        res = self.cmd("tree.snapshot", {"format": "full", "force_refresh": True})
        nodes = res.get("nodes") or (res.get("result") or {}).get("nodes") or []
        for node in nodes:
            if not isinstance(node, dict):
                continue
            for key in ("accessibility_id", "resource_id"):
                val = node.get(key)
                if isinstance(val, str) and val.startswith(prefix) and val.endswith(suffix):
                    return val
        return None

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
        self.settle(380)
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


def capture_picker(tour: TourDriver, filename: str) -> None:
    if tour.click_any([{"accessibility_id": "chat.model", "visible": True}], timeout_ms=4000, step="open_model_picker"):
        tour.wait_for({"accessibility_id": "picker.sheet"}, timeout_ms=5000)
        tour.capture(filename, "In-Chat Model Picker Sheet")
        tour.dismiss_sheet(
            "picker.sheet",
            [
                {"accessibility_id": "picker.close", "visible": True},
                {"label": "Close", "visible": True},
                {"label": "Dismiss", "visible": True},
            ],
        )


def gallery_theme(tour: TourDriver, locale: str, dark: bool) -> bool:
    # UIKit switches expose toggle, but may not expose the standard click action.
    theme = ("المظهر: داكن" if dark else "المظهر: فاتح") if locale == "ar" else ("Theme: dark" if dark else "Theme: light")
    def confirmed() -> bool:
        return tour.wait_for({"resource_id": "gallery.theme.state", "text_contains": theme}, timeout_ms=1500) or tour.wait_for(
            {"label_contains": theme, "visible": True}, timeout_ms=1500,
        )

    if tour.target == "ios":
        tour.cmd("element.toggle", {"selector": {"resource_id": "gallery.dark"}, "target_state": dark})
    else:
        tour.click({"accessibility_id": "gallery.dark", "visible": True})
    if confirmed():
        return True
    if tour.click({"accessibility_id": "gallery.dark.label", "visible": True}) and confirmed():
        return True
    tour.warn(f"Gallery theme could not be confirmed ({theme})")
    return False


def capture_approval(tour: TourDriver, locale: str) -> None:
    if not tour.click({"accessibility_id": "gallery.tab.approval", "visible": True}):
        tour.warn(f"Approval gallery unavailable ({locale})")
        return
    approve = {"accessibility_id": "approval.gallery.approve", "visible": True}
    tour.wait_for(approve, timeout_ms=3000)
    tour.capture(f"{locale}-approval-dark.png", "Approval actions and thinking effort (Dark)")
    light = gallery_theme(tour, locale, dark=False)
    if light:
        tour.capture(f"{locale}-approval-light.png", "Approval actions and thinking effort (Light)")
    label = "موافقة لمرة واحدة" if locale == "ar" else "Approve once"
    tapped = tour.click_any([approve, {"label": label, "visible": True}], step="approve_gallery_request")
    if tapped and light:
        tour.capture(f"{locale}-approving-light.png", "Approval in progress (Light)")
    if light:
        gallery_theme(tour, locale, dark=True)
    if tapped:
        tour.capture(f"{locale}-approving-dark.png", "Approval in progress (Dark)")


def run_tour(tour: TourDriver) -> None:
    # Wait until Kira finishes seeding the full visual tour workspace (including HITL card).
    tour.wait_for({"accessibility_id": "chat.composer.input"}, timeout_ms=25000)
    tour.dismiss_system_alerts()
    if not tour.wait_for({"label": "Deny", "visible": True}, timeout_ms=20000):
        # If the app landed on the empty welcome chat while seeding finished, select KMP Architecture Review.
        if tour.wait_for({"accessibility_id": "chat.empty", "visible": True}, timeout_ms=2000):
            tour.select_seeded_chat()
        elif not tour.wait_for({"label": "Approve once", "visible": True}, timeout_ms=2000):
            tour.select_seeded_chat()
        tour.wait_for({"label": "Deny", "visible": True}, timeout_ms=15000)
    tour.dismiss_system_alerts()
    time.sleep(0.5)

    # 01. Active Chat (Dark) + Native 5-Tab Bottom Bar + Inline HITL Approval Card
    tour.capture("01-chat-active-hitl-approval-dark.png", "Active Chat (Dark) + Native Tab Bar + HITL Approval")

    # 02. Dismiss HITL approval card to reveal inline Memory Confirmation card above composer
    if tour.click_any(
        [{"label": "Deny", "visible": True}, {"label_contains": "Deny", "visible": True}],
        timeout_ms=4000,
        step="dismiss HITL card",
    ):
        tour.wait_for({"label": "Remember this?"}, timeout_ms=5000)
    tour.capture("02-chat-memory-confirm-card.png", "Inline Memory Confirmation Card Above Composer")

    # Dismiss inline Memory Confirmation card so the full message viewport is unobstructed
    # for Citation Sheet, Artifact Sheet, and Work Log Accordion captures.
    tour.click_any(
        [
            {"accessibility_id": "chat.inline.memory.forget", "visible": True},
            {"label": "Forget", "visible": True},
        ],
        timeout_ms=2500,
    )
    tour.settle(350)

    # 03. Open Citation Sheet (scroll up to ADR-020 citation chip -> resolved excerpt)
    if not tour.wait_for({"accessibility_id": "chat.citation.0", "visible": True}, timeout_ms=1200):
        tour.scroll_into_view({"accessibility_id": "chat.citation.0"}, direction="up")
    if not tour.wait_for({"accessibility_id": "chat.citation.0", "visible": True}, timeout_ms=1200):
        tour.scroll_any([{"accessibility_id": "chat.messages"}, {"accessibility_id": "chat.root"}], direction="up", distance=0.55, repeats=2)
    if tour.click_any(
        [
            {"accessibility_id": "chat.citation.0", "visible": True},
            {"label_contains": "ADR-020", "visible": True},
        ],
        timeout_ms=4500,
        step="open citation sheet",
    ):
        tour.wait_for({"accessibility_id": "chat.citation.close"}, timeout_ms=5000)
        tour.capture("03-chat-citation-sheet.png", "Citation Sheet Overlay (Resolved Excerpt)")
        tour.dismiss_sheet(
            "chat.citation.close",
            [
                {"accessibility_id": "chat.citation.close", "visible": True},
                {"label": "Close", "visible": True},
                {"label": "Dismiss", "visible": True},
            ],
        )

    # 04. Open Code Artifact Preview Sheet (KiraArtifactSheet on JSON snippet)
    # Scroll upward slightly so the JSON code block's Preview button sits well below the sticky header.
    tour.scroll_any([{"accessibility_id": "chat.messages"}, {"accessibility_id": "chat.root"}], direction="up", distance=0.45, repeats=1)
    preview_selectors = [
        {"accessibility_id": "code.preview.3", "visible": True},
        {"accessibility_id": "code.preview.2", "visible": True},
        {"accessibility_id": "code.preview.1", "visible": True},
        {"accessibility_id": "code.preview.0", "visible": True},
        {"label": "Preview", "visible": True},
        {"label_contains": "Preview", "visible": True},
    ]
    if not tour.wait_for({"label": "Preview", "visible": True}, timeout_ms=1500):
        tour.scroll_into_view({"label": "Preview"}, direction="up")
    if not tour.wait_for({"label": "Preview", "visible": True}, timeout_ms=1500):
        tour.scroll_into_view({"label": "Preview"}, direction="down")
    if not tour.wait_for({"label": "Preview", "visible": True}, timeout_ms=1200):
        tour.scroll_any([{"accessibility_id": "chat.messages"}, {"accessibility_id": "chat.root"}], direction="up", distance=0.35, repeats=1)
    if tour.click_any(
        preview_selectors,
        timeout_ms=5000,
        step="open artifact preview",
    ):
        if tour.wait_for({"accessibility_id": "artifact.sheet"}, timeout_ms=6000) or tour.wait_for({"accessibility_id": "artifact.close"}, timeout_ms=3500):
            tour.capture("05-chat-artifact-sheet.png", "KiraArtifactSheet Code Preview")
            tour.dismiss_sheet(
                "artifact.close",
                [
                    {"accessibility_id": "artifact.close", "visible": True},
                    {"label": "Close", "visible": True},
                    {"label": "Dismiss", "visible": True},
                ],
            )
            time.sleep(0.4)
        else:
            tour.warn("open artifact preview: artifact sheet did not appear")

    # 05. Scroll UP to reveal Work-Log Accordion (2 tools + Reasoning) & Rich Markdown Table
    if not tour.wait_for({"label_contains": "2 tools", "visible": True}, timeout_ms=1200):
        tour.scroll_into_view({"label_contains": "2 tools"}, direction="up")
    if not tour.wait_for({"label_contains": "2 tools", "visible": True}, timeout_ms=1200):
        tour.scroll_any(
            [{"accessibility_id": "chat.messages"}, {"accessibility_id": "chat.root"}],
            direction="up",
            distance=0.7,
            repeats=3,
        )
    # A node can report visible while it is behind the pinned header. Bring the
    # first turn all the way below it before tapping or capturing the summary.
    messages = [{"accessibility_id": "chat.messages"}, {"accessibility_id": "chat.root"}]
    tour.scroll_any(messages, direction="up", distance=0.65, repeats=2)
    tour.settle()
    tour.capture("04a-thinking-collapsed.png", "Collapsed reasoning and tool summary")
    if tour.click_any(
        [
            {"label_contains": "2 tools", "visible": True},
            {"label_contains": "Reasoning", "visible": True},
            {"label_contains": "Work log", "visible": True},
        ],
        timeout_ms=4000,
        step="expand worklog accordion",
    ):
        tour.settle()
        body_id = tour.find_id_by_prefix("chat.msg.", ".reasoning")
        if not body_id:
            tour.scroll_any(messages, direction="up", distance=0.45)
            tour.settle()
            body_id = tour.find_id_by_prefix("chat.msg.", ".reasoning")
        reasoning = {"accessibility_id": body_id, "visible": True} if body_id else {
            "label_contains": "Inspected :ui:designsystem", "visible": True,
        }
        if tour.wait_for(reasoning, timeout_ms=3000):
            tour.capture("04-chat-worklog-markdown-table.png", "Expanded Work Log Accordion & Markdown Table")
            if tour.click(reasoning) and tour.wait_for(reasoning, state="absent", timeout_ms=3000):
                tour.capture("04b-thinking-after-tap.png", "Reasoning after tapping the body")
            else:
                tour.warn("Reasoning did not collapse after body tap")
        else:
            tour.warn("Expanded reasoning was not visible in the first turn")

    capture_picker(tour, "06-chat-model-picker-sheet.png")

    # 07. Chat Actions / Organize / Export Sheet
    if tour.click_any([{"accessibility_id": "chat.actions", "visible": True}], timeout_ms=4000, step="open_chat_actions"):
        tour.wait_for({"accessibility_id": "chat.actions.sheet"}, timeout_ms=5000)
        tour.capture("07-chat-actions-sheet.png", "Chat Actions, Rename & Export Sheet")
        tour.dismiss_sheet(
            "chat.actions.sheet",
            [
                {"accessibility_id": "chat.actions.close", "visible": True},
                {"label": "Close", "visible": True},
            ],
        )

    # 08. Composer Attachment Menu (+)
    if tour.click_any([{"accessibility_id": "chat.composer.attach", "visible": True}], timeout_ms=4000, step="open_attach_menu"):
        if tour.wait_for({"label": "Choose file", "visible": True}, timeout_ms=3500) or tour.wait_for({"accessibility_id": "chat.attach.files", "visible": True}, timeout_ms=2000):
            tour.capture("08-chat-attach-menu.png", "Composer Attachment Menu (+)")
            tour.dismiss_popover()
        else:
            tour.warn("open_attach_menu: attach popup did not appear")

    # 09. Empty Chat / Welcome State
    if tour.click_any([{"accessibility_id": "chat.new", "visible": True}], timeout_ms=4000, step="open_empty_chat"):
        tour.wait_for({"accessibility_id": "chat.empty"}, timeout_ms=5000)
        tour.capture("09-chat-empty-welcome.png", "Empty Chat & Welcome Shortcuts")

    # 10. Search Screen with Live Query Hits
    search_selectors = (
        [{"role": "button", "label": "Search", "visible": True}, {"accessibility_id": "nav.search", "visible": True}]
        if tour.target == "ios"
        else [{"accessibility_id": "nav.search", "visible": True}, {"label": "Search", "visible": True}]
    )
    if tour.click_any(search_selectors, timeout_ms=4000, step="open_search"):
        tour.wait_for({"accessibility_id": "search.root"}, timeout_ms=6000)
        tour.insert_text([{"accessibility_id": "search.input"}], "Kira", clear_first=False)
        tour.dismiss_keyboard()
        tour.capture("10-search-screen.png", "Search Screen & Live Hits")
        tour.go_back(step="back_from_search")

    # 11. Dedicated Native Chats Directory Tab (Dark)
    if tour.tap_tab("nav.threads", "Chats", "المحادثات", "chats.directory.root"):
        tour.capture("11-chats-directory-dark.png", "Dedicated Chats Directory Tab (Dark)")

    # 12–19. Memory Hub: ALL 7 Sub-tabs + Detail Sheet + Add Memory Sheet
    if tour.tap_tab("nav.memory", "Memory", "الذاكرة", "memory.filter.preferences"):
        tour.capture("12-memory-brain-list.png", "Memory Hub: Memories (Search, Filters, Pending & Active)")

        # 13. Memory Detail & History Sheet (Issue #237: deterministic scroll past Pending Confirmation)
        exact_detail_id = tour.find_id_by_prefix("memory.details.")
        if not exact_detail_id:
            for _ in range(4):
                tour.scroll_any(
                    [{"accessibility_id": "memory.list"}, {"accessibility_id": "memory.root"}],
                    direction="down",
                    distance=0.55,
                    repeats=1,
                )
                tour.settle(300)
                exact_detail_id = tour.find_id_by_prefix("memory.details.")
                if exact_detail_id or tour.wait_for({"label_contains": "Details:", "visible": True}, timeout_ms=1000):
                    break
        detail_selectors = []
        if exact_detail_id:
            detail_selectors.append({"accessibility_id": exact_detail_id, "visible": True})
        detail_selectors.extend([
            {"label_contains": "Details:", "visible": True},
            {"label_contains": "Prefers concise", "visible": True},
            {"text_contains": "Prefers concise", "visible": True},
            {"label_contains": "Primary development", "visible": True},
            {"text_contains": "Primary development", "visible": True},
        ])
        if tour.click_any(detail_selectors, timeout_ms=5000, step="open_memory_detail"):
            if tour.wait_for({"accessibility_id": "memory.detail.sheet"}, timeout_ms=5500) or tour.wait_for({"accessibility_id": "memory.detail.close"}, timeout_ms=3000):
                tour.capture("13-memory-detail-sheet.png", "Memory Detail & History Sheet")
                tour.dismiss_sheet(
                    "memory.detail.sheet",
                    [{"accessibility_id": "memory.detail.close", "visible": True}, {"label": "Close", "visible": True}],
                )
            tour.scroll_any(
                [{"accessibility_id": "memory.list"}, {"accessibility_id": "memory.root"}],
                direction="up",
                distance=0.75,
                repeats=3,
            )

        # 14. Add Memory Sheet
        if tour.click_any([{"accessibility_id": "memory.add", "visible": True}], timeout_ms=3500, step="open_add_memory"):
            tour.wait_for({"accessibility_id": "memory.add.input"}, timeout_ms=4000)
            tour.dismiss_keyboard()
            tour.capture("14-memory-add-sheet.png", "Add Memory Sheet")
            tour.dismiss_sheet("memory.add.sheet", [{"label": "Dismiss", "visible": True}])

        # 15. Life Hub sub-tab
        if tour.select_memory_subtab("memory.tab.life_hub", "Life Hub"):
            tour.capture("15-memory-life-hub.png", "Memory Hub: Life Hub Sub-tab")

        # 16. Notes & Checklists sub-tab
        if tour.select_memory_subtab("memory.tab.notes", "Notes"):
            tour.capture("16-memory-notes-checklists.png", "Memory Hub: Notes & Checklists Sub-tab")

        # 17. Reminders sub-tab
        if tour.select_memory_subtab("memory.tab.reminders", "Reminders"):
            tour.capture("17-memory-reminders-tab.png", "Memory Hub: Reminders Sub-tab")

        # 18. Space Docs (PDF RAG) sub-tab
        if tour.select_memory_subtab("memory.tab.docs", "Docs"):
            tour.capture("18-memory-space-docs-rag.png", "Memory Hub: Space Docs (PDF RAG) Sub-tab")

        # 19. Skills & Playbooks sub-tab
        if tour.select_memory_subtab("memory.tab.skills", "Skills"):
            tour.capture("19-memory-skills-playbooks.png", "Memory Hub: Skills & Playbooks Sub-tab")

        # 20. Trash sub-tab
        if tour.select_memory_subtab("memory.tab.trash", "Trash"):
            tour.capture("20-memory-trash-tab.png", "Memory Hub: Trash Sub-tab")

    # 21–23. Inbox / Activity Feed + New Reminder Sheet
    if tour.open_inbox(arabic=False):
        tour.capture("21-inbox-today-reminders.png", "Inbox (Today Schedule & Reminders)")
        if tour.click_any([{"accessibility_id": "inbox.reminder.add", "visible": True}], timeout_ms=4000, step="open_new_reminder"):
            tour.wait_for({"accessibility_id": "inbox.reminder.sheet"}, timeout_ms=5000)
            tour.capture("22-inbox-new-reminder-sheet.png", "New Reminder Sheet")
            tour.dismiss_sheet(
                "inbox.reminder.sheet",
                [{"accessibility_id": "inbox.reminder.cancel", "visible": True}, {"label": "Cancel", "visible": True}],
            )
        if not tour.scroll_into_view({"label_contains": "t3.launch"}, direction="down"):
            tour.scroll_any([{"accessibility_id": "inbox.root"}], direction="down", distance=0.75, repeats=2)
        tour.capture("23-inbox-activity-feed.png", "Inbox Activity Feed & Recent Actions")
        tour.go_back(step="back_from_inbox")

    # 24–28. Workspaces & T3 Code Bridge + Connect Chooser + Daemon Setup + Pair T3 + Automations Hub
    if tour.tap_tab("nav.machines", "Workspaces", "المساحات", "machines.add"):
        tour.capture("24-workspaces-t3-bridge.png", "Workspaces Header & Connected T3 Machines")

        if tour.click_any([{"accessibility_id": "machines.add", "visible": True}], timeout_ms=4000, step="open_workspace_connect"):
            tour.wait_for({"accessibility_id": "machines.connect.sheet"}, timeout_ms=5000)
            tour.capture("25-workspaces-connect-chooser.png", "Workspace Connect Chooser Sheet")
            if tour.click_any([{"accessibility_id": "machines.add_daemon", "visible": True}], timeout_ms=4000, step="open_daemon_setup"):
                tour.wait_for({"accessibility_id": "daemon.setup.sheet"}, timeout_ms=5000)
                tour.capture("26-daemon-setup-sheet.png", "Daemon Setup Sheet (SSH / Tailscale / LAN / QR)")
                tour.dismiss_sheet(
                    "daemon.setup.sheet",
                    [{"accessibility_id": "daemon.setup.close", "visible": True}, {"label": "Close", "visible": True}],
                )
                time.sleep(0.5)
            else:
                tour.dismiss_sheet("machines.connect.sheet", [{"label": "Close", "visible": True}])
                time.sleep(0.4)

        if tour.wait_for({"accessibility_id": "machines.add", "visible": True}, timeout_ms=4000) and tour.click_any(
            [{"accessibility_id": "machines.add", "visible": True}],
            timeout_ms=4000,
            step="reopen_workspace_connect_for_t3",
        ):
            tour.wait_for({"accessibility_id": "machines.connect.sheet"}, timeout_ms=4500)
            tour.wait_for({"accessibility_id": "machines.add_t3", "visible": True}, timeout_ms=4500)
            if tour.click_any([{"accessibility_id": "machines.add_t3", "visible": True}, {"label": "Pair machine", "visible": True}], timeout_ms=4500, step="open_pair_t3"):
                if tour.wait_for({"accessibility_id": "machines.pair.name"}, timeout_ms=6000) or tour.wait_for({"accessibility_id": "machines.pair.sheet"}, timeout_ms=3500):
                    tour.capture("27-pair-t3-machine-sheet.png", "Pair T3 Code Machine Sheet")
                    tour.dismiss_sheet(
                        "machines.pair.sheet",
                        [{"accessibility_id": "machines.pair.cancel", "visible": True}, {"label": "Cancel", "visible": True}],
                    )
                    time.sleep(0.4)
                else:
                    tour.dismiss_sheet("machines.connect.sheet", [{"label": "Close", "visible": True}])

        if tour.click_any([{"accessibility_id": "machines.automations-hub", "visible": True}], timeout_ms=4000, step="open_automations_hub"):
            tour.wait_for({"accessibility_id": "automations.sheet"}, timeout_ms=5000)
            tour.capture("28-automations-hub-sheet.png", "Scripts & Automations Control Center")
            tour.dismiss_sheet(
                "automations.sheet",
                [{"accessibility_id": "automations.close", "visible": True}, {"label": "Close", "visible": True}],
            )

    # 29. Live Voice Screen (from Home composer -> Voice -> Close)
    if tour.tap_tab("nav.chat", "Home", "الرئيسية", "chat.composer.input"):
        if tour.click_any([{"accessibility_id": "chat.composer.voice", "visible": True}], timeout_ms=5000, step="open_live_voice"):
            tour.wait_for({"accessibility_id": "voice.start"}, timeout_ms=8000)
            tour.capture("29-live-voice-session.png", "Live Voice Session & Captions UI")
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

    # 30–46. ALL 7 Grouped Settings Sub-Screens + Key Settings Sheets + ALL 3 Onboarding Steps
    if tour.tap_tab("nav.settings", "Settings", "الإعدادات", "settings.group.models"):
        tour.capture("30-settings-grouped-root-dark.png", "Grouped Settings Root (Dark)")

        # 31 & 32. Models & Context + Model Provider Setup Sheet
        if tour.open_settings_group("settings.group.models", "settings.models"):
            if tour.click_any([{"accessibility_id": "settings.models", "visible": True}], timeout_ms=4000, step="open_model_setup"):
                if tour.wait_for({"accessibility_id": "model.provider"}, timeout_ms=5000):
                    tour.capture("32-model-provider-setup-sheet.png", "Model Provider Setup Sheet")
                    tour.dismiss_sheet(
                        "model.provider",
                        [{"accessibility_id": "model.cancel", "visible": True}, {"label": "Cancel", "visible": True}],
                    )
            tour.scroll_into_view({"accessibility_id": "settings.usage.card"}, direction="down")
            tour.capture("31-settings-models-context.png", "Settings -> Models, Context Size & Usage Budget")
            tour.go_back("settings.group.models", step="back_from_models")

        # 33 & 34. Voice, Web & Offline Packs + Web Search Sheet
        if tour.open_settings_group("settings.group.voice-web", "settings.web-search"):
            tour.capture("33-settings-voice-web-offline.png", "Settings -> Voice, Web & Offline Packs")
            if tour.click_any([{"accessibility_id": "settings.web-search", "visible": True}], timeout_ms=4000, step="open_web_search"):
                tour.wait_for({"accessibility_id": "settings.web-search.sheet"}, timeout_ms=5000)
                tour.capture("34-settings-web-search-sheet.png", "Settings -> Web Search Config Sheet")
                tour.dismiss_sheet("settings.web-search.sheet", [{"label": "Close", "visible": True}, {"label": "Cancel", "visible": True}])
            tour.go_back("settings.group.models", step="back_from_voice_web")

        # 35. Execution & Sync
        if tour.open_settings_group("settings.group.execution-sync", "settings.execution.mode"):
            tour.capture("35-settings-execution-sync.png", "Settings -> Execution & Sync")
            tour.go_back("settings.group.models", step="back_from_execution_sync")

        # 36, 37, 38. Servers, Daemon & MCP + MCP Hub + Add MCP Server Sheet
        if tour.open_settings_group("settings.group.servers", "settings.mcp"):
            tour.capture("36-settings-servers-root.png", "Settings -> Servers, Daemon & MCP")
            if tour.click_any([{"accessibility_id": "settings.mcp", "visible": True}], timeout_ms=5000, step="open_mcp_hub"):
                tour.wait_for({"accessibility_id": "mcp.add"}, timeout_ms=8000)
                tour.capture("37-mcp-hub.png", "MCP Hub (Top-of-Card Controls & Collapsible Tools)")
                if tour.click_any([{"accessibility_id": "mcp.add", "visible": True}], timeout_ms=4000, step="open_add_mcp"):
                    tour.wait_for({"accessibility_id": "mcp.add.sheet"}, timeout_ms=5000)
                    tour.capture("38-mcp-add-server-sheet.png", "Add MCP Server Sheet")
                    tour.dismiss_sheet(
                        "mcp.add.sheet",
                        [{"accessibility_id": "mcp.add.cancel", "visible": True}, {"label": "Cancel", "visible": True}],
                    )
                tour.go_back("settings.mcp", step="back_from_mcp")
            tour.go_back("settings.group.models", step="back_from_servers")

        # 39 & 40. Privacy, App Lock & Backup + Encrypted Backup Sheet
        if tour.open_settings_group("settings.group.privacy", "settings.backup"):
            tour.capture("39-settings-privacy-backup.png", "Settings -> Privacy, App Lock & Backup")
            if tour.click_any([{"accessibility_id": "settings.backup", "visible": True}], timeout_ms=4000, step="open_backup_sheet"):
                tour.wait_for({"accessibility_id": "settings.backup.sheet"}, timeout_ms=5000)
                tour.capture("40-settings-backup-sheet.png", "Encrypted Backup & Restore Sheet")
                tour.dismiss_sheet(
                    "settings.backup.sheet",
                    [{"accessibility_id": "settings.backup.close", "visible": True}, {"label": "Close", "visible": True}],
                )
            tour.go_back("settings.group.models", step="back_from_privacy")

        # 41 & 42. Appearance, Language & Notifications + Push Notifications Sheet
        if tour.open_settings_group("settings.group.appearance", "settings.dark"):
            tour.capture("41-settings-appearance-language.png", "Settings -> Appearance, Language & Notifications")
            if tour.click_any([{"accessibility_id": "settings.push.open", "visible": True}], timeout_ms=4000, step="open_push_sheet"):
                tour.wait_for({"accessibility_id": "settings.push.sheet"}, timeout_ms=5000)
                tour.capture("42-settings-push-notifications-sheet.png", "Settings -> Push Notifications Sheet")
                tour.dismiss_sheet("settings.push.sheet", [{"label": "Close", "visible": True}, {"label": "Cancel", "visible": True}])
            tour.go_back("settings.group.models", step="back_from_appearance_tour")

        # 43, 44, 45, 46. Diagnostics & Deep Debug + Onboarding Steps 0, 1, 2
        if tour.open_settings_group("settings.group.diagnostics", "settings.diagnostics"):
            tour.capture("43-settings-diagnostics-debug.png", "Settings -> Diagnostics, Deep Debug Mode & Live Log Sink")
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
                tour.capture("44-onboarding-step0-language.png", "Onboarding Step 0: Welcome & Language Picker")
                if tour.click_any([{"accessibility_id": "onboarding.next", "visible": True}], timeout_ms=4000):
                    tour.wait_for({"accessibility_id": "onboarding.lang.0"}, timeout_ms=4000, state="absent")
                    tour.capture("45-onboarding-step1-privacy.png", "Onboarding Step 1: Private by Design")
                    if tour.click_any([{"accessibility_id": "onboarding.next", "visible": True}], timeout_ms=4000):
                        if not tour.wait_for({"accessibility_id": "onboarding.finish"}, timeout_ms=3000):
                            tour.click_any([{"accessibility_id": "onboarding.next", "visible": True}], timeout_ms=2500)
                            tour.wait_for({"accessibility_id": "onboarding.finish"}, timeout_ms=4000)
                        tour.capture("46-onboarding-step2-quick-connect.png", "Onboarding Step 2: Models & Quick Connect")
                tour.click_any(
                    [
                        {"accessibility_id": "onboarding.skip", "visible": True},
                        {"accessibility_id": "onboarding.finish", "visible": True},
                        {"accessibility_id": "onboarding.back", "visible": True},
                    ],
                    timeout_ms=4000,
                    step="leave_onboarding",
                )
            tour.go_back("settings.group.models", step="back_from_diagnostics")

    # Re-select populated KMP Architecture Review chat before Light Theme & Popovers!
    tour.select_seeded_chat()

    # 47–51. Light Theme Sweep across ALL 5 Main Tabs
    if tour.toggle_theme_via_settings(arabic=False):
        tour.capture("47-settings-root-light.png", "Grouped Settings Root (Light Theme)")
        if tour.tap_tab("nav.chat", "Home", "الرئيسية", "chat.composer.input"):
            tour.capture("48-chat-active-light.png", "Active Chat (Light Theme) + Native Tab Bar")
            capture_picker(tour, "en-light-picker.png")
        if tour.tap_tab("nav.threads", "Chats", "المحادثات", "chats.directory.root"):
            tour.capture("49-chats-directory-light.png", "Chats Directory Tab (Light Theme)")
        if tour.tap_tab("nav.memory", "Memory", "الذاكرة", "memory.root"):
            tour.capture("50-memory-brain-light.png", "Memory Hub Tab (Light Theme)")
        if tour.tap_tab("nav.machines", "Workspaces", "المساحات", "machines.root"):
            tour.capture("51-workspaces-light.png", "Workspaces Tab (Light Theme)")
        # Restore Dark Mode for composer popovers & Assistants Studio
        tour.toggle_theme_via_settings(arabic=False)
        tour.tap_tab("nav.chat", "Home", "الرئيسية", "chat.composer.input")

    # 52. Slash Command Popover (`/` showing `/browser`, `/assistants`, etc.)
    if tour.insert_text(COMPOSER_SELECTORS, "/", clear_first=True):
        tour.wait_for({"accessibility_id": "chat.slash.assistants"}, timeout_ms=5000)
        tour.dismiss_keyboard()
        tour.capture("52-chat-slash-popover.png", "Slash Command Quick-Trigger Popover (with /browser)")

    # 53. @assistant Mention Popover (`@`)
    if tour.insert_text(COMPOSER_SELECTORS, "@", clear_first=True):
        tour.wait_for({"label_contains": "Research"}, timeout_ms=5000)
        tour.dismiss_keyboard()
        tour.capture("53-chat-mention-popover.png", "@assistant Mention Quick-Insert Popover")

    # 54 & 55. Assistants & Routines Studio via `/assistants` (BOTH Tab 0 & Tab 1)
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
            tour.capture("54-assistants-studio-tab0.png", "Assistants & Routines Studio (Assistants Tab)")
            if tour.click_any([{"accessibility_id": "assistants.tab.1", "visible": True}, {"label": "Routines", "visible": True}], timeout_ms=3500):
                tour.capture("55-assistants-studio-tab1-routines.png", "Assistants & Routines Studio (Routines Tab)")
            tour.dismiss_sheet(
                "assistants.close",
                [
                    {"accessibility_id": "assistants.close", "visible": True},
                    {"label": "Close", "visible": True},
                    {"label": "Dismiss", "visible": True},
                    {"label": "Done", "visible": True},
                ],
            )
    tour.clear_text(COMPOSER_SELECTORS)

    # 56. Private / Ephemeral Chat via `/private`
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
            tour.capture("56-chat-private-ephemeral.png", "Ephemeral / Private Chat Mode")

    # 57 & 58. Expanded Component Gallery (All categories + Schedules & Automations showcase)
    if tour.open_gallery(arabic=False):
        tour.capture("57-component-gallery-all-dark.png", "Component Gallery — All Categories & Primitives (Dark)")
        capture_approval(tour, "en")
        if tour.click_any([{"accessibility_id": "gallery.tab.chat", "visible": True}, {"label": "Chat", "visible": True}], step="gallery_chat"):
            tour.capture("en-routine-dark.png", "Active routine and first reply (Dark)")
            if gallery_theme(tour, "en", dark=False):
                tour.capture("en-routine-light.png", "Active routine and first reply (Light)")
                gallery_theme(tour, "en", dark=True)
            if tour.click({"accessibility_id": "chat.msg.gal-ai-1.worklog", "visible": True}):
                if tour.wait_for({"accessibility_id": "chat.msg.gal-ai-1.reasoning"}, timeout_ms=2500):
                    tour.capture("57a-worklog-outcomes.png", "Tool success, partial failure and failure")
                    tour.click({"accessibility_id": "chat.msg.gal-ai-1.reasoning"})
        if tour.click_any([{"accessibility_id": "gallery.tab.schedules", "visible": True}, {"label": "Schedules", "visible": True}], timeout_ms=4000, step="gallery_schedules_tab"):
            tour.settle(350)
            tour.capture("58-component-gallery-schedules-dark.png", "Component Gallery — Schedules, Priority & Execution History (Dark)")
        if tour.click_any([{"accessibility_id": "gallery.tab.rich-ui", "visible": True}, {"label": "Rich UI & Debug", "visible": True}], timeout_ms=4000, step="gallery_rich_en"):
            tour.settle(350)
            tour.capture("59-component-gallery-rich-ui-dark.png", "Component Gallery — Rich UI & Debug (en, Dark)")
            if tour.reveal_gallery_report():
                tour.settle(350)
                tour.capture("60-component-gallery-debug-dark.png", "Component Gallery — Bug report (en, Dark)")
                if gallery_theme(tour, "en", dark=False):
                    tour.settle(350)
                    tour.capture("61-component-gallery-debug-light.png", "Component Gallery — Bug report (Light)")
        tour.click_any([{"accessibility_id": "gallery.close", "visible": True}, {"label": "Close gallery", "visible": True}], timeout_ms=5000, step="close_gallery_en")
        tour.wait_for({"accessibility_id": "chat.composer.input"}, timeout_ms=6000)


def run_arabic_rtl_tour(tour: TourDriver) -> None:
    """Switch Kira to Arabic RTL in Settings -> Appearance and capture every major surface in RTL layout."""
    tour.wait_for({"accessibility_id": "chat.composer.input"}, timeout_ms=25000)
    tour.dismiss_system_alerts()
    time.sleep(0.4)

    # Re-select the populated KMP Architecture Review chat so `--locale both` never captures an empty Private chat!
    tour.select_seeded_chat()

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
            tour.settle(550)
            tour.go_back("settings.group.models", step="rtl->back_settings_root")

    # 1. Grouped Settings Root (Arabic RTL, Dark)
    tour.capture("ar-01-settings-grouped-rtl-dark.png", "Grouped Settings Root (Arabic RTL, Dark)")

    # 2. Settings Models & Context (Arabic RTL)
    if tour.open_settings_group("settings.group.models", "settings.models"):
        tour.scroll_into_view({"accessibility_id": "settings.usage.card"}, direction="down")
        tour.capture("ar-02-settings-models-context-rtl.png", "Settings Models, Context & Budget (Arabic RTL)")
        tour.go_back("settings.group.models", step="rtl->back_from_models")

    # 3. Settings Privacy & Backup (Arabic RTL)
    if tour.open_settings_group("settings.group.privacy", "settings.backup"):
        tour.capture("ar-03-settings-privacy-rtl.png", "Settings Privacy & Backup (Arabic RTL)")
        tour.go_back("settings.group.models", step="rtl->back_from_privacy")

    # 4. MCP Tools Hub (Arabic RTL)
    if tour.open_settings_group("settings.group.servers", "settings.mcp"):
        if tour.click_any([{"accessibility_id": "settings.mcp", "visible": True}], timeout_ms=5000, step="rtl->mcp"):
            tour.wait_for({"accessibility_id": "mcp.root"}, timeout_ms=8000)
            tour.capture("ar-04-mcp-hub-rtl.png", "MCP Hub (Arabic RTL)")
            tour.go_back("settings.mcp", step="rtl->back_from_mcp")
        tour.go_back("settings.group.models", step="rtl->back_from_servers")

    # 5. Dedicated Chats Directory Tab (Arabic RTL)
    if tour.tap_tab("nav.threads", "Chats", "المحادثات", "chats.directory.root"):
        tour.capture("ar-05-chats-directory-rtl-dark.png", "Chats Directory Tab (Arabic RTL)")

    # 6. Populated Active Chat + Native Mirrored Tab Bar (Arabic RTL, Dark)
    if tour.tap_tab("nav.chat", "Home", "الرئيسية", "chat.composer.input"):
        tour.capture("ar-06-chat-active-rtl-dark.png", "Populated Active Chat + Native Tab Bar (Arabic RTL, Dark)")
        capture_picker(tour, "ar-dark-picker.png")

    # 7. Memory Brain (Arabic RTL)
    if tour.tap_tab("nav.memory", "Memory", "الذاكرة", "memory.root"):
        tour.capture("ar-07-memory-brain-rtl.png", "Memory Brain & Confirmations (Arabic RTL)")

    # 8. Inbox & Reminders (Arabic RTL via More menu)
    if tour.open_inbox(arabic=True):
        tour.capture("ar-08-inbox-reminders-rtl.png", "Inbox & Reminders (Arabic RTL)")
        tour.go_back(step="rtl->back_from_inbox")

    # 9. Workspaces / T3 Bridge (Arabic RTL — verified zero crushed header column)
    if tour.tap_tab("nav.machines", "Workspaces", "المساحات", "machines.root"):
        tour.capture("ar-09-workspaces-t3-rtl.png", "Workspaces & T3 Bridge (Arabic RTL)")

    # 10. Live Voice (Arabic RTL)
    if tour.tap_tab("nav.chat", "Home", "الرئيسية", "chat.composer.input"):
        if tour.click_any([{"accessibility_id": "chat.composer.voice", "visible": True}], timeout_ms=5000, step="rtl->voice"):
            tour.wait_for({"accessibility_id": "voice.root"}, timeout_ms=8000)
            tour.capture("ar-10-live-voice-rtl.png", "Live Voice Session (Arabic RTL)")
            tour.click_any([{"accessibility_id": "voice.close", "visible": True}], timeout_ms=4000)
            tour.wait_for({"accessibility_id": "chat.composer.input"}, timeout_ms=6000)

    # 11. Populated Active Chat (Arabic RTL, Light Theme)
    if tour.toggle_theme_via_settings(arabic=True):
        if tour.tap_tab("nav.chat", "Home", "الرئيسية", "chat.composer.input"):
            tour.capture("ar-11-chat-active-rtl-light.png", "Populated Active Chat (Arabic RTL, Light Theme)")
            capture_picker(tour, "ar-light-picker.png")
        tour.toggle_theme_via_settings(arabic=True)
        tour.tap_tab("nav.chat", "Home", "الرئيسية", "chat.composer.input")

    # 12. Assistants & Routines Studio (Arabic RTL)
    if tour.insert_text(COMPOSER_SELECTORS, "/assist", clear_first=True):
        tour.dismiss_keyboard()
        if tour.click_any([{"accessibility_id": "chat.slash.assistants", "visible": True}], timeout_ms=5000, step="rtl->assistants"):
            tour.wait_for({"accessibility_id": "assistants.close"}, timeout_ms=6000)
            tour.dismiss_keyboard()
            tour.capture("ar-12-assistants-routines-rtl.png", "Assistants & Routines Studio (Arabic RTL)")
            tour.dismiss_sheet("assistants.close", [{"accessibility_id": "assistants.close", "visible": True}])
    tour.clear_text(COMPOSER_SELECTORS)

    # 13. Private Chat (Arabic RTL)
    if tour.insert_text(COMPOSER_SELECTORS, "/priv", clear_first=True):
        tour.dismiss_keyboard()
        if tour.click_any([{"accessibility_id": "chat.slash.private", "visible": True}], timeout_ms=5000, step="rtl->private"):
            tour.dismiss_keyboard()
            tour.settle(450)
            tour.capture("ar-13-chat-private-rtl.png", "Private / Ephemeral Chat (Arabic RTL)")

    # 14 & 15. Expanded Component Gallery (Arabic RTL — All + Schedules)
    if tour.open_gallery(arabic=True):
        tour.capture("ar-14-component-gallery-rtl-dark.png", "Component Gallery — All Categories (Arabic RTL, Dark)")
        capture_approval(tour, "ar")
        if tour.click_any([{"accessibility_id": "gallery.tab.chat", "visible": True}, {"label": "المحادثة", "visible": True}], step="gallery_chat"):
            tour.capture("ar-routine-dark.png", "Active routine and first reply (Dark)")
            if gallery_theme(tour, "ar", dark=False):
                tour.capture("ar-routine-light.png", "Active routine and first reply (Light)")
                gallery_theme(tour, "ar", dark=True)
            if tour.click({"accessibility_id": "chat.msg.gal-ai-1.worklog", "visible": True}):
                if tour.wait_for({"accessibility_id": "chat.msg.gal-ai-1.reasoning"}, timeout_ms=2500):
                    tour.capture("ar-14a-worklog-outcomes.png", "Tool success, partial failure and failure")
                    tour.click({"accessibility_id": "chat.msg.gal-ai-1.reasoning"})
        if tour.click_any([{"accessibility_id": "gallery.tab.schedules", "visible": True}, {"label": "المهام المجدولة", "visible": True}], timeout_ms=4000, step="rtl->gallery_schedules"):
            tour.settle(350)
            tour.capture("ar-15-component-gallery-schedules-rtl-dark.png", "Component Gallery — Schedules & Priority (Arabic RTL, Dark)")
        if tour.click_any([{"accessibility_id": "gallery.tab.rich-ui", "visible": True}, {"label": "العرض التفاعلي والتشخيص", "visible": True}], timeout_ms=4000, step="gallery_rich_ar"):
            tour.settle(350)
            tour.capture("ar-16-component-gallery-rich-ui-rtl-dark.png", "Component Gallery — Rich UI & Debug (ar, Dark)")
            if tour.reveal_gallery_report():
                tour.settle(350)
                tour.capture("ar-17-component-gallery-debug-rtl-dark.png", "Component Gallery — Bug report (ar, Dark)")
        tour.click_any([{"accessibility_id": "gallery.close", "visible": True}, {"label": "إغلاق المعرض", "visible": True}], timeout_ms=5000, step="close_gallery_ar")
        tour.wait_for({"accessibility_id": "chat.composer.input"}, timeout_ms=6000)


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
            min_shots = 55
        elif args.locale == "ar":
            run_arabic_rtl_tour(tour)
            min_shots = 11
        else:
            run_tour(tour)
            min_shots = 45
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
    (args.output / "manifest.json").write_text(json.dumps(manifest, indent=2) + "\n", encoding="utf-8")
    print(json.dumps(manifest, indent=2), flush=True)
    return exit_code


if __name__ == "__main__":
    raise SystemExit(main())

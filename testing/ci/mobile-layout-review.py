#!/usr/bin/env python3
"""Generate real mobile layout-review replays for an English, seeded, unlocked Chat workspace.

The observer captures a screenshot after every step. A replay returns to English Chat and discards
its draft forms. Android also restores 100% type. Use --layout sidebar at widths >= 720 dp.
The iOS runner sets each replay's Dynamic Type category with a prepare hook.
The pinned driver's numeric font_scale option maps both 1.5 and 2.0 to Accessibility Extra Large.
"""

import argparse
import json
from pathlib import Path
from xml.etree import ElementTree


APP = "dev.kira.app.uitest"
STRINGS = Path(__file__).resolve().parents[2] / "ui/designsystem/src/commonMain/composeResources"


def tag(value):
    return {"resource_id": value}


def on_screen(selector):
    return {**selector, "visible": True}


class LayoutReview:
    def __init__(self, target, layout):
        self.target = target
        self.sidebar = layout == "sidebar"
        self.locale = "en"
        self.steps = []
        self.strings = {
            locale: {
                row.attrib["name"]: row.text
                for row in ElementTree.parse(STRINGS / directory / "strings.xml").getroot().findall("string")
            }
            for locale, directory in (("en", "values"), ("ar", "values-ar"))
        }

    def add(self, summary, action, expected, state="present"):
        self.steps.append({
            "summary": summary,
            "action": action,
            "expect": {"element": {"selector": expected, "state": state}, "timeout_ms": 10000},
        })

    def command(self, summary, command, params, expected):
        self.add(summary, {"command": command, "params": params}, expected)

    def tap(self, summary, selector, expected, state="present"):
        self.add(summary, {"selector": on_screen(selector)}, expected, state)

    def reveal(self, control):
        self.command("Scroll to " + control, "element.scroll_into_view", {"selector": tag(control)}, on_screen(tag(control)))

    def open_and_cancel(self, name, control, field, cancel, parent, reveal_control=False):
        if reveal_control:
            self.reveal(control)
        self.tap("Open " + name, tag(control), tag(field))
        self.reveal(cancel)
        self.tap("Cancel " + name, tag(cancel), tag(parent))

    def native(self, key, resource):
        if self.target == "ios" and not self.sidebar:
            role = "radio" if resource in ("nav.chat", "nav.memory", "nav.machines", "nav.inbox") else "button"
            return {"role": role, "label": self.strings[self.locale][key]}
        return tag(resource)

    def caption(self, key):
        return {"label" if self.target == "ios" else "text": self.strings[self.locale][key]}

    def tab(self, key, control, expected):
        if self.sidebar:
            self.reveal(control)
        self.tap("Navigate to " + key.removeprefix("tab_"), self.native(key, control), tag(expected))

    def settings(self):
        if self.sidebar:
            self.reveal("nav.settings")
            self.tap("Open Settings from the sidebar", tag("nav.settings"), tag("settings.root"))
        else:
            item = self.caption("settings_title") if self.target == "ios" else tag("nav.settings")
            self.tap("Open the application menu", self.native("more_options", "shell.more"), item)
            self.tap("Open Settings", item, tag("settings.root"))

    def restart(self):
        self.command("Restart on Chat", "app.restart", {"id": APP, "wait_ready": True}, tag("chat.root"))

    def language(self, locale):
        index = 1 if locale == "ar" else 0
        field = f"settings.lang.{index}"
        self.reveal(field)
        self.locale = locale
        self.tap("Apply the " + locale + " interface language", tag(field), self.caption("language"))

    def type_text(self, field, value, expected_field=None):
        params = {"selector": tag(field), "text": value}
        if self.target == "ios":
            params["method"] = "native"
        else:
            params["replace"] = True
        self.command("Type into " + field, "text.insert", params, {**tag(expected_field or field), "text_contains": value})

    def configure(self, scale):
        self.command(f"Set system text scale to {scale:g}", "device.configure", {"font_scale": scale}, tag("chat.root"))
        self.restart()

    def appearance(self, dark):
        switch = tag("settings.dark")
        self.reveal("settings.dark")
        self.command(
            "Apply dark appearance" if dark else "Apply light appearance",
            "element.toggle", {"selector": switch, "target_state": dark},
            {**switch, "properties": {"checked": dark}},
        )

    def build(self, scale, locale):
        # Each Android viewport exercises both themes at each size across the EN and AR replays.
        dark = (scale == 1.5) == (locale == "ar")
        if self.target == "android":
            self.configure(scale)
        else:
            self.restart()
        self.settings()
        self.language(locale)
        if self.target == "android":
            self.appearance(dark)
        self.reveal("settings.applock")
        self.open_and_cancel("model setup", "settings.models", "model.provider", "model.cancel", "settings.root", True)
        self.open_and_cancel("backup", "settings.backup", "settings.backup.passphrase", "settings.backup.close", "settings.root", True)
        self.reveal("settings.onboarding")
        self.tap("Resume the setup guide", tag("settings.onboarding"), tag("onboarding.root"))
        self.reveal("onboarding.skip")
        self.tap("Leave the guide on Chat", tag("onboarding.skip"), tag("chat.root"))

        self.open_and_cancel("chat options", "chat.actions", "chat.actions.title", "chat.actions.close", "chat.root")
        self.tap("Open the model picker", tag("chat.model"), tag("picker.search"))
        self.type_text("picker.search", "LayoutProbe")
        self.command("Dismiss the picker keyboard", "keyboard.dismiss", {}, tag("picker.search"))
        self.reveal("picker.empty")
        self.reveal("picker.close")
        self.tap("Close the filtered picker", tag("picker.close"), tag("chat.root"))

        self.reveal("chat.space")
        self.tap("Open the Space chooser", tag("chat.space"), self.caption("space_new"))
        self.tap("Open the new Space form", self.caption("space_new"), tag("space.new.name"))
        self.reveal("space.new.cancel")
        self.tap("Cancel creating a Space", tag("space.new.cancel"), tag("chat.root"))

        # The platform Files interface belongs to the system's English simulator/emulator locale.
        if self.target == "ios":
            cancel = {"label": "Cancel"}
            self.tap("Open the system attachment picker", tag("chat.composer.attach"), cancel)
            self.tap("Cancel file selection", cancel, tag("chat.composer.input"))
        else:
            self.tap("Open the system attachment picker", tag("chat.composer.attach"), {"text": "kira-notes.md"})
            self.command("Cancel file selection", "keyboard.press", {"keys": ["back"]}, tag("chat.composer.input"))

        self.tap("Open Live Voice", tag("chat.composer.voice"), tag("voice.root"))
        self.tap("Close Live Voice", tag("voice.close"), tag("chat.root"))

        if self.sidebar:
            # Enter one character in the sidebar to navigate. The full Search field reflects the same query.
            self.reveal("nav.search")
            self.type_text("nav.search", "K", expected_field="search.input")
            self.command("Dismiss the search keyboard", "keyboard.dismiss", {}, tag("search.root"))
            self.tap("Clear the sidebar search query", tag("search.clear"), tag("search.empty"))
            self.tab("tab_chat", "nav.chat", "chat.root")
        else:
            self.tap("Open Search", self.native("tab_search", "nav.search"), tag("search.input"))
            self.tap("Return from Search", self.native("back", "shell.back"), tag("chat.root"))

        self.tab("tab_memory", "nav.memory", "memory.root")
        self.reveal("memory.filter.preferences")
        selected = tag("memory.filter.preferences")
        if self.target == "android":
            selected["properties"] = {"checked": True}
        self.tap("Filter saved preferences", tag("memory.filter.preferences"), selected)
        # The Forget control's accessibility label also contains the memory body.
        saved = {"label" if self.target == "ios" else "text": "Prefers concise technical answers with runnable Kotlin Multiplatform examples."}
        self.command("Read the matching saved memory", "element.scroll_into_view", {"selector": saved}, on_screen(saved))
        self.tab("tab_inbox", "nav.inbox", "inbox.root")
        self.tap("Open the reminder editor", tag("inbox.reminder.add"), tag("inbox.reminder.title"))
        self.type_text("inbox.reminder.title", "Layout review")
        self.command("Dismiss the reminder keyboard", "keyboard.dismiss", {}, tag("inbox.reminder.sheet"))
        self.reveal("inbox.reminder.cancel")
        self.tap("Discard the unscheduled reminder", tag("inbox.reminder.cancel"), tag("inbox.root"))

        self.tab("tab_machines", "nav.machines", "agents.tab.0")
        self.tap("Select T3 Workspaces", tag("agents.tab.0"), tag("machines.root"))
        self.open_and_cancel("raw thread activity", "machines.thread.raw.thr-ui-polish", "machines.raw.sheet", "machines.raw.close", "machines.root", True)
        self.open_and_cancel("machine pairing", "machines.add", "machines.pair.name", "machines.pair.cancel", "machines.root", True)
        self.tap("Select MCP Tools", tag("agents.tab.1"), tag("mcp.root"))
        self.open_and_cancel("MCP server setup", "mcp.add", "mcp.add.address", "mcp.add.cancel", "mcp.root", True)
        self.tap("Restore the Workspaces tab", tag("agents.tab.0"), tag("machines.root"))
        self.tab("tab_chat", "nav.chat", "chat.root")

        if locale != "en" or (self.target == "android" and not dark):
            self.settings()
            if self.target == "android" and not dark:
                self.appearance(True)
            if locale != "en":
                self.language("en")
            self.restart()
        if self.target == "android" and scale != 1.0:
            self.configure(1.0)
        return {"version": 1, "target": self.target, "inputs": [], "steps": self.steps}


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--target", required=True, choices=("android", "ios"))
    parser.add_argument("--output", required=True, type=Path)
    parser.add_argument("--locale", required=True, choices=("en", "ar", "both"))
    parser.add_argument("--layout", choices=("phone", "sidebar"), default="phone")
    args = parser.parse_args()
    args.output.mkdir(parents=True, exist_ok=True)
    locales = ("en", "ar") if args.locale == "both" else (args.locale,)
    for locale in locales:
        stem = f"layout-{locale}" if args.locale == "both" else "layout"
        for scale in (1.0, 1.5, 2.0):
            workflow = LayoutReview(args.target, args.layout).build(scale, locale)
            output = args.output / f"{stem}-{int(scale * 100)}.yaml"
            output.write_text(json.dumps(workflow, indent=2, ensure_ascii=False) + "\n", encoding="utf-8")


if __name__ == "__main__":
    main()

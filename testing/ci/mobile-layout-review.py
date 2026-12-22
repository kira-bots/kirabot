#!/usr/bin/env python3
"""Generate mobile layout-review replays for a seeded, unlocked Chat workspace.

The observer captures a screenshot after every step. A replay returns to English Chat and discards
its draft forms. Android also restores 100% type. Use --layout sidebar at widths >= 720 dp.
The iOS runner sets Dynamic Type and binds the phone's initial menu labels in a prepare hook.
The pinned driver's numeric font_scale option maps both 1.5 and 2.0 to Accessibility Extra Large.
"""

import argparse
import json
import os
from pathlib import Path
import signal
import sys
import time
from xml.etree import ElementTree


APP = "dev.kira.app.uitest"
STRINGS = Path(__file__).resolve().parents[2] / "ui/designsystem/src/commonMain/composeResources"
MENU_INPUTS = {"starting_settings": "tab_settings"}


def load_strings():
    return {
        locale: {
            row.attrib["name"]: row.text
            for row in ElementTree.parse(STRINGS / directory / "strings.xml").getroot().findall("string")
        }
        for locale, directory in (("en", "values"), ("ar", "values-ar"))
    }


def ios_session():
    sys.path.insert(0, str(Path(os.environ.get("UI_HARNESS", ".ui-harness")).resolve()))
    from agent import Client
    from explore import UI

    runner_temp = Path(os.environ["RUNNER_TEMP"])
    connections = list(runner_temp.glob("ui-session-*/connection.json"))
    if len(connections) != 1:
        raise ValueError(f"Expected one runner session, found {len(connections)}")
    work = runner_temp / "kira-ui"
    client = Client(json.loads(connections[0].read_text(encoding="utf-8")), work / "token")
    client.identify()
    return work, UI(client)


def prepare_ios(stem):
    """Start on Chat and measure the current language without opening the menu under test."""
    work, ui = ios_session()
    ui.call("app.restart", {"id": APP, "wait_ready": True})
    ui.call("element.wait", {
        "selector": on_screen(tag("chat.composer.input")), "state": "present", "timeout_ms": 15000,
    })
    ui.call("ui.settle", {"mode": "normal"})
    nodes = ui.call("tree.snapshot", {"format": "full", "force_refresh": True})["nodes"]
    labels = {
        node["label"] for node in nodes
        if node.get("role") in ("button", "radio") and node.get("visible") and node.get("label")
    }
    matches = [(locale, strings) for locale, strings in load_strings().items() if strings["more_options"] in labels]
    if len(matches) != 1:
        raise ValueError(f"Expected one localized More button on Chat, found {len(matches)} languages")
    locale, strings = matches[0]
    inputs = {name: strings[key] for name, key in MENU_INPUTS.items()}
    (work / "evidence" / f"{stem}.inputs.json").write_text(
        json.dumps(inputs, indent=2, ensure_ascii=False) + "\n", encoding="utf-8",
    )
    print(f"{stem}: bound the starting iOS menu labels for {locale}")


def wait_for_files(stem):
    """Block the continuation until the presented phone picker's Cancel target stops moving."""
    def expired(_signum, _frame):
        raise SystemExit("Files Cancel did not produce two identical, fully on-screen frames in 20 seconds")

    # A blocked driver read must respect the same deadline as a moving or missing target.
    signal.signal(signal.SIGALRM, expired)
    signal.alarm(20)
    try:
        work, ui = ios_session()
        report = work / "evidence" / stem / "report.json"
        if not report.exists() or json.loads(report.read_text())["status"] != "passed":
            raise SystemExit(f"{stem} did not successfully open the Files picker")
        previous = None
        while True:
            tree = ui.call("tree.snapshot", {"format": "full", "force_refresh": True})
            matches = [n for n in tree["nodes"] if n.get("label") == "Cancel" and n.get("visible")]
            current = None
            if len(matches) == 1 and matches[0].get("enabled"):
                node = matches[0]
                bounds = node.get("bounds") or {}
                # AXe clips bounds to the viewport. A partly visible raw frame cannot qualify.
                if (bounds == node.get("raw_bounds") and bounds.get("width", 0) > 0
                        and bounds.get("height", 0) > 0):
                    current = (node["id"], bounds)
            if current is not None and current == previous:
                print(f"{stem}: Files Cancel frame stable across fresh reads: {current[1]}")
                return
            previous = current
            time.sleep(0.4)
    finally:
        signal.alarm(0)


def tag(value):
    return {"resource_id": value}


def on_screen(selector):
    return {**selector, "visible": True}


class LayoutReview:
    def __init__(self, target, layout):
        self.target = target
        self.sidebar = layout == "sidebar"
        self.ios_phone = target == "ios" and not self.sidebar
        self.locale = "en"
        self.steps = []
        self.files_resume_at = None
        self.strings = load_strings()

    def add(self, summary, action, expected, state="present"):
        step = {"summary": summary}
        if expected is not None:
            step["expect"] = {"element": {"selector": expected, "state": state}, "timeout_ms": 10000}
        if action is not None:
            step["action"] = action
        self.steps.append(step)

    def command(self, summary, command, params, expected):
        self.add(summary, {"command": command, "params": params}, expected)

    def tap(self, summary, selector, expected, state="present"):
        self.add(summary, {"selector": on_screen(selector)}, expected, state)

    def reveal(self, control):
        self.scroll_to("Scroll to " + control, tag(control))

    def scroll_to(self, summary, selector, **options):
        self.command(summary, "element.scroll_into_view", {"selector": selector, **options}, on_screen(selector))

    def open_and_cancel(self, name, control, field, cancel, parent, reveal_control=False):
        if reveal_control:
            self.reveal(control)
        self.tap("Open " + name, tag(control), tag(field))
        self.reveal(cancel)
        self.tap("Cancel " + name, tag(cancel), tag(parent))

    def native(self, key, resource):
        if self.ios_phone:
            role = "radio" if resource in ("nav.chat", "nav.threads", "nav.memory", "nav.machines", "nav.settings") else "button"
            return {"role": role, "label": self.strings[self.locale][key]}
        return tag(resource)

    def caption(self, key):
        return {"label" if self.target == "ios" else "text": self.strings[self.locale][key]}

    def tab(self, key, control, expected):
        if self.sidebar:
            self.reveal(control)
            self.tap("Navigate to " + key.removeprefix("tab_"), self.native(key, control), tag(expected))
        elif control == "nav.inbox":
            more = self.native("more_options", "shell.more")
            item = self.caption("tab_inbox") if self.target == "ios" else tag("nav.inbox")
            self.tap("Open the application menu", more, item)
            self.tap("Open Inbox", item, tag(expected))
        else:
            self.tap("Navigate to " + key.removeprefix("tab_"), self.native(key, control), tag(expected))

    def settings(self, bind_starting_labels=False):
        if self.sidebar:
            self.reveal("nav.settings")
            self.tap("Open Settings from the sidebar", tag("nav.settings"), tag("settings.group.models"))
        else:
            sel = self.native("tab_settings", "nav.settings")
            if bind_starting_labels and self.ios_phone:
                sel["label"] = {"input": "starting_settings"}
            self.tap("Open Settings", sel, tag("settings.group.models"))

    def open_settings_group(self, group_tag, expected_tag):
        self.reveal(group_tag)
        self.tap(f"Open {group_tag}", tag(group_tag), tag(expected_tag))

    def leave_settings_group(self):
        self.tap("Return to Settings root", self.native("back", "shell.back"), tag("settings.group.models"))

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
        elif self.ios_phone:
            self.add("Verify the restarted Chat workspace", None, tag("chat.root"))
        else:
            self.restart()
        self.settings(bind_starting_labels=self.ios_phone)
        self.open_settings_group("settings.group.appearance", "settings.lang.0")
        self.language(locale)
        if self.target == "android":
            self.appearance(dark)
        self.leave_settings_group()
        self.open_settings_group("settings.group.models", "settings.models")
        self.open_and_cancel("model setup", "settings.models", "model.provider", "model.cancel", "settings.root", False)
        self.leave_settings_group()
        self.open_settings_group("settings.group.privacy", "settings.backup")
        self.reveal("settings.applock")
        self.open_and_cancel("backup", "settings.backup", "settings.backup.passphrase", "settings.backup.close", "settings.root", True)
        self.leave_settings_group()
        self.open_settings_group("settings.group.diagnostics", "settings.diagnostics")
        self.reveal("settings.onboarding")
        self.tap("Resume the setup guide", tag("settings.onboarding"), tag("onboarding.root"))
        self.reveal("onboarding.skip")
        self.tap("Leave the guide", tag("onboarding.skip"), tag("settings.root"))
        self.leave_settings_group()
        self.tab("tab_home" if not self.sidebar else "tab_chat", "nav.chat", "chat.root")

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
            if self.sidebar:
                self.tap("Open the attachment menu", tag("chat.composer.attach"), tag("chat.attach.files"))
                self.tap("Open the system attachment picker", tag("chat.attach.files"), cancel)
                # On iPad the AX Cancel group spans the Files popover. Its center opens View Options.
                self.add("Dismiss the iPad Files popover with Escape",
                         {"command": "keyboard.press", "params": {"keys": ["escape"]}}, cancel, "absent")
                self.add("Verify the Files popover is gone", None, {"label": "dismiss popup"}, "absent")
                self.add("Return to the visible composer", None, on_screen(tag("chat.composer.input")))
            else:
                # UIKit can open Files before its Cancel node is published. The continuation's
                # prepare hook waits for that node and measures its frame before any tap.
                self.tap("Open the attachment menu", tag("chat.composer.attach"), tag("chat.attach.files"))
                self.tap("Open the system attachment picker", tag("chat.attach.files"), None)
                self.files_resume_at = len(self.steps)
                self.tap("Cancel file selection", cancel, cancel, "absent")
                self.steps[-1]["before"] = {
                    "element": {"selector": on_screen(cancel), "state": "present"}, "timeout_ms": 10000,
                }
                self.add("Return to the visible composer", None, on_screen(tag("chat.composer.input")))
        else:
            self.tap("Open the attachment menu", tag("chat.composer.attach"), tag("chat.attach.files"))
            self.tap("Open the system attachment picker", tag("chat.attach.files"), {"text": "kira-notes.md"})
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

        if not self.sidebar:
            self.tab("tab_chats", "nav.threads", "chats.directory.root")
        self.tab("tab_memory", "nav.memory", "memory.root")
        self.reveal("memory.filter.preferences")
        selected = tag("memory.filter.preferences")
        if self.target == "android":
            selected["properties"] = {"checked": True}
        self.tap("Filter saved preferences", tag("memory.filter.preferences"), selected)
        # The Forget control's accessibility label also contains the memory body.
        saved = {"label" if self.target == "ios" else "text": "Prefers concise technical answers with runnable Kotlin Multiplatform examples."}
        self.command("Read the matching saved memory", "element.scroll_into_view", {"selector": saved}, on_screen(saved))
        if not self.sidebar and self.target == "android" and scale > 1.0:
            self.command(
                "Reveal the top app bar on Memory",
                "element.scroll",
                {"selector": tag("memory.list"), "direction": "up", "distance": 0.6},
                on_screen(tag("shell.more")),
            )
        self.tab("tab_inbox", "nav.inbox", "inbox.root")
        self.tap("Open the reminder editor", tag("inbox.reminder.add"), tag("inbox.reminder.title"))
        self.type_text("inbox.reminder.title", "Layout review")
        self.command("Dismiss the reminder keyboard", "keyboard.dismiss", {}, tag("inbox.reminder.sheet"))
        self.reveal("inbox.reminder.cancel")
        self.tap("Discard the unscheduled reminder", tag("inbox.reminder.cancel"), tag("inbox.root"))
        if not self.sidebar:
            self.tap("Return from Inbox", self.native("back", "shell.back"), tag("memory.root"))

        self.tab("tab_workspaces" if not self.sidebar else "tab_machines", "nav.machines", "agents.tab.0")
        self.tap("Select T3 Workspaces", tag("agents.tab.0"), tag("machines.root"))
        if self.ios_phone and scale > 1.0:
            # The floating bar can cover the raw activity button while AX still reports it visible.
            self.scroll_to("Bring the Active threads section into view", self.caption("active_threads"))
            self.scroll_to(
                "Scroll past the raw activity button",
                {"label": "Cross-platform UI regression suite"},
                step_distance=0.3,
            )
        if not self.sidebar and self.target == "android" and scale > 1.0:
            self.reveal("machines.thread.raw.thr-ui-polish")
            self.command(
                "Center raw activity button above gesture bar",
                "element.scroll",
                {"selector": tag("machines.root"), "direction": "down", "distance": 0.35},
                on_screen(tag("machines.thread.raw.thr-ui-polish")),
            )
            self.open_and_cancel("raw thread activity", "machines.thread.raw.thr-ui-polish", "machines.raw.sheet", "machines.raw.close", "machines.root", False)
        else:
            self.open_and_cancel("raw thread activity", "machines.thread.raw.thr-ui-polish", "machines.raw.sheet", "machines.raw.close", "machines.root", True)
        if self.ios_phone and scale > 1.0:
            self.reveal("machines.add")
            # The leading edge of Pair Device can be visible behind the tab strip after closing activity.
            self.command("Scroll the Workspaces header fully into view", "element.scroll",
                         {"selector": tag("machines.root"), "direction": "up", "distance": 0.6},
                         on_screen(tag("machines.add")))
        self.reveal("machines.add")
        self.tap("Open Connect Workspace chooser", tag("machines.add"), tag("machines.add_t3"))
        self.open_and_cancel("machine pairing", "machines.add_t3", "machines.pair.name", "machines.pair.cancel", "machines.root", False)
        self.tap("Select MCP Tools", tag("agents.tab.1"), tag("mcp.root"))
        self.open_and_cancel("MCP server setup", "mcp.add", "mcp.add.address", "mcp.add.cancel", "mcp.root", True)
        self.tap("Restore the Workspaces tab", tag("agents.tab.0"), tag("machines.root"))
        self.tab("tab_home" if not self.sidebar else "tab_chat", "nav.chat", "chat.root")

        if locale != "en" or (self.target == "android" and not dark):
            self.settings()
            self.open_settings_group("settings.group.appearance", "settings.lang.0")
            if self.target == "android" and not dark:
                self.appearance(True)
            if locale != "en":
                self.language("en")
            self.restart()
        if self.target == "android" and scale != 1.0:
            self.configure(1.0)
        return {"version": 1, "target": self.target, "inputs": list(MENU_INPUTS) if self.ios_phone else [], "steps": self.steps}


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    mode = parser.add_mutually_exclusive_group(required=True)
    mode.add_argument("--target", choices=("android", "ios"))
    mode.add_argument("--prepare-ios", metavar="STEM")
    mode.add_argument("--wait-for-files", metavar="STEM")
    parser.add_argument("--output", type=Path)
    parser.add_argument("--locale", choices=("en", "ar", "both"))
    parser.add_argument("--layout", choices=("phone", "sidebar"), default="phone")
    args = parser.parse_args()
    if args.prepare_ios is not None:
        prepare_ios(args.prepare_ios)
        return
    if args.wait_for_files is not None:
        wait_for_files(args.wait_for_files)
        return
    if args.output is None or args.locale is None:
        parser.error("--target requires --output and --locale")
    args.output.mkdir(parents=True, exist_ok=True)
    locales = ("en", "ar") if args.locale == "both" else (args.locale,)
    for locale in locales:
        stem = f"layout-{locale}" if args.locale == "both" else "layout"
        for scale in (1.0, 1.5, 2.0):
            review = LayoutReview(args.target, args.layout)
            workflow = review.build(scale, locale)
            flows = {"": workflow}
            if review.files_resume_at is not None:
                steps = workflow["steps"]
                flows[""] = {**workflow, "steps": steps[:review.files_resume_at]}
                flows["_resume"] = {**workflow, "steps": steps[review.files_resume_at:], "inputs": []}
            for suffix, flow in flows.items():
                output = args.output / f"{stem}-{int(scale * 100)}{suffix}.yaml"
                output.write_text(json.dumps(flow, indent=2, ensure_ascii=False) + "\n", encoding="utf-8")


if __name__ == "__main__":
    main()

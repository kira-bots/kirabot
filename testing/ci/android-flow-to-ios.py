#!/usr/bin/env python3
"""Draft an iOS flow from an Android one, using the conventions of the hand-written iOS flows. Prints notes for steps
that need a human decision (Android back key, checked properties). Usage: to_ios.py android.yaml ios.yaml"""
import copy
import json
import sys

LABEL_FOR = {
    "menu.new-chat": {"role": "button", "label": "New chat", "index": 0},
    "nav.settings": {"label": "Settings"},
    "model.provider.compatible": {"label": "OpenAI-compatible"},
}
EXPECT_LABEL_FOR = {
    "menu.new-chat": {"label": "New chat"},
    "nav.settings": {"label": "Settings"},
    "model.provider.compatible": {"label": "OpenAI-compatible"},
}
notes = []
# Fields that open holding text; Android's replace clears them, iOS native typing would append.
PREFILLED = {"chat.actions.title", "chat.message.edit_input"}


def fix_selector(sel, where, for_expect=False):
    if not isinstance(sel, dict):
        return sel
    sel = dict(sel)
    rid = sel.get("resource_id")
    tabs = {"nav.chat": "Chats", "nav.memory": "Memory", "nav.machines": "Agents", "nav.inbox": "Inbox"}
    if rid in tabs:
        del sel["resource_id"]
        return {**sel, "role": "radio", "label": tabs[rid]}
    table = EXPECT_LABEL_FOR if for_expect else LABEL_FOR
    if rid in table:
        return dict(table[rid])
    if "text" in sel:
        sel["text_contains"] = sel.pop("text")
    if "properties" in sel:
        notes.append(f"{where}: properties {sel['properties']} kept; check that iOS exposes them")
    for k in ("within", "has_child"):
        if k in sel:
            sel[k] = fix_selector(sel[k], where)
    return sel


def convert(steps):
    out = []
    prev_menu = False
    for i, s in enumerate(steps):
        s = copy.deepcopy(s)
        a = s.get("action") or {}
        summary = s.get("summary", "")
        if prev_menu and a.get("command") == "screenshot.capture" and "menu" in summary.lower():
            prev_menu = False
            continue  # iOS menus are native and open at once
        prev_menu = a.get("selector", {}).get("resource_id") in ("shell.more", "chat.space") if isinstance(a.get("selector"), dict) else False
        if "selector" in a:
            a["selector"] = fix_selector(a["selector"], f"step {i}")
        params = a.get("params") or {}
        if "selector" in params:
            params["selector"] = fix_selector(params["selector"], f"step {i}")
        if a.get("command") == "text.insert":
            params["replace"] = False
            params["method"] = "native"
            rid = params.get("selector", {}).get("resource_id")
            if rid in PREFILLED:
                out.append({"summary": "Clear the field: it opens holding the current text.",
                            "action": {"command": "text.clear", "params": {"selector": dict(params["selector"])}},
                            "expect": {"element": {"selector": {"resource_id": rid, "text_contains": params["text"]}, "state": "absent"}, "timeout_ms": 5000}})
                s.setdefault("expect", {"element": {"selector": {"resource_id": rid, "text_contains": params["text"]}, "state": "present"}, "timeout_ms": 5000})
        if a.get("command") == "keyboard.press" and steps[i + 1].get("action", {}).get("command") == "app.restart":
            notes.append(f"step {i}: dropped keyboard.press ({summary}); the next step restarts the app")
            continue
        if a.get("command") == "keyboard.press":
            notes.append(f"step {i}: keyboard.press {params} ({summary}) has no iOS equivalent")
        for key in ("expect", "before"):
            el = (s.get(key) or {}).get("element")
            if el and "selector" in el:
                el["selector"] = fix_selector(el["selector"], f"step {i} {key}", for_expect=True)
        out.append(s)
    return out


if __name__ == "__main__":
    src, dst = sys.argv[1], sys.argv[2]
    data = json.load(open(src, encoding="utf-8"))
    data["target"] = "ios"
    data["steps"] = convert(data["steps"])
    with open(dst, "w", encoding="utf-8") as f:
        json.dump(data, f, ensure_ascii=False, indent=2)
        f.write("\n")
    print(f"{dst}: {len(data['steps'])} steps")
    for n in notes:
        print("  NOTE", n)

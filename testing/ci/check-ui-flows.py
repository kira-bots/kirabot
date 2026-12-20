#!/usr/bin/env python3
"""Static check of testing/ui-workflows/*/*.yaml against the ui-test-actions v4.4.4 replay schema.

ui-test-actions validates a workflow only when the UI job runs it, so a schema mistake costs a full emulator or
simulator run. This mirrors the rules of the pinned release (workflow.py and explore.py at a03b5390; the replay schema is
unchanged since v4.4.0):

- The top level holds only `version` (1), `steps`, `target`, `inputs` and `blocks` (workflow.py expand_steps; a
  `description` key made v4.5.1 refuse theme.yaml before its first step in ui 46808354588).
- Step fields are limited to the replay set.
- `before`/`expect` hold `element` (`selector` + `state` of present/absent only) and/or `pixel`, plus
  `timeout_ms` in 100..10000. Richer states (selected, checked, ...) are selector `properties` or an
  `element.assert` command, not expectation states.
- A step without an action needs an expectation.
- `element.wait` command timeouts are 100..30000.
- On iOS, `text.insert` must type natively (`method: native`, no `replace`). Otherwise AXe pastes with Cmd+A and
  Cmd+V, which doesn't reach Compose text fields, and the step still reports success.
- A replayed selector click needs exactly one match unless it gives `index` (honoured since v4.4.0,
  ui-test-actions#39). Replay refuses `element.click` commands; use a selector click or
  `element.perform_action` with `action: click`.
- Replay also refuses `ui.settle` ("This command cannot be replayed directly", run 46413936084); wait for a
  stable screen with `screenshot.capture` and `wait_stable_ms` instead.

Run with --self-test to check the checker.
"""
import json
import re
import sys
from pathlib import Path

STEP_FIELDS = {"summary", "action", "before", "expect", "save_as", "display", "ms",
               "timestamp_utc", "request_id", "duration_ms", "snapshot_id"}
ASSERTION_FIELDS = {"element", "pixel", "timeout_ms"}
ELEMENT_STATES = {"present", "absent"}
ACTION_FIELDS = {"selector", "command", "params", "legacy"}
SELECTOR_KEYS = {"id", "role", "name", "name_contains", "text", "text_contains", "label", "label_contains",
                 "value", "value_contains", "resource_id", "accessibility_id", "window_id", "owner_app",
                 "enabled", "visible", "index", "properties", "within", "has_child"}
PROPERTY_FLAGS = {"focused", "selected", "checked", "editable", "checkable", "clickable",
                  "scrollable", "password", "adjustable", "expanded", "modal"}
TOP_LEVEL_FIELDS = {"version", "steps", "target", "inputs", "blocks"}
MAX_STEPS = 240  # INPUT_LIMIT in ui-test-actions interaction_trace.py / workflow.py expand_steps.
TARGETS = {"android", "ios", "macos", "windows", "linux"}
NOT_REPLAYABLE = {
    "element.click": "use a selector click or element.perform_action with action click",
    "ui.settle": "wait with screenshot.capture and wait_stable_ms",
}

# The commands workflow replay accepts: RECORDABLE in ui-test-actions v4.5.1 interaction_trace.py, less element.click.
# Anything else fails with "This command cannot be replayed directly" before step 1 (app.permission.set, run
# 46682441106); run such device steps from the workflow, e.g. with the observer's --prepare hook.
REPLAYABLE = frozenset({
    "pointer.move", "pointer.click", "pointer.double_tap", "pointer.long_press",
    "pointer.drag", "pointer.swipe", "pointer.scroll", "pointer.pinch", "pointer.gesture",
    "keyboard.press", "keyboard.dismiss",
    "text.insert", "text.replace", "text.clear", "clipboard.set",
    "element.toggle", "element.adjust", "element.set_value",
    "element.focus", "element.perform_action", "element.assert", "element.wait",
    "element.scroll", "element.scroll_into_view", "element.scroll_to_start",
    "element.scroll_to_end", "element.drag",
    "alert.accept", "alert.deny", "alert.dismiss",
    "ui.target", "screenshot.capture",
    "visual.sample", "visual.wait",
    "app.launch", "app.close", "app.restart", "app.background", "app.foreground",
    "app.suspend", "app.resume", "app.terminate", "app.kill", "app.wait_ready",
    "device.rotate", "device.orientation", "device.configure",
})


def selector_errors(sel, where, depth=2):
    if not isinstance(sel, dict) or not sel:
        return [f"{where}: selector must be a non-empty object"]
    errors = [f"{where}: unknown selector key '{k}'" for k in sel if k not in SELECTOR_KEYS]
    for k in ("within", "has_child"):
        if k in sel:
            if depth == 0:
                errors.append(f"{where}: '{k}' nested too deep")
            else:
                errors += selector_errors(sel[k], f"{where}.{k}", depth - 1)
    props = sel.get("properties")
    if props is not None:
        if not isinstance(props, dict):
            errors.append(f"{where}: properties must be an object")
        else:
            errors += [f"{where}: unknown property flag '{k}'" for k in props if k not in PROPERTY_FLAGS]
            errors += [f"{where}: property '{k}' must be boolean" for k, v in props.items() if not isinstance(v, bool)]
    for k in ("enabled", "visible"):
        if k in sel and not isinstance(sel[k], bool):
            errors.append(f"{where}: '{k}' must be boolean")
    return errors


def assertion_errors(a, where):
    if not isinstance(a, dict):
        return [f"{where}: must be an object"]
    errors = [f"{where}: unknown field '{k}'" for k in a if k not in ASSERTION_FIELDS]
    t = a.get("timeout_ms")
    if t is not None and (not isinstance(t, int) or not 100 <= t <= 10000):
        errors.append(f"{where}.timeout_ms: {t} is out of range (100..10000); use an element.wait action for longer waits")
    el = a.get("element")
    if el is not None:
        if set(el) - {"selector", "state"} or "selector" not in el or "state" not in el:
            errors.append(f"{where}.element: needs exactly selector and state")
        if el.get("state") not in ELEMENT_STATES:
            errors.append(f"{where}.element.state: '{el.get('state')}' is not allowed (present/absent only); "
                          "use selector properties for selected/checked")
        errors += selector_errors(el.get("selector"), f"{where}.element.selector")
    if "element" not in a and "pixel" not in a:
        errors.append(f"{where}: needs element or pixel")
    return errors


def flow_errors(flow, name):
    errors = []
    if not isinstance(flow, dict) or not isinstance(flow.get("steps"), list) or not flow["steps"]:
        return [f"{name}: needs a non-empty steps list"]
    if len(flow["steps"]) > MAX_STEPS:
        errors.append(f"{name}: has {len(flow['steps'])} steps, exceeding ui-test-actions INPUT_LIMIT ({MAX_STEPS})")
    if flow.get("version") != 1:
        errors.append(f"{name}: version must be 1")
    errors += [f"{name}: unknown top-level field '{k}'" for k in flow if k not in TOP_LEVEL_FIELDS]
    if flow.get("target") not in TARGETS:
        errors.append(f"{name}: unknown target {flow.get('target')!r}")
    for i, step in enumerate(flow["steps"], 1):
        where = f"{name} step {i}"
        if not isinstance(step, dict):
            errors.append(f"{where}: must be an object")
            continue
        errors += [f"{where}: unknown field '{k}'" for k in step if k not in STEP_FIELDS]
        if isinstance(step.get("summary"), str) and len(step["summary"]) > 300:
            errors.append(f"{where}: summary longer than 300 characters")
        for field in ("before", "expect"):
            if field in step:
                errors += assertion_errors(step[field], f"{where}.{field}")
        action = step.get("action")
        if action is None:
            if "expect" not in step:
                errors.append(f"{where}: an assertion-only step needs expect")
            continue
        if not isinstance(action, dict) or set(action) - ACTION_FIELDS:
            errors.append(f"{where}.action: unknown fields")
            continue
        if "selector" in action and set(action) == {"selector"}:
            errors += selector_errors(action["selector"], f"{where}.action.selector")
            index = action["selector"].get("index")
            if index is not None and (not isinstance(index, int) or isinstance(index, bool) or index < 0):
                errors.append(f"{where}.action.selector: 'index' must be a non-negative integer")
        elif "command" in action:
            params = action.get("params", {})
            for key in ("selector", "container_selector"):
                if key in params:
                    errors += selector_errors(params[key], f"{where}.action.params.{key}")
            if (action["command"] == "text.insert" and flow.get("target") == "ios"
                    and (params.get("replace") or params.get("method") != "native")):
                errors.append(f"{where}: on iOS use text.insert with method native and no replace; "
                              "the clipboard paste doesn't reach Compose fields")
            if action["command"] in NOT_REPLAYABLE:
                errors.append(f"{where}: replay refuses {action['command']} commands; {NOT_REPLAYABLE[action['command']]}")
            elif action["command"] not in REPLAYABLE:
                errors.append(f"{where}: replay refuses {action['command']} commands; run it from the workflow instead")
            if action["command"] == "element.wait":
                t = params.get("timeout_ms")
                if t is not None and not (isinstance(t, int) and 100 <= t <= 30000):
                    errors.append(f"{where}: element.wait timeout_ms {t} out of range (100..30000)")
        elif "legacy" not in action:
            errors.append(f"{where}.action: needs selector, command or legacy")
    return errors


def text_field_tag_errors(source, where):
    """A KiraTextField's test tag belongs on `inputModifier`, the editable node. On `modifier` it tags a wrapper:
    typing read-back and text checks cannot see the field's value (live Android run 46942372579, `space.new.name`)."""
    errors = []
    for match in re.finditer(r"\bKiraTextField\(", source):
        depth, i = 0, match.end() - 1
        while i < len(source):
            depth += {"(": 1, ")": -1}.get(source[i], 0)
            if depth == 0:
                break
            i += 1
        # Only the call's own arguments: split at commas outside any nested (), {} or [] (a trailing button's
        # modifier inside a lambda is not the field's).
        args, nest, start = [], 0, match.end()
        for j in range(match.end(), i):
            c = source[j]
            nest += 1 if c in "({[" else -1 if c in ")}]" else 0
            if c == "," and nest == 0:
                args.append(source[start:j])
                start = j + 1
        args.append(source[start:i])
        for arg in args:
            found = re.fullmatch(r"\s*modifier\s*=\s*Modifier.*?\.testTag\(\"([^\"]+)\"\).*", arg, re.S)
            if found:
                line = source.count("\n", 0, match.start()) + 1
                errors.append(f"{where}:{line}: KiraTextField tag {found[1]!r} is on modifier; put it on inputModifier")
    return errors


def self_test():
    good = {"version": 1, "target": "android", "steps": [
        {"summary": "ok", "expect": {"element": {"selector": {"resource_id": "a", "properties": {"checked": True}}, "state": "present"}, "timeout_ms": 10000}},
        {"action": {"command": "element.wait", "params": {"selector": {"label": "x"}, "state": "present", "timeout_ms": 25000}},
         "expect": {"element": {"selector": {"label": "x"}, "state": "present"}, "timeout_ms": 10000}},
        {"action": {"selector": {"label_contains": "y", "within": {"resource_id": "z"}}}},
        {"action": {"selector": {"label": "Set up provider", "index": 0}}},
    ]}
    assert flow_errors(good, "good") == [], flow_errors(good, "good")
    bad = {"version": 1, "target": "android", "description": "notes", "steps": [
        {"expect": {"element": {"selector": {"resource_id": "a"}, "state": "selected"}, "timeout_ms": 15000}},
        {"summary": "no expect"},
        {"action": {"selector": {"color": "red"}}},
        {"action": {"selector": {"label": "Set up", "index": -1}}},
        {"action": {"command": "element.click", "params": {"selector": {"label": "Set up", "index": 0}}}},
        {"action": {"command": "ui.settle", "params": {"mode": "fast"}}},
        {"action": {"command": "app.permission.set", "params": {"id": "x", "permission": "notifications", "state": "denied"}}},
    ]}
    errs = flow_errors(bad, "bad")
    assert any("version must be 1" in e for e in flow_errors({"target": "ios", "steps": good["steps"]}, "v")), "missing version"
    too_long = {"version": 1, "target": "ios", "steps": [good["steps"][0]] * (MAX_STEPS + 1)}
    assert any(f"INPUT_LIMIT ({MAX_STEPS})" in e for e in flow_errors(too_long, "long")), "step limit"
    ios = {"version": 1, "target": "ios", "steps": [{"action": {"command": "text.insert", "params": {"text": "x", "replace": True}}}]}
    assert any("method native" in e for e in flow_errors(ios, "ios")), flow_errors(ios, "ios")
    ios["steps"][0]["action"]["params"] = {"text": "x", "method": "native"}
    assert flow_errors(ios, "ios") == [], flow_errors(ios, "ios")
    for needle in ("state: 'selected'", "out of range (100..10000)", "assertion-only", "unknown selector key 'color'", "non-negative integer", "replay refuses element.click", "replay refuses ui.settle", "replay refuses app.permission.set", "unknown top-level field 'description'"):
        assert any(needle in e for e in errs), (needle, errs)
    wrapped = 'KiraTextField(\n value = v,\n modifier = Modifier.fillMaxWidth().testTag("space.new.name"),\n)'
    assert text_field_tag_errors(wrapped, "x.kt") == ["x.kt:1: KiraTextField tag 'space.new.name' is on modifier; put it on inputModifier"]
    inner = 'KiraTextField(\n value = f(a),\n modifier = Modifier.fillMaxWidth(),\n inputModifier = Modifier.testTag("space.new.name"),\n)'
    assert text_field_tag_errors(inner, "x.kt") == []
    nested = 'KiraTextField(\n trailingAction = { Button(modifier = Modifier.testTag("search.clear")) },\n inputModifier = Modifier.testTag("q"),\n)'
    assert text_field_tag_errors(nested, "x.kt") == [], text_field_tag_errors(nested, "x.kt")
    print("check-ui-flows self-test passed")


def main():
    if "--self-test" in sys.argv:
        self_test()
        return 0
    root = Path(__file__).resolve().parents[2] / "testing" / "ui-workflows"
    errors, count = [], 0
    for path in sorted(root.glob("*/*.yaml")):
        count += 1
        rel = path.relative_to(root)
        try:
            flow = json.loads(path.read_text(encoding="utf-8"))
        except json.JSONDecodeError as e:
            errors.append(f"{rel}: not JSON-compatible YAML ({e})")
            continue
        if flow.get("target") and flow["target"] != path.parent.name:
            errors.append(f"{rel}: target {flow['target']!r} does not match its folder")
        errors += flow_errors(flow, str(rel))
    repo = Path(__file__).resolve().parents[2]
    for source in sorted(list((repo / "ui").rglob("*.kt")) + list((repo / "app").rglob("*.kt"))):
        if "/build/" not in source.as_posix() and "KiraTextField(" in (text := source.read_text(encoding="utf-8")):
            errors += text_field_tag_errors(text, str(source.relative_to(repo)))
    for e in errors:
        print(f"::error::{e}")
    print(f"Checked {count} UI flows: {len(errors)} problem(s).")
    return 1 if errors else 0


if __name__ == "__main__":
    sys.exit(main())

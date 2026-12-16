#!/usr/bin/env python3
"""Workflow policy check (T-R1-CI-01, AT-CI-01 policy part, Issue #3).

Rules:
  1. No workflow uses the `pull_request_target` trigger.
  2. Every `uses:` is a local action or pinned to a full 40-character commit SHA (docker images by digest).
  3. Every workflow declares top-level `permissions:`.
  4. Workflows triggered by `pull_request` or `merge_group` reference no secrets other than GITHUB_TOKEN.
  5. Workflows triggered by `workflow_run` must never check out `workflow_run.head_sha` or `workflow_run.head_branch`.
  6. Writable cache actions (`actions/cache@` or `actions/cache/save@`) in workflows reachable from
     `pull_request`, `merge_group`, or `workflow_run` must be guarded by an `if:` restricting writes to
     `github.event_name == 'push'` on `refs/heads/main`.
  7. Every workflow job runs exclusively on Linux runners (`ubuntu-*`); `macos-*` and `windows-*` runners are prohibited.

Standard library only, so it runs before any setup step. `--self-test` checks the rules against known cases.
"""
import pathlib
import re
import sys

USES = re.compile(r"^\s*(?:-\s*)?uses:\s*['\"]?([^'\"\s#]+)", re.M)
PINNED = re.compile(r"^[\w.-]+/[\w./-]+@[0-9a-f]{40}$")
SECRET = re.compile(r"secrets\.([A-Za-z_][A-Za-z0-9_]*)")
WORKFLOW_RUN_HEAD_REF = re.compile(r"workflow_run\.head_(?:sha|branch)")
WRITABLE_CACHE_USE = re.compile(r"^actions/cache(?:/save)?@")
DISALLOWED_RUNNER = re.compile(r"^\s*runs-on:\s*['\"]?(macos-|windows-)", re.M)
STEP_SPLIT = re.compile(r"(?m)^(\s*)-\s+")


def triggers(text: str) -> set[str]:
    found = set()
    m = re.search(r"^on:\s*(.*)$", text, re.M)
    if not m:
        return found
    inline = m.group(1).strip()
    if inline:
        found.update(re.findall(r"[a-z_]+", inline))
    lines = text[m.end():].splitlines()
    for line in lines:
        if line and not line[0].isspace():
            break
        key = re.match(r"^  ([a-z_]+):", line)
        if key:
            found.add(key.group(1))
    return found


def iter_steps(text: str) -> list[str]:
    """Splits YAML step blocks roughly by `- ` list entries under `steps:`."""
    blocks: list[str] = []
    lines = text.splitlines()
    in_steps = False
    steps_indent = 0
    current: list[str] = []
    for line in lines:
        stripped = line.lstrip(" ")
        indent = len(line) - len(stripped)
        if stripped.startswith("steps:"):
            if current:
                blocks.append("\n".join(current))
                current = []
            in_steps = True
            steps_indent = indent
            continue
        if in_steps:
            if stripped and not stripped.startswith("#") and indent <= steps_indent:
                if current:
                    blocks.append("\n".join(current))
                    current = []
                in_steps = False
                continue
            if stripped.startswith("- "):
                if current:
                    blocks.append("\n".join(current))
                current = [line]
            elif current:
                current.append(line)
    if current:
        blocks.append("\n".join(current))
    return blocks


def has_main_push_guard(step_block: str) -> bool:
    m = re.search(r"^\s*(?:-\s*)?if:\s*(.+)$", step_block, re.M)
    if not m:
        return False
    cond = m.group(1)
    if "!(" in cond or "!=" in cond:
        return False
    return ("github.event_name == 'push'" in cond or 'github.event_name == "push"' in cond) and (
        "refs/heads/main" in cond
    )


def check(name: str, text: str) -> list[str]:
    problems = []
    on = triggers(text)
    if "pull_request_target" in on or re.search(r"\bpull_request_target\b", text):
        problems.append(f"{name}: pull_request_target is not allowed")
    for ref in USES.findall(text):
        if ref.startswith("./"):
            continue
        if ref.startswith("docker://"):
            if "@sha256:" not in ref:
                problems.append(f"{name}: docker image not pinned by digest: {ref}")
            continue
        if not PINNED.match(ref):
            problems.append(f"{name}: action not pinned to a commit SHA: {ref}")
    if not re.search(r"^permissions:", text, re.M):
        problems.append(f"{name}: missing top-level permissions")
    if on & {"pull_request", "merge_group"}:
        for secret in sorted(set(SECRET.findall(text)) - {"GITHUB_TOKEN"}):
            problems.append(f"{name}: PR-triggered workflow references secrets.{secret}")
    if "workflow_run" in on and WORKFLOW_RUN_HEAD_REF.search(text):
        problems.append(f"{name}: workflow_run checks out untrusted workflow_run.head_sha/head_branch (pwn-request)")
    if on & {"pull_request", "merge_group", "workflow_run"}:
        for block in iter_steps(text):
            for ref in USES.findall(block):
                if WRITABLE_CACHE_USE.match(ref) and not has_main_push_guard(block):
                    problems.append(f"{name}: unguarded writable cache step ({ref}) reachable from PR/fork event")
    if DISALLOWED_RUNNER.search(text):
        problems.append(f"{name}: non-Linux runner is prohibited (use ubuntu-24.04 with darwinkit/ui-test-actions)")
    return problems


def self_test() -> None:
    sha = "a" * 40
    good = (
        "on:\n  push:\n    branches: [main]\n  pull_request:\n"
        "permissions:\n  contents: read\njobs:\n  a:\n    steps:\n"
        f"      - uses: actions/checkout@{sha}\n"
        "      - if: ${{ github.event_name == 'push' && github.ref == 'refs/heads/main' }}\n"
        f"        uses: actions/cache@{sha}\n"
        "      - if: ${{ !(github.event_name == 'push' && github.ref == 'refs/heads/main') }}\n"
        f"        uses: actions/cache/restore@{sha}\n"
    )
    assert check("good", good) == [], check("good", good)
    cases = {
        "on: [pull_request_target]\npermissions: {}\n": "pull_request_target",
        "on:\n  push:\npermissions: {}\njobs:\n  a:\n    steps:\n      - uses: actions/checkout@v4\n": "not pinned",
        "on:\n  push:\njobs: {}\n": "permissions",
        "on:\n  pull_request:\npermissions: {}\nenv:\n  K: ${{ secrets.OPENAI_KEY }}\n": "secrets.OPENAI_KEY",
        "on:\n  push:\npermissions: {}\njobs:\n  a:\n    steps:\n      - uses: docker://alpine:3\n": "digest",
        (
            "on:\n  workflow_run:\n    workflows: [compile-check]\n    types: [completed]\n"
            "permissions:\n  contents: read\njobs:\n  a:\n    steps:\n"
            f"      - uses: actions/checkout@{sha}\n        with:\n          ref: ${{{{ github.event.workflow_run.head_sha }}}}\n"
        ): "workflow_run",
        (
            "on:\n  pull_request:\npermissions:\n  contents: read\njobs:\n  a:\n    steps:\n"
            f"      - uses: actions/cache@{sha}\n        with:\n          path: ~/.konan\n"
        ): "unguarded writable cache",
    }
    for text, expected in cases.items():
        problems = check("case", text)
        assert any(expected in p for p in problems), (expected, problems)
    print("check_workflows self-test passed")


def main() -> int:
    if "--self-test" in sys.argv:
        self_test()
        return 0
    root = pathlib.Path(__file__).resolve().parents[2]
    files = sorted((root / ".github" / "workflows").glob("*.y*ml"))
    problems = [p for f in files for p in check(f.name, f.read_text())]
    for p in problems:
        print(p)
    print(f"checked {len(files)} workflows, {len(problems)} problems")
    return 1 if problems else 0


if __name__ == "__main__":
    sys.exit(main())

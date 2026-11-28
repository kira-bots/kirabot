#!/usr/bin/env python3
"""Workflow policy check (T-R1-CI-01, AT-CI-01 policy part).

Rules:
  1. No workflow uses the `pull_request_target` trigger.
  2. Every `uses:` is a local action or pinned to a full 40-character commit SHA (docker images by digest).
  3. Every workflow declares top-level `permissions:`.
  4. Workflows triggered by `pull_request` or `merge_group` reference no secrets other than GITHUB_TOKEN.

Standard library only, so it runs before any setup step. `--self-test` checks the rules against known cases.
"""
import pathlib
import re
import sys

USES = re.compile(r"^\s*(?:-\s*)?uses:\s*['\"]?([^'\"\s#]+)", re.M)
PINNED = re.compile(r"^[\w.-]+/[\w./-]+@[0-9a-f]{40}$")
SECRET = re.compile(r"secrets\.([A-Za-z_][A-Za-z0-9_]*)")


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
    return problems


def self_test() -> None:
    good = "on:\n  pull_request:\npermissions:\n  contents: read\njobs:\n  a:\n    steps:\n      - uses: actions/checkout@" + "a" * 40 + "\n"
    assert check("good", good) == [], check("good", good)
    cases = {
        "on: [pull_request_target]\npermissions: {}\n": "pull_request_target",
        "on:\n  push:\npermissions: {}\njobs:\n  a:\n    steps:\n      - uses: actions/checkout@v4\n": "not pinned",
        "on:\n  push:\njobs: {}\n": "permissions",
        "on:\n  pull_request:\npermissions: {}\nenv:\n  K: ${{ secrets.OPENAI_KEY }}\n": "secrets.OPENAI_KEY",
        "on:\n  push:\npermissions: {}\njobs:\n  a:\n    steps:\n      - uses: docker://alpine:3\n": "digest",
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

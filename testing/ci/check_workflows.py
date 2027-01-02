#!/usr/bin/env python3
"""Workflow policy check (T-R1-CI-01, AT-CI-01 policy part, Issue #3).

Rules:
  1. No workflow uses the `pull_request_target` trigger.
  2. Every `uses:` is a local action or pinned to a full 40-character commit SHA (docker images by digest).
  3. Every workflow declares top-level `permissions:`.
  4. Workflows triggered by `pull_request` or `merge_group` reference no secrets other than GITHUB_TOKEN,
     and must not request write `permissions:` (top-level or job-level).
  5. Workflows triggered by `workflow_run` must never check out `workflow_run.head_sha` or `workflow_run.head_branch`.
  6. Writable cache actions (`actions/cache@` or `actions/cache/save@`) in workflows reachable from
     `pull_request`, `merge_group`, or `workflow_run` must be guarded by an `if:` restricting writes to
     `github.event_name == 'push'` on `refs/heads/main`.
     `gradle/actions/setup-gradle@` in such workflows must set `cache-read-only:` (either `true` or guarded so
     cache writes are restricted to `refs/heads/main`).
  7. Every workflow job runs exclusively on the allowlisted runner (`ubuntu-24.04`).
  8. Every `actions/checkout@` step sets `persist-credentials: false`.
  9. `UI_HARNESS_REF` and `DARWINKIT_REF` must be 40-char commit SHAs matching every `uses:` for
     `ui-test-actions/ui-test-actions@` / `ios-linux/darwinkit/...@` within each workflow and across all workflows.

Standard library only, so it runs before any setup step. `--self-test` checks the rules against known cases.
"""
import pathlib
import re
import sys

USES = re.compile(r"^\s*(?:-\s*)?uses:\s*['\"]?([^'\"\s#]+)", re.M)
PINNED = re.compile(r"^[\w.-]+/[\w./-]+@[0-9a-f]{40}$")
SHA40 = re.compile(r"^[0-9a-f]{40}$")
SECRET = re.compile(r"secrets(?:\.([A-Za-z_][A-Za-z0-9_]*)|\[['\"]([A-Za-z_][A-Za-z0-9_]*)['\"]\])")
SECRETS_INHERIT = re.compile(r"^\s*secrets:\s*['\"]?inherit['\"]?\s*(?:#.*)?$", re.M)
WORKFLOW_RUN_HEAD_REF = re.compile(r"workflow_run\.head_(?:sha|branch)")
WRITABLE_CACHE_USE = re.compile(r"^actions/cache(?:/save)?@")
SETUP_GRADLE_USE = re.compile(r"^gradle/actions/setup-gradle@")
CHECKOUT_USE = re.compile(r"^actions/checkout@")
RUNS_ON = re.compile(r"^\s*runs-on:\s*([^\n#]+)", re.M)
ALLOWED_RUNNERS = {"ubuntu-24.04"}
UI_HARNESS_ENV = re.compile(r"^\s*UI_HARNESS_REF:\s*['\"]?([^'\"\s#]+)", re.M)
DARWINKIT_ENV = re.compile(r"^\s*DARWINKIT_REF:\s*['\"]?([^'\"\s#]+)", re.M)
UI_HARNESS_USE = re.compile(r"^ui-test-actions/ui-test-actions@([0-9a-f]{40})$")
DARWINKIT_USE = re.compile(r"^ios-linux/darwinkit(?:/[\w./-]+)?@([0-9a-f]{40})$")


def triggers(text: str) -> set[str]:
    found = set()
    m = re.search(r"^on:\s*(.*)$", text, re.M)
    if not m:
        return found
    inline = m.group(1).split("#", 1)[0].strip()
    if inline:
        found.update(re.findall(r"[a-z_]+", inline))
    lines = text[m.end():].splitlines()
    block_indent: int | None = None
    for line in lines:
        raw = line.split("#", 1)[0]
        if not raw.strip():
            continue
        if not raw[0].isspace():
            break
        stripped = raw.lstrip(" ")
        indent = len(raw) - len(stripped)
        if block_indent is None:
            block_indent = indent
        if indent == block_indent:
            key = re.match(r"^(?:-\s+)?([a-z_]+)(?::|\s*$)", stripped)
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
    cond = m.group(1).split("#", 1)[0].strip()
    if "!(" in cond or "!=" in cond or "||" in cond:
        return False
    return ("github.event_name == 'push'" in cond or 'github.event_name == "push"' in cond) and (
        "refs/heads/main" in cond
    )


SAFE_GRADLE_CACHE_READONLY_PATTERNS = (
    re.compile(r"^!\(\s*github\.event_name\s*==\s*['\"]push['\"]\s*&&\s*github\.ref\s*==\s*['\"]refs/heads/main['\"]\s*\)$"),
    re.compile(r"^!\(\s*github\.ref\s*==\s*['\"]refs/heads/main['\"]\s*&&\s*github\.event_name\s*==\s*['\"]push['\"]\s*\)$"),
    re.compile(r"^github\.event_name\s*!=\s*['\"]push['\"]\s*\|\|\s*github\.ref\s*!=\s*['\"]refs/heads/main['\"]$"),
    re.compile(r"^github\.ref\s*!=\s*['\"]refs/heads/main['\"]\s*\|\|\s*github\.event_name\s*!=\s*['\"]push['\"]$"),
)


def has_safe_gradle_cache_readonly(step_block: str) -> bool:
    m = re.search(r"^\s*cache-read-only:\s*([^\n#]+)", step_block, re.M)
    if not m:
        return False
    val = m.group(1).strip().strip("'\"")
    if val.lower() == "true":
        return True
    if val.lower() == "false":
        return False
    expr_match = re.fullmatch(r"\$\{\{\s*(.+?)\s*\}\}", val)
    if not expr_match:
        return False
    expr = expr_match.group(1).strip()
    return any(p.fullmatch(expr) for p in SAFE_GRADLE_CACHE_READONLY_PATTERNS)


INLINE_WRITE_PERM = re.compile(r"\b([a-z-]+)\s*:\s*['\"]?write['\"]?")


def has_write_permissions(text: str) -> list[str]:
    """Returns any write permission declarations in top-level or job-level `permissions:` blocks."""
    found: list[str] = []
    lines = text.splitlines()
    in_perms = False
    in_flow_perms = False
    perms_indent = 0
    for line in lines:
        raw_no_comment = line.split("#", 1)[0]
        stripped = raw_no_comment.lstrip(" ")
        if not stripped:
            continue
        indent = len(raw_no_comment) - len(stripped)
        if in_perms and not in_flow_perms and indent <= perms_indent:
            in_perms = False
        if re.match(r"^permissions:\s*(.*)$", stripped):
            rest = stripped.split(":", 1)[1].strip()
            rest_unquoted = rest.strip("'\"")
            if rest_unquoted == "write-all":
                found.append("write-all")
            elif rest.startswith("{"):
                for m in INLINE_WRITE_PERM.finditer(rest):
                    found.append(f"{m.group(1)}: write")
                if "}" not in rest:
                    in_perms = True
                    in_flow_perms = True
                    perms_indent = indent
            elif rest == "":
                in_perms = True
                in_flow_perms = False
                perms_indent = indent
            continue
        if in_perms:
            if in_flow_perms:
                for m in INLINE_WRITE_PERM.finditer(stripped):
                    found.append(f"{m.group(1)}: write")
                if "}" in stripped:
                    in_perms = False
                    in_flow_perms = False
            else:
                m = re.match(r"^([a-z-]+):\s*['\"]?([a-z-]+)['\"]?\s*$", stripped)
                if m and m.group(2) == "write":
                    found.append(f"{m.group(1)}: write")
    return found


def check(name: str, text: str) -> list[str]:
    problems = []
    on = triggers(text)
    if "pull_request_target" in on or re.search(r"\bpull_request_target\b", text):
        problems.append(f"{name}: pull_request_target is not allowed")
    uses_refs = USES.findall(text)
    for ref in uses_refs:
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
        referenced_secrets = {g1 or g2 for g1, g2 in SECRET.findall(text)}
        for secret in sorted(referenced_secrets - {"GITHUB_TOKEN"}):
            problems.append(f"{name}: PR-triggered workflow references secrets.{secret}")
        if SECRETS_INHERIT.search(text):
            problems.append(f"{name}: PR-triggered workflow uses `secrets: inherit`")
        for perm in has_write_permissions(text):
            problems.append(f"{name}: PR/merge_group workflow requests write permission ({perm})")
    if "workflow_run" in on and WORKFLOW_RUN_HEAD_REF.search(text):
        problems.append(f"{name}: workflow_run checks out untrusted workflow_run.head_sha/head_branch (pwn-request)")
    steps = iter_steps(text)
    for block in steps:
        for ref in USES.findall(block):
            if CHECKOUT_USE.match(ref):
                if not re.search(r"^\s*persist-credentials:\s*['\"]?false['\"]?\s*(?:#.*)?$", block, re.M):
                    problems.append(f"{name}: actions/checkout step missing `persist-credentials: false`")
            if on & {"pull_request", "merge_group", "workflow_run"}:
                if WRITABLE_CACHE_USE.match(ref) and not has_main_push_guard(block):
                    problems.append(f"{name}: unguarded writable cache step ({ref}) reachable from PR/fork event")
                if SETUP_GRADLE_USE.match(ref) and not has_safe_gradle_cache_readonly(block):
                    problems.append(
                        f"{name}: gradle/actions/setup-gradle step missing read-only cache guard (`cache-read-only`)"
                    )
    for raw_runner in RUNS_ON.findall(text):
        runner = raw_runner.strip().strip("'\"")
        if runner not in ALLOWED_RUNNERS:
            problems.append(
                f"{name}: runner {runner!r} is not in allowlist {sorted(ALLOWED_RUNNERS)}"
            )

    # Pin consistency for UI_HARNESS_REF / DARWINKIT_REF and matching `uses:`.
    ui_envs = UI_HARNESS_ENV.findall(text)
    ui_uses = [m.group(1) for r in uses_refs if (m := UI_HARNESS_USE.match(r))]
    for val in ui_envs:
        if not SHA40.match(val):
            problems.append(f"{name}: UI_HARNESS_REF is not a 40-char commit SHA: {val}")
    if ui_envs and ui_uses:
        expected = set(ui_envs)
        if len(expected) > 1 or set(ui_uses) != expected:
            problems.append(
                f"{name}: UI_HARNESS_REF ({sorted(expected)}) does not match ui-test-actions uses ({sorted(set(ui_uses))})"
            )

    dk_envs = DARWINKIT_ENV.findall(text)
    dk_uses = [m.group(1) for r in uses_refs if (m := DARWINKIT_USE.match(r))]
    for val in dk_envs:
        if not SHA40.match(val):
            problems.append(f"{name}: DARWINKIT_REF is not a 40-char commit SHA: {val}")
    if dk_envs and dk_uses:
        expected = set(dk_envs)
        if len(expected) > 1 or set(dk_uses) != expected:
            problems.append(
                f"{name}: DARWINKIT_REF ({sorted(expected)}) does not match darwinkit uses ({sorted(set(dk_uses))})"
            )

    return problems


def check_all(workflows: dict[str, str]) -> list[str]:
    problems: list[str] = []
    ui_pins: dict[str, set[str]] = {}
    dk_pins: dict[str, set[str]] = {}
    for name, text in sorted(workflows.items()):
        problems.extend(check(name, text))
        uses_refs = USES.findall(text)
        for sha in UI_HARNESS_ENV.findall(text):
            if SHA40.match(sha):
                ui_pins.setdefault(sha, set()).add(name)
        for r in uses_refs:
            if m := UI_HARNESS_USE.match(r):
                ui_pins.setdefault(m.group(1), set()).add(name)
        for sha in DARWINKIT_ENV.findall(text):
            if SHA40.match(sha):
                dk_pins.setdefault(sha, set()).add(name)
        for r in uses_refs:
            if m := DARWINKIT_USE.match(r):
                dk_pins.setdefault(m.group(1), set()).add(name)
    if len(ui_pins) > 1:
        detail = ", ".join(f"{sha[:12]} ({', '.join(sorted(wfs))})" for sha, wfs in sorted(ui_pins.items()))
        problems.append(f"cross-workflow: inconsistent ui-test-actions SHA pins: {detail}")
    if len(dk_pins) > 1:
        detail = ", ".join(f"{sha[:12]} ({', '.join(sorted(wfs))})" for sha, wfs in sorted(dk_pins.items()))
        problems.append(f"cross-workflow: inconsistent darwinkit SHA pins: {detail}")
    return problems


def self_test() -> None:
    sha = "a" * 40
    sha2 = "b" * 40
    good = (
        "on:\n  push:\n    branches: [main]\n  pull_request:\n"
        "permissions:\n  contents: read\n"
        f"env:\n  UI_HARNESS_REF: {sha}\n  DARWINKIT_REF: {sha2}\n"
        "jobs:\n  a:\n    runs-on: ubuntu-24.04\n    steps:\n"
        f"      - uses: actions/checkout@{sha}\n"
        "        with:\n          persist-credentials: false\n"
        f"      - uses: gradle/actions/setup-gradle@{sha}\n"
        "        with:\n          cache-read-only: ${{ !(github.event_name == 'push' && github.ref == 'refs/heads/main') }}\n"
        "      - if: ${{ github.event_name == 'push' && github.ref == 'refs/heads/main' }}\n"
        f"        uses: actions/cache@{sha}\n"
        "      - if: ${{ !(github.event_name == 'push' && github.ref == 'refs/heads/main') }}\n"
        f"        uses: actions/cache/restore@{sha}\n"
        f"      - uses: ui-test-actions/ui-test-actions@{sha}\n"
        f"      - uses: ios-linux/darwinkit/actions/setup-toolchain@{sha2}\n"
    )
    assert check("good", good) == [], check("good", good)
    cases = {
        "on: [pull_request_target]\npermissions: {}\n": "pull_request_target",
        "on:\n  push:\npermissions: {}\njobs:\n  a:\n    runs-on: ubuntu-24.04\n    steps:\n      - uses: actions/checkout@v4\n": "not pinned",
        "on:\n  push:\njobs: {}\n": "permissions",
        "on:\n  pull_request:\npermissions: {}\nenv:\n  K: ${{ secrets.OPENAI_KEY }}\n": "secrets.OPENAI_KEY",
        "on:\n  pull_request:\npermissions:\n  contents: write\njobs: {}\n": "write permission",
        "on:\n  pull_request:\npermissions: { contents: write }\njobs: {}\n": "write permission",
        "on:\n  pull_request:\npermissions: { contents: read, id-token: write }\njobs: {}\n": "write permission",
        "on:\n    pull_request:\npermissions: {}\nenv:\n  K: ${{ secrets['OPENAI_KEY'] }}\n": "secrets.OPENAI_KEY",
        "on:\n  - pull_request\npermissions: {}\njobs:\n  call:\n    secrets: inherit\n": "secrets: inherit",
        "on:\n  merge_group:\npermissions: write-all\njobs: {}\n": "write permission",
        "on:\n  push:\npermissions: {}\njobs:\n  a:\n    runs-on: ubuntu-24.04\n    steps:\n      - uses: docker://alpine:3\n": "digest",
        "on:\n  push:\npermissions: {}\njobs:\n  a:\n    runs-on: ubuntu-latest\n    steps: []\n": "allowlist",
        "on:\n  push:\npermissions: {}\njobs:\n  a:\n    runs-on: macos-15\n    steps: []\n": "allowlist",
        (
            "on:\n  push:\npermissions:\n  contents: read\njobs:\n  a:\n    runs-on: ubuntu-24.04\n    steps:\n"
            f"      - uses: actions/checkout@{sha}\n"
        ): "persist-credentials: false",
        (
            "on:\n  pull_request:\npermissions:\n  contents: read\njobs:\n  a:\n    runs-on: ubuntu-24.04\n    steps:\n"
            f"      - uses: gradle/actions/setup-gradle@{sha}\n"
        ): "cache-read-only",
        (
            "on:\n  merge_group:\npermissions:\n  contents: read\njobs:\n  a:\n    runs-on: ubuntu-24.04\n    steps:\n"
            f"      - uses: gradle/actions/setup-gradle@{sha}\n"
            "        with:\n          cache-read-only: false\n"
        ): "cache-read-only",
        (
            "on:\n  pull_request:\npermissions:\n  contents: read\njobs:\n  a:\n    runs-on: ubuntu-24.04\n    steps:\n"
            f"      - uses: gradle/actions/setup-gradle@{sha}\n"
            "        with:\n          cache-read-only: ${{ github.ref != 'refs/heads/main' }}\n"
        ): "cache-read-only",
        (
            "on:\n  workflow_run:\n    workflows: [compile-check]\n    types: [completed]\n"
            "permissions:\n  contents: read\njobs:\n  a:\n    runs-on: ubuntu-24.04\n    steps:\n"
            f"      - uses: gradle/actions/setup-gradle@{sha}\n"
            "        with:\n          cache-read-only: ${{ !(github.event_name == 'push' || github.ref == 'refs/heads/main') }}\n"
        ): "cache-read-only",
        (
            "on:\n  pull_request:\npermissions:\n  contents: read\njobs:\n  a:\n    runs-on: ubuntu-24.04\n    steps:\n"
            "      - if: ${{ github.event_name == 'push' && github.ref == 'refs/heads/main' || true }}\n"
            f"        uses: actions/cache@{sha}\n"
        ): "unguarded writable cache",
        (
            "on:\n  workflow_run:\n    workflows: [compile-check]\n    types: [completed]\n"
            "permissions:\n  contents: read\njobs:\n  a:\n    runs-on: ubuntu-24.04\n    steps:\n"
            f"      - uses: actions/checkout@{sha}\n        with:\n          persist-credentials: false\n          ref: ${{{{ github.event.workflow_run.head_sha }}}}\n"
        ): "workflow_run",
        (
            "on:\n  pull_request:\npermissions:\n  contents: read\njobs:\n  a:\n    runs-on: ubuntu-24.04\n    steps:\n"
            f"      - uses: actions/cache@{sha}\n        with:\n          path: ~/.konan\n"
        ): "unguarded writable cache",
        (
            "on:\n  workflow_dispatch:\npermissions:\n  contents: read\n"
            f"env:\n  UI_HARNESS_REF: v5.7.3\njobs:\n  a:\n    runs-on: ubuntu-24.04\n    steps: []\n"
        ): "UI_HARNESS_REF is not a 40-char",
        (
            "on:\n  workflow_dispatch:\npermissions:\n  contents: read\n"
            f"env:\n  UI_HARNESS_REF: {sha}\njobs:\n  a:\n    runs-on: ubuntu-24.04\n    steps:\n"
            f"      - uses: ui-test-actions/ui-test-actions@{sha2}\n"
        ): "does not match ui-test-actions uses",
        (
            "on:\n  workflow_dispatch:\npermissions:\n  contents: read\n"
            f"env:\n  DARWINKIT_REF: {sha}\njobs:\n  a:\n    runs-on: ubuntu-24.04\n    steps:\n"
            f"      - uses: ios-linux/darwinkit/actions/setup-toolchain@{sha2}\n"
        ): "does not match darwinkit uses",
    }
    for text, expected in cases.items():
        problems = check("case", text)
        assert any(expected in p for p in problems), (expected, problems)

    cross = check_all({
        "a.yml": (
            "on:\n  workflow_dispatch:\npermissions:\n  contents: read\n"
            f"env:\n  UI_HARNESS_REF: {sha}\njobs:\n  a:\n    runs-on: ubuntu-24.04\n    steps: []\n"
        ),
        "b.yml": (
            "on:\n  workflow_dispatch:\npermissions:\n  contents: read\n"
            f"env:\n  UI_HARNESS_REF: {sha2}\njobs:\n  b:\n    runs-on: ubuntu-24.04\n    steps: []\n"
        ),
    })
    assert any("inconsistent ui-test-actions SHA pins" in p for p in cross), cross
    print("check_workflows self-test passed")


def main() -> int:
    if "--self-test" in sys.argv:
        self_test()
        return 0
    root = pathlib.Path(__file__).resolve().parents[2]
    files = sorted((root / ".github" / "workflows").glob("*.y*ml"))
    workflows = {f.name: f.read_text(encoding="utf-8") for f in files}
    problems = check_all(workflows)
    for p in problems:
        print(p)
    print(f"checked {len(files)} workflows, {len(problems)} problems")
    return 1 if problems else 0


if __name__ == "__main__":
    sys.exit(main())

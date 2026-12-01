Owner: Sol 6.2 (lead) · Date: 2026-12-01 (Africa/Cairo) · Status: In review. CI and live-API evidence only; physical hardware, owner credentials and store accounts pending.

# Kira Bot R1: completion qualification (2026-12-01)

This report closes the R1 test campaign the owner asked for on 2026-12-01: the six remaining R1 tests, an independent held-out routing eval, end-to-end OpenAI and Gemini checks (chat, attachments, voice messages, Gemini Live) and an OpenCode feasibility study. It updates the [R1 end-to-end qualification report](r1-e2e-qualification-report.md), whose bottom line it supersedes where they differ. What still needs the owner is in [r1-remaining-dependencies.md](r1-remaining-dependencies.md).

Rules followed:
- Every build, test, emulator and simulator ran on GitHub Actions. ui-test-actions is v4.5.1, pinned to `fc1ecef36c8e8c7cecb8565d7ec63bdc87e4ed55`.
- Live calls used the repository's `OPENAI_API_KEY` and `GEMINI_API_KEY` secrets through the dispatch-only `live-openai.yml`. No Anthropic or OpenRouter key was used.
- Fixes came with regression tests. No assertion was weakened, and screenshots are layout evidence only.
- A result marked **CI (emulator)** or **CI (simulator)** is not a device result.

**Bottom line:** PENDING (filled when the last runs finish).

## 1. Qualification matrix

PENDING

## 2. Results per test

### 2.1 Desktop chat (macOS, Windows, Linux)

PENDING

### 2.2 Cancellation, retry and recovery

PENDING

### 2.3 Accessibility, RTL and responsive layout

PENDING

### 2.4 T3 agent launch against a CI-hosted T3 Code

PENDING

### 2.5 Memory extraction quality

PENDING

### 2.6 Reminders with the app killed

PENDING

## 3. Held-out routing eval

PENDING

## 4. OpenAI and Gemini end to end

PENDING

## 5. Performance and latency

PENDING

## 6. Issues found and fixed

PENDING

## 7. OpenCode

See [opencode-feasibility.md](opencode-feasibility.md). In short:
- OpenCode is a coding agent, not a model provider.
- R1 adds no OpenCode integration of its own. Kira reaches OpenCode through T3 Code, which lists OpenCode as an agent provider. That keeps OpenCode behind T3's pairing, approvals, Inbox and audit, which R1 already has.
- A direct OpenCode connector would be a new integration type: R2 scope, with its own ADR.

## 8. What needs physical devices, credentials or accounts

PENDING

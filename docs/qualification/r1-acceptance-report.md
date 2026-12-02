Owner: Sol 6.2 (lead) · Date: 2026-12-02 (Africa/Cairo) · Status: In review. CI, emulator, simulator and live-API evidence only; physical devices, owner credentials and store accounts pending.

# Kira Bot R1: final acceptance report (2026-12-02)

This report closes the campaign the owner approved on 2026-12-02: optimize the T1 planner within its 600 ms budget, finish the remaining R1 work, and test Android and iOS end to end through the real UI. It updates the [R1 completion report](r1-completion-report.md) of 2026-12-01 where they differ. What still needs the owner is in [r1-remaining-dependencies.md](r1-remaining-dependencies.md).

Rules followed:
- Every build, test, emulator and simulator ran on GitHub Actions. ui-test-actions is v4.5.1, pinned to `fc1ecef36c8e8c7cecb8565d7ec63bdc87e4ed55`.
- Live calls used the repository's `OPENAI_API_KEY` and `GEMINI_API_KEY` secrets through the dispatch-only `live-openai.yml`. No key was typed into the app. The live UI suites point the app at a relay on the runner, and the relay adds the key outside the app.
- No Anthropic or OpenRouter key was used.
- Fixes came with regression tests. No assertion was weakened, and no failing scenario was skipped.
- A rerun that passed is not counted as proof that an intermittent fault is fixed. Infrastructure reruns are listed with their cause.
- **CI (emulator)** and **CI (simulator)** results are not device results. Runner latencies are indicative, not device numbers.
- The held-out sets (planner, routing) were never used to change Kira.

PENDING: bottom line, sections 1–8.

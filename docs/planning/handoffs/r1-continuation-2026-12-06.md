# R1 continuation handoff

Owner: Sol 6.2 (lead), drafted by Opus 5.5 and finalized by Gemini 4 Neon. Date: 2026-12-06 (Africa/Cairo). Status: handoff to the next agent continuing Kira R1. It describes the state at the time of writing (`main` at `c0ebfeb3`); check every PR and run listed here before acting on it.

Read this first, then [CLAUDE.md](../../../CLAUDE.md), then [implementation status](../../production-plan/implementation-status.md) and the [R1 acceptance report](../../qualification/r1-acceptance-report.md).

## 1. Mandate

The user authorized **R1 only** (ADR-010–021). No R2–R4 work, no releases, no new repositories, accounts or deployments, and no branch-protection changes. The governing directive (2026-12-05) has these sections:

1. **Arabic memory (option 2).** Multilingual search terms are written when a memory is saved. The target is AT-AMEM-04: Arabic recall@5 ≥ 0.85. Keep Space isolation, privacy and the confirmation rules. Never promote uncertain information into a confirmed fact. Avoid model calls on ordinary replies.
2. **Never stop.** Loop: pick the highest-priority actionable R1 item → fix → test on GitHub Actions → review the evidence → merge → verify after merge → next. A merged PR or a finished run is never a reason to stop. Ask the user only about:
   - physical devices;
   - credentials;
   - external account authorization;
   - genuine product decisions.

   A blocker never stops unrelated work.
3. **Large evals** with dev, tuning, frozen held-out and fresh-final splits. Never tune on held-out or final data and then present it as independent evidence. Once a final set has been read, it is spent; write a new one.
4. **Live provider spend.** Use the per-run caps and cheap models. Never print or log an API key, in logs or in test artifacts. Keep the OpenAI qualification report current.
5. **Android and iOS UI tests** run through ui-test-actions on GitHub Actions only.
6. **UI work.** UI fixes were planned for an Astra sub-agent, with the lead reviewing. Astra hit a usage limit until 2026-12-10. If a sub-agent cannot start for any reason, take its work over yourself: no retries, no switching provider, no pausing.
7. **The 30-minute watchdog** (T3 scheduled task `scheduled-task:d3e5caf1-52d8-4973-8727-7f3dd7dc6b5c`) stays active.
8. **Fix all R1 issues.**
9. **Done means:**
   - the qualification matrix is filled in;
   - the large evals have run;
   - the live OpenAI report is written;
   - the UI coverage is complete;
   - every bug is fixed with a regression test;
   - the security gates pass;
   - PRs are merged and verified after merge;
   - a list of the remaining hardware and authorization items exists.

## 2. Hard rules

- **No local execution.** Never run `./gradlew`, Xcode builds, emulators, simulators or test runners locally. Everything builds and tests on GitHub Actions (repo `kira-bots/kirabot`, public). Allowed locally:
  - `git` and `gh`;
  - reading files;
  - `python3 testing/ci/check_workflows.py --self-test && python3 testing/ci/check_workflows.py`;
  - `python3 testing/ci/check-ui-flows.py`;
  - `actionlint`;
  - eval-set generators;
  - `python3 -m py_compile`;
  - `bash -n`.
- **Never weaken an assertion,** skip a failing scenario silently, or treat a passing retry as proof that an intermittent bug is fixed. A rerun that passes after a flake is recorded as a flake (e.g. issue #182), not as a fix.
- **Never change the router,** planner or retrieval based on held-out or final cases and then reuse those cases as evidence.
- **Effects:** never retry an external write blindly. An uncertain dispatch ends `outcome_unknown`.
- **Privacy:** no user name or email in commits, issues, PRs or requests to outside services. Commit as:
  ```
  git -c user.name=Apdelrahman1911 -c user.email=104788132+Apdelrahman1911@users.noreply.github.com commit
  ```
  Commit messages end with a `Co-Authored-By:` trailer for the authoring model. PR bodies end with the generator attribution line.
- **Branching:** branch from `origin/main`, push early (scratchpad worktrees have been wiped mid-session), open the PR with `gh pr create`, and link and watch it.
- **Merging:** squash-merge only after all checks pass. Before merging:
  - download the run's `jvm-test-results` artifact;
  - confirm that the new or changed test's `<testcase>` is in the XML with no `<failure>`;
  - for UI changes, check each flow's `report.json` status and step count and the target's `initial.tree.json` node count / `target-bounds.json`, not only the job conclusion.

  Merge against the exact head SHA (`gh pr view N --json headRefOid`).
- **Waiting:** no `gh run watch`. Use T3 `watch_pull_request` for PR waits (end turn and let T3 wake you).
- **Sub-agents:** don't spawn any unless the user asks.
- **Dependency bots:** don't re-add Dependabot or any other update bot.

## 3. How to run things on CI

- **PR checks** (`pr.yml`), on every PR:
  - the policy job;
  - fast compile;
  - the build, rules and tests job (`build checkAll`, the JVM tests, and the AT-ORCH-06 latency gate as its own step);
  - iOS simulator tests and the iOS framework;
  - an artifact named `jvm-test-results`, with a `desktopTest-build` copy for `:app:shared`.
- **UI tests** (`ui.yml`, ui-test-actions v4.5.7 pinned by SHA). For an iOS-only audit:
  ```
  gh workflow run ui.yml --ref <branch> -f audit=true -f run_android=false -f run_desktop=false
  ```
  - The audit runs `testing/ci/ui-target-bounds.py`, which checks the AX frames (44 pt on iOS, 48 dp on Android) and taps the probes.
  - xcodebuild hides Kotlin compile errors. To see them, open a draft PR: `pr.yml`'s build job prints them.
  - Flow rules are in `testing/ci/check-ui-flows.py`. Live UI flows are generated by `testing/ci/gen-live-ui-flows.py`; edit the generator, not the YAML.
- **Live suites** (`live-openai.yml`, dispatch only). The workflow's concurrency group holds one pending run, so dispatch one at a time and wait for each to finish:
  ```
  gh workflow run live-openai.yml --ref <branch> -f suite=<suite> [-f model=<id>] [-f provider=gemini]
  ```
  - Suites include: `openai`, `openai-bench`, `openai-qual`, `routing-eval`, `routing-dev2`, `routing-dev3`, `routing-heldout`, `routing-heldout2`, `routing-heldout3`, `planner-bench`, `planner-heldout`, `memory-eval`, `memory-retrieval-live*` (`-final`, `-final2`, `-final3`, `-final4`, `-final5`), `ui-live-android`, `ui-live-ios`, `providers-app`, `gemini-voice` and `t3-agent`.
  - Every `held-out` set and every `final*` set up to `final5` is spent or reported. Reuse none of them for tuning.
  - Repo secrets: `OPENAI_API_KEY` (replaced by the user at 04:18Z on 2026-12-06; credit and expiry unknown) and `GEMINI_API_KEY`. No Anthropic or OpenRouter keys exist, so those providers cannot be qualified live.

## 4. State at handoff

### 4.1 Merged this session (2026-12-06)

| PR | What |
| --- | --- |
| #192 | Multilingual search terms per Arabic variety at save time (Arabic memory option 2); AT-AMEM-04 report updates |
| #201 | iOS file picker reads attachments with a bounded read |
| #202 | Store open closes the opened store if the caller is cancelled (#118) |
| #203 | App startup finishes under one owner when its caller is cancelled (#124) |
| #204 | A provider account is removed only after its key is deleted (#113) |
| #205 | Search runs on the store dispatcher (#111) |
| #206 | Sidebar previews use the latest message |
| #207 | `pr.yml` keeps both shared-app test result sets |
| #208 | Today's and the Reminders header's counts survive a restart (#135) |
| #209 | Durability kill-loop fails if its child exits early or never acknowledges a commit (#107) |
| #210 | Effect dispatch cancelled during begin-dispatch still ends `outcome_unknown` |
| #211 | Live routing eval supports Gemini as well as OpenAI (dev run [47611085193](https://github.com/kira-bots/kirabot/actions/runs/47611085193)) |
| #212 | iOS navigation bar buttons get a transparent 44 × 44 pt touch target on the bar (#137; iOS audit [47611577251](https://github.com/kira-bots/kirabot/actions/runs/47611577251)) |
| #213 | Hybrid decision architecture evaluation ([hybrid-decision-evaluation.md](../../production-plan/hybrid-decision-evaluation.md)) |
| #214 | Per-provider `DecisionProfile` on `InferencePort`, removing dialect branching from `ContextPlanner` (hybrid step 1) |
| #215 | Realtime barge-in truncates at audible playback position across Android, desktop and iOS (#114) |

### 4.2 Open PRs (check each first)

No open R1 PRs at handoff (`main` is clean through #215). Only #32 (`docs/r2-plan`, unauthorized R2 prep plan) remains open and must not be merged without explicit user approval.

### 4.3 Evidence and decisions you must not redo

- **AT-AMEM-04, Arabic recall@5.** Met on the chat path on the fresh `final5` set: 0.890 (CI 0.850–0.921). The retriever alone scores 0.813. Maghrebi is 70.0% and Franco-Arabic 76.7%; controls 2/36. `final5` is now spent; any further memory change needs a new `final6`. The reports are updated in #192.
- **Planner (T1).**
  - Planner models and profiles live in `DecisionProfiles` (`domain/providers/DecisionProfile.kt`, merged in #214): `gpt-5.4-mini` with 3 hedged calls on OpenAI, `gemini-3.5-flash-lite` with 2 on Gemini.
  - The 600 ms budget is unchanged.
  - Within budget: 92–96% on dev, 77–84% on held-out.
  - On `final4`, 58 of 60 chat-path misses fell back on `SLOW_ROUTE` (41) or `TIMEOUT` (17).
- **Routing.** AT-ORCH-01 is not met (held-out 2: 4/6; held-out 3: 34/38). It was left as measured to keep the held-out sets clean.
- **Routing on Gemini** (development set, run [47611085193](https://github.com/kira-bots/kirabot/actions/runs/47611085193), `gemini-3.5-flash-lite` as both the chat and the planner model). Results:
  - chit-chat in one call: 40/40;
  - tool selection: 92.5% (OpenAI dev: 99.6%);
  - tools outside the labels: 6.7%;
  - memory searched with nothing needed: 0.4%;
  - planner fallbacks: 0 of 204 planner turns.

  The selection gap is the chat model's own tool choice on history (5/12) and calendar (9/14) turns. A Gemini held-out run is still needed as evidence.
- **Hybrid decision architecture** (user request, 2026-12-06). The evaluation is in [hybrid-decision-evaluation.md](../../production-plan/hybrid-decision-evaluation.md) (#213):
  1. **Done (#214):** `DecisionProfile` per provider on `InferencePort` with offline tests (`DecisionProfileContractTest`, `DecisionProfilePlannerTest`) proving identical OpenAI/Gemini requests and plug-in support for new dialects without orchestrator edits.
  2. **Next:** latency work — start the fallback memory search concurrently with T1, cache late plans, tune the slow-route pause per profile. Measure on dev, then confirm on a fresh `final6`.
  3. **After 2:** per-provider `extractionModel` on `DecisionProfile`, adopted only where the extraction eval shows a gain on a fresh split.
  - **Product decision pending with the user:** whether to raise the planner budget per provider (e.g. to 720 ms). This changes AT-ORCH-06. Don't change it without an answer.

### 4.4 Open issues (21 remaining)

| Issue | Area | Notes |
| --- | --- | --- |
| #102 | iOS voice audio engine left running | Code fix landed; needs a physical device to verify |
| #106 | Mobile T3 pairing lacks an HTTPS callback | High severity; implement app/manifest/Universal-Link routing and fixtures in CI without deploying/claiming a domain (ask user before any outward-facing domain setup) |
| #108 | New reminder schedules "Follow up" without a title or time | Needs flows that check the saved values after a restart, on Android and iOS |
| #109 | Module rules accept cross-domain dependencies on concrete services | `build-logic` `ModuleRules` |
| #119 | Arabic mode moves English punctuation | Bidi isolation in chat bubbles |
| #125 | Which account failed model discovery | |
| #136 | T3 summaries lack Read raw | |
| #138 | First launch skips the language and privacy tour | |
| #139 | Memory filter buttons repeat their AX names on iOS | |
| #140, #141, #143 | Compact chat navigation, message actions, launcher icon | Enhancements |
| #142, #144 | Truncation at large text sizes, Space name cut off | |
| #145 | Android splits icon labels and click actions | |
| #146 | First More-options tap after a fresh simulator boot | |
| #160, #167, #171, #188 | UI audit harness accepting the wrong state | Fix the flows, not the assertions |
| #182 | AT-ORCH-06 local tool overhead flake | Record flakes; don't call a passing rerun a fix |

### 4.5 Remaining hardware and authorization items

- **Physical devices:** iPhone and Android phone acceptance, including audio and voice (#102, #114 hardware playback), notifications under real power management, VoiceOver and TalkBack, and device latency for T1.
- **Credentials:** Anthropic and OpenRouter API keys, for live qualification of those providers.
- **Outward-facing setup:** the static association domain, for the HTTPS callback in #106.
- **Product decision:** the per-provider planner budget (§4.3).

## 5. Suggested next steps, in order

1. Work the remaining open R1 bugs by severity: #106 (the app/manifest/test parts that need no outward-facing domain), #108, #109, #125, #119, #136, #138–#146, and the UI audit flow fixes (#160, #167, #171, #188). Each gets a regression test or a UI flow.
2. Implement hybrid decision step 2 (concurrent fallback memory search with T1, caching late plans, per-profile slow-route tuning) measured on dev and confirmed on a fresh `final6`.
3. Run a Gemini held-out routing eval (`routing-heldout2` / `routing-heldout3` with `provider=gemini`) as independent evidence.
4. After each merge, update the acceptance report, the OpenAI qualification report and `implementation-status.md` with the run links.

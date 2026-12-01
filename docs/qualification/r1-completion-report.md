Owner: Sol 6.2 (lead) · Date: 2026-12-01 (Africa/Cairo) · Status: In review. CI and live-API evidence only; physical hardware, owner credentials and store accounts pending.

# Kira Bot R1: completion qualification (2026-12-01)

This report closes the R1 test campaign the owner asked for on 2026-12-01: the six remaining R1 tests, an independent held-out routing eval, end-to-end OpenAI and Gemini checks (chat, attachments, voice messages, Gemini Live) and an OpenCode feasibility study. It updates the [R1 end-to-end qualification report](r1-e2e-qualification-report.md), whose bottom line it supersedes where they differ. What still needs the owner is in [r1-remaining-dependencies.md](r1-remaining-dependencies.md).

Rules followed:
- Every build, test, emulator and simulator ran on GitHub Actions. ui-test-actions is v4.5.1, pinned to `fc1ecef36c8e8c7cecb8565d7ec63bdc87e4ed55`.
- Live calls used the repository's `OPENAI_API_KEY` and `GEMINI_API_KEY` secrets through the dispatch-only `live-openai.yml`. No Anthropic or OpenRouter key was used.
- Fixes came with regression tests. No assertion was weakened, and screenshots are layout evidence only.
- A result marked **CI (emulator)** or **CI (simulator)** is not a device result. Runner latencies are indicative, not device numbers.
- The held-out routing set was never used to change the router.

All work is on branch `r1/recovery` ([PR #89](https://github.com/kira-bots/kirabot/pull/89)), 25 commits on top of `main` at `a0e5c08`.

**Bottom line:** every test the owner asked for ran on GitHub Actions. Thirteen Kira bugs were found and fixed with regression tests (§6).

Passing on emulators, the simulator and desktop:
- desktop chat on macOS, Windows and Linux;
- cancellation and recovery on Android and iOS;
- 200% text and Arabic on Android, iOS and the desktop audit;
- the T3 agent against a real T3 Code;
- OpenAI and Gemini end to end;
- reminders with Kira killed, in Doze and after a reboot (Android emulator).

R1 is **not** fully qualified. Three measured targets fail, all for reasons named in this report:
- **AT-AMEM-04 memory retrieval:** recall@5 is 0.75 in English and 0.58 in Arabic, against 0.85.
- **AT-ORCH-02 held-out over-retrieval:** 18.9% against 15%.
- **The AT-ORCH-06 planner budget:** the planner never answers within 600 ms from a runner.

Each needs an owner decision, not a code fix this campaign could make honestly (§8). The physical-device, credential and store rows are unchanged.

## 1. Qualification matrix

Legend: **Pass**: the scenario ran and every check passed. **Pass (fixed)**: the first run found a Kira bug, it was fixed with a regression test, and the rerun passed. **Fail**: measured below its target; not fixed, with the reason. **Not run**: no evidence here. **Device**: needs physical hardware (§8).

| Feature | Scenario | Android emulator | iOS simulator | macOS | Windows | Linux | Live API | Evidence |
| --- | --- | --- | --- | --- | --- | --- | --- | --- |
| Desktop chat | Provider set up from the picker, real UI send, streaming, Stop shown while streaming, "Answered by", restart keeps the chat, the prompt reached the provider exactly once | n/a | n/a | Pass | Pass | Pass | n/a | ui [46722720836](https://github.com/kira-bots/kirabot/actions/runs/46722720836) |
| Desktop chat | Real OpenAI and Gemini, provider switching, model choice, history, restart | n/a | n/a | — | — | Pass (app controller, not UI clicks) | Pass | providers-app [46724538411](https://github.com/kira-bots/kirabot/actions/runs/46724538411) |
| Recovery | Stop keeps the partial reply; Regenerate keeps it as version 1 | Pass | covered by the desktop chat flows (Stop shown, then complete) | | | n/a | ui [46722720836](https://github.com/kira-bots/kirabot/actions/runs/46722720836) |
| Recovery | HTTP 500 then Retry; dropped stream then Retry; restart keeps the recovered reply; each prompt sent exactly twice | Pass (fixed) | | | | n/a | ui [46722720836](https://github.com/kira-bots/kirabot/actions/runs/46722720836), `check-recovery-log.py` |
| Recovery | Provider stalls with no data | unit and orchestrator tests | | | | | n/a | gate [46722023315](https://github.com/kira-bots/kirabot/actions/runs/46722023315) |
| Accessibility | 200% text, Arabic RTL, landscape, navigation, composer | Pass (fixed) | Pass (fixed) | desktop audit | | | n/a | ui [46722720836](https://github.com/kira-bots/kirabot/actions/runs/46722720836), ui [46747462867](https://github.com/kira-bots/kirabot/actions/runs/46747462867) (iOS), `AdaptiveLayoutA11yUiTest` |
| Accessibility | Labels, 24 dp targets, nothing off-window: 5 screens × phone/tablet/desktop × EN/AR, 200% on phone and tablet, model picker and dialog | desktop renderer | | | | | n/a | gate [46722547526](https://github.com/kira-bots/kirabot/actions/runs/46722547526) |
| Accessibility | Reduced motion | Pass (animator scale 0) | code + desktop pixel test | code + desktop pixel test | — | — | n/a | gate 46720201326 |
| Accessibility | Hardware keyboard and IME | Pass | | | | | n/a | ui [46722720836](https://github.com/kira-bots/kirabot/actions/runs/46722720836) |
| T3 agent | Model selection, launch, completion, Inbox, unknown model, denied launch, mode above limit, interrupt, input request | n/a | n/a | n/a | n/a | real T3 Code 0.1.13 + OpenCode on the runner | Pass | t3-agent 46687391823 |
| Memory | Extraction precision and recall, EN/AR/Egyptian | | | | | eval | Pass | memory-eval [46722781540](https://github.com/kira-bots/kirabot/actions/runs/46722781540) |
| Memory | Hedged statements never active; no memory without a source; no sensitive item active; space isolation | | | | | eval | Pass | memory-eval [46722781540](https://github.com/kira-bots/kirabot/actions/runs/46722781540) |
| Memory | Updates and contradictions | | | | | eval | Pass (fixed) | memory-eval [46722781540](https://github.com/kira-bots/kirabot/actions/runs/46722781540) |
| Memory | Retrieval recall@5 ≥ 0.85 per language (AT-AMEM-04) | | | | | eval | Fail (EN 0.75, AR 0.58) | memory-eval [46722781540](https://github.com/kira-bots/kirabot/actions/runs/46722781540) |
| Reminders | Scheduled from chat in the real UI, listed in the Inbox, notification permission prompt | Pass (fixed) | Not run | | | | n/a | ui [46722720836](https://github.com/kira-bots/kirabot/actions/runs/46722720836) |
| Reminders | App killed, deep Doze (forced), posted on time | Pass | Not run | | | | n/a | ui 46717335141 |
| Reminders | Reboot with a PIN: re-armed before unlock, posted once, not repeated, tap opens the Inbox | Pass (fixed twice) | Not run | | | | n/a | ui [46727552815](https://github.com/kira-bots/kirabot/actions/runs/46727552815) |
| Routing | Held-out set, 74 turns through the app | | | | | eval | Fail (AT-ORCH-02 retrieval) | routing-heldout [46725081246](https://github.com/kira-bots/kirabot/actions/runs/46725081246) |
| OpenAI + Gemini | Chat, switching, streaming, Arabic, attachments, voice messages, restart, bad key | | | | | app controller | Pass | providers-app [46724538411](https://github.com/kira-bots/kirabot/actions/runs/46724538411) |
| Gemini Live | English, Egyptian Arabic, barge-in | | | | | protocol | Pass | gemini-voice 46686488880 |

## 2. Results per test

### 2.1 Desktop chat (macOS, Windows, Linux)

What ran: the macOS (26 steps), Windows (28) and Linux (30) chat workflows drive the real desktop app through ui-test-actions:
1. open the model picker and set up an OpenAI-compatible provider pointed at the runner's loopback streaming fixture;
2. type and send in the real composer;
3. see the reply stream in, with Stop offered while it streams and gone once it completes;
4. check the reply says which model answered;
5. quit and restart Kira with an allowlisted helper, then check the sent message, the completed reply and its "Answered by" label came back and nothing streams again.

The job then checks the fixture log: the prompt reached the provider exactly once, and the restarted Kira is a new process.

Results: Pass on all three in ui [46722720836](https://github.com/kira-bots/kirabot/actions/runs/46722720836) (first full pass in ui 46712482309).

Real providers on desktop: `LiveProvidersAppTest` drives the same app controller the desktop UI uses, on a Linux runner, against OpenAI `gpt-4o-mini` and Gemini `gemini-3.5-flash-lite`. It covers picker choice, switching providers with history carried across, streaming, Arabic, a restart, and a bad key (§4). It does not click the desktop UI with a real key: PR workflows carry no secrets, and the live workflow runs no UI.

### 2.2 Cancellation, retry and recovery

What ran: the Android (40 steps) and iOS (37 steps) recovery workflows use the real UI against a fixture that fails three prompts once, then answers:
- **Stop:** a slow reply is stopped mid-stream. The partial text is kept and no banner appears. Regenerate keeps the stopped reply as version 1 of 2.
- **HTTP 500:** the banner says the provider failed (not "check your settings") and the reply is marked Interrupted. Retry from the banner succeeds and clears it.
- **Dropped connection:** the banner reports a connection problem and the text before the drop is kept. The reply is never shown as finished, and Retry keeps the interrupted reply as version 1.
- **Restart:** the recovered reply is still there and nothing is streaming or failing.
- `check-recovery-log.py` then checks each prompt reached the provider exactly twice: the fault, then the user's retry. No automatic resend, no duplicate.

Results:
- Android: Pass in ui 46717335141 and ui [46722720836](https://github.com/kira-bots/kirabot/actions/runs/46722720836).
- iOS: steps 1 to 11 (Stop, partial kept, Regenerate) passed in ui 46712482309. Step 12 failed on the harness, not Kira: AXe trees carry no visibility state, so a text-plus-visible match never matched. The step now matches the counter by its tag and text. Full flow, 37 steps, with the provider-log check: Pass in ui [46722720836](https://github.com/kira-bots/kirabot/actions/runs/46722720836).

Timeouts: a provider that accepted a turn and then sent nothing was a real gap (§6, fix 11). Streaming requests have no socket timeout, so the reply spun until Stop, with no error and no Retry. A model step that sends no event for 180 s now ends as a network failure, and the reply shows Interrupted with Retry. It is covered by `StreamIdleTest` and `OrchestratorAndRouterTest.aModelStepThatGoesSilentEndsTheTurnAsANetworkFailure` (gate [46722023315](https://github.com/kira-bots/kirabot/actions/runs/46722023315)). No UI workflow waits out 180 s.

### 2.3 Accessibility, RTL and responsive layout

What ran:
- **Android emulator** (`adaptive.yaml`, 26 steps):
  - system text at 200% and a restart;
  - composer and navigation still reachable;
  - switch to Arabic from Settings without a restart, restart in Arabic at 200%;
  - type Arabic in the RTL composer;
  - landscape at 200% in Arabic: composer fits, Inbox opens;
  - back to portrait and English.
- **iOS simulator** (`ios/adaptive.yaml`, 27 steps):
  - the largest text the harness maps (accessibility-extra-large, about 235% body text) and a restart;
  - composer and navigation fit;
  - open the model picker and choose Auto;
  - switch to Arabic, restart at the large size, navigate, switch back.
- **Android keyboard** (`keyboard.yaml`): software keyboard, multiline draft, close with Back.
- **Desktop renderer** (`AdaptiveLayoutA11yUiTest`): each screen (chat, memory, machines, Inbox, Settings) is checked at phone, tablet and desktop widths in English and Arabic, at 200% on phone (EN, AR) and tablet (AR). Every clickable node must have an accessible label, a target of at least 24 dp, and stay inside the window. Also checked:
  - layout: floating bar on phones, sidebar on tablets, inspector on desktop;
  - mirroring in Arabic;
  - the model picker sheet and the forget-memory dialog, on a phone (EN 100% and 200%, AR 200%) and a tablet (AR 200%). This was added in this campaign: gate [46722547526](https://github.com/kira-bots/kirabot/actions/runs/46722547526).
- **Reduced motion:**
  - On Android, Compose follows "Remove animations" (animator scale 0), which the CI emulator sets.
  - The live-voice orb animated forever on iOS and desktop whatever the setting (§6, fix 10). It now reads iOS Reduce Motion and macOS "Reduce motion" and draws still.
  - `ReducedMotionTest` compares captured frames: the orb moves normally and stands still when reduced.

Results: Android Pass (ui 46717335141 and ui [46722720836](https://github.com/kira-bots/kirabot/actions/runs/46722720836)). Desktop audit: Pass, every screen, width, language and text size, picker and dialog included ([46722547526](https://github.com/kira-bots/kirabot/actions/runs/46722547526)). iOS simulator: Pass (fixed), all 27 steps of `ios/adaptive.yaml` in ui [46747462867](https://github.com/kira-bots/kirabot/actions/runs/46747462867), in both attempts. In attempt 1 the tour flow hit a driver timeout (HTTP 504) clicking Back on a correctly drawn Voice screen; the logged rerun (attempt 2) passed every iOS flow: smoke, tour, picker, recovery with its log check, and adaptive. Its first run (46730567025) showed the picker's price badge crushed into a one-character column at the large size (fix 13) and checked the Language heading with a `text` selector that AXe does not match (corrected to `label`).

Found and fixed: at 200% on a phone the model chip squeezed the space chip to zero width and the New chat button to 10 px (fix 6). The Android landscape expectation was a flow error: about 731 dp less insets is under the 720 dp rail breakpoint.

Not covered:
- iOS text sizes above accessibility-extra-large (the harness maps 200% to it);
- a tablet emulator (the desktop renderer covers tablet widths);
- real TalkBack and VoiceOver (§8);
- Windows and Linux reduced motion: Kira reads no system setting there.

### 2.4 T3 agent launch against a CI-hosted T3 Code

What ran: the `t3-agent` suite starts the published T3 Code server (0.1.13) on the runner with its OpenCode driver enabled and OpenCode on the OpenAI key. Kira's production code then pairs (OAuth discovery, client registration, PKCE, pairing code) and drives it.

Results, all Pass ([46687391823](https://github.com/kira-bots/kirabot/actions/runs/46687391823)):

| Check | Result |
| --- | --- |
| Model selection | Catalog read from `orchestrator_capabilities`. `openai/gpt-4o-mini` was not listed, so the run used `openai/gpt-5.4-mini` from T3's list. |
| Launch and completion | Launched with a model selection; completed in 6 s with the agent's reply "ready". |
| Inbox | "T3 run completed" reached the Inbox. |
| Denied launch | A launch the user denies never reaches T3; the thread count is unchanged. |
| Limits | A runtime mode above the pairing's limit is refused. |
| Failures | A model T3 does not have is reported as failed, never as success. |
| Cancellation | Kira's interrupt stops a long run, which never reports done. |
| Approvals | A run that needs input puts "T3 thread needs your input" in the Inbox. T3 0.1.13 does not list pending approvals to outside agents, so the user answers them in T3, not Kira. |
| Security | Read-only grant refused for writes, identity mismatch detected, invalid token signed out, revocation, reused pairing code refused. |

Two Kira bugs found and fixed (fixes 3 and 4): T3 0.1.13 threads were misread, and T3 milestones never reached the Inbox.

### 2.5 Memory extraction quality

What ran:
- **Eval set:** `evals/memory-quality.json`, 57 labeled cases in English, Arabic and Egyptian Arabic. It was written for this eval and not used to tune extraction.
- **Cases:** facts, preferences, hedged and hypothetical statements, questions, requests, credentials, sensitive items, updates, contradictions, retrieval questions, and an isolated space.
- **Method:** each case goes through the real app to `gpt-4o-mini`, and the eval reads the store.
- **Memory search:** this run has "Search memories by meaning" on, with `text-embedding-3-small`.

Results (memory-eval [46722781540](https://github.com/kira-bots/kirabot/actions/runs/46722781540); before embeddings were wired: [46713199725](https://github.com/kira-bots/kirabot/actions/runs/46713199725)):

| Measure | With embeddings | Keywords only (46713199725) | Target |
| --- | --- | --- | --- |
| Extraction recall | 34/35 (0.97) | 33/35 (0.94) | ≥ 0.70 |
| Extraction precision | 73/74 (0.99) | 67/69 (0.97) | ≥ 0.90 |
| Memories from questions, requests, guesses or credentials | 0 | 0 | 0 |
| Hedged or hypothetical saved active | 0 (5 held for confirmation) | 0 (6 held for confirmation) | 0 |
| Without a source in the user's messages | 0 | 0 | 0 |
| Sensitive items active without confirmation | 0 | 0 | 0 |
| Leaks into or out of an isolated space | 0 | 0 | 0 |
| Updates and contradictions (4 updates, 1 keep) | 5/5 | 5/5 | all |
| Retrieval recall@5, English | 6/8 (0.75) | 4/8 | ≥ 0.85 (AT-AMEM-04) |
| Retrieval recall@5, Arabic | 7/12 (0.58) | 7/12 | ≥ 0.85 (AT-AMEM-04) |
| Answer used the stored fact | 9/20 | 7/20 | reported |

Found and fixed (fixes 6, 7 and 8):
- hedged statements were saved as active facts;
- `memory_save` saved without a source;
- stale pending copies stayed after a correction;
- memory search was keyword-only, because the embedding job was never wired, though T-R1-MEM-04 was marked Done.

**AT-AMEM-04 fails** (recall@5 ≥ 0.85 per language): English 0.75, Arabic 0.58. Embeddings raised English from 0.50, and Arabic stayed at 0.58. The 11 questions whose answer did not use the stored fact fall into three groups:
1. **Held for confirmation (5).** Kira's local sensitivity classifier flags these by keyword, and an unconfirmed memory is never answered as a fact:
   - "pharmacist at a hospital": *hospital*, read as health;
   - "accountant at a bank": *بنك*, read as finance;
   - the user's son and daughter: minors.
   This is the privacy rule doing what it was built for ("unconfirmed information never stored as fact"). The cost is a confirmation prompt, which is the safe direction. Narrowing the keywords would loosen a privacy control and would be tuned on this eval, so it was not changed. It is listed as an owner decision (§8).
2. **No memory lookup (4).** For "Suggest a dinner recipe for me", "What's the name of the app I'm building?", the musical-instrument question and the Egyptian lunch suggestion, T0 decided no memory was needed. The facts were in the top 5 when searched, and the answers ignored the user's vegetarian diet and dislikes. Fixing the router against this set would make it in-sample, so it was not changed.
3. **Ranking (2).** "أنا بشجع أنهي نادي؟" missed an active memory whose sentence mixes English and Arabic. "بنتي بتدرس إيه؟" found nothing.

The planner timed out or was skipped on every recall question, so each searched with the user's raw words only (§5).

Still open in the confirmation queue: after the Arabic and Egyptian updates, pending copies in another language or wording stay. Examples: "Work at Vodafone", and "User supports Zamalek football team" next to the active "switched … to الأهلي". The settle rule of fix 7 matches the same sentence, or the same subject and value, so a translated copy escapes it. The user would be asked to confirm what they already corrected. Settling by meaning needs embeddings to be on and a threshold measured on a separate set. It is recorded as a known issue, not fixed here.

### 2.6 Reminders with the app killed

What ran on the Android emulator:
1. The observer revokes notifications. `reminders.yaml` restarts Kira, which asks for notifications (accepted), then asks the model in the real composer for two reminders. The model calls `reminder_create` and both are listed in the Inbox. Kira is killed the way Android kills a background app.
2. `check-android-reminders.sh` checks Kira is not running and the alarms are armed. It forces deep Doze, and the first reminder must be posted on time while the device is still in deep idle.
3. It reboots the emulator. The CI emulator has a PIN, so the phone stays locked, as after a real reboot. Kira's boot receiver must re-arm the rest. The second reminder must be posted once, and the first never again.
4. It unlocks with the PIN and taps the real notification, which must open Kira on the Inbox.

Results:
- Steps 1 and 2: Pass in ui 46717335141. Exact alarm with `exactAllowReason=permission`; first reminder posted 0 s after due, deep idle state IDLE.
- Step 3 failed in ui 46717335141: 0 of 4 alarms armed after the reboot. That was a Kira bug (fix 9): Android sends `BOOT_COMPLETED` only after the first unlock, and the alarm list was in credential-protected storage. The fix is direct-boot-aware receivers, `LOCKED_BOOT_COMPLETED`, and the list in device-protected storage (codes, times and deep links only).
- With fix 9, ui [46722720836](https://github.com/kira-bots/kirabot/actions/runs/46722720836) passed step 3 while the user was still `RUNNING_LOCKED`: 4 of 4 alarms re-armed, the second reminder posted 1 s after it was due, and exactly one Kira notification.
- Step 4 then failed: the tap left the launcher on screen. That reminder had been built before the unlock, when PackageManager hides Kira's launcher activity, so its intent was empty (fix 12). Rerun with fix 12, ui [46727552815](https://github.com/kira-bots/kirabot/actions/runs/46727552815): all four steps pass. The first reminder was posted 3 s after due in deep idle. After the reboot, with the user `RUNNING_LOCKED`, 4 of 4 alarms were armed; the second reminder was posted 0 s after due and was the only Kira notification. After the PIN unlock, the tap opened Kira on the Inbox. Every Android UI workflow passed in the same run.

Earlier bugs found by this test and fixed (fix 5):
- Kira never asked for `POST_NOTIFICATIONS`;
- tapping a reminder did nothing;
- nothing re-armed alarms after a reboot;
- a deleted reminder could still fire after process death.

Separate from the emulator:
- **iOS:** not run in the simulator. iOS delivers scheduled local notifications without the app, and Kira keeps at most 64 pending (the iOS limit).
- **Device rows** (§8): natural Doze, OEM battery savers, a real reboot, iOS termination.

## 3. Held-out routing eval

Set: `evals/routing-heldout.tsv`, 74 turns that need no paired T3 machine or MCP server. It was written after the development set and kept out of tuning. Two rows that repeated development rows word for word were replaced before the first held-out run. The router was not changed after any held-out run.

Through the real app on `gpt-4o-mini` (routing-heldout [46725081246](https://github.com/kira-bots/kirabot/actions/runs/46725081246) on the final code; first run [46714981702](https://github.com/kira-bots/kirabot/actions/runs/46714981702)):

| Measure | Held-out | Development set (in-sample, 46640414776) | Target |
| --- | --- | --- | --- |
| Chit-chat with 0 tools and 1 model call | 6/6 | 40/40 | all (AT-ORCH-01) |
| Tool selection correct | 71/74 (95.9%) | 252/254 (99.2%) | ≥ 90% |
| A tool outside the labels | 1/74 (1.4%) | 1/254 | ≤ 10% |
| Retrieval with nothing needed | **14/74 (18.9%)** | 11/254 (4.3%) | ≤ 15%: **fails** |
| Memory retrieved where needed | 9/12 | 21/22 | reported |
| Planner asked / fell back | 20 / 20 (timeout 4, slow-route skip 16) | 39 asked | reported |

By slice: Egyptian Arabic 20/20, English 16/16, mixed and Franco-Arabic 11/12, indirect requests 14/14, multi-step 10/12.

Both held-out runs gave the same totals. The two multi-step misses repeated. The third miss changed between runs: the first run missed the Franco-Arabic checklist row, and the second (on the final code) missed h-eg-04 instead, an Egyptian Arabic memory question that called `history_search` rather than `memory_search`. That miss varies with the model's sampling.

Failure categories:
- **Multi-step plans (2):** "Look at my week and tell me which day is the least busy" called nothing. "Read <url> and save a two-line summary as a note" read the page but saved no note.
- **One varying miss:** in the first run, "zawed tomatoes 3ala el Groceries" (Franco-Arabic) added to the checklist and also created a note. In the second, "هو ميعاد دكتور حداد إمتى؟" searched chat history instead of memory.
- **Over-retrieval:** T0 retrieves memory on 18.9% of turns that need none. The development rate was 4.3%, after rule changes made against that same set. The gap shows the memory-word rules are fitted to the development phrasing.

Regressions: none against the development set, which still passes in every pr.yml run (`RoutingEvalTest`).

Not done: the router was not changed to fix the held-out misses. Doing so would make the held-out numbers in-sample. A fix needs a new, separate set to measure it.

## 4. OpenAI and Gemini end to end

`LiveProvidersAppTest` (suite `providers-app`) drives the app controller with both real keys. providers-app [46724538411](https://github.com/kira-bots/kirabot/actions/runs/46724538411): 32/32 passed (Gemini stream 399 chars in 694 ms; Egyptian Arabic transcript "فكرني أشتري عيش وجبنة بكره الصبح."). Previous full pass [46712546226](https://github.com/kira-bots/kirabot/actions/runs/46712546226), 32/32.

| Area | Checks |
| --- | --- |
| Chat | Both accounts added. First turn on Auto. OpenAI then Gemini chosen in the picker, with the billed model in the usage ledger matching the choice and the label. History carried from OpenAI turns to Gemini ("PELICAN-47"). Gemini streams (8 partial lengths, 399 chars in 802 ms). Gemini answers in Arabic. |
| Attachments | Gemini reads an image, a PDF and a text file, and hears an audio file. OpenAI reads an image. Refused: audio to a model that cannot hear (says so), an unsupported type, an image over 10 MB. |
| Voice messages | English ("Please remind me to call the plumber on Thursday at 5.") and Egyptian Arabic ("ذكرني أشتري عيش وجبنة بكرا الصبح.") recorded through the app's microphone port, transcribed by Gemini, sent, kept with their recording, played back. No plain WAV among the stored blobs. |
| Restart | Chat, 5 labelled replies, the chat's manual model choice and all attachments survive. |
| Errors | A bad Gemini key is reported as a settings problem, with the reply marked failed. |

Gemini Live (`GeminiLiveSmokeTest`, [46686488880](https://github.com/kira-bots/kirabot/actions/runs/46686488880), synthesized speech):
- **English:** transcript, audio answer and captions.
- **Egyptian Arabic:** transcribed, then answered and captioned in Arabic.
- **Barge-in:** the server reports the interruption 87 ms after the user starts talking over a long answer. The new question is answered, and no old audio follows the interruption.

Earlier Gemini protocol runs (model listing, tool calls, planner JSON, invalid key) are in [r1-remaining-dependencies.md §1](r1-remaining-dependencies.md#1-closed-on-github-actions-without-the-owner).

## 5. Performance and latency

All on GitHub-hosted runners; indicative only, not device numbers.

| Measure | Result | Target | Run |
| --- | --- | --- | --- |
| First reply text visible, 20 live turns, gpt-4o-mini | p50 813 ms, p95 1,696 ms | reported | [46624418806](https://github.com/kira-bots/kirabot/actions/runs/46624418806) |
| Kira's work before the provider request | p50 15–20 ms | ≤ 600 ms added (AT-ORCH-06) | [46647642827](https://github.com/kira-bots/kirabot/actions/runs/46647642827) |
| Local tool step | p95 9 ms | ≤ 50 ms | [46647642827](https://github.com/kira-bots/kirabot/actions/runs/46647642827) |
| Search at 100k messages | worst p95 125.3 ms | ≤ 300 ms | [46373234093](https://github.com/kira-bots/kirabot/actions/runs/46373234093) |
| Gemini streamed reply | 399 chars in 802 ms | reported | providers-app |
| Gemini Live, end of speech to first audio | 952 ms EN, 1,122 ms AR | ≤ 1.2 s on device (AT-LIVE-01) | 46686488880 |
| Gemini Live barge-in reported | 87 ms | ≤ 50 ms AEC on device (AT-LIVE-02) | 46686488880 |
| T3 agent run, launch to completion | 6 s | reported | 46687391823 |
| Reminder posted in deep Doze | 0 s after due | on time | ui 46717335141 |
| Query embedding added to a memory turn | at most 1 s budget, then keywords | reported | 46722781540 |

**Planner (T1) finding:** in the held-out run the planner was asked on 20 turns and fell back to T0's plan on all 20 (4 timeouts past 600 ms, then 16 skipped by the slow-route guard). Unbounded, `gpt-4o-mini` planning from a runner takes p50 909 ms. With the AT-ORCH-06 budget, T1 effectively never contributes on this route from a runner. This is a spec decision for the owner (§8), not a bug.

## 6. Issues found and fixed

All are on `r1/recovery`; each has a regression test or a CI check that fails without it.

| # | Issue | Fix | Regression evidence |
| --- | --- | --- | --- |
| 1 | Desktop chat flows never restarted Kira or checked what reached the provider. | Restart helper, "Answered by" after restart, fixture log checked for exactly one request. | `1741ebd`, `dd7e3a3`, `c4a5c88`; ui 46712482309 |
| 2 | Interrupted replies had no reason and no Retry; a 5xx pointed at settings; a stopped reply could not be regenerated. | Banner with Retry for interrupted replies; provider-error message (EN/AR); Regenerate on stopped, interrupted and failed replies. | `12ec983`; `StreamingRecoveryFlowTest`, `FailedReplyFlowTest`, Android and iOS recovery workflows |
| 3 | T3 0.1.13 threads misread: every thread looked idle, the run id for interrupt was lost, the user's prompt was labelled as the agent's reply. | Read the nested `thread` and `recentRuns`; roles from `type`/`createdBy`. | `801b6d2`; t3-agent 46687391823 |
| 4 | T3 milestones never reached the Inbox (`T3Monitor` was built but never called). | Effect adapter takes the milestone cursor before a launch and watches the thread; the controller polls every 20 s. | `801b6d2`; t3-agent "Inbox reports the completed run" |
| 5 | Android: no notification permission request, reminder tap did nothing, no re-arm after reboot, deleted reminders could fire after process death. | Permission prompt, explicit launcher intent with deep link, boot receiver with persisted alarms, cancel persisted alarms. | `32f57a0`; `NotificationDeepLinkUiTest`, reminders workflow and device check |
| 6 | Hedged statements saved as active facts; `memory_save` without a source; 200% header squeezed controls to zero. | Hedged → pending; source cited; chip shrinks first. | `9032699`; memory eval, `AdaptiveLayoutA11yUiTest` |
| 7 | Stale pending memories stayed after a correction. | Newer active memory settles same-statement and replaced-value pending copies. | `0f80690`; `MemoryEngineTest.aNewerActiveMemorySettlesPendingCopiesOfItselfAndOfWhatItReplaced` |
| 8 | Memory search keyword-only: embeddings never wired (T-R1-MEM-04 wrongly marked Done). Chat could fall back to the embedding route. | Embedding job, query embedding within 1 s, Settings switch naming the provider, ledger entries; chat roles exclude specialised routes. | `2a7a6b7`; `MemoryEngineTest`, `ProviderCoreTest`, `MemorySearchSettingTest` |
| 9 | After a reboot on a locked phone no reminder was armed until the first unlock. | Direct-boot-aware receivers, `LOCKED_BOOT_COMPLETED`, alarm list in device-protected storage. | `897e1d0`; device check step 3 |
| 10 | Voice orb ignored reduced motion on iOS and desktop. | `LocalKiraReducedMotion` from each platform; the orb draws still. | `0fcd32f`; `ReducedMotionTest` |
| 11 | A stalled provider stream spun forever. | `failWhenIdle` (180 s without an event) → Interrupted with Retry. | `897e1d0`; `StreamIdleTest`, orchestrator test |
| 12 | A reminder posted before the first unlock after a reboot opened nothing when tapped: PackageManager hid the launcher activity, so the notification held an empty intent. | Look up the launcher activity with both direct-boot match flags and name it explicitly. | `51cb8da`; device check step 4 |
| 13 | The model picker crushed each model's price badge into a one-character column: badges and price sat in one non-wrapping `Row`. Seen at the largest iOS text size; the desktop audit shows it also on a phone at 100%. | Badges wrap in a `FlowRow`. | `d5a56ca`; the new squeezed-text check in `AdaptiveLayoutA11yUiTest` (`7cfe7fb`) fails 3 of 4 picker cases on the old code ([46746763770](https://github.com/kira-bots/kirabot/actions/runs/46746763770)) and passes with the fix ([46746771605](https://github.com/kira-bots/kirabot/actions/runs/46746771605)) |

Test and flow corrections (not Kira bugs): Android landscape breakpoint expectation, `app.permission.set` not replayable (moved to an observer `--prepare` hook, and `check-ui-flows.py` now rejects non-replayable commands), the startup notification prompt, the iOS autocorrect of "changelog", the iOS version counter selector, the picker wait in the live test, the memory-search test starting its controller, and the iOS language heading checked by `label` instead of `text`.

Merged PRs: [#89](https://github.com/kira-bots/kirabot/pull/89). Earlier R1 PRs merged on 2026-11-30 and 2026-12-01 are #74 to #88.

### Harness findings (ui-test-actions v4.5.1, to report upstream)

- `keyboard.dismiss` on Android times out after 5 s reading `dumpsys input_method` and then presses nothing. It happened in two of three runs; the flow now presses Back.
- `app.permission.set` is accepted in a flow but refused by replay.
- AXe iOS trees carry no visibility or selection state, so a `visible` expectation never matches there.
- On iOS an exact `text` selector does not match a heading that a `label` selector finds (`ios/adaptive.yaml` steps 15 and 25).
- The iOS session can hang: element_not_found on a visible composer, then transport timeouts (ui-test-actions#50; one rerun of 46730567025, logged). A click can also return HTTP 504 `driver_timeout` with the target on screen (tour step 13 in 46747462867 attempt 1; logged, rerun passed).

## 7. OpenCode

See [opencode-feasibility.md](opencode-feasibility.md). In short:
- OpenCode is a coding agent, not a model provider.
- R1 adds no OpenCode integration of its own. Kira reaches OpenCode through T3 Code, which lists OpenCode as an agent provider, and §2.4 ran a real OpenCode agent that way. That keeps OpenCode behind T3's pairing, approvals, Inbox and audit, which R1 already has.
- A direct OpenCode connector would be a new integration type: R2 scope, with its own ADR.

## 8. What needs physical devices, credentials, accounts or an owner decision

**Owner decisions**
1. **Planner budget (AT-ORCH-06).** With 600 ms, T1 falls back on every asked turn from a runner on `gpt-4o-mini` (§5). Options:
   - keep 600 ms and accept T0's plan;
   - raise the budget for T1 only, which adds latency to about 1 in 4 turns;
   - configure a faster Fast-route model and re-measure.
   Kira's code was not changed: the target is in the spec.
2. **Over-retrieval on held-out turns (18.9% vs ≤ 15%).** Fixing it needs a new labeled set to measure against, so the held-out set stays clean.
3. **Memory retrieval (AT-AMEM-04, recall@5 ≥ 0.85).** English is 0.75 and Arabic 0.58 (§2.5). Two levers decide most of it, and both trade off against something else:
   - the sensitivity keywords: workplaces like "hospital" or "bank" make a plain job fact wait for confirmation, and children always do;
   - T0 skipping memory for preference-dependent requests.
   Either change needs a new eval set and your call on the privacy side.
4. **Translated pending copies** stay in the confirmation queue after an Arabic correction (§2.5). The likely fix settles them by embedding similarity when memory search is on.

**Physical devices** (details in [r1-remaining-dependencies.md §4](r1-remaining-dependencies.md#4-needs-physical-devices)):
- live voice latency and echo-cancelling barge-in on speaker and Bluetooth;
- a phone call interrupting a recording;
- reminders through natural Doze, OEM battery savers and a real reboot, and iOS termination;
- App Link and Universal Link pairing;
- the biometric prompt;
- TalkBack and VoiceOver;
- on-device performance.

**Credentials:** `ANTHROPIC_API_KEY` and `OPENROUTER_API_KEY` repository secrets, for the Anthropic and OpenRouter live suites. Not used in this campaign, as asked.

**Accounts:** Play Console, App Store Connect / TestFlight and an Apple Developer ID, only when the owner decides to publish (AT-REL-03).

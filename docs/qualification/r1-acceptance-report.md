Owner: Sol 6.2 (lead) · Date: 2026-12-03 (Africa/Cairo) · Status: In review. CI, emulator, simulator and live-API evidence only; physical devices, owner credentials and store accounts pending.

# Kira Bot R1: final acceptance report (2026-12-02)

This report closes the campaign the owner approved on 2026-12-02: optimize the T1 planner within its 600 ms budget, finish the remaining R1 work, and test Android and iOS end to end through the real UI. It updates the [R1 completion report](r1-completion-report.md) of 2026-12-01 where they differ. What still needs the owner is in [r1-remaining-dependencies.md](r1-remaining-dependencies.md).

Rules followed:
- Every build, test, emulator and simulator ran on GitHub Actions. ui-test-actions is v4.5.6, pinned to `218dfdb2aab8e3e3c45cfdc3766c9b761c1448f2`. This campaign released v4.5.2 to v4.5.6 to fix harness bugs it found (§6).
- Live calls used the repository's `OPENAI_API_KEY` and `GEMINI_API_KEY` secrets through the dispatch-only `live-openai.yml`. No key was typed into the app. The live UI suites point the app at a relay on the runner, and the relay adds the key outside the app.
- No Anthropic or OpenRouter key was used.
- Fixes came with regression tests. No assertion was weakened. One scenario was left out on one target: the live iOS flow has no Arabic typing, because AXe types ASCII only (§7).
- A rerun that passed is not counted as proof that an intermittent fault is fixed. Infrastructure reruns are listed with their cause.
- **CI (emulator)** and **CI (simulator)** results are not device results. Runner latencies are indicative, not device numbers.
- The planner held-out set and the second routing held-out set (`routing-heldout2.tsv`) were never used to change Kira. The first routing held-out set had its failures read while fixing bugs, so it is reported as seen, not as independent evidence.

## Bottom line

- **All five targets pass the full UI suite through the real UI**, in one run on the final code (ui [47085358912](https://github.com/kira-bots/kirabot/actions/runs/47085358912)): Android 18/18, iOS 20/20, macOS 3/3, Windows 3/3, Linux 4/4, 1,183 steps (§2.1).
- **Real OpenAI and Gemini pass end to end through the UI on Android and iOS.** The live Android flow passed 135/135 steps; live iOS passed 121/121 steps with 23 relay calls, all HTTP 200 (live [47095529041](https://github.com/kira-bots/kirabot/actions/runs/47095529041), §2.2, §2.3). iOS got there once the simulator's push service stopped flooding the logs (§2.3) and two harness bugs were fixed (ui-test-actions v4.5.5, v4.5.6).
- **OpenAI and Gemini work through the app**: chat, model switching, streaming, Arabic, attachments, voice messages and restart passed 32/32. The live voice probes passed for both providers (§5).
- **The T1 planner now usually answers within 600 ms**, with the budget unchanged: 92–96% of development turns and 77–84% of held-out turns from a runner, up from 0–2% (§3). Held-out memory recall as deployed went from 32% to 56–63%, and Arabic and Egyptian Arabic from none of 10 found to 3–6 of 10.
- **Routing meets its tool-selection and over-retrieval targets on unseen turns, but AT-ORCH-01 does not:** 4/6 on held-out 2, and 34/38 on held-out 3 after the 2026-12-05 change, which was designed on a new development slice. AT-AMEM-04 for Arabic is met on the chat path on both fresh 480-question sets: `final5` (89.0%, CI 85.0–92.1%, #192) and `final6` after hybrid step 2 (#219, #222): **90.7% (95% CI 86.8–93.5%, 91.5% overall, 94.6% given stored)**, with every individual Arabic dialect and Franco-Arabic reaching ≥ 85.0% (Maghrebi 85.0%, Franco-Arabic 85.0%, Gulf 88.3%, Egyptian 91.7%, Levantine 91.7%, MSA 96.7%) and `SLOW_ROUTE` misses dropping to 8/36 (§4.2, §7). The retriever alone, without the planner's queries or the rewrite, reaches 82.0% Arabic on `final6` (81.3% on `final5`).
- **17 Kira bugs were found and fixed in the campaign**, each with a regression test or CI check (row 12 of the table is a fault in the routing eval, not in Kira). **The 2026-12-03 audit's issues are closed in CI except the physical-device verification rows**: #102's ownership logic is tested on JVM (device pending), #106's mobile App Link / Universal Link routing and `.well-known` templates landed in [#217](https://github.com/kira-bots/kirabot/pull/217) (physical device + real domain pending), and #109's cross-domain SPI boundary rule landed in [#220](https://github.com/kira-bots/kirabot/pull/220) (§6). 9 harness bugs were fixed upstream and released in ui-test-actions v4.5.2–v4.5.6 (§6).

## 1. Evidence matrix

Legend: **Pass**: the scenario ran and every check passed. **Pass (fixed)**: a run found a Kira bug, it was fixed with a regression test, and a later run passed. **Fail**: measured below its target, with the reason. **Not passing**: the scenario does not complete on that target, with the cause. **Device**: needs physical hardware (§8).

| Area | Scenario | Android emulator | iOS simulator | macOS | Windows | Linux | Evidence |
| --- | --- | --- | --- | --- | --- | --- | --- |
| UI suite | All non-live flows through the real UI, scripted provider | Pass (18/18) | Pass (20/20) | Pass (3/3) | Pass (3/3) | Pass (4/4) | §2.1 |
| Live chat | Both providers set up in the app's screens; chat, model switching, Arabic (Android), memory save and recall, Space isolation, Stop, Regenerate, restart; real OpenAI and Gemini | Pass (fixed) | Pass (121/121) | n/a | n/a | n/a | §2.2, §2.3 |
| Providers | Chat, switching, streaming, Arabic, attachments, voice messages, restart, bad key; real OpenAI and Gemini through the app's controller | | | | | Pass (32/32) | §5 |
| Live voice | OpenAI Realtime and transcription; Gemini Live English, Egyptian Arabic and barge-in (protocol, not the app's audio) | | | | | Pass | §5 |
| T1 planner | Within 600 ms, recall@5 and memory decisions, development and held-out sets | | | | | 92–96% dev; 77–84% held-out (Fail) | §3 |
| Routing | Held-out 2: tool selection, outside labels, needless memory searches | | | | | Pass | §4 |
| Routing | AT-ORCH-01 chit-chat with one call, held-out 2; held-out 3 after the 2026-12-05 change | | | | | Fail (4/6; 34/38) | §4.1 |
| Routing (Gemini) | Independent held-out 2 & held-out 3 on `gemini-3.5-flash-lite` | | | | | Held-out 2: Fail (77.1%, 5/6); Held-out 3: AT-ORCH-02 Pass (91.1%), AT-ORCH-01 Fail (32/38) | §4.1 |
| Memory | AT-AMEM-01, -02, -03, -06 | | | | | Pass | §4 |
| Memory | AT-AMEM-04 recall@5, Arabic | | | | | Pass on the chat path (`final6` 0.907, CI 0.868–0.935; `final5` 0.890, CI 0.850–0.921); retriever alone 0.820 | §4.2 |
| Chat | A sent turn is brought into view (bug 17) | Pass (fixed) | shared code | shared code | shared code | unit test | §6 |

Desktop columns ran on GitHub's macOS, Windows and Linux runners. The provider, voice, planner, routing and memory rows ran on a Linux runner against the live APIs; their latencies are runner numbers.

## 2. Mobile and desktop UI through ui-test-actions

Every flow drives the real app through its accessibility tree: AXe on the iOS simulator, an accessibility daemon on the Android emulator, macOS AX, Windows Java Access Bridge and Linux AT-SPI. Each run's `initial.tree.json` was checked for its engine and node count, and each flow's `report.json` for its status and step count, not only the job's conclusion.

### 2.1 Full UI suite on the final code (ui-test-actions v4.5.6)

ui [47085358912](https://github.com/kira-bots/kirabot/actions/runs/47085358912) ran every target on `d6cdd3b`, PR #90's head. Each flow's `report.json` and each target's first tree were checked:

| Target | Nodes in the first tree | Flows passed | Steps |
| --- | --- | --- | --- |
| Android emulator | 35 | 18/18 | 575 |
| iOS simulator | 23 | 20/20 | 456 |
| macOS | 48 | 3/3 | 48 |
| Windows | 73 | 3/3 | 50 |
| Linux | 55 | 4/4 | 54 |

How iOS got from 13–19/20 to 20/20 on 2026-12-03, with no assertion weakened:
- **A loaded simulator, not Kira.** In ui 47040096408 the iOS 26.2 simulator logged 1,021,955 lines in five minutes, 776,818 of them from `apsd` (Kira: 4,060). The two `diagnosticd` processes averaged 33% and 43% CPU, `modelcatalogd` 72%, and the load average reached 486. [`quiet-simulator.sh`](../../testing/ci/quiet-simulator.sh) now turns `apsd` logging off (the service keeps running) and stops `modelcatalogd` after boot. Back to back on the same code, the load-average median fell from 76 to 37 and the log volume from 1,113,895 to 297,291 lines; iOS went from 17/20 (47068614816) to 19/20 (47069049820). Kira's own CPU was unchanged (mean 19–23%).
- **Harness bugs** (§6): an iOS `text.clear` of a field it could not read answered `cleared: true` without deleting, so the rename typed after "Plan the organize tes" (v4.5.5, #75); v4.5.5 then reported a correctly typed passphrase as a mismatch (v4.5.6).
- **Flow corrections:** the rename flow now fails at the clear if any of the old title remains; the gallery's "switch to dark" step ran while the gallery was already dark (Kira's default) and tested nothing, so it now checks the dark start, switches to light, then back; evidence uploads also run when a job times out.

### 2.1.2 UI audit redesign (2026-12-04)

The redesign from the UI audit adds native iOS bars and menus, a message action row under each message (long press) and a larger logo. On `audit/ui-ux`: Android 19/19, macOS 3/3, Windows 3/3 and Linux 4/4 (ui [47221211075](https://github.com/kira-bots/kirabot/actions/runs/47221211075)); iOS 20/20, 475 steps (ui [47232664189](https://github.com/kira-bots/kirabot/actions/runs/47232664189), on the final flow order). Fixes found on the way: native menus were rebuilt with new click callbacks on every recomposition (`NativeMenuItemsTest`), and the iOS workspace flow expected Back to return to Chats where the redesign returns to the screen that opened Settings. The first-menu behaviour on a fresh simulator is in §7 (#146).

### 2.1.3 R1 mobile UI follow-up (2026-12-05)

On main at `23ea5477`, the scheduled run passed all 19 Android emulator flows (599 steps) and all 20 iPhone simulator flows (475 steps). These counts come from the individual flow reports. Screenshots and accessibility trees are under `kira-ui/evidence/` in each artifact. [Android evidence](https://github.com/kira-bots/kirabot/actions/runs/47510944735/artifacts/15930050430) · [iPhone evidence](https://github.com/kira-bots/kirabot/actions/runs/47510944735/artifacts/15930099484)

| Surface | Evidence to inspect |
| --- | --- |
| Onboarding, tour, Settings, gallery and adaptive layout | `smoke/`, `tour/`, `theme/`, `gallery/` and `adaptive/`. App lock enable, lock, unlock and disable have separate reports. |
| Chat, model picker and message actions | `picker/`, `turns/`, `recovery/` and `streaming/`. The reports distinguish the rendered response, the retry and the individual edit and regenerate actions. |
| Spaces, Search, archive, trash, memory and backup | `workspace/` and `organize/` cover switching Spaces, finding a conversation, forgetting a memory across restart, backup restoration, diagnostics and the archive/restore path. |
| Inbox, Today, reminders, T3 machines and MCP | `reminders/`, `notification-tap/`, `remote/` and `tour/` cover reminder delivery, opening Inbox, and machine and server forms. |

The focused audits cover first-launch controls, file-picker cancellation, recording and discarding a voice message, the Live Voice setup entry, quiet hours and message actions. The Android audit passed nine flows. The iPhone audit passed nine flows after its keyboard prelude and failed the separate touch-target gate. Search and More each exposed a 44 × 36 pt accessibility frame against the 44 × 44 pt minimum. Record and Voice measured 48 × 48 pt. All four Android actions measured 48 × 48 dp. [Android audit](https://github.com/kira-bots/kirabot/actions/runs/47497968887/artifacts/15923746698) · [iPhone audit](https://github.com/kira-bots/kirabot/actions/runs/47497968887/artifacts/15931763186) · [Target measurements](https://github.com/kira-bots/kirabot/issues/137#issuecomment-7434606945)

All 18 Android layout tours passed across compact, standard and tablet viewports, in English and Arabic at 100%, 150% and 200%. The iPad Air simulator passed all six tours, including dismissing Files, returning to the composer and opening Live Voice. The compact iPhone passed five of six and the standard iPhone passed two of six on `b8484cee`. At large text, the compact failure occurred at Pair Device and the four standard failures at Setup Guide. The iPhone accessibility categories used for the three scales were `large`, `accessibility-medium` and `accessibility-large`. [Compact](https://github.com/kira-bots/kirabot/actions/runs/47497959512) · [Standard](https://github.com/kira-bots/kirabot/actions/runs/47497962275) · [Tablet](https://github.com/kira-bots/kirabot/actions/runs/47497966031)

At Arabic 150% on the iPhone simulator, the native Back chevron points right and tapping it returns from Search to Chat. On the repeated-navigation branch, Android passed 33 steps and iPhone passed 31, including returning from Settings to Inbox and restoring the selected conversation and Space after backgrounding. [Arabic Back screenshot and report](https://github.com/kira-bots/kirabot/actions/runs/47498090900/artifacts/15926019396) · [Android navigation](https://github.com/kira-bots/kirabot/actions/runs/47499301228/artifacts/15924886675) · [iPhone navigation](https://github.com/kira-bots/kirabot/actions/runs/47499301228/artifacts/15929050387)

After the scroll adjustment on `9a4d8b5a`, all eight English and Arabic large-text iPhone tours opened Setup Guide and Pair Device. The standard iPhone passed all six tours. The compact iPhone passed five and stopped in English 100% when Files Cancel returned `stale_snapshot`. The original report did not record the subtype. Six Cancel taps completed in a separate v4.5.7 diagnostic. Its English 200% tour later stopped at Raw Activity with `action_outcome_unknown`, without a ledger entry or a failure screenshot. [Compact replay](https://github.com/kira-bots/kirabot/actions/runs/47519160654) · [Standard replay](https://github.com/kira-bots/kirabot/actions/runs/47519163787) · [v4.5.7 diagnostic](https://github.com/kira-bots/kirabot/actions/runs/47532012734)

| Merged change | GitHub-hosted Android emulator and iPhone simulator evidence before merge |
| --- | --- |
| Chat model and Space controls (#154) | At `ca907f7d`, Android passed all 20 workflows and iPhone passed all 22 in 35 min 40 s. The iPhone Picker reopened the selected Beta model after restart, Turns verified the edited branch, and Adaptive opened Settings in English and Arabic at accessibility-extra-large text. In the English menu capture only part of the last row, Component gallery, is visible. That flow exercised Settings. [Android](https://github.com/kira-bots/kirabot/actions/runs/47547520164/artifacts/15944014310) · [iPhone](https://github.com/kira-bots/kirabot/actions/runs/47547520164/artifacts/15948199411) |
| Saved and pending memory editing (#177) | The Workspace flows verify the exact saved sentence after restart, Created and Edited history, cancellation without an edit, and a pending memory still awaiting review after editing and restarting. The full replay passed on `b2e74514`. [Android](https://github.com/kira-bots/kirabot/actions/runs/47520397327/artifacts/15933762543) · [iPhone](https://github.com/kira-bots/kirabot/actions/runs/47520397327/artifacts/15939539430) |
| Gallery controls at large text (#172) | The full replay passed on `ce12d6d3`, including the Gallery theme and layout assertions. The iPhone session used 36 min 12 s of its 60 min budget. [Android](https://github.com/kira-bots/kirabot/actions/runs/47520376474/artifacts/15933798640) · [iPhone](https://github.com/kira-bots/kirabot/actions/runs/47520376474/artifacts/15937268779) |
| Streaming, archive and restore (#161) | The full replay passed on `971f0c85`. Android tapped Archive after permanently deleting the last trashed conversation and then restored the chat. iPhone observed Stop and the partial response together before the fixture released the final chunk. [Android](https://github.com/kira-bots/kirabot/actions/runs/47522044625/artifacts/15934771039) · [iPhone](https://github.com/kira-bots/kirabot/actions/runs/47522044625/artifacts/15939562006) |

At `41757231`, all twelve compact and standard iPhone tours completed in English and Arabic at the three type sizes. Each tour waited for two equal, fully visible Files Cancel frames, tapped once, checked the picker closed and returned to the composer. All twelve reached Raw Activity. [Compact iPhone](https://github.com/kira-bots/kirabot/actions/runs/47546921726/artifacts/15946502173) · [Standard iPhone](https://github.com/kira-bots/kirabot/actions/runs/47546932103/artifacts/15949240043)

In the compact Arabic 150% Files case, the Cancel center measured y=58 pt during preparation and appeared near y=78 pt in the later screenshot. The driver resolved the selector again, tapped once and dismissed Files. The report records the snapshot identifier used for the tap. [Compact Arabic evidence](https://github.com/kira-bots/kirabot/actions/runs/47546921726/artifacts/15946502173)

The short Edit message and Pair machine sheets filled the iPhone presentation on both sheet-fix builds. On `b2bed3bf`, the Android emulator also passed all 37 Organize steps, including the clipboard overlay wait and a single Copy as JSON tap. The iPhone simulator session passed in 45 min 15 s. [Before the sheet fix](https://github.com/kira-bots/kirabot/actions/runs/47540414248/artifacts/15943704133) · [After the sheet fix](https://github.com/kira-bots/kirabot/actions/runs/47540439562/artifacts/15947535525) · [Android export](https://github.com/kira-bots/kirabot/actions/runs/47543148141/artifacts/15942833100) · [Final iPhone run](https://github.com/kira-bots/kirabot/actions/runs/47546958611/artifacts/15948578256)

The light launcher capture on `513ed55b` opened Kira by tapping a reminder banner. That capture provides no light icon launch evidence. The dark capture in the same artifact shows the SpringBoard icon. The cause of a separate, earlier failure to open Kira after a dark Home Screen tap remains unresolved. [Banner screenshot and target metadata](https://github.com/kira-bots/kirabot/actions/runs/47540414248/artifacts/15943704133) · [Launcher issue](https://github.com/kira-bots/kirabot/issues/188)

Physical-device evidence is still needed for the first native menu tap on a fresh iPhone, VoiceOver and TalkBack traversal, microphone permission and interruptions, importing a real file, biometric prompts, and reminder delivery under natural power management. The simulator recording audit pre-granted microphone access. [First-menu issue](https://github.com/kira-bots/kirabot/issues/146)

### 2.1.1 Earlier suite on ui-test-actions v4.5.4 (history)

Android, macOS, Windows and Linux ran in ui [46954038808](https://github.com/kira-bots/kirabot/actions/runs/46954038808) on the v4.5.4 pin. iOS ran in ui [46972614143](https://github.com/kira-bots/kirabot/actions/runs/46972614143), after the iOS job's time limit was raised (the first run's iOS job was cut off mid-session with no evidence, §6). Between the two commits only the live flows and that limit changed.

| Target | Engine, nodes in the first tree | Flows passed | Steps |
| --- | --- | --- | --- |
| Android emulator | accessibility daemon, 35 | 18/18 | 568 |
| macOS | AX, 48 | 3/3 | 48 |
| Windows | Java Access Bridge, 73 | 3/3 | 50 |
| Linux | AT-SPI, 55 | 4/4 | 54 |
| iOS simulator, attempt 1 | AXe, 23 | 19/20 | 419 in the passing flows |
| iOS simulator, attempt 2 | AXe, 23 | 11/20 | — |

**The iOS gallery flow did not pass.** In attempt 1 it stopped at step 15: a scroll to the menu trigger timed out in the driver (HTTP 504), although the tree read after the failure shows the trigger on screen, and the screenshot two steps earlier had taken 10.4 s against its 10 s limit. So its dark-theme steps, fixed after ui 46936044279, have not yet run on iOS.

Attempt 2 reran the iOS job once to reach those steps. It is reported, not counted. It failed more widely, and every failure traces to a slow simulator:
- `streaming`: the fixture's 7 s stream ended before the 3 s Stop check;
- `reminders`: AXe repeated a space, and iOS's double-space shortcut typed a period (`Reminder.   test: …`). The harness caught it as `text_mismatch`;
- `gallery` and `adaptive` lost their responses;
- the session then stopped answering, so the four app-lock flows did not run.

These are the same load effects as live iOS (§2.3). No further reruns were made.

The suite covers onboarding and the tour, chat with streaming, Stop, retry and recovery, the model picker, Spaces, attachments, organize and search, reminders and notifications, app lock, voice, adaptive layout at 200% text and in Arabic, the tablet layout, theme and the component gallery.

How it got here:
- ui [46904627487](https://github.com/kira-bots/kirabot/actions/runs/46904627487) on v4.5.3: Android 18/18 and all desktop flows passed; iOS 5/18, because `ios/notifications.yaml` restarted Kira while the launch's permission prompt was pending (§6, flow corrections).
- ui [46936044279](https://github.com/kira-bots/kirabot/actions/runs/46936044279) on the v4.5.4 candidate: Android 18/18, macOS 3/3, Windows 3/3, Linux 4/4, iOS 19/20. The one failure was the gallery's dark-theme tap on a clipped switch, a flow fault fixed in 92ca3aa.

### 2.2 Live Android: real OpenAI and Gemini through the real UI

`ui-live-android` sets up both providers from the app's own screens, then chats, switches models, sends Arabic, saves and recalls memories, checks Space isolation, stops a long reply and restarts. A relay on the runner adds the key and logs every call.

- [46920839912](https://github.com/kira-bots/kirabot/actions/runs/46920839912): **passed 135/135 steps**; 19 relay calls, all HTTP 200, no problems.
- [46961310612](https://github.com/kira-bots/kirabot/actions/runs/46961310612), final flow on ui-test-actions v4.5.4 with a read-back check after every typed field: **passed 135/135 steps**; 17 relay calls (7 answered by `gpt-4o-mini`, 10 by `gemini-3.5-flash-lite`), all HTTP 200, 0 problems from the relay check.

Before that, the live Android flow found Kira bugs 4, 5, 9 and 17 and the harness bug #63 (§6).

### 2.3 Live iOS: passing

`ui-live-ios` runs the same flow without the Arabic steps (AXe types ASCII only). **Live [47095529041](https://github.com/kira-bots/kirabot/actions/runs/47095529041) on `d6cdd3b` passed 121/121 steps**, with 23 relay calls (7 OpenAI, 16 Gemini), all HTTP 200. It is the first completed run, on the quieted simulator (§2.1).

Earlier runs did not complete. Every stop was traced; none was a Kira fault after bug 17:

| Run | Stopped at | Cause |
| --- | --- | --- |
| [46803648288](https://github.com/kira-bots/kirabot/actions/runs/46803648288) | Arabic typing | AXe types ASCII only (HTTP 502); Arabic removed from the iOS flow |
| [46904814540](https://github.com/kira-bots/kirabot/actions/runs/46904814540) | step 66 | a correct insert's answer lost after 38 s: harness #65, fixed |
| [46920912371](https://github.com/kira-bots/kirabot/actions/runs/46920912371) | step 16 | a wait's only read outlasted it: harness #66, fixed |
| [46928233871](https://github.com/kira-bots/kirabot/actions/runs/46928233871) | step 7 | AXe repeated a key (`127.0..0.1`); caught as `text_mismatch`, AXe limitation |
| [46933835913](https://github.com/kira-bots/kirabot/actions/runs/46933835913) | step 6 | a tap was resent after a serve timeout: harness #67, fixed |
| [46936143979](https://github.com/kira-bots/kirabot/actions/runs/46936143979) | step 73 of 122 | the 700-word reply ended before the duplicate-Stop check; flow reply length changed (§6) |
| [46942319944](https://github.com/kira-bots/kirabot/actions/runs/46942319944) | step 41 | driver_timeout; each typed field had taken 20–66 s after the first provider was saved (5–10 s in the other iOS flows) |
| [46952648402](https://github.com/kira-bots/kirabot/actions/runs/46952648402) | step 38 | a screenshot of a settled screen timed out (driver_timeout) |

The last run sampled CPU every 5 s ([`sample-cpu.sh`](../../testing/ci/sample-cpu.sh)). The host's load average stayed between 161 and 428 (median 198) for the whole session. The simulator's `diagnosticd` took 73% of a core on average and `apsd` 17%; Kira took 11% and AXe 6%, and Kira wrote nothing to its console. So the slowness is the runner's simulator, not Kira being busy. Before it stopped, that run set up the relay provider through the UI, sent a question and got OpenAI's correct answer with its route label and no error banner.

What iOS does have:
- every non-live iOS flow (§2.1), including chat, streaming, Stop, recovery, the picker, Spaces, reminders and notifications, against a scripted provider;
- the same provider, attachment and voice-message checks on the shared Kotlin code through the app's controller (§5);
- the chat-follow fix (bug 17) in shared code, unit-tested and proven on Android.

This is a simulator on a GitHub runner, not an iPhone. Device behaviour (audio, notifications under real power management, VoiceOver) still needs hardware (§8).

## 3. T1 planner: model, hedging and the 600 ms budget

**Why T1 timed out.** Without a route given the Fast role, T1 fell back to the chat model. On OpenAI that was `gpt-4o-mini`, which plans in p50 909–938 ms from a runner, so every asked turn missed 600 ms. The slow-route guard then skipped T1 entirely. In the held-out routing run of 2026-12-01 T1 was asked 20 times and answered 0 times.

**What changed (#90).**
- On an account whose Fast role has no route of its own, T1 now uses the provider's planner model: `gpt-5.4-mini` with reasoning effort `none` on OpenAI, and `gemini-3.5-flash-lite` with minimal thinking on Gemini.
- If the provider refuses that model, T1 goes back to the route's own model and does not try it again.
- T1 sends identical calls in parallel and the first valid plan wins: three for `gpt-5.4-mini`, two for flash-lite. The calls still running are cancelled and billed as estimates.
- T1 now runs wherever the Space has memories, except on short small talk, and no longer only where T0 asks for it.
- The slow-route guard now pauses after 4 misses in the last 5 calls, not 2 in a row.
- The budget is still 600 ms. Security, Space isolation, permissions and approvals are unchanged: T1 only proposes searches, and T0's plan is merged in.

**Sets.**
- `app/shared/src/desktopTest/resources/evals/planner-dev.tsv`: 48 turns, used for every choice.
- `…/evals/planner-heldout.tsv`: 64 turns, written separately and never used to change Kira.

Both sets cover English, Arabic, Egyptian Arabic and complex requests, against a seeded Space of memories.

**Development set** (choices made here):

| Candidate | p50 | p95 | Within 600 ms | Recall@5 as deployed | Memory decision as deployed | Cost / 1,000 plans | Run |
| --- | --- | --- | --- | --- | --- | --- | --- |
| T0 alone (floor) | — | — | — | 27% | 63% | $0 | 46801388844 |
| `gpt-4o-mini` (old default) | 873 ms | — | 2% | — | — | — | 46794046103 |
| `gpt-5.4-mini`, 2 calls | 552 ms | 725 ms | 77% | 63% | 77% | $0.72 | 46801388844 |
| `gpt-5.4-mini`, 3 calls (**chosen**) | 536 ms | 607 ms | 92% | 73% | 83% | $1.07 | 46801388844 |
| `flash-lite`, 2 calls (**chosen**) | 518 ms | 595 ms | 96% | 77% | 90% | $0.32 | 46801388844 |
| `flash-lite`, 3 calls | 511 ms | 569 ms | 98% | 77% | 88% | $0.49 | 46801388844 |

All plans were valid JSON.

**Held-out set** (measured, not tuned):

| Candidate | p50 | p95 | Within 600 ms | Recall@5 as deployed (en/ar/eg/cx) | Memory decision as deployed | Cost / 1,000 plans | Run |
| --- | --- | --- | --- | --- | --- | --- | --- |
| T0 alone (floor) | — | — | — | 32% (6/10, 0/10, 0/10, 7/11) | 64% | $0 | 46798632220 |
| `gpt-4o-mini` | 938 ms | 1,262 ms | 0% | 32% | 64% | $0.06 | 46798632220 |
| `gpt-5.4-mini`, 1 call | 596 ms | 835 ms | 52% | 51% | 73% | $0.36 | 46798632220 |
| `gpt-5.4-mini`, 2 calls | 561 ms | 643 ms | 75% | 61% (6/10, 6/10, 4/10, 9/11) | 73% | $0.72 | 46798632220 |
| `flash-lite`, 1 call | 631 ms | 745 ms | 31% | 39% | 66% | $0.16 | 46798632220 |
| `flash-lite`, 2 calls | 574 ms | 643 ms | 69% | 54% | 73% | $0.32 | 46798632220 |
| `gpt-5.4-mini`, 3 calls (**deployed**) | 539 ms | 637 ms | 84% | 63% (8/10, 5/10, 4/10, 9/11) | 77% | $1.07 | [46802847658](https://github.com/kira-bots/kirabot/actions/runs/46802847658) |
| `flash-lite`, 2 calls (**deployed**, second run) | 573 ms | 659 ms | 77% | 56% (6/10, 5/10, 3/10, 9/11) | 78% | $0.32 | [46802847658](https://github.com/kira-bots/kirabot/actions/runs/46802847658) |

The last two rows are one confirmation run of the deployed setup, made after the development-set choice and not used to change it. Against two calls on the earlier day, three calls on gpt-5.4-mini answered within the budget more often (84% against 75%) and made slightly better memory decisions (77% against 73%). It also searched memory when none was needed more often: 22% of those turns against 13%, or 17% for T1's raw plans before T0's plan was merged in. Those searches stay inside the active Space; the cost is extra context, not exposure. The same flash-lite setup measured 69% and then 77% on the two days, so day-to-day network variation alone is several points.

**What the held-out set shows.**
- The new planner roughly doubles Arabic and Egyptian Arabic recall over T0 alone, which found none of them.
- It still misses 600 ms on about a quarter to a third of held-out turns. The late answers mostly land between 600 and 720 ms, so the budget, not plan quality, limits recall.
- The single-call runs were 50–125 ms slower on the held-out day than on the development day, so part of the difference between the sets is network time.
- Five held-out turns were treated as short small talk and skipped T1, and one of them needed a memory. The rule was not changed, because the held-out set is what found it.

**End to end through the app** (openai-bench [46800000449](https://github.com/kira-bots/kirabot/actions/runs/46800000449); 20 live turns, `gpt-4o-mini` as the chat model, `gpt-5.4-mini` planning):
- first reply text p50 557 ms, p95 1,736 ms, against 813 ms and 1,696 ms before ([46624418806](https://github.com/kira-bots/kirabot/actions/runs/46624418806));
- prompt cache hit ratio 88.5%;
- cost $0.0111 for the run;
- token targets AT-TOK-01 met (uncached input at turn ~20: 153; total p95 6,561).

That conversation started with no memories, so T1 was asked on only 4 turns. Two calls missed by 4 ms and 32 ms, and the old guard then skipped two more turns. That led to the 4-in-5 guard.

**Not met.** With the deployed setup, T1 answers within 600 ms on 92–96% of development turns but only 77–84% of held-out turns from a runner. Device numbers are pending (§8).

## 4. Routing and memory quality

**Method.**
- Routing changes were designed on the development sets only: `routing.tsv` (254 turns) and `routing-dev2.tsv` (44 turns of tool requests that say "my", plus memory controls).
- `routing-heldout2.tsv` (70 turns in five slices: Egyptian Arabic, English, mixed and Franco-Arabic, indirect requests, multi-step tasks) was written before any dev2 result. It was run once, on the final routing code, and not used to change Kira.
- The first held-out set (`routing-heldout.tsv`, run 46812123830) had its failures read while bugs were being fixed, so it is reported as seen, not as independent evidence.
- The memory eval (`memory-quality.json`) is the AT-AMEM gate set. It was used to diagnose the faults in §6 (bugs 14–16), so its results below are not independent evidence of those fixes.

**Routing, before and after** (`gpt-4o-mini` as the chat model, through the app):

| Set | Run | Chit-chat with 1 call (AT-ORCH-01) | Tool selection (≥ 90%) | Outside labels (≤ 10%) | Memory searched for nothing (≤ 15%) | Memory found where needed | Planner fallbacks |
| --- | --- | --- | --- | --- | --- | --- | --- |
| dev, before | [46813959970](https://github.com/kira-bots/kirabot/actions/runs/46813959970) | 36/40 (eval race, bug 12) | 99.2% | — | 11.8% | 22/22 | — |
| dev, after | [46890468811](https://github.com/kira-bots/kirabot/actions/runs/46890468811) | 40/40 | 99.6% | 0.0% | 6.3% | 21/22 | 6 |
| dev2, before | [46876105863](https://github.com/kira-bots/kirabot/actions/runs/46876105863) | 1/2 | 93.2% | — | 27.3% | 8/9 | 15 |
| dev2, after | [46884761576](https://github.com/kira-bots/kirabot/actions/runs/46884761576) | 2/2 | 93.2% | 2.3% | 9.1% | 7/9 | 1 |
| **held-out 2** (once, final code) | [46893320013](https://github.com/kira-bots/kirabot/actions/runs/46893320013) | **4/6 (not met)** | **94.3%** | **1.4%** | **14.3%** | **12/13** | 7 |

What the held-out run shows:
- Tool selection, tools outside the labels and needless memory searches meet their targets on turns never used for tuning. The needless-search rate (14.3%) is close to its 15% limit.
- AT-ORCH-01 is not met. "صباح الفل يا كيرا" (an Egyptian greeting the social list lacks) and "ugh, Mondays..." (venting) each took three planner calls before a plain reply. The answers were correct; the cost is latency and planner tokens. The rule was not changed after this run, because the held-out set found it.
- The four mis-selected turns are model choices: a salary sum answered without the calculator, a date answered with extra calculator calls, a meeting question with no tool call, and a URL read without the note save.

### 4.1 AT-ORCH-01 follow-up (2026-12-05)

**Method.**
- `routing-heldout3.tsv` (56 turns: 38 chit-chat in English, Egyptian and other Arabic, mixed and Franco-Arabic; 18 controls that open socially but ask for something) was committed first, in c2d5813, before any router change.
- No offline test reads held-out 3. It was run once, on the final code (5c23957).
- The change was designed on a new development slice, `routing-dev3.tsv` (48 turns, written after held-out 3 was frozen). Its phrases do not repeat held-out 3, and the offline test checks that dev3 repeats no earlier set.
- Limit: the same author wrote both sets and the change, so held-out 3 is less independent than a set written by someone else.

**Change** (`DeterministicRouter`, [PR #149](https://github.com/kira-bots/kirabot/pull/149)):
- Social turns are also recognised by their form:
  - open greeting formulas ("صباح <anything>", "مساء <anything>", "happy <x>");
  - laughter;
  - interjections;
  - emoji-only turns.
- A statement of up to four words is small talk when it has no request word, no memory, history or T3 signal, and no calendar noun.
- A bare day or time word in such a turn no longer offers the calendar.
- The offline eval now counts T1 wherever it would run in a Space with memories, as the live eval does. Before, a short social turn that T1 would see still passed offline.

| Set | Run | Chit-chat with 1 call (AT-ORCH-01) | Tool selection (≥ 90%) | Outside labels (≤ 10%) | Memory searched for nothing (≤ 15%) | Memory found where needed | Planner fallbacks |
| --- | --- | --- | --- | --- | --- | --- | --- |
| dev3 | [47486341565](https://github.com/kira-bots/kirabot/actions/runs/47486341565) | 34/34 | 100% | 0.0% | 0.0% | 3/3 | 1 |
| dev (regression check) | [47487073102](https://github.com/kira-bots/kirabot/actions/runs/47487073102) | 40/40 | 99.6% | 0.0% | 2.8% | 21/22 | 42 |
| dev2 (regression check) | [47486353839](https://github.com/kira-bots/kirabot/actions/runs/47486353839) | 2/2 | 95.5% | 2.3% | 6.8% | 6/9 | 5 |
| **held-out 3** (once, final code) | [47488206496](https://github.com/kira-bots/kirabot/actions/runs/47488206496) | **34/38 (not met)** | **100%** | **0.0%** | **1.8%** | **5/5** | 0 |

What held-out 3 shows:
- 34 of 38 unseen chit-chat turns took one plain call. On held-out 2 the same measure was 4/6, with only six chit-chat turns.
- Every control that opened socially kept its tool and its memory search (18/18).
- AT-ORCH-01 is still not met. Four turns each took the planner before a plain reply:
  - "what a week": an exclamation that starts with a question word;
  - "my bad, ignore that" and "you made my day": "my" is a memory signal;
  - "كيفك اليوم؟": a greeting question with a time word that the social-question list lacks.
- The rule was not changed after this run, so held-out 3 stays clean.
- Planner fallbacks on the dev run (42) are T1 timeouts and slow-route pauses, the same budget behaviour as §3. They are not caused by this change.
- Memory found on dev2 was 6/9, against 7/9 before. The change only affects turns of up to four words without a request, and dev2 has none, so this is run-to-run variation.

**Independent Gemini routing runs (2026-12-06, `gemini-3.5-flash-lite`, not used for tuning).** PR [#211](https://github.com/kira-bots/kirabot/pull/211) added `provider=gemini` to `LiveRoutingEvalTest`. All three sets ran against `main` without changing routing rules:

| Set | Run | Chit-chat with 1 call (AT-ORCH-01) | Tool selection (≥ 90%) | Outside labels (≤ 10%) | Memory searched for nothing (≤ 15%) | Memory found where needed | Planner fallbacks | Cost |
| --- | --- | --- | --- | --- | --- | --- | --- | --- |
| dev (`routing-eval`, 254 turns) | [47611085193](https://github.com/kira-bots/kirabot/actions/runs/47611085193) | 40/40 | 92.5% | 6.7% | 0.4% | — | 0/204 | — |
| **held-out 2** (70 turns, unseen) | [47620430668](https://github.com/kira-bots/kirabot/actions/runs/47620430668) | **5/6 (not met)** | **54/70 (77.1%, not met)** | **14/70 (20.0%, not met)** | **12/70 (17.1%, not met)** | 11/13 | **63/64** (23 `TIMEOUT`, 40 `SLOW_ROUTE`) | $0.1187 |
| **held-out 3** (56 turns, unseen) | [47620875103](https://github.com/kira-bots/kirabot/actions/runs/47620875103) | **32/38 (not met)** | **51/56 (91.1%, met)** | **5/56 (8.9%, met)** | **2/56 (3.6%, met)** | 4/5 | **19/22** (9 `TIMEOUT`, 10 `SLOW_ROUTE`) | $0.0512 |

On held-out 3, Gemini met all three AT-ORCH-02 thresholds (including 15/15 on Egyptian Arabic and 8/8 on Mixed/Franco-Arabic) and missed AT-ORCH-01 on 6/38 social turns (OpenAI missed 4/38). On held-out 2, runner-to-Gemini latency triggered 23 T1 timeouts and 40 subsequent `SLOW_ROUTE` pauses (63/64 planner turns fell back to T0), lifting needless memory searches to 17.1%, while `gemini-3.5-flash-lite` also invoked extra tools (`datetime` on calendar turns, `memory_search` on history turns). Neither held-out set was used to tune Kira.

**Memory eval** (AT-AMEM gate set; four runs of the same eval while fixing):

| Run | Extraction recall / precision | Update and keep cases (AT-AMEM-03) | Recall@5 confirmed, English | Recall@5 confirmed, Arabic (AT-AMEM-04, ≥ 0.85) | As deployed, Arabic | Answer used the fact, Arabic |
| --- | --- | --- | --- | --- | --- | --- |
| [46876784713](https://github.com/kira-bots/kirabot/actions/runs/46876784713) (before) | 34/35, 69/70 | 4/5 (eg-k01) | 6/6 | 7/9 (0.78) | — | 4/12 |
| [46879838205](https://github.com/kira-bots/kirabot/actions/runs/46879838205) | 35/35, 73/73 | 5/5 | 6/6 | 8/10 (0.80) | — | 7/12 |
| [46882394250](https://github.com/kira-bots/kirabot/actions/runs/46882394250) | 35/35, 69/71 | 5/5 | 6/6 | 7/8 (0.88) | 6/8 | 6/12 |
| [46884849459](https://github.com/kira-bots/kirabot/actions/runs/46884849459) (final code) | 35/35, 69/70 | 5/5 | 6/6 | 6/8 (0.75) | 8/8 | 7/12 |

- AT-AMEM-01, -02, -03 and -06 met in every run after the fixes; no sensitive item was saved active, and no memory lacked a source in the user's own words.
- **AT-AMEM-04 is not met for Arabic.** As specified, it measures the raw question through the hybrid retriever. Arabic ranged 0.75–0.88 over four runs, and the number of confirmed facts itself varies (8–10), because extraction holds different facts for confirmation from run to run. The persistent misses are dialect questions whose fact is stored in English or MSA ("ما هي وظيفتي؟", "بنتي بتدرس إيه؟"), with cosine 0.16–0.27 against the 0.35 vector threshold and no shared keyword. The threshold was not tuned on the gate set.
- "As deployed" searches what the turn itself searched (the planner's queries plus the user's words, bug 14). On the final code it found 8/8 confirmed Arabic facts. It is reported, not gated, and it is one run.

### 4.2 Arabic memory option 2: large evaluation sets (2026-12-05)

The memory retrieval eval stores facts through the live extractor (`gpt-4o-mini`) and asks about each in eight variants: English, MSA, Egyptian, Gulf, Levantine, Maghrebi, Franco-Arabic and code-switched. Each `final` set has 60 facts in three persona Spaces, 480 questions and 36 off-topic controls. Recall@5 is measured on the chat path, the way a turn retrieves: router, planner queries, the user's words and the hard-case rewrite. Generators are under `testing/evals/`.

The dev set, `final2` (after its one evidence run) and `final4` (after its one evidence run) were used for tuning. `final3`, `final4` and `final5` were each written before the code they measure and run once as evidence. `final5` was committed with 20 concepts that appear in no earlier set before any result existed, and was run once on #192's frozen head.

| Set | Role | Code | Run | Arabic recall@5 (95% CI) | All | Franco | Maghrebi |
| --- | --- | --- | --- | --- | --- | --- | --- |
| `final2` | evidence, run once | before skeleton matching | [47541170747](https://github.com/kira-bots/kirabot/actions/runs/47541170747) | 81.3% (76.5–85.3%) | 75.6% | 23.3% | 66.7% |
| `final3` | baseline | `main` before #184 | [47552964543](https://github.com/kira-bots/kirabot/actions/runs/47552964543) | 69.0% | 70.4% | 35.0% | 43.3% |
| `final3` | evidence, run once | #184 at `2dd38bc4` | [47551587905](https://github.com/kira-bots/kirabot/actions/runs/47551587905) | 75.3% (70.2–79.9%) | 80.0% | 81.7% | 71.7% |
| **`final4`** | **evidence, run once** | **`main` after #184 (`2348594f`)** | [47559728002](https://github.com/kira-bots/kirabot/actions/runs/47559728002) | **81.3% (76.5–85.3%)** | 81.7% | 68.3% | 63.3% |
| dev | tuning | #184 at `04129136` | [47556870209](https://github.com/kira-bots/kirabot/actions/runs/47556870209) | 92.1% | — | — | — |
| dev | tuning | #192 at `afa536e4` | [47572273080](https://github.com/kira-bots/kirabot/actions/runs/47572273080) | 91.7% | — | — | — |
| `final4` | tuning (spent) | #192 at `afa536e4` | [47608220249](https://github.com/kira-bots/kirabot/actions/runs/47608220249) | 87.3% (83.1–90.6%) | 87.3% | 71.7% | 70.0% |
| **`final5`** | **evidence, run once** | **#192 at `afa536e4`** | [47609269928](https://github.com/kira-bots/kirabot/actions/runs/47609269928) | **89.0% (85.0–92.1%)** | 90.2% | 76.7% | 70.0% |
| dev | post-hybrid step 2 check | `main` after #219, #222 (`71ecb8bf`) | [47625371489](https://github.com/kira-bots/kirabot/actions/runs/47625371489) | 90.0% (86.8–92.5%) | 91.1% | 91.7% | 91.7% |
| **`final6`** | **evidence, run once** | **`main` after #219, #222, #223 (`aa73fbfa`)** | [47627191139](https://github.com/kira-bots/kirabot/actions/runs/47627191139) | **90.7% (86.8–93.5%)** | **91.5%** | **85.0%** | **85.0%** |

- **On `final4`:**
  - 57 of 60 facts were stored. 6 of 36 off-topic controls retrieved a memory. Of the misses, 84 were stored facts that weren't retrieved and 24 were facts that weren't stored.
  - Only 2 of 480 questions searched no memory.
  - The hard-case rewrite ran on 31 questions that found nothing and found the fact on 22.
- **The tuning sets overstated the gain every time:** dev reaches 92.1% and `final4` 81.3%. The held-out numbers above are the ones to cite.
- **On `final5` (#192, evidence):**
  - All 60 facts were stored, so all 71 misses are retrieval misses. 2 of 36 off-topic controls retrieved a memory; the spent `final4` rerun on the same code had 9 of 36, so the control rate varies by set.
  - Every question searched memory. The rewrite ran on 24 questions that found nothing and found the fact on 23. Queries beyond the user's words came from T1 on 33 of 480.
  - The retriever alone, on the raw question, reaches 81.3% Arabic. The chat path adds T1's queries and the rewrite.
  - The lower bound of the 95% interval is 85.0%, at the target. Maghrebi (70.0%) and Franco-Arabic (76.7%) stay below it, and Arabic questions about facts stated in English reach 78.0% on the retriever alone.
  - End to end, the answer named the fact for 25 of 48 dialect and Franco questions (52.1%). Retrieval is the gated measure; answer use is reported.
  - Ledger cost $0.107. The `final4` tuning rerun cost $0.105; the earlier `final4` tuning run 47573726242 is invalid because the key was revoked during it.
- **On `final6` (hybrid step 2 evidence, run [47627191139](https://github.com/kira-bots/kirabot/actions/runs/47627191139)):**
  - 20 brand-new concepts disjoint from all 149 prior concepts across `dev`, `heldout`, and `final`–`final5`; run once on frozen `main` (`aa73fbfa`), ledger cost $0.1802. `final6` is now spent.
  - 58 of 60 facts were stored active; given stored, chat-path Recall@5 is **94.6%** (CI 92.2–96.3%).
  - **Arabic Recall@5 reached 90.7% (95% CI 86.8–93.5%)** — the entire 95% confidence interval is above the 85.0% AT-AMEM-04 target — and every individual Arabic dialect and Franco-Arabic reached ≥ 85.0% (MSA 96.7%, Egyptian 91.7%, Levantine 91.7%, Gulf 88.3%, Maghrebi 85.0%, Franco-Arabic 85.0%, Mixed 96.7%, English 96.7%).
  - `SlowRoutePolicy.MEASURED_FAST` (#222) cut `SLOW_ROUTE` chat-path misses from 41/60 (`final4`) to **8/36** (`final6`); T1 contributed queries beyond the user's words on 40/480 turns (8.3%), and the hard-case rewrite ran on 35 turns that found nothing and recovered **30/35** (85.7%).
  - Retriever alone on the raw question: 82.0% Arabic (85.6% overall). Off-topic controls: 5/36 (13.9%); end-to-end answer named the fact: 25/48 (52.1%); retrieval latency: mean 2.85 ms, p95 5.63 ms.
- **What #192 changed:** the extractor writes 2–4 search terms per memory for each of English, MSA, Egyptian, Gulf, Levantine, Maghrebi and Franco-Arabic when it saves the memory, so no model call is added to ordinary turns. Space isolation and the confirmation rules are unchanged.
- **What #184 changed:**
  - consonant-skeleton matching for dialect and Franco-Arabic spellings;
  - the one-shot rewrite, which only runs when a question finds no memory, bounded at 2.5 s and skipped on a paused, failed or disabled planner;
  - a memory search with the question's own words when the planner doesn't answer.
- **Unchanged:** Space isolation and the confirmation rules.

## 5. OpenAI and Gemini end to end

**Through the app's controller** (providers-app [46928398924](https://github.com/kira-bots/kirabot/actions/runs/46928398924), Linux runner; OpenAI `gpt-4o-mini`, Gemini `gemini-3.5-flash-lite`): **32/32 checks passed.**
- Chat: both accounts added, Auto answered, each model chosen in the picker answered and was billed as itself, history carried from OpenAI turns to Gemini, the reply shows which model answered, Gemini streamed (8 partial lengths in 818 ms), and Gemini answered in Arabic.
- Attachments: Gemini read an image, a PDF and a text file and heard an audio file; OpenAI read an image. Audio to a model that cannot hear, an unsupported type and an image over 10 MB were each refused with their own issue code.
- Voice messages: English and Egyptian Arabic speech were transcribed through Gemini, each message kept and played back its recording, and no plain WAV was found among the stored blobs.
- Restart kept the switched chat (10 messages), the answer labels, the chat's model choice and all six attachments.
- A bad Gemini key was reported as a settings problem (`PROVIDER_SETTINGS`), not as a reply.

**Through the real UI on the Android emulator** (ui-live-android): passed 135/135 steps on the final flow ([46961310612](https://github.com/kira-bots/kirabot/actions/runs/46961310612)), with every call answered by the model the flow chose (§2.2).

**Through the real UI on the iOS simulator** (ui-live-ios): passed 121/121 steps with 23 HTTP 200 relay calls ([47095529041](https://github.com/kira-bots/kirabot/actions/runs/47095529041), §2.3).

**Live voice (protocol probes from a runner, not the app's audio path):**
- OpenAI ([46933863050](https://github.com/kira-bots/kirabot/actions/runs/46933863050)): `gpt-4o-mini-transcribe` transcribed the spoken request; a Realtime client secret was minted and is not the API key; the Realtime session detected the speech, answered with 4.1 s of audio and a transcript, and reported usage. End of speech to first audio was 3,529 ms, including semantic VAD's end-of-turn wait. All checks passed.
- Gemini Live `gemini-3.8-live` ([46936211891](https://github.com/kira-bots/kirabot/actions/runs/46936211891)): an English turn and an Egyptian Arabic turn were transcribed and answered with audio and captions in their language; barge-in was reported 528 ms after the user talked over a long answer, and the new question was answered. First audio about 1 s after the end of speech. All checks passed.
- These are runner numbers and indicative only. Device latency and echo-cancelling barge-in on a speaker are device rows (§8).

## 6. Issues found and fixed in this campaign

All Kira fixes are in [PR #90](https://github.com/kira-bots/kirabot/pull/90). Each has a regression test or a CI check that fails without the fix.

**Kira bugs**

| # | Issue | Found by | Fix | Regression evidence |
| --- | --- | --- | --- | --- |
| 1 | T1 never answered within 600 ms. With no Fast route, it planned with the chat model (`gpt-4o-mini`, p50 ~900 ms). | planner-bench 46794046103 | Planner model per provider, with hedged calls | `PlannerHedgeAndModelTest`; §3 |
| 2 | T1 ran only where T0 already asked for it, so T0's misses (all Arabic and Egyptian Arabic memory needs) were never planned. | planner-bench, dev set | T1 runs wherever the Space has memories, except short small talk | `TurnRouterTest` |
| 3 | The slow-route guard paused T1 for 8 turns after two misses in a row. A planner that misses 25% of the time lost about a third of its turns. | openai-bench 46800000449 | Pause after 4 misses in the last 5 calls | `TurnRouterTest.occasionalBudgetMissesDoNotPauseTheRoute` |
| 4 | Gemini through an OpenAI-compatible account: the thought signature on a tool call was dropped, so Gemini 3 refused the tool follow-up with HTTP 400. | live Android 46799563730 | Read `extra_content.google.thought_signature` from the stream, keep it through the orchestrator, send it back | 3 tests in `OpenAiCompatAdapterTest`; `OrchestratorAndRouterTest.aThoughtSignatureReportedAtTheEndOfAToolCallIsSentWithTheNextStep` |
| 5 | Same route: Gemini streams parallel tool calls with no `index`. Kira merged the second `memory_save` into the first (`{…}{…}` arguments), and the follow-up got HTTP 400 again. | live Android 46801334517; the relay's structure log in 46802356451 shows both calls with `index: null` | A new call `id` always starts a new call | `OpenAiCompatAdapterTest.parallelCallsStreamedWithTheSameIndexStayApart`, `argumentDeltasWithoutAnIdContinueTheCallAtTheirIndex`; live rerun: follow-up 200 |
| 6 | iOS never asked for notification permission, so reminders could not alert. | iOS flow review | Kira asks for permission through `requestAuthorizationWithOptions`, as Android does | `ios/notifications.yaml` |
| 7 | iOS had no notification delegate: no banner while Kira was open, and tapping a reminder did not open the Inbox. | iOS flow review | `UNUserNotificationCenterDelegate` installed at launch; deep link from `userInfo` | `ios/notification-tap.yaml` (simulated push) |
| 8 | The model picker gave a provider's "Set up" catalog card and a configured route the same tag, so a click on a model matched two elements. | live Android 46797517537 | Catalog cards tagged `picker.catalog.<id>` | `ModelRowTagTest` |
| 9 | Extraction queued a second confirmation for a statement the chat model's `memory_save` had already queued ("allergic to penicillin" asked twice). | live Android 46803336826 | Extraction reuses a waiting copy that says the same thing; a waiting copy not marked sensitive gives way to a sensitive one | `MemoryEngineTest.extractionDoesNotQueueAStatementThatIsAlreadyWaiting` |
| 10 | Once T1 saw every turn in a Space with memories, social turns longer than three words, or holding a calendar word ("thank you so much", "good night", "long day today"), got three planner calls before a reply that needs no context (AT-ORCH-01). | routing dev set; routing-heldout 46812123830 (chit-chat 4/6) | Social-phrase rule: up to five words, no question, no memory/history/T3 signal | `OrchestratorAndRouterTest.socialTurnsDoNotAskThePlannerButQuestionsWithThanksDo` |
| 11 | The idle voice orb animated forever, even when the visualizer was inactive or reduced motion was on, so the iOS driver never saw a settled screen (504 timeouts in tour and gallery). | ui 46813955260 | Animate only when active and motion is allowed | `VoiceVisualizerMotionTest` |
| 12 | Usage was read before the outbox recorded it, so some turns counted 0 calls (an eval race that hid real planner calls). | routing dev run 46813959970 | Eval drains the outbox and waits for running jobs | `LiveRoutingEvalTest` |
| 13 | T0's "my" signal forced a memory search on tool requests ("remind me to renew my passport", "what's on my calendar"): 27% of dev2 turns searched for nothing. | routing-dev2 46876105863 | When "my" is T0's only memory signal, T1's answer decides; named entities still bind; a planner timeout or failure keeps T0's plan | 4 tests in `TurnRouterTest` |
| 14 | A planned memory search used only T1's English keywords. Arabic facts the question itself finds were missed, and the reply said it did not know ("في أي شركة أعمل الآن؟"). | memory eval 46876784713 | The user's own words are always searched as well, with embeddings fetched in parallel | `ConversationEngineTest.aPlannedSearchAlsoUsesTheUsersOwnWords` |
| 15 | Any turn of three words or fewer counted as small talk, even a question, so short Arabic personal questions ("ما هي وظيفتي؟") never reached T1. | memory eval 46876784713 | Short questions are not small talk | `OrchestratorAndRouterTest.shortQuestionsAreNotSmallTalk` |
| 16 | Extraction reused an existing predicate for an additive fact, so "loves tea" was held as a contradiction of "takes tea without sugar" (eg-k01, 1 of 2 runs). | memory eval 46876784713 | Extraction rule: an additive fact gets its own predicate | memory eval rerun |
| 17 | A chat turn could stay below the screen. The list followed the newest message only while its first visible index was ≤ 1, but the user's message and the reply's placeholder arrive together and move the bottom item to index 2. An Arabic question was sent and answered (relay HTTP 200) and never came into view. | live Android [46910700613](https://github.com/kira-bots/kirabot/actions/runs/46910700613) | The list follows a turn the user sent, and messages that arrive together while the list is at the bottom (`followsNewest`) | `ChatFollowNewestTest` (4 tests); live Android [46920839912](https://github.com/kira-bots/kirabot/actions/runs/46920839912) passed |
| 18 | Four text fields put their test tag on the wrapper, not on the editable node: Space name, search, voice transcript and the sidebar search. A test could not read back what had been typed. Users were not affected. | live Android [46942372579](https://github.com/kira-bots/kirabot/actions/runs/46942372579) (new field check, step 118) | Tags moved to `inputModifier` | `check-ui-flows.py` now fails on a `KiraTextField` tagged through `modifier` (with self-tests) |

**Audit fixes (2026-12-03)**

Five audits (architecture, security, AI, platform, UI) filed issues #91–#131. Every critical and high issue below was fixed with a regression test that fails without the fix, and verified in the PR gate on `d6cdd3b` ([47085358931](https://github.com/kira-bots/kirabot/actions/runs/47085358931)).

| Issue | Problem | Fix commits |
| --- | --- | --- |
| [#91](https://github.com/kira-bots/kirabot/issues/91) | Android Activity recreation leaked the runtime and lost control of active replies | 22c5f7f |
| [#92](https://github.com/kira-bots/kirabot/issues/92) | Restore merged a user-created isolated Space named Personal into the default Space | af08334 |
| [#93](https://github.com/kira-bots/kirabot/issues/93) | Android share intents kept unread payloads in a process-wide queue | 0d9c164 |
| [#94](https://github.com/kira-bots/kirabot/issues/94) | Memory extraction in an isolated Space could replace a personal fact | 3bae2bb |
| [#96](https://github.com/kira-bots/kirabot/issues/96) | Confirming a conflicting memory left both values active | f31f848 |
| [#97](https://github.com/kira-bots/kirabot/issues/97) | A late transcription could show a discarded voice draft in another Space | 7381a1d |
| [#98](https://github.com/kira-bots/kirabot/issues/98) | An interrupted migration rollback could replace the store with an empty database | 4ad9404 (contract test also ran on iOS in the PR gate) |
| [#99](https://github.com/kira-bots/kirabot/issues/99) | Desktop MCP servers configured for stdio had no callable transport | 30de9db, 1ae80fb |
| [#103](https://github.com/kira-bots/kirabot/issues/103) | Live voice never advertised Kira's tools to OpenAI Realtime or Gemini Live | aa28e72 |
| [#104](https://github.com/kira-bots/kirabot/issues/104) | Restoring an older backup reactivated a revoked MCP standing approval | 8ffbd00 |
| [#105](https://github.com/kira-bots/kirabot/issues/105) | Live voice captions disappeared instead of becoming messages in the originating chat | e24b613 |
| [#110](https://github.com/kira-bots/kirabot/issues/110) | OpenAI-compatible chat dropped PDF and audio bytes after accepting the attachment | dc584b7 |
| [#112](https://github.com/kira-bots/kirabot/issues/112) | OpenAI-compatible streaming treated an in-band provider error as a completed reply | 1f72a4d |
| [#116](https://github.com/kira-bots/kirabot/issues/116) | The model loop dispatched pending tools when the provider stopped at its token limit | 7b14a94 |
| [#122](https://github.com/kira-bots/kirabot/issues/122) | The iOS URL reader did not bind the connection to the addresses its SSRF guard approved | 351b340, 849b498, 22b6058, 2835758: Network.framework transport; `PinnedUrlReaderTest` (common) and `NetworkPinnedTransportTest` (iOS simulator, PR gate) |
| [#126](https://github.com/kira-bots/kirabot/issues/126) | Starting a second desktop process marked the first process's live work interrupted | c97ce11 |
| [#127](https://github.com/kira-bots/kirabot/issues/127) | Live Voice stayed on Set up after saving a live model until Kira restarted | b0d8613 |
| [#128](https://github.com/kira-bots/kirabot/issues/128) | Losing the store key made both in-app backup restore paths unavailable | 5c69efe, 51f3a60 |
| [#129](https://github.com/kira-bots/kirabot/issues/129) | Delayed memory extraction used the old Space after a chat moved | 1ddd4a0 |
| [#131](https://github.com/kira-bots/kirabot/issues/131) | A pending MCP effect could dispatch after its tool policy changed to Deny | 08daf54, 317becb |

Partly fixed or blocked, and left open:
- [#100](https://github.com/kira-bots/kirabot/issues/100) (128 overdue reminders blocked future ones): the arming window now skips overdue reminders (e802029). Since 2026-12-05 the reconciler also records which reminders it armed with notification permission, settles them as delivered once due, and Kira sweeps reminders that could not fire into the inbox at every start; regression tests passed in [run 47476930071](https://github.com/kira-bots/kirabot/actions/runs/47476930071). Whether the OS actually showed a given notification is inferred from arming with permission, not observed.
- [#102](https://github.com/kira-bots/kirabot/issues/102) (iOS voice left the audio engine running): the ownership logic is fixed and unit-tested (ee9ba40); the real iOS audio session has not run on a device.
- **2026-12-06 follow-up fixes merged to `main` (each with regression tests and verified XML / UI artifacts):**
  - [#106](https://github.com/kira-bots/kirabot/issues/106) ([PR #217](https://github.com/kira-bots/kirabot/pull/217), [run 47616502318](https://github.com/kira-bots/kirabot/actions/runs/47616502318)): mobile claimed-HTTPS OAuth callback routing (`HttpsCallbackConfig`, `HttpsCallbackRouter`, Android `autoVerify` App Link + `MainActivity`, iOS `applinks` Universal Link + `KiraIOSApp.swift`, `.well-known` templates, CI declaration check). Physical-device + real-domain verification remains in §8.
  - [#107](https://github.com/kira-bots/kirabot/issues/107) ([PR #209](https://github.com/kira-bots/kirabot/pull/209), [run 47612110449](https://github.com/kira-bots/kirabot/actions/runs/47612110449)): durability kill-loop fails if a child exits early or never acknowledges a commit.
  - [#109](https://github.com/kira-bots/kirabot/issues/109) ([PR #220](https://github.com/kira-bots/kirabot/pull/220), [run 47620583503](https://github.com/kira-bots/kirabot/actions/runs/47620583503)): `DomainBoundaryRule` + `checkDomainBoundary` task enforce interfaces-only cross-domain dependencies across all 11 `domain/*` modules, with all concrete edges migrated to narrow SPI contracts bound in `app/shared`.
  - [#114](https://github.com/kira-bots/kirabot/issues/114) ([PR #215](https://github.com/kira-bots/kirabot/pull/215), [run 47613336830](https://github.com/kira-bots/kirabot/actions/runs/47613336830)): realtime barge-in truncates at audible playback position across Android, desktop, and iOS (`BufferedPlaybackTrackerTest`, `VoiceServicesTest`). Physical hardware playback timing stays in §8.
  - [#125](https://github.com/kira-bots/kirabot/issues/125) ([PR #218](https://github.com/kira-bots/kirabot/pull/218), [run 47618046646](https://github.com/kira-bots/kirabot/actions/runs/47618046646)): duplicate model-picker account labels disambiguated by sanitized `Origin` host/port (`ModelPickerTest` 9/9).
  - [#137](https://github.com/kira-bots/kirabot/issues/137) ([PR #212](https://github.com/kira-bots/kirabot/pull/212), iOS audit [47611577251](https://github.com/kira-bots/kirabot/actions/runs/47611577251)): iOS navigation bar buttons expose 44 × 44 pt touch targets (`target-bounds.json` `errors: []`, 10/10 flows passing).
  - Hybrid decision architecture ([PR #213](https://github.com/kira-bots/kirabot/pull/213), [#214](https://github.com/kira-bots/kirabot/pull/214), [#219](https://github.com/kira-bots/kirabot/pull/219), [#222](https://github.com/kira-bots/kirabot/pull/222), [#223](https://github.com/kira-bots/kirabot/pull/223)): per-provider `DecisionProfile` on `InferencePort`, concurrent fallback memory prefetch with T1, bounded late T1 plan topic caching (`lateCacheGraceMillis = 400L`), `SlowRoutePolicy.MEASURED_FAST` (`5 in 6 -> 3 skips`) for measured fast profiles (confirmed on unseen `final6` [47627191139](https://github.com/kira-bots/kirabot/actions/runs/47627191139)), and `DecisionProfile.extractionModel` + `supportsStructuredOutput` wiring in `PostTurnMemoryExtraction` / `AutomaticMemoryExtractor` (default `null` until measured on a fresh extraction split).
  - UI Compose regressions and verification ([PR #221](https://github.com/kira-bots/kirabot/pull/221), [run 47622491918](https://github.com/kira-bots/kirabot/actions/runs/47622491918)): closes [#119](https://github.com/kira-bots/kirabot/issues/119) (bidi paragraph direction in Arabic RTL mode at 100% & 200%) and [#136](https://github.com/kira-bots/kirabot/issues/136) (`RawThreadSheet` >160-char content and empty/missing-citation/load-error states). All actionable R1 UI and audit issues are now closed; only `#102` and `#146` (physical iPhone) and `#182` (CI runner CPU flake tracker) remain open.
  - Additional audit fixes merged: [#95](https://github.com/kira-bots/kirabot/issues/95) ([#206](https://github.com/kira-bots/kirabot/pull/206)), [#101](https://github.com/kira-bots/kirabot/issues/101) ([#207](https://github.com/kira-bots/kirabot/pull/207)), [#111](https://github.com/kira-bots/kirabot/issues/111) ([#205](https://github.com/kira-bots/kirabot/pull/205)), [#113](https://github.com/kira-bots/kirabot/issues/113) ([#204](https://github.com/kira-bots/kirabot/pull/204)), [#117](https://github.com/kira-bots/kirabot/issues/117) ([#201](https://github.com/kira-bots/kirabot/pull/201)), [#118](https://github.com/kira-bots/kirabot/issues/118) ([#202](https://github.com/kira-bots/kirabot/pull/202)), [#124](https://github.com/kira-bots/kirabot/issues/124) ([#203](https://github.com/kira-bots/kirabot/pull/203)), [#135](https://github.com/kira-bots/kirabot/issues/135) ([#208](https://github.com/kira-bots/kirabot/pull/208)), and effect-dispatch cancel race ([#210](https://github.com/kira-bots/kirabot/pull/210)).

**Harness bugs (ui-test-actions, fixed upstream and released)**

Every fix below has unit tests in the harness repository. #59, #61 and #63 were also confirmed on a real simulator or emulator. #65, #66 and #67 depend on a slow host and were not reproduced on purpose. Kira's pin moved v4.5.1 → v4.5.2 → v4.5.3 → v4.5.4 → v4.5.5 → v4.5.6 during the campaign.

- **v4.5.2** ([#59](https://github.com/ui-test-actions/ui-test-actions/issues/59)). iOS `text.clear` trusted Cmd+A, which Compose fields ignore. It deleted one character and still answered `cleared: true`. The fix reads the field back, deletes per character and probes a placeholder reported as the value. The clear also outlasted the client's 38 s wait (its own verify run 46874683837), so `text.clear` gets a 120 s client wait. A typing mismatch is re-checked with a one-shot read, because `axe serve` reads stayed on the placeholder for over 6 s once.
- **v4.5.3** ([#61](https://github.com/ui-test-actions/ui-test-actions/issues/61)). A Compose secure field's AXe value is bullets and is not marked as a password, so a correct passphrase failed `text_mismatch`. A value of mask characters only now answers `unverified`. An unreadable read before scoped typing is retried once.
- **v4.5.4** ([PR #64](https://github.com/ui-test-actions/ui-test-actions/pull/64)):
  - [#63](https://github.com/ui-test-actions/ui-test-actions/issues/63): on Android the test input method committed text through the window's fallback connection when no editor had started. `commitText()` returned true, the field stayed empty, and the step passed: live Android 46904712004 lost the endpoint URL this way. Text now goes only into a started editor, `NO_FOCUS` is retried for 2 s, and a scoped insert reads the field back and fails `text_mismatch` when the text did not land. The read-back's cached tree then hid the next screen's Send button (46907512110), so the cache is cleared after it.
  - [#65](https://github.com/ui-test-actions/ui-test-actions/issues/65): on a loaded simulator a correct iOS insert outlasted the client's 38 s wait, and its answer was lost (46904814540). Typing now gets the 120 s wait.
  - [#66](https://github.com/ui-test-actions/ui-test-actions/issues/66): an `element.wait` whose only read outlasted its timeout failed, although the field held the text (46920912371). A wait whose deadline passed before any read succeeded reads once more.
  - [#67](https://github.com/ui-test-actions/ui-test-actions/issues/67): after `axe serve` took a tap and gave no reply, the driver sent the same tap again one-shot (46933835913). An input is never sent twice now; reads still fall back.
- **v4.5.5** ([#75](https://github.com/ui-test-actions/ui-test-actions/issues/75)). When iOS `text.clear` could not read the field before deleting, it answered `cleared: true` without deleting anything; the rename flow then typed after "Plan the organize tes". An unreadable field is now read again fresh, and a field still unreadable fails `text_mismatch` (reason `unreadable`).
- **v4.5.6**. v4.5.5's fresh re-read made a correctly typed secure field fail: its value is masked, so the passphrase in `ios/workspace.yaml` (step 51) failed `text_mismatch`. A fresh masked read answers `unverified` again. Upstream verify 47080190004 and tests 47080176113 passed; the port to v5 is [PR #76](https://github.com/ui-test-actions/ui-test-actions/pull/76).
- Open, not a harness bug: AXe `type` can repeat a key on a loaded simulator (`127.0..0.1`, 46928233871). The harness catches it as `text_mismatch`, as designed. AXe has no pacing option, so this stays a known AXe limitation ([#56](https://github.com/ui-test-actions/ui-test-actions/issues/56)).

**Test, flow and checker corrections (not Kira bugs)**
- Live flows only checked "Answered by", which a failed reply also shows. They now also require no error banner after every turn. This is how bug 5 was caught.
- Live recall matched "teal" case-sensitively, and the model answered "Teal." The check now matches both, and the isolated-Space check rejects both spellings.
- The Android theme flow looked for the item text on the tagged menu item. On Android the text is a child node.
- The live Stop step waited for the screen to settle, so the 1.5 s reply finished first. It now presses Stop at once on a longer reply.
- Three unit tests still assumed the old router: T1 only on T0's request, and one hedged call (`TurnRouterTest`, `BoundedPlannerFlowTest`, `OrchestrationOverheadTest`). Every earlier gate on the branch had been cancelled by the next push, so they surfaced late. Their thresholds are unchanged.
- Two conversation-engine cancel tests raced the stall guard's channel. A flag set in the fake provider could fire before the engine had the text (gate 46808345318). They now wait for the engine's own live text, which is a stronger condition.
- `android/theme.yaml` and `ios/workspace.yaml` carried a top-level `description` key, which v4.5.1 refuses before the first step (ui 46808354588). `check-ui-flows.py` now checks the harness's top-level fields and `version`.
- iOS flows assumed things the AXe tree does not do. A sheet is not an ancestor of its rows, so `within` was dropped there. A key press counts as hardware-keyboard input and hides the software keyboard. Banners need a wait. These were fixed in a800dc7.
- `ios/notifications.yaml` accepted the permission prompt 1.5 s after launch. Kira asks a few seconds later, once the store is open and the reminders are listed. The prompt that appeared next blocked the following 16 iOS flows (ui 46808354588). The flow now waits for the prompt. `alert.accept` itself does not wait, although its schema takes `timeout_ms` (harness gap).
- iOS cannot type Arabic: AXe types ASCII only (HTTP 502 `driver_error`). The Arabic steps run on Android only, and Arabic search normalization is unit-tested.
- Live memory flow: Memory was opened 14 s after the turn, before extraction's 20 s quiet window. It now waits for the memory list.
- The memory eval's update table now shows each memory's origin, history reason and extraction outcomes, so a held memory can be explained.
- The relay now logs error bodies and a content-free outline of tool calls and refused requests.
- Android keyguard: the PIN was typed before the PIN pad showed. The unlock step now retries, checks the keyguard state, and saves a screenshot if the device stays locked.
- iOS flows: `workspace.yaml` matched both a row and its text node (`index: 0`). `organize.yaml` used a weak `text_contains` (now exact). `notification-tap.yaml` tapped a banner that is not in the AXe tree (now a coordinate tap). `applock-enable.yaml` accepted an allow-alert the simulator does not show. The gallery's indeterminate spinner screenshots no longer bind a snapshot.
- `ios/notifications.yaml` restarted Kira while the permission prompt from the session's launch was still pending. iOS showed the prompt again more than 30 s later, and it blocked the next flows' restarts (ui 46904627487: iOS 5/18). The flow now answers the launch's prompt and does not restart first.
- `ios/gallery.yaml` toggled the dark theme on a switch clipped at the bottom edge, so the tap missed (ui 46936044279: iOS 19/20). The flow now scrolls the gallery until the switch is in view and waits for a stable screen.
- The live Stop step's reply length was wrong twice. A 700-word reply could finish on a slow simulator before the duplicate-Stop check ran (live iOS 46936143979). A 2,000-word reply, regenerated after the Stop, took 33.5 s and outlasted the 30 s wait for the finished turn (live Android 46952718075; Kira stopped and regenerated correctly). The step now asks for 1,200 words, about 20 s at the measured rate.
- `ui.yml` gave the iOS job 60 minutes. In ui 46954038808 the build, simulator boot and fixtures took 21 minutes, and the 45-minute session was cut off with no evidence uploaded. The job limit is now 85 minutes, so the session's own limit governs.
- iOS runner load: [`quiet-simulator.sh`](../../testing/ci/quiet-simulator.sh) turns off `apsd` logging and stops `modelcatalogd` after the simulator boots (§2.1). Evidence uploads now run with `if: always()`, so a timed-out job still leaves its reports.
- `android/gallery.yaml` and `ios/gallery.yaml` "switched to dark" while the gallery was already dark. They now check dark, switch to light, then back.
- `ios/organize.yaml` now fails at the clear step if any part of the old title is left.
- `check-android-reminders.sh` read the notification shade once; an empty `uiautomator dump` failed the check. It now retries until the XML parses.
- The live flows are generated by `testing/ci/gen-live-ui-flows.py`. Checks that the typed text landed had been added by hand to the generated Android file, and a regeneration dropped them. The generator now adds a `text_contains` check after every typed field on both targets, which is how bug 18 was found.

## 7. Known gaps

These are measured or observed and not fixed. None was hidden by changing a test.

| Gap | Measured | Why it is not fixed here |
| --- | --- | --- |
| AT-ORCH-01 on held-out turns | 4/6 on held-out 2 ([46893320013](https://github.com/kira-bots/kirabot/actions/runs/46893320013)); 34/38 on held-out 3 after the 2026-12-05 change ([47488206496](https://github.com/kira-bots/kirabot/actions/runs/47488206496)) | Held-out 3 found the last four: exclamations that start with a question word, social phrases with "my", and a greeting question with a time word (§4.1). Fixing them and citing the same set would not be independent evidence; a further change needs another new set. |
| AT-AMEM-04 Arabic | Met on the chat path: `final6` 90.7% (95% CI 86.8–93.5%, all dialects & Franco ≥ 85.0%), run once on frozen `main` after #219/#222/#223; `final5` 89.0% (CI 85.0–92.1%). Retriever alone on `final6`: 82.0% (§4.2) | `final6` is now spent; any further memory change needs a fresh `final7`. |
| T1 within 600 ms on held-out turns | 77–84% from a runner (92–96% on the development set) | The budget stays 600 ms, as asked. The late answers land at 600–720 ms; T0's plan is used for them. Device numbers are pending. |
| Needless memory searches | 14.3% on held-out 2, against ≤ 15%; 22% of the planner held-out turns that needed none with three calls | Within its target on the routing set, close to the limit. The searches stay inside the active Space. |
| AXe repeated keys | twice on a loaded simulator: `127.0..0.1` (46928233871) and a doubled space that iOS turned into a period (46972614143 attempt 2) | AXe `type` has no pacing option. The harness reports it as `text_mismatch`, so it cannot pass silently. |
| Audit residuals #102, #106 | see §6 | #102 needs a device; #106 needs the association domain (§8). |
| First native iOS menu after a fresh simulator boot ([#146](https://github.com/kira-bots/kirabot/issues/146)) | Until a hardware Return or Escape had reached a focused field, no More options tap opened the redesign's native menu (five runs); afterwards it opened in every Kira process | The iOS flows check the menu after the keyboard flow. Whether a physical iPhone opens it on the first tap after install is not known. |
| iOS Arabic typing | AXe types ASCII only | Arabic UI steps run on Android only. Arabic search normalization is unit-tested, and Arabic chat through the shared code is covered by the controller suite on Linux (§5), not by the iOS UI. |

## 8. What needs physical devices, credentials, accounts or an owner decision

**Owner decisions**
1. **Routing and memory follow-up.** AT-ORCH-01 is at 34/38 on held-out 3 (§4.1). Its remaining misses, and AT-AMEM-04 Arabic, each need a new labeled set to fix against, so the current held-out and gate sets stay clean. The 2026-12-05 work added a model call only on questions that found no memory (the hard-case rewrite, as asked); going further, for example rewriting every Maghrebi or Franco-Arabic question, would add a model call to ordinary turns.
2. **Live iOS on a device.** Live iOS now passes on the simulator (§2.3). The same flow on a physical iPhone is still needed for device behaviour.
3. **Planner budget.** 600 ms is kept. From a runner, 16–23% of held-out turns fall back to T0's plan. Device measurements decide whether that holds on a phone.

**Physical devices, credentials and accounts:** unchanged from the [completion report §8](r1-completion-report.md#8-what-needs-physical-devices-credentials-accounts-or-an-owner-decision) and [r1-remaining-dependencies.md](r1-remaining-dependencies.md): live voice latency and echo-cancelling barge-in, interruptions, reminders through natural Doze and iOS termination, link pairing, the biometric prompt, TalkBack and VoiceOver, on-device performance; `ANTHROPIC_API_KEY` and `OPENROUTER_API_KEY` (not used, as asked); store accounts, only when the owner decides to publish.

Owner: Sol 6.2 (lead) · Date: 2026-12-03 (Africa/Cairo) · Status: In review. CI, emulator, simulator and live-API evidence only; physical devices, owner credentials and store accounts pending.

# Kira Bot R1: final acceptance report (2026-12-02)

This report closes the campaign the owner approved on 2026-12-02: optimize the T1 planner within its 600 ms budget, finish the remaining R1 work, and test Android and iOS end to end through the real UI. It updates the [R1 completion report](r1-completion-report.md) of 2026-12-01 where they differ. What still needs the owner is in [r1-remaining-dependencies.md](r1-remaining-dependencies.md).

Rules followed:
- Every build, test, emulator and simulator ran on GitHub Actions. ui-test-actions is v4.5.4, pinned to `9a013652687bddc5a01d2aaf3991553a899648ca`. This campaign released v4.5.2, v4.5.3 and v4.5.4 to fix harness bugs it found (§6).
- Live calls used the repository's `OPENAI_API_KEY` and `GEMINI_API_KEY` secrets through the dispatch-only `live-openai.yml`. No key was typed into the app. The live UI suites point the app at a relay on the runner, and the relay adds the key outside the app.
- No Anthropic or OpenRouter key was used.
- Fixes came with regression tests. No assertion was weakened, and no failing scenario was skipped.
- A rerun that passed is not counted as proof that an intermittent fault is fixed. Infrastructure reruns are listed with their cause.
- **CI (emulator)** and **CI (simulator)** results are not device results. Runner latencies are indicative, not device numbers.
- The planner held-out set and the second routing held-out set (`routing-heldout2.tsv`) were never used to change Kira. The first routing held-out set had its failures read while fixing bugs, so it is reported as seen, not as independent evidence.

## Bottom line

- **Android, macOS, Windows and Linux pass through the real UI, and Android passes end to end with real OpenAI and Gemini.** The live Android flow sets up both providers in the app's own screens and passed all 135 steps, with every call answered by the chosen model (§2.2). iOS passed 19 of 20 flows; the gallery stopped on simulator timeouts (§2.1).
- **Live iOS does not pass.** Real OpenAI and Gemini through the iOS UI never completed on a GitHub macOS runner. The last run sampled CPU: the simulator's own daemons kept the host's load average at 161–428, while Kira used 11% (§2.3). It needs a physical iPhone.
- **OpenAI and Gemini work through the app**: chat, model switching, streaming, Arabic, attachments, voice messages and restart passed 32/32. The live voice probes passed for both providers (§5).
- **The T1 planner now usually answers within 600 ms**, with the budget unchanged: 92–96% of development turns and 77–84% of held-out turns from a runner, up from 0–2% (§3). Held-out memory recall as deployed went from 32% to 56–63%, and Arabic and Egyptian Arabic from none of 10 found to 3–6 of 10.
- **Routing meets its tool-selection and over-retrieval targets on unseen turns, but AT-ORCH-01 (4/6) does not.** AT-AMEM-04 is still not met for Arabic (0.75–0.88). Both were left as measured, so the held-out and gate sets stay clean (§4, §7).
- **18 Kira bugs were found and fixed**, each with a regression test or CI check, and 6 harness bugs were fixed upstream and released in ui-test-actions v4.5.2–v4.5.4 (§6).

## 1. Evidence matrix

Legend: **Pass**: the scenario ran and every check passed. **Pass (fixed)**: a run found a Kira bug, it was fixed with a regression test, and a later run passed. **Fail**: measured below its target, with the reason. **Not passing**: the scenario does not complete on that target, with the cause. **Device**: needs physical hardware (§8).

| Area | Scenario | Android emulator | iOS simulator | macOS | Windows | Linux | Evidence |
| --- | --- | --- | --- | --- | --- | --- | --- |
| UI suite | All non-live flows through the real UI, scripted provider | Pass (18/18) | 19/20 (gallery: simulator timeouts) | Pass (3/3) | Pass (3/3) | Pass (4/4) | §2.1 |
| Live chat | Both providers set up in the app's screens; chat, model switching, Arabic (Android), memory save and recall, Space isolation, Stop, Regenerate, restart; real OpenAI and Gemini | Pass (fixed) | Not passing (runner load; §2.3) | n/a | n/a | n/a | §2.2, §2.3 |
| Providers | Chat, switching, streaming, Arabic, attachments, voice messages, restart, bad key; real OpenAI and Gemini through the app's controller | | | | | Pass (32/32) | §5 |
| Live voice | OpenAI Realtime and transcription; Gemini Live English, Egyptian Arabic and barge-in (protocol, not the app's audio) | | | | | Pass | §5 |
| T1 planner | Within 600 ms, recall@5 and memory decisions, development and held-out sets | | | | | 92–96% dev; 77–84% held-out (Fail) | §3 |
| Routing | Held-out 2: tool selection, outside labels, needless memory searches | | | | | Pass | §4 |
| Routing | AT-ORCH-01 chit-chat with one call, held-out 2 | | | | | Fail (4/6) | §4 |
| Memory | AT-AMEM-01, -02, -03, -06 | | | | | Pass | §4 |
| Memory | AT-AMEM-04 recall@5, Arabic | | | | | Fail (0.75–0.88) | §4 |
| Chat | A sent turn is brought into view (bug 17) | Pass (fixed) | shared code | shared code | shared code | unit test | §6 |

Desktop columns ran on GitHub's macOS, Windows and Linux runners. The provider, voice, planner, routing and memory rows ran on a Linux runner against the live APIs; their latencies are runner numbers.

## 2. Mobile and desktop UI through ui-test-actions

Every flow drives the real app through its accessibility tree: AXe on the iOS simulator, an accessibility daemon on the Android emulator, macOS AX, Windows Java Access Bridge and Linux AT-SPI. Each run's `initial.tree.json` was checked for its engine and node count, and each flow's `report.json` for its status and step count, not only the job's conclusion.

### 2.1 Full UI suite on ui-test-actions v4.5.4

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

### 2.3 Live iOS: not passing

`ui-live-ios` runs the same flow without the Arabic steps (AXe types ASCII only). **It has not completed on any run.** Every stop was traced; none was a Kira fault after bug 17:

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

Real OpenAI and Gemini through the iOS UI remain unproven. A physical iPhone or a less loaded macOS runner is needed (§8).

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

## 5. OpenAI and Gemini end to end

**Through the app's controller** (providers-app [46928398924](https://github.com/kira-bots/kirabot/actions/runs/46928398924), Linux runner; OpenAI `gpt-4o-mini`, Gemini `gemini-3.5-flash-lite`): **32/32 checks passed.**
- Chat: both accounts added, Auto answered, each model chosen in the picker answered and was billed as itself, history carried from OpenAI turns to Gemini, the reply shows which model answered, Gemini streamed (8 partial lengths in 818 ms), and Gemini answered in Arabic.
- Attachments: Gemini read an image, a PDF and a text file and heard an audio file; OpenAI read an image. Audio to a model that cannot hear, an unsupported type and an image over 10 MB were each refused with their own issue code.
- Voice messages: English and Egyptian Arabic speech were transcribed through Gemini, each message kept and played back its recording, and no plain WAV was found among the stored blobs.
- Restart kept the switched chat (10 messages), the answer labels, the chat's model choice and all six attachments.
- A bad Gemini key was reported as a settings problem (`PROVIDER_SETTINGS`), not as a reply.

**Through the real UI on the Android emulator** (ui-live-android): passed 135/135 steps on the final flow ([46961310612](https://github.com/kira-bots/kirabot/actions/runs/46961310612)), with every call answered by the model the flow chose (§2.2).

**Through the real UI on the iOS simulator** (ui-live-ios): see §2.3. It has not completed.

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
| 18 | Four text fields put their test tag on the wrapper, not on the editable node: Space name, search, voice transcript and the sidebar search. A test could not read what had been typed, and assistive technology saw the tag on a node that holds no text. | live Android [46942372579](https://github.com/kira-bots/kirabot/actions/runs/46942372579) (new field check, step 118) | Tags moved to `inputModifier` | `check-ui-flows.py` now fails on a `KiraTextField` tagged through `modifier` (with self-tests) |

**Harness bugs (ui-test-actions, fixed upstream and released)**

Every fix below has unit tests in the harness repository and a real-simulator or real-emulator check. Kira's pin moved v4.5.1 → v4.5.2 → v4.5.3 → v4.5.4 during the campaign.

- **v4.5.2** ([#59](https://github.com/ui-test-actions/ui-test-actions/issues/59)). iOS `text.clear` trusted Cmd+A, which Compose fields ignore. It deleted one character and still answered `cleared: true`. The fix reads the field back, deletes per character and probes a placeholder reported as the value. The clear also outlasted the client's 38 s wait (its own verify run 46874683837), so `text.clear` gets a 120 s client wait. A typing mismatch is re-checked with a one-shot read, because `axe serve` reads stayed on the placeholder for over 6 s once.
- **v4.5.3** ([#61](https://github.com/ui-test-actions/ui-test-actions/issues/61)). A Compose secure field's AXe value is bullets and is not marked as a password, so a correct passphrase failed `text_mismatch`. A value of mask characters only now answers `unverified`. An unreadable read before scoped typing is retried once.
- **v4.5.4** ([PR #64](https://github.com/ui-test-actions/ui-test-actions/pull/64)):
  - [#63](https://github.com/ui-test-actions/ui-test-actions/issues/63): on Android the test input method committed text through the window's fallback connection when no editor had started. `commitText()` returned true, the field stayed empty, and the step passed: live Android 46904712004 lost the endpoint URL this way. Text now goes only into a started editor, `NO_FOCUS` is retried for 2 s, and a scoped insert reads the field back and fails `text_mismatch` when the text did not land. The read-back's cached tree then hid the next screen's Send button (46907512110), so the cache is cleared after it.
  - [#65](https://github.com/ui-test-actions/ui-test-actions/issues/65): on a loaded simulator a correct iOS insert outlasted the client's 38 s wait, and its answer was lost (46904814540). Typing now gets the 120 s wait.
  - [#66](https://github.com/ui-test-actions/ui-test-actions/issues/66): an `element.wait` whose only read outlasted its timeout failed, although the field held the text (46920912371). A wait whose deadline passed before any read succeeded reads once more.
  - [#67](https://github.com/ui-test-actions/ui-test-actions/issues/67): after `axe serve` took a tap and gave no reply, the driver sent the same tap again one-shot (46933835913). An input is never sent twice now; reads still fall back.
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
- The live flows are generated by `testing/ci/gen-live-ui-flows.py`. Checks that the typed text landed had been added by hand to the generated Android file, and a regeneration dropped them. The generator now adds a `text_contains` check after every typed field on both targets, which is how bug 18 was found.

## 7. Known gaps

These are measured or observed and not fixed. None was hidden by changing a test.

| Gap | Measured | Why it is not fixed here |
| --- | --- | --- |
| AT-ORCH-01 on held-out turns | 4/6 chit-chat turns with one call (held-out 2, [46893320013](https://github.com/kira-bots/kirabot/actions/runs/46893320013)) | The held-out set found it. Changing the social-phrase rule for these turns and then citing the same set would not be independent evidence. It needs a new labeled set (§8). |
| AT-AMEM-04 Arabic | recall@5 0.75–0.88 over four runs, against ≥ 0.85 | The misses are dialect questions against English or MSA facts below the vector threshold. Tuning the threshold on the gate set would overfit it (§8). |
| T1 within 600 ms on held-out turns | 77–84% from a runner (92–96% on the development set) | The budget stays 600 ms, as asked. The late answers land at 600–720 ms; T0's plan is used for them. Device numbers are pending. |
| Needless memory searches | 14.3% on held-out 2, against ≤ 15%; 22% of the planner held-out turns that needed none with three calls | Within its target on the routing set, close to the limit. The searches stay inside the active Space. |
| Live iOS through the real UI | No run completed; the last two stopped on driver timeouts at steps 41 and 38, with the host's load average 161–428 (§2.3) | The CPU samples show the simulator's own daemons, not Kira (11%), loading the runner. Kira's part of each stop was fixed (bug 17); the harness faults were fixed in v4.5.4. Rerunning until a pass would not show that anything was fixed. |
| iOS gallery flow | stopped on simulator timeouts in both attempts of ui 46972614143 (§2.1) | Its dark-theme fix has not run on iOS yet. The timeouts come from the loaded simulator, not Kira. |
| AXe repeated keys | twice on a loaded simulator: `127.0..0.1` (46928233871) and a doubled space that iOS turned into a period (46972614143 attempt 2) | AXe `type` has no pacing option. The harness reports it as `text_mismatch`, so it cannot pass silently. |
| iOS Arabic typing | AXe types ASCII only | Arabic UI steps run on Android only. Arabic search normalization is unit-tested, and Arabic chat through the shared code is covered by the controller suite on Linux (§5), not by the iOS UI. |

## 8. What needs physical devices, credentials, accounts or an owner decision

**Owner decisions**
1. **Routing and memory follow-up.** AT-ORCH-01 (Egyptian greetings, venting) and AT-AMEM-04 Arabic each need a new labeled set to fix against, so the current held-out and gate sets stay clean. Arabic retrieval also needs a call on whether to translate or normalize dialect queries before embedding, which adds a model call on some turns.
2. **Live iOS.** Real OpenAI and Gemini through the iOS UI need a physical iPhone. A larger, paid macOS runner size might reduce the load, but that is untested.
3. **Planner budget.** 600 ms is kept. From a runner, 16–23% of held-out turns fall back to T0's plan. Device measurements decide whether that holds on a phone.

**Physical devices, credentials and accounts:** unchanged from the [completion report §8](r1-completion-report.md#8-what-needs-physical-devices-credentials-accounts-or-an-owner-decision) and [r1-remaining-dependencies.md](r1-remaining-dependencies.md): live voice latency and echo-cancelling barge-in, interruptions, reminders through natural Doze and iOS termination, link pairing, the biometric prompt, TalkBack and VoiceOver, on-device performance; `ANTHROPIC_API_KEY` and `OPENROUTER_API_KEY` (not used, as asked); store accounts, only when the owner decides to publish.

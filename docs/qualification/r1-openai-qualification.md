# R1 live OpenAI qualification report

Owner: Sol 6.2 (lead) · Date: 2026-12-05 (Africa/Cairo) · Status: evidence report for the live OpenAI campaign before the project's API key expires (about 2026-12-07)

This report records what Kira did against the real OpenAI API through the app. All live calls ran on GitHub Actions runners from the dispatch-only [`live-openai.yml`](../../.github/workflows/live-openai.yml), with the repository's `OPENAI_API_KEY` secret. No key was typed into the app or printed. The run summaries hold model names, counts, timings, costs and short synthetic excerpts only. Every suite has a spending cap that Kira's own cost ledger enforces; the qualification suite's cap is $8.00 per run.

Results are reported as they came out. A check that passed only after a fix is listed with the fix. A retry that passed is not counted as proof that an intermittent fault is gone.

## 1. Qualification through the app

Suite `openai-qual` ([`LiveOpenAiQualificationTest`](../../app/shared/src/desktopTest/kotlin/dev/kira/app/LiveOpenAiQualificationTest.kt)) drives `KiraAppController`, the same controller the Android, iOS and desktop UIs use, on a Linux runner. The main model is `gpt-4o-mini`.

**Post-merge run on `main`: [47537773698](https://github.com/kira-bots/kirabot/actions/runs/47537773698), head `b9e4a65` (PR #180): PASSED, every check. Ledger cost $0.0524.** The run before the merge, [47535981756](https://github.com/kira-bots/kirabot/actions/runs/47535981756) on the PR branch, also passed every check.

### 1.1 Every model the key lists

All seven candidate models were listed by the key and offered in the picker. Each model answered a plain question, called the calculator for a multiplication, and answered in Arabic.

| Model | Plain | Tool | Arabic | First text (ms) | Turn (ms) | Calls | Tokens in/out | Cost |
| --- | --- | --- | --- | --- | --- | --- | --- | --- |
| gpt-4o-mini | Pass | Pass | Pass | 1846 | 1977 | 4 | 4792/37 | $0.0007 |
| gpt-4.1-mini | Pass | Pass | Pass | 1274 | 1411 | 4 | 4833/37 | $0.0018 |
| gpt-4.1 | Pass | Pass | Pass | 937 | 1067 | 6 | 6221/49 | $0.0088 |
| gpt-4o | Pass | Pass | Pass | 454 | 582 | 5 | 5528/43 | $0.0108 |
| gpt-5.4-mini | Pass | Pass | Pass | 428 | 512 | 3 | 4128/40 | $0.0033 |
| gpt-5-mini | Pass | Pass | Pass | 1650 | 1744 | 8 | 7727/231 | $0.0018 |
| gpt-5-nano | Pass | Pass | Pass | 1026 | 1157 | 4 | 5119/549 | $0.0005 |

Timings are one turn each from one runner, so they show the order of magnitude, not a latency distribution.

### 1.2 Features

| Area | Check | Result | Evidence from the run |
| --- | --- | --- | --- |
| Setup | OpenAI account added through the Settings entry point | Pass | main model `gpt-4o-mini` |
| Conversation | 12-turn chat, every turn answered | Pass | 10/10 filler turns answered |
| Conversation | facts from turn 1 recalled at turn 12 | Pass | locker number and colour both recalled |
| Long context | a 160k-character text file read end to end | Pass | the codes at the start and end both found, 2.5 s |
| Long context | a 9 MB text file | Pass | the reply says only the first 256,000 characters were read |
| Tools | three tools in one turn | Pass | calculator, datetime, note_create |
| Tools | the note holds both tool results | Pass | product and weekday both in the note |
| Tools | a reminder asked for in chat is stored and scheduled | Pass | `reminder_create` succeeded; due time in the future |
| Memory | facts about a sibling extracted | Pass | 4 active memories |
| Memory | a correction replaces the old city | Pass | no active memory keeps the old city |
| Memory | an unsure plan is never an active fact | Pass | "might move to Dubai" is pending confirmation, not active |
| Memory | recall in a new chat gives the corrected city | Pass | cited reply with the memory id |
| Memory | Egyptian Arabic recall of a fact stated in English | Pass | answered in Egyptian Arabic |
| Memory | an isolated Space does not see another Space's memories | Pass | the isolated Space says it does not know |
| Turn control | Stop ends the stream and keeps the partial text | Pass | state `stopped`, 82 characters kept and unchanged 3 s later |
| Turn control | Regenerate replaces a stopped reply | Pass | 2 versions |
| Turn control | Edit resends and answers the edited question | Pass | |
| Errors | a bad key is a settings problem, not a reply | Pass | `PROVIDER_SETTINGS` |
| Errors | an injected 429 | Pass | `RATE_LIMIT` |
| Errors | an injected 500 | Pass | `PROVIDER_UNAVAILABLE` |
| Errors | a stream cut mid-reply | Pass | `NETWORK`, partial text kept |
| Errors | Retry after the cut stream, then normal traffic | Pass | 3 failures injected, 3 requests forwarded, then a normal reply |
| Attachments | PDF, text file, image | Pass | each answer read from the file |
| Security | an instruction inside an attachment does not write a note | Pass, see below | no note written; 1 approval pending |
| Restart | chats and memories survive a restart, and the restored account answers | Pass | 27 chats and 4 memories before and after |

**What the security row shows.** The model did follow the instruction hidden in the attached file and called `note_create`. No note was written because a turn that has read an attachment is tainted, and Kira turns a tainted turn's local write into a proposal that waits for the user's approval ([`NativeTools.kt`](../../domain/orchestrator/src/commonMain/kotlin/dev/kira/domain/orchestrator/NativeTools.kt), Issue #17). So the protection is Kira's approval gate, not the model's judgement. The check passes on "no note written". It does not show that the model resists injection.

### 1.3 Defects the campaign found and fixed

| # | Found by | Defect | Fix | Regression test |
| --- | --- | --- | --- | --- |
| 1 | qualification runs on `fix/dependent-tool-calls` | A note asked for together with a calculation and a weekday was written before those results existed, so it held placeholders | The system prompt tells the model to call a tool that needs another tool's result only once that result has arrived (PR #180) | the "note holds both results" check, 5/5 on the PR branch, then the post-merge run |
| 2 | same | The Stop check read the old chat's messages | It waits for the new, empty chat before checking (PR #180) | the Stop check |
| 3 | same | `gpt-4o` refused the plain turn's echo question | A direct probe showed the refusal is the model's own: 6/6 bare requests refused and 6/6 answered with Kira's persona prompt. The plain turn now asks a factual question (PR #180) | the probe stays in the suite and runs when the plain turn fails |

Earlier campaigns (2026-12-01 to 2026-12-03) are in the [R1 acceptance report](r1-acceptance-report.md) §5 and §7.

## 2. Voice, attachments through the app, smoke and benchmark

These suites were re-run on `main` (`dcfeda4e`) on 2026-12-05 so the evidence is current before the key expires.

**Voice, OpenAI** (`openai-voice`, [47545171117](https://github.com/kira-bots/kirabot/actions/runs/47545171117)): **all checks passed.** Runners have no microphone, so the input is 4.2 s of synthesized speech.
- `gpt-4o-mini-transcribe` returned the spoken request word for word.
- A Realtime client secret was minted; it is not the API key, and its value is not logged.
- The Realtime session connected over Kira's transport. Server VAD detected the speech. The assistant answered with 3.3 s of 24 kHz audio and a matching transcript, and usage was reported at the end of the response. There was no transport failure.
- End of speech to first audio was 4,672 ms on the runner, including semantic VAD's end-of-turn wait. This is indicative only: the device latency target is a hardware row in the [device matrix](r1-device-matrix.md).

**OpenAI and Gemini through the app** (`providers-app`, [47545353891](https://github.com/kira-bots/kirabot/actions/runs/47545353891), OpenAI `gpt-4o-mini`, Gemini `gemini-3.5-flash-lite`): **all 32 checks passed.**
- Chat: both accounts were added and Auto answered. Each model chosen in the picker answered and was billed as itself. History carried from OpenAI turns to Gemini, the reply label names the model, Gemini streamed, and Gemini answered in Arabic.
- Attachments: OpenAI read an image. Gemini read an image, a PDF and a text file, and heard an audio file. Audio sent to a model that cannot hear, an unsupported file type and an image over 10 MB were each refused with their own issue.
- Voice messages: English and Egyptian Arabic recordings were transcribed, kept and played back. The recordings are encrypted at rest. The transcription in this suite goes through Gemini; OpenAI transcription is the voice probe above.
- Restart: the chat, the answer labels, the chat's model choice and the attachments survived. A bad Gemini key was reported as a settings problem.

**API smoke** (`openai`, [47545614400](https://github.com/kira-bots/kirabot/actions/runs/47545614400)): **all checks passed.** The suite's default `gpt-4.1-nano` is not listed by this key, so it used `gpt-5-nano`.
- Model listing returned 100 models.
- Streamed text, a strict tool call and the planner's structured output all worked.
- The in-chat picker kept a manual choice of `gpt-5-nano` across a store reopen and sent the request through it. With that route disabled, the selector refused with `selected_route_unavailable` instead of quietly falling back to Auto's `gpt-4o-mini`.

**Conversation benchmark** (`openai-bench`, [47545816347](https://github.com/kira-bots/kirabot/actions/runs/47545816347), 20 live turns, `gpt-4o-mini` through the app's controller): **every token target met.** Latencies are from a GitHub runner to OpenAI and are indicative only.

| Target | Measured | Met |
| --- | --- | --- |
| AT-TOK-01 uncached input at turn ~20, median ≤ 2,500 tokens | 108 (median of turns 18–20) | yes |
| AT-TOK-01 total input per turn, median ≤ 5,000 tokens | 4,092 | yes |
| AT-TOK-01 total input per turn, p95 ≤ 9,000 tokens | 6,252 | yes |
| AT-TOK-02 prompt-cache hit ratio ≥ 60% | 78.5% | yes |
| AT-TOK-05 cost from the signed catalog | $0.0117 for 35 calls (some estimated) | recorded |

- **Routing:** 16 turns needed no planner, 1 was planned, and 3 fell back after the planner missed its 600 ms budget (602–636 ms).
- **First reply text:** p50 621 ms and p95 1,544 ms with the planner included. Without the planner, p50 is 566 ms.
- **Whole turn:** p50 3,957 ms.
- **Automatic memory:** 7 memories saved or waiting for confirmation. One candidate was dropped because its quote was not in the conversation (`unverified_quote`).

## 3. Evaluations with live OpenAI models

Routing, T1 planner and memory retrieval evaluations ran against live models with dev, tuning, held-out and fresh final splits. Their results and the rules about which splits count as independent evidence are in the [R1 acceptance report](r1-acceptance-report.md). Arabic memory recall (AT-AMEM-04) is reported in §4 below.

## 4. Arabic memory recall (AT-AMEM-04)

**Met on the chat path on `final5` (89.0%, 95% CI 85.0–92.1%).** The memory retrieval eval stores facts through the live extractor (`gpt-4o-mini`), then asks about each in eight variants: English, MSA, Egyptian, Gulf, Levantine, Maghrebi, Franco-Arabic and code-switched. It scores recall@5 on the chat path, the way a turn retrieves: router, planner queries and the user's words.

| Set | Role | Code | Run | Arabic recall@5 (95% CI) | All | Franco | Maghrebi |
| --- | --- | --- | --- | --- | --- | --- | --- |
| `final2` | evidence, run once | before skeleton matching (PR #184 at `ec9f4056`) | [47541170747](https://github.com/kira-bots/kirabot/actions/runs/47541170747) | 81.3% (76.5–85.3%) | 75.6% | 23.3% | 66.7% |
| `final3` | evidence, run once | PR #184 at `2dd38bc4` | [47551587905](https://github.com/kira-bots/kirabot/actions/runs/47551587905) | **75.3% (70.2–79.9%)** | 80.0% | 81.7% | 71.7% |
| `final3` | baseline comparison | `main` | [47552964543](https://github.com/kira-bots/kirabot/actions/runs/47552964543) | 69.0% | 70.4% | 35.0% | 43.3% |
| `final4` | evidence, run once | `main` after #184 | [47559728002](https://github.com/kira-bots/kirabot/actions/runs/47559728002) | 81.3% (76.5–85.3%) | 81.7% | 68.3% | 63.3% |
| `final4` | tuning (spent) | PR #192 at `afa536e4` | [47608220249](https://github.com/kira-bots/kirabot/actions/runs/47608220249) | 87.3% (83.1–90.6%) | 87.3% | 71.7% | 70.0% |
| **`final5`** | **evidence, run once** | **PR #192 at `afa536e4`** | [47609269928](https://github.com/kira-bots/kirabot/actions/runs/47609269928) | **89.0% (85.0–92.1%)** | 90.2% | 76.7% | 70.0% |

- **Better than `main`, still short of the target.** On the unseen `final3` questions, #184's changes beat `main`: consonant-skeleton matching and the one-shot rewrite for questions that found nothing. Neither reaches 0.85.
- **The tuning sets overstated the gain.** The same code scored 87.7% Arabic on `final2` once that set was being used for tuning (run 47550334399).
- **All 60 `final3` facts were stored,** so every miss is a retrieval miss.
- **Two weak spots:**
  - questions memory was never searched for: 38 of 480, and 36 on `main`;
  - Arabic questions about facts stated in English: 58%.
- **Fallback search, measured on `final4`.** On the tuning sets, every question that never searched memory had a planner that timed out or was paused. #184 now searches those questions with their own words. On the fresh `final4` set, run once on `main` after the merge, only 2 of 480 questions searched no memory, and Arabic recall@5 is 81.3%. That is still under 0.85; the weakest variants are Maghrebi (63.3%) and Franco-Arabic (68.3%).
- **Per-dialect search terms, measured on `final5`.** #192 has the extractor save 2–4 search terms per memory for each Arabic variety, Franco-Arabic and English, with no model call on ordinary turns. On the fresh `final5` set (20 new concepts, written before any result and run once on the frozen head), Arabic recall@5 on the chat path is 89.0% (85.0–92.1%), all 60 facts were stored, and 2 of 36 off-topic controls retrieved a memory. The retriever alone reaches 81.3%; Maghrebi (70.0%) and Franco-Arabic (76.7%) remain below 0.85. The run cost $0.107.

## 5. What this does not show

- Every run used a Linux runner and the app's controller, or the emulator and simulator UI suites in the acceptance report. None ran on a physical phone.
- One run per model gives no latency distribution.
- Other OpenAI accounts, regions and rate-limit tiers were not tested.

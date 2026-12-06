Owner: Sol 6.2 (lead) · Date: 2026-11-30, updated 2026-12-06 (Africa/Cairo) · Status: Living checklist for closing R1 qualification

# R1 qualification: what is left and what the owner must provide

This list covers every R1 test that is not yet verified end to end. For each one it gives:

- what is missing;
- what Kira needs from the owner, if anything;
- what runs on GitHub Actions without the owner;
- whether an emulator, simulator or temporary server is enough;
- what counts as evidence;
- whether R1 requires it.

It is the companion to the [end-to-end qualification report](r1-e2e-qualification-report.md) and the [physical-device matrix](r1-device-matrix.md).

**Ground rules**

- Credentials go into **GitHub repository secrets** only. They never go into chat, files or logs.
- Every automated test runs on **GitHub-hosted runners**.
- A physical-device row is never marked verified from an emulator or simulator run.

**What the owner needs to provide, in total**

1. Two repository secrets: `ANTHROPIC_API_KEY` and `OPENROUTER_API_KEY` (§3). `GEMINI_API_KEY` was added on 2026-12-01.
2. About 1 to 2 hours with an Android phone, an iPhone and an Apple Silicon Mac, using builds and scripts Kira provides (§4). This comes after the product gaps in §5 are closed.
3. Store and signing accounts, only when you decide to publish (§3, AT-REL-03).

The owner does not need to provide:

- **a T3 server or account:** CI runs a real T3 Code server;
- **an MCP server:** CI runs the official MCP reference server;
- **any other OpenAI access:** the existing `OPENAI_API_KEY` already covers chat, transcription and Realtime.

## 1. Closed on GitHub Actions without the owner

| Test | What ran | Evidence | Bugs it found (all fixed) |
| --- | --- | --- | --- |
| **Real MCP server** (AT-MCP-01/02/04) | Kira's MCP client, service, tool registry and effect broker against the official reference server (`@modelcontextprotocol/server-everything` 2.4.0, Streamable HTTP) on the runner. 17 checks: handshake, discovery, digest pinning, ask/allow/deny, UTF-8, structured and image content, invalid arguments, allowed and refused writes, session expiry and re-initialize, egress confinement. | `integration.yml` job `mcp-reference`, run [46371708152](https://github.com/kira-bots/kirabot/actions/runs/46371708152): 17/17 | [#54](https://github.com/kira-bots/kirabot/issues/54): no `initialize`, so real servers refused every call. [#53](https://github.com/kira-bots/kirabot/issues/53): tool errors were recorded as succeeded writes. |
| **Real T3 Code server** (AT-T3-02/03/05/07, protocol level) | The published T3 Code server (`t3` 0.1.13) with a throwaway database on the runner. The job plays the T3 owner: a CLI session and one-time pairing codes. Kira's production code does the rest: OAuth discovery from the 401 challenge, client registration, PKCE, code exchange, `MachineService`, `T3Projection`, `T3McpTransport`, `T3EffectAdapter`. It also checks a read-only grant, identity mismatch, a forged token, revocation and a reused pairing code. | `integration.yml` job `t3-real`, run [46374706833](https://github.com/kira-bots/kirabot/actions/runs/46374706833): every check passed | [#57](https://github.com/kira-bots/kirabot/issues/57): wrong `T3-Mode-Limit`, so every call was refused. [#59](https://github.com/kira-bots/kirabot/issues/59): T3 serves events only in the per-request MCP form. [#60](https://github.com/kira-bots/kirabot/issues/60): refused launches stayed "outcome unknown". |
| **Search at 100k messages** (AT-CHAT-05, ≤ 300 ms) | `SearchBenchmarkTest`: 100,000 Arabic and English messages in the encrypted store. Seven queries, 25 timed runs each. | `integration.yml` job `search-benchmark`, run [46373234093](https://github.com/kira-bots/kirabot/actions/runs/46373234093). Worst p95 is 125.3 ms on a 4-CPU runner. A phone number stays a device row (§4). | |
| **Voice provider paths** (AT-VMSG-01 provider half, AT-LIVE-01 protocol half) | `VoiceLiveSmokeTest`, using the existing OpenAI secret. Runners have no microphone, so the input is synthesized speech. It covers `OpenAiTranscription`, the ephemeral Realtime secret (`OpenAiRealtimeSecrets`), and one speech-to-speech turn over `OpenAiRealtimeTransport` (VAD, audio reply, transcript, usage). | `live-openai.yml` suite `openai-voice`, run [46376080172](https://github.com/kira-bots/kirabot/actions/runs/46376080172): all checks passed. The transcript was exact, and the model answered in audio with a matching transcript and usage. End of speech to first audio was 1.1 s in one run and 4.8 s in another, almost all of it semantic VAD's end-of-turn wait. | Test-side only: the first probe expected "six" where the transcript wrote "6". It also stopped sending audio, so VAD (which counts received audio) could not end the turn. |
| **Gemini live** (AT-PROV-01/02 for Gemini) | `ProviderLiveSmokeTest` with the owner's `GEMINI_API_KEY`: model listing, streamed text with usage, a forced tool call, the planner's JSON and invalid-key refusal | Suite `gemini`: all checks passed on `gemini-3.5-flash-lite` ([run 46619427784](https://github.com/kira-bots/kirabot/actions/runs/46619427784)), `gemini-3.8-flash` ([46620424430](https://github.com/kira-bots/kirabot/actions/runs/46620424430)) and `gemini-4-hydrogen` ([46620851221](https://github.com/kira-bots/kirabot/actions/runs/46620851221)) | The first runs found three bugs, fixed in [#84](https://github.com/kira-bots/kirabot/pull/84): strict tool schemas Gemini refused, an invalid key reported as an invalid request, and catalog models (2.5) that new keys cannot use. |
| **Gemini Live voice** (AT-LIVE-01 protocol half for Gemini) | `GeminiLiveSmokeTest`: one speech-to-speech turn over `GeminiLiveTransport`, with synthesized speech | Suite `gemini-voice` on `gemini-3.8-live`, [run 46622748938](https://github.com/kira-bots/kirabot/actions/runs/46622748938): setup, user transcript, audio answer with transcript, usage. First audio 535 ms after the end of speech (runner, indicative). | The first run never connected: the transport read only text frames and Gemini Live sends binary ones. Fixed with the rest of the protocol in [#86](https://github.com/kira-bots/kirabot/pull/86). |
| **Orchestrator latency and tokens** (AT-ORCH-06, AT-TOK-01/02/05) | `LiveOpenAiBenchmarkTest` (20 turns, gpt-4o-mini) and the offline `OrchestrationOverheadTest` | Live [run 46624418806](https://github.com/kira-bots/kirabot/actions/runs/46624418806): first reply text visible p50 813 ms, p95 1,696 ms (baseline [46589324669](https://github.com/kira-bots/kirabot/actions/runs/46589324669): 2,630 and 3,049 ms); T1 on 4 of 20 turns, at most 621 ms; token targets met; quality probes 4/4. Offline on an idle runner (pr.yml [46647642827](https://github.com/kira-bots/kirabot/actions/runs/46647642827), [#88](https://github.com/kira-bots/kirabot/pull/88)): Kira adds p50 15 to 20 ms before the provider request (was 71 to 86 ms); local tool invocation overhead p50 5 ms, p95 9 ms over 60 real tool steps (target p95 ≤ 50 ms); UI token latency p95 1 ms. | Indicative runner network. The tool overhead first measured p95 70 ms. The causes were Nagle's algorithm left on Kira's OkHttp sockets and a store connection opened and closed per statement, both fixed in #88 (details in implementation-status T-R1-ORCH-02). |
| **Routing eval** (AT-ORCH-01/02) | 300 labeled English and Arabic turns. `RoutingEvalTest`: the router's decisions and offered tools on all 300, in every pr.yml run. `LiveRoutingEvalTest`: the 254 turns that need no paired T3 machine or MCP server, through the real app on gpt-4o-mini. | Live `live-openai.yml` suite `routing-eval`, [46640414776](https://github.com/kira-bots/kirabot/actions/runs/46640414776): chit-chat 0 tools and 1 model call 40/40; tool selection correct 252/254 (99.2%); a tool outside the labels on 1/254 turns; retrieval with nothing needed 11/254 (4.3%); cost $0.0802. Router half [46650797707](https://github.com/kira-bots/kirabot/actions/runs/46650797707): required tool offered 172/172, retrieval with nothing needed 3.7%. | The router was tuned on this same set after its first run (15.3% unneeded retrieval), so these numbers are in-sample. The 46 T3 and MCP turns are checked by the router half only. |
| **Provider workflows are ready** | The `anthropic`, `gemini`, `openrouter` and `other-providers` suites of `live-openai.yml` | Run [46375256080](https://github.com/kira-bots/kirabot/actions/runs/46375256080): each suite stopped at "No … repository secret", as designed. No API call was made. | GitHub dispatches only workflows on the default branch, so the provider and voice suites live in the existing `live-openai.yml`. |

## 2. Can be completed on GitHub Actions without the owner (queued)

**Update 2026-12-01:** every row below has now run. The results are in the [R1 completion report](r1-completion-report.md):
- T3 launch, completion, interrupt and Inbox: pass against a real OpenCode agent (§2.4).
- Desktop send on macOS, Windows and Linux: pass (§2.1).
- Cancel and retry through the Android and iOS UI: pass (§2.2).
- Killed-app reminders on the emulator: pass in Doze; reboot fixed and rerun (§2.6). iOS was not run.
- 200% text, reduced motion and tablet widths: pass, with gaps listed (§2.3).
- Memory extraction quality: measured (§2.5).

The table is kept as the plan it was.

| Test | What is missing | How it will run | Is an emulator or simulator enough? | Evidence | R1? |
| --- | --- | --- | --- | --- | --- |
| Successful T3 launch, send, interrupt and milestone notification | The CI T3 has no agent provider, so it refuses launches ("no default model"). Kira sends no `modelSelection` (#60). | Give the CI T3 an agent: T3's ACP mock agent, or Codex with the existing OpenAI secret in a dispatch-only job. Add a model choice to Kira's launch. Then launch, wait for `thread.run_settled`, and check the Inbox item from `T3Monitor`. | Yes. It is a real T3 server. | `t3-real` report | Required |
| Desktop message send (macOS, Windows, Linux) | Desktop flows open the picker but never configure a provider or send. | Start `provider-fixture.py` on the desktop UI runners, configure a provider in Settings, send, check the reply, "Answered by" and the fixture log, then restart. | Yes. The desktop app is the product on these runners. | ui-test-actions reports and the fixture log | Required (macOS Tier A; Windows and Linux Tier B) |
| Cancel mid-stream; retry after an error (UI) | Tested in logic only | Fixture modes for a slow stream and HTTP 500. The Android and iOS flows tap Stop, check the partial reply is kept, then retry after the error banner. | Yes | Flow reports and fixture log | Required |
| Killed-app reminder, **emulator part** of AT-REMIND-01 | Not run | Schedule a reminder, `am kill` (not force-stop, which cancels alarms), `dumpsys deviceidle force-idle`, wait, then assert with `dumpsys notification`. iOS simulator: `simctl terminate`, then check delivery. | **Partly.** It proves alarm delivery after process death under forced Doze, but not natural Doze, OEM killers or reboot, so the device row stays open. | Logs, `dumpsys` output, screenshot | Required |
| 200% text, reduced motion, tablet sizes (AT-UI-03/04) | No flow | Android `font_scale 2.0`, `animator_duration_scale 0`, a tablet AVD. iOS `simctl ui content_size accessibility-extra-extra-extra-large`. Re-run tour and picker and assert key controls stay visible and enabled. | Yes, for layout | Flow reports and screenshots | Required |
| Memory extraction quality (AT-AMEM-01/03/04, EV) | No eval set | Write a labelled EN and AR set, then run extraction with the existing key and report precision and recall | Yes | Eval report | Required per spec |

## 3. Needs API keys or accounts from the owner

| Test | What is missing | What I need | Exact steps for the owner | What it verifies, and the evidence | R1? |
| --- | --- | --- | --- | --- | --- |
| **Anthropic live** (AT-PROV-01/02) | No live call | An Anthropic API key with a little credit (each run is a few short Haiku-class generations) | 1. console.anthropic.com → API keys → Create key. 2. GitHub repo → Settings → Secrets and variables → Actions → New repository secret, named `ANTHROPIC_API_KEY`. 3. Tell me it is added. I dispatch `live-openai.yml` with suite `anthropic`. | Model discovery, streamed text with usage, a forced tool call, the app's planner JSON, and refusal of an invalid key, all through Kira's adapter. Evidence: the run summary report. | Required |
| **OpenRouter live** | No live call | An OpenRouter API key with a few dollars of credit | openrouter.ai → Keys → Create. Repository secret `OPENROUTER_API_KEY`. | The same checks through the OpenAI-compatible adapter at `openrouter.ai/api/v1` | Required |
| Store and beta installs (AT-REL-03) | No signed builds | Play Console, App Store Connect / TestFlight, and an Apple Developer ID for notarization. The signing credentials go into secrets of a `release` environment. | Only when you decide to release. Publishing needs your explicit go-ahead. | Signed builds install from the store channels | Required before public release; not needed for functional qualification |

## 4. Needs physical devices

Hardware needed:

- an Android phone (Android 14 or later);
- an iPhone (iOS 18 or later);
- an Apple Silicon Mac;
- Bluetooth earbuds, for the voice row.

| Test | Why an emulator or simulator is not enough | What I need from you | R1? |
| --- | --- | --- | --- |
| Live voice latency ≤ 1.2 s and AEC barge-in ≤ 50 ms, on speaker and Bluetooth (AT-LIVE-01/02) | Emulators have no acoustic path from speaker to microphone, so echo cancellation is never exercised. They have no Bluetooth audio route, and their audio latency says nothing about phones. The runner's 1.1–4.8 s (§1) is network, model and VAD time only. **Risk:** semantic VAD's end-of-turn wait alone varied by more than 3 s, so the 1.2 s target may need a VAD setting change (eagerness, or server VAD with a silence duration). Measure it on the device first. | Run the provided build and voice script on each device, then send the redacted diagnostics export. | Required |
| Background recording interrupted by a phone call (AT-VMSG-03) | Emulators cannot receive a real cellular call or interrupt the audio session the way the OS does. Needs voice messages first ([#61](https://github.com/kira-bots/kirabot/issues/61)). | During a recording, have someone call the phone, then send the diagnostics export. | Required |
| Killed-app reminders through natural Doze, OEM battery savers and reboot (AT-REMIND-01, device part) | Real Doze timing, OEM task killers and iOS termination differ from forced idle on an emulator. | Set a reminder, swipe the app away, lock the phone for at least 30 minutes, and record when it fired. | Required |
| Mobile T3 pairing through App Links and Universal Links over HTTPS (AT-T3-01) | App-side claimed-HTTPS routing, Android `autoVerify` App Link, iOS Universal Link entitlement, `.well-known` templates and CI tests landed in [#217](https://github.com/kira-bots/kirabot/pull/217) ([#106](https://github.com/kira-bots/kirabot/issues/106)). End-to-end verification still needs a signed app with associated domains, the owner's static association domain hosting `.well-known`, and a T3 reachable over HTTPS (for example `t3 serve --tailscale-serve`). | Your static association domain + signed build + your T3 machine on your tailnet and a phone on the same tailnet | Required |
| Biometric app lock (AT-SEC-18) | Blocked by [#56](https://github.com/kira-bots/kirabot/issues/56). After the fix, emulators with an enrolled fingerprint test the logic, but the real Face ID, Touch ID and StrongBox prompt needs hardware. | After #56: turn on App lock on each device, and confirm the prompt appears and that cancel keeps the app locked. | Required |
| Real screen readers (TalkBack, VoiceOver) | CI checks the same semantics, but VoiceOver does not run in the simulator. | A guided 15-minute pass on each phone | Required for accessibility claims |
| On-device performance (cold start, memory, battery during voice, search on a phone) | Emulator and runner numbers are not device numbers. | Run the provided build and send the diagnostics export after the scripted session. | Required (targets are hypotheses) |

**How device runs will be made easy.** Actions builds the installable debug artifacts:

- **Android:** an APK; install with `adb install`.
- **macOS:** an unsigned app; right-click → Open.
- **iPhone:** needs a development-signed build, which needs your Apple Developer account.

**Device farms.** Firebase Test Lab or AWS Device Farm can drive real phones from Actions with a service-account secret. That helps only the Android reminder row. It cannot help the acoustic, Bluetooth, telephony, biometric or App Link rows, so it is optional.

## 5. Blocked by product gaps (to be built before testing)

**Update 2026-12-01:** every gap in this table is now closed: #56 by PR #62, #58 by PR #63, #61 by PR #65, #55 by PR #66, the `modelSelection` half of #60 by PR #80, and saving exports and backups to a user-chosen file by PR [#82](https://github.com/kira-bots/kirabot/pull/82). The device rows in §4 that waited on them can now run.

| Gap | Issue | Blocks |
| --- | --- | --- |
| No UI to add an MCP server or pair a T3 machine | [#55](https://github.com/kira-bots/kirabot/issues/55) | UI end to end for MCP and T3, and AT-T3-01 |
| App lock unlocks without authentication | [#56](https://github.com/kira-bots/kirabot/issues/56) (security) | AT-SEC-18 |
| No attach button or picker, and no way to create spaces | [#58](https://github.com/kira-bots/kirabot/issues/58) | Attachment and space-isolation UI tests |
| Voice messages unreachable; no production `TranscriptionPort` | [#61](https://github.com/kira-bots/kirabot/issues/61) | AT-VMSG-01/02 through the UI, and AT-VMSG-03 |
| No model choice for a T3 launch (`modelSelection`) | [#60](https://github.com/kira-bots/kirabot/issues/60) note | Launches on T3 projects without a default model |
| Saving exports and backups to a user-chosen file | Report §6; closed by PR [#82](https://github.com/kira-bots/kirabot/pull/82) | Backup moved to another device |

All of these are R1 scope, so R1 can't be called fully qualified until they are built and tested. Each one is a Kira code change that R1 authorization covers. None needs anything from the owner.

## 6. Blocked by platform or testing-library limits

| Limit | Effect | Workaround |
| --- | --- | --- |
| iOS AXe trees carry no selection state | The picker's selected row can't be read as a flag. | Checked through the chip label and the "Answered by" line |
| The ui-test-actions iOS session can hang ([ui-test-actions#50](https://github.com/ui-test-actions/ui-test-actions/issues/50)) | A flow fails before its first step. | Reported upstream. Reruns are recorded, never silent. |
| Compose has no Linux accessibility ([#36](https://github.com/kira-bots/kirabot/issues/36)) | Linux runs through a CI-only Java ATK Wrapper, and text focus needs a coordinate click. | AT-SPI action clicks (v4.4.0). Linux screen-reader support is not claimed. |
| Hosted runners have no microphone, speaker or Bluetooth | No real capture in CI | Synthesized speech through the provider paths (§1), plus the device rows (§4) |
| Emulator Doze is forced, not natural | Real idle timing can't be proven in CI. | Emulator part in §2, device part in §4 |
| GitHub dispatches only workflows on the default branch | New dispatch-only workflow files can't run before a merge. | Live suites live in the existing `live-openai.yml`. |

## 7. Shortest path to full qualification

1. **Kira, no input needed:** finish §2 and fix §5 (#56 first, because it is a security gap), each with CI tests.
2. **Owner, about 10 minutes:** add the three provider secrets (§3). Kira then dispatches `live-openai.yml` with suite `other-providers` and records the results.
3. **Owner, about 1 to 2 hours, after step 1:** the §4 device session, with the builds and scripts Kira provides.

R1 is qualified when all three steps are done and their evidence is linked in the report.

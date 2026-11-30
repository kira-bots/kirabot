Owner: Sol 6.2 (lead) · Date: 2026-11-30 (Africa/Cairo) · Status: Living checklist for closing R1 qualification

# R1 qualification: what is left and what the owner must provide

This list covers every R1 test that is not yet verified end to end. For each test it says:

- what is missing;
- what Kira needs from the owner, if anything;
- what runs on GitHub Actions without the owner;
- why an emulator or simulator is or isn't enough;
- what counts as evidence;
- whether R1 requires it.

It is the companion to the [end-to-end qualification report](r1-e2e-qualification-report.md) and the [physical-device matrix](r1-device-matrix.md).

**Ground rules**

- Credentials go into **GitHub repository secrets** only, never into chat, files or logs.
- Every automated test runs on **GitHub-hosted runners**.
- Physical-device rows are never marked verified from an emulator or simulator run.

## 1. Already closed without the owner (this round)

| Test | What ran | Evidence | Bugs it found |
| --- | --- | --- | --- |
| **Real MCP server** (AT-MCP-01/02/04) | Kira's MCP client, service, tool registry and effect broker against the **official MCP reference server** (`@modelcontextprotocol/server-everything` 2.4.0, Streamable HTTP) on the runner. 17 checks: handshake, discovery, digest pinning, ask/allow/deny, UTF-8, structured and image content, invalid arguments, allowed and refused writes, session expiry and re-initialize, egress confinement. | `integration.yml` job `mcp-reference`, run [46371708152](https://github.com/kira-bots/kirabot/actions/runs/46371708152): all 17 checks passed. Server log: 2 sessions opened, 1 closed by idle timeout. | [#54](https://github.com/kira-bots/kirabot/issues/54): Kira never sent `initialize`, so real servers refused tool discovery. [#53](https://github.com/kira-bots/kirabot/issues/53): tool results with `isError` were recorded as succeeded writes. Both fixed. |
| **Real T3 Code server** (AT-T3-02/03/05/07) | The published T3 Code server (`t3` 0.1.13 from npm) with its own throwaway database on the runner. The job plays the T3 owner (CLI session plus one-time agent pairing codes). Kira's production code does the rest: OAuth discovery from the 401 challenge, client registration, PKCE, code exchange, `MachineService`, `T3Projection`, `T3McpTransport` and `T3EffectAdapter`. | `integration.yml` job `t3-real`. Pairing passed end to end in run [46372758544](https://github.com/kira-bots/kirabot/actions/runs/46372758544). See §1a for the control checks. | [#57](https://github.com/kira-bots/kirabot/issues/57): the `T3-Mode-Limit` header had the wrong format, so T3 refused every call. Fixed. T3's `serverVersion` field was also not read. |
| **Search at 100k messages** (AT-CHAT-05) | `SearchBenchmarkTest`: 100,000 Arabic and English messages in the encrypted store. Seven queries (Arabic variants, English prefix, common words, no match), p50, p95 and max. | `integration.yml` job `search-benchmark`. See §1a. | |

### 1a. Results of the latest run

Filled from run [46373234093](https://github.com/kira-bots/kirabot/actions/runs/46373234093) once it finishes; see the report §7.

## 2. Can be completed on GitHub Actions without the owner (queued next)

| Test | What is missing | How it will run | Emulator/simulator enough? | Evidence | R1? |
| --- | --- | --- | --- | --- | --- |
| Desktop message send (macOS, Windows, Linux) | Desktop flows open the picker and read it, but never configure a provider or send. | Start `provider-fixture.py` on the desktop runners, configure an OpenAI-compatible provider through Settings, send, check the reply, the "Answered by" route and the fixture log, then restart and check persistence. | Yes. The desktop app *is* the product on these runners. | ui-test-actions reports per OS, plus the fixture request log | Required (Tier A macOS; Tier B Windows and Linux) |
| Cancel mid-stream and retry after an error (UI) | Logic only today | Fixture modes for a slow stream and an HTTP 500. The Android and iOS flows tap Stop, check the partial reply is kept and the composer is idle, then retry after the error banner. | Yes | Flow reports and the fixture log (request aborted, then retried) | Required |
| Killed-app reminder, **emulator part** of AT-REMIND-01 | Not run | Schedule a reminder, kill the process with `am kill` (not force-stop, which cancels alarms), force Doze (`dumpsys deviceidle force-idle`), wait, and assert the notification with `dumpsys notification`. iOS simulator: schedule, `simctl terminate`, then check delivery. | **Partial.** It proves alarm scheduling and delivery after process death under forced Doze. It does not prove behavior under real-device Doze, OEM battery managers or reboot. The device row stays open. | Emulator logs, `dumpsys` output, screenshot | Required (the device part is too) |
| Large text, reduced motion, tablet sizes (AT-UI-03/04) | No flow | Android: `font_scale 2.0`, `animator_duration_scale 0`, a tablet AVD. iOS: `simctl ui content_size accessibility-extra-extra-extra-large`. Rerun tour and picker and assert nothing is clipped: key controls stay visible and enabled. | Yes, for layout | Flow reports and screenshots | Required |
| Voice messages through the provider (transcription) | Only the setup screen is tested | Feed a fixed WAV file through Kira's transcription adapter with the existing `OPENAI_API_KEY`, using a cheap transcribe model. | **Partial.** It proves the provider path, not the microphone. | Live run report with the transcript | Required |
| Live voice protocol (speech to speech) | Only the setup screen is tested | Stream a synthesized PCM clip to the realtime adapter with the existing key and assert audio and transcript come back. | **Partial.** No acoustic echo, latency or barge-in. | Live run report | Required (the latency and AEC part is HW) |
| Orchestrator latency and token use (AT-ORCH-06, token benchmarks) | Not measured | Timed runs over a fixed prompt set with the existing OpenAI key, reporting p50 and p95 time to first token and tokens per turn | Runner network only, so indicative | Live report | Required (target is a hypothesis until measured) |
| Memory extraction quality (AT-AMEM-01/03/04, EV rows) | No eval set in the repo | Write a small labelled set (EN and AR), then run extraction with the existing key and report precision and recall | Yes | Eval report | Required per spec (thresholds are hypotheses) |

## 3. Needs API keys or accounts from the owner

| Test | What is missing | What I need | Exact steps for the owner | What the test verifies, and the evidence | R1? |
| --- | --- | --- | --- | --- | --- |
| **Anthropic live** (AT-PROV-01/02) | No live call | An Anthropic API key with a little prepaid credit (a few US cents per run on a Haiku-class model) | 1. console.anthropic.com → API keys → Create key. 2. GitHub repo → Settings → Secrets and variables → Actions → New repository secret, name `ANTHROPIC_API_KEY`. 3. Tell me it's there. I run `live-providers.yml` (provider `anthropic`). | Model discovery, streamed text with usage, forced tool call, the app's planner JSON, and invalid-key refusal, through Kira's own adapter. Evidence: the run summary report. | Required (the R1 provider set) |
| **Gemini live** | No live call | A Gemini API key. The AI Studio free tier is enough, but availability depends on region and plan. | aistudio.google.com → Get API key → create. Add repository secret `GEMINI_API_KEY`. | Same checks through `GeminiAdapter` | Required |
| **OpenRouter live** | No live call | An OpenRouter API key with a few dollars of credit | openrouter.ai → Keys → Create. Add repository secret `OPENROUTER_API_KEY`. | Same checks through the OpenAI-compatible adapter against `openrouter.ai/api/v1` | Required |
| Store and beta installs (AT-REL-03) | No signed builds | Play Console, App Store Connect/TestFlight and an Apple Developer ID for notarization, with signing credentials stored as secrets | Only when you decide to release: publishing needs your explicit go-ahead | Signed artifacts install from the store channels | Required before public release, not for functional qualification |

**Not needed from you:**

- **T3 Code server or account.** CI runs a real T3 server.
- **An MCP server.** CI runs the official reference server.
- **OpenAI.** Your `OPENAI_API_KEY` secret already covers OpenAI, voice transcription and the realtime probes.

If that key lacks access to the transcribe or realtime models, the run will say so, and only then will you be asked to enable them.

## 4. Needs physical devices

Hardware needed for each row:

- an Android phone (Android 14 or later);
- an iPhone (iOS 18 or later);
- an Apple Silicon Mac;
- Bluetooth earbuds, for the voice row.

| Test | Why an emulator or simulator is not enough | What I need from you | R1? |
| --- | --- | --- | --- |
| Live voice latency ≤ 1.2 s and AEC barge-in ≤ 50 ms, on speaker and Bluetooth (AT-LIVE-01/02) | Emulators have no acoustic path from speaker to microphone, so echo cancellation can't be exercised. They have no Bluetooth audio routing, and their audio latency says nothing about phones. | Run the build on each device with the voice script I'll provide, which logs timestamps in the app's diagnostics. Send the redacted diagnostics export. | Required |
| Background recording interrupted by a phone call (AT-VMSG-03) | Emulators can't place a real cellular call or interrupt the audio session the way the OS does. | During a recording, have someone call the phone, then send the diagnostics export. | Required |
| Killed-app reminders through Doze, OEM battery savers and reboot (AT-REMIND-01, device part) | Real Doze timing, OEM task killers and iOS termination behavior differ from the emulator, even with forced idle. | Set a reminder, swipe the app away, lock the phone for 30 minutes or more, and record whether and when it fired. | Required |
| Mobile T3 pairing through App Links and Universal Links over HTTPS (AT-T3-01) | Needs a signed app with associated domains, the real association domain, and a reachable T3 over HTTPS (for example Tailscale). Blocked by [#55](https://github.com/kira-bots/kirabot/issues/55): the pairing screen doesn't exist yet. | After #55 lands: your T3 machine with `t3 serve --tailscale-serve`, and a phone on the same tailnet | Required |
| Biometric app lock (AT-SEC-18) | Blocked by [#56](https://github.com/kira-bots/kirabot/issues/56): no platform authenticator is wired, so the lock unlocks without authentication. After the fix, the logic can be tested on emulators with enrolled fingerprints. The real Face ID, Touch ID and StrongBox prompt needs hardware. | After #56: enable App lock on each device and confirm the prompt appears and a cancel keeps the app locked | Required |
| Real screen readers (TalkBack, VoiceOver) | CI checks the same accessibility semantics, but VoiceOver doesn't run on the simulator, and TalkBack is only on Play images. | A 15-minute guided pass with TalkBack and VoiceOver | Required for accessibility claims |
| On-device performance (cold start, memory, battery during voice) | Emulator numbers aren't device numbers | Run the build and send the diagnostics export after the scripted session | Required (targets are hypotheses) |

**How to make device runs easy.** I can build installable debug artifacts on Actions:

- **Android:** APK; install with `adb install`.
- **macOS:** an unsigned app; right-click → Open.
- **iPhone:** needs your Apple Developer account for a development-signed build. The iOS simulator doesn't count as the device row.

**Device farms.** Firebase Test Lab or AWS Device Farm run real phones from GitHub Actions, using a service-account key stored as a secret. They help with the killed-app reminder row on Android. They can't help with the acoustic, Bluetooth, telephony or biometric rows.

## 5. Blocked by product gaps (implementation needed before testing)

| Gap | Issue | What it blocks |
| --- | --- | --- |
| No UI to add an MCP server or pair a T3 machine; only seeded rows | [#55](https://github.com/kira-bots/kirabot/issues/55) | UI end to end for MCP and T3, and AT-T3-01 |
| App lock unlocks without authentication | [#56](https://github.com/kira-bots/kirabot/issues/56) (security) | AT-SEC-18 |
| No attach button or file picker, and no way to create spaces | [#58](https://github.com/kira-bots/kirabot/issues/58) | Attachment and space-isolation UI tests |
| Saving exports and backups to a user-chosen file | Report §6 | Device-to-device backup test |

These are R1 scope as written in the task packs, so R1 can't be called fully qualified until they are built and tested. Each one is a Kira code change I can make (R1 work is authorized). They are listed separately because each is a feature, not a test.

## 6. Blocked by platform or testing-library limits

| Limit | Effect | Workaround in place |
| --- | --- | --- |
| iOS AXe trees carry no selection state | The picker's selected row is checked through labels, not a selected flag. | Chip label and "Answered by" line |
| ui-test-actions iOS session can hang (ui-test-actions#50) | A whole flow fails before its first step. | Reported upstream; reruns are recorded, never silently retried. |
| Compose has no Linux accessibility ([#36](https://github.com/kira-bots/kirabot/issues/36)) | Linux runs through a CI-only Java ATK Wrapper experiment, and text focus uses coordinates. | AT-SPI action clicks (v4.4.0). Linux screen-reader support is not claimed. |
| Hosted runners have no microphone, speaker or Bluetooth | No real capture on any OS in CI | Fixed audio files through the provider adapters (§2), plus the device rows (§4) |
| Emulator Doze is forced, not natural | Reminder timing under real idle can't be proven in CI. | Emulator part in §2, device part in §4 |

## 7. Shortest path to full qualification

1. **Me, no input needed:** finish §2.
2. **You, about 10 minutes:** add the three provider secrets (§3). I dispatch `live-providers.yml` and record the results.
3. **Me:** implement #56, #55 and #58, with CI tests.
4. **You, about 1 to 2 hours with the devices:** the §4 device session from the build artifacts and scripts I provide.

R1 is fully qualified when all four are done, with evidence linked in the report.

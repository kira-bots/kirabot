Owner: Sol 6.2 (lead) · Date: 2026-11-29 (Africa/Cairo) · Status: In review. CI evidence only; physical hardware and owner credentials pending.

# Kira Bot R1: end-to-end qualification report

This report records what the R1 app was shown to do through its real UI, driven by [ui-test-actions](https://github.com/ui-test-actions/ui-test-actions) on GitHub-hosted runners. It also records what is proven only below the UI, and what is not proven. It supplements [r1-report.md](r1-report.md) and the [physical-device matrix](r1-device-matrix.md).

**Bottom line:** R1 is **not fully qualified**.
- **Shown working:** the chat, model selection, chat management, search, memory, reminders and encrypted backup paths work end to end on the Android emulator. The model picker is partly exercised on macOS, Windows and Linux, and model selection on the iOS simulator.
- **Not shown:**
  - voice on real audio hardware;
  - reminders firing with the app killed;
  - T3 against a real T3 server;
  - MCP against a real server;
  - the Anthropic, Gemini and OpenRouter APIs;
  - Linux beyond the model picker (no send, no settings flows);
  - every physical-device row.

A green CI run is not, by itself, evidence that a feature works. Each claim below names the flow or test, the commit and the run.

All work is on branch `e2e/r1-qualification`. It was merged with the redesign branch `ui/redesign` at `f191786`, `7abe1ee` and `a15c279`, so the final runs test the redesigned app with the qualification fixes. The final evidence is from commit `67bd138`: every flow on all five targets passed in UI run [46313968076](https://github.com/kira-bots/kirabot/actions/runs/46313968076) (iOS on its second attempt, see §5).

## 1. How it was tested

| Layer | What runs | Where |
| --- | --- | --- |
| UI end to end | ui-test-actions **v4.4.0** (latest stable, released 2026-11-29) pinned to `fc67fd7fbd1b89953f3eccd76a2871fe3f50e157`. Earlier runs in this report used v4.3.2 (`f873dd45`). Flows in `testing/ui-workflows/<target>/*.yaml` click, type, restart the app and assert on the accessibility tree. | `ui.yml`: Android API 36 emulator (`a11y_daemon`), iOS simulator (AXe), macOS (`macos_ax`), Windows (Java Access Bridge), Linux (AT-SPI through the experimental Java ATK Wrapper) |
| Provider fixture | `testing/ci/provider-fixture.py`, an OpenAI-compatible server on the runner. It serves `/v1/models` (two chat models and one embedding model) and records every request to `kira-provider-requests.jsonl`. `check-fixture-log.py` fails the job unless the answer request used the model chosen in the UI. | Android and iOS UI jobs |
| Live provider | `live-openai.yml` (dispatch only, repository secret, cheap models). It runs `OpenAiLiveSmokeTest` through the app's own adapter, route selector and model picker service. | ubuntu runner |
| Unit, contract and red-team | `pr.yml`: 357 JVM tests plus iOS simulator tests. `integration.yml`: egress/SSRF, SQLCipher durability kill loop, Android device tests, OS secret stores. | GitHub-hosted runners |
| Flow schema | `testing/ci/check-ui-flows.py` (new) checks every flow against the v4.4.0 replay schema in the PR policy job. | `pr.yml` |

**Fixture versus live.**
- Every UI chat reply below comes from the local fixture, not a real provider.
- The only real provider calls in this qualification are the OpenAI calls in §4.
- No result for Anthropic, Gemini or OpenRouter is a live result.

## 2. Platform results

Classification:
- **Interactive**: the flow clicks, types and checks state changes through semantics.
- **Partial**: some steps are interactive, others are reads or screenshots.
- **Read-only**: the semantic tree is checked, but no interaction works.
- **Screenshot-only**: no semantics.

| Target | Engine | Flows (steps) | Classification | Run |
| --- | --- | --- | --- | --- |
| Android API 36 emulator | `a11y_daemon` | smoke (3), keyboard (7), tour (60), gallery (28), streaming (20), picker (50), organize (35), turns (23), workspace (93) | Interactive | [46313968076](https://github.com/kira-bots/kirabot/actions/runs/46313968076) |
| iOS simulator | AXe | smoke (13), tour (16), picker (46) | Interactive, except that selection state isn't exposed (see §6) | [46313968076](https://github.com/kira-bots/kirabot/actions/runs/46313968076) |
| macOS 15 | `macos_ax` | smoke (6), picker (16) | Partial: the picker opens, search, setup form, chat options and copy as JSON; no send | [46313968076](https://github.com/kira-bots/kirabot/actions/runs/46313968076) |
| Windows Server 2025 | `windows_jab` | smoke (6), picker (16) | Partial: same as macOS | [46313968076](https://github.com/kira-bots/kirabot/actions/runs/46313968076) |
| Linux (Ubuntu 24.04) | AT-SPI through the Java ATK Wrapper (CI-only experiment, #36) | smoke (1), store-open (6), picker (17) | Partial: same as macOS. Clicks use the AT-SPI `Action` interface (v4.4.0); text focus still uses coordinates (see §6). | [46313968076](https://github.com/kira-bots/kirabot/actions/runs/46313968076) |

Each target's `initial.tree.json` and every flow's `report.json` are in the run's `ui-*` artifacts. Screenshots are kept as evidence of layout only, never of function.

## 3. Feature coverage

Status per feature:
- **E2E**: driven through the UI with verified state change and persistence.
- **E2E (fixture)**: the same, with the local provider fixture.
- **Logic**: unit, contract or integration tests only.
- **HW**: needs physical hardware.
- **Gap**: not implemented or not working.

### Chat

| Behavior | Status | Evidence |
| --- | --- | --- |
| Send, stream, finish; composer returns to idle | E2E (fixture), Android | `android/streaming.yaml`, `android/picker.yaml` |
| Reply is labeled with the route that answered ("Answered by") | E2E (fixture), Android and iOS | `picker.yaml` steps "The reply says which route answered it" |
| Restart keeps messages | E2E, Android and iOS | `picker.yaml` "The earlier reply is still in the restored chat". Logic: `KiraModulesTest.endToEndControllerSendsMessagePersistsReplyAndSurvivesRestart` |
| Cancel mid-stream | Logic | `ConversationEngineTest`. No UI flow cancels a live stream. |
| Retry after a provider error | Logic | `ConversationEngineTest`. Errors are shown as a localized `chat.error` banner. |
| Regenerate, edit and branch (C-07) | Automated coverage | Android `turns.yaml` switches reply versions and returns from an edited branch to the original. `ConversationEngineTest` verifies the original history is preserved and only the selected branch reaches the provider. |
| Auto-title from the first prompt; a user name is never replaced | E2E (fixture), Android; Logic | `organize.yaml`, `KiraModulesTest.newChatIsNamedAfterItsFirstPromptAndAUserNameIsNeverReplaced`. Fixed in [#44](https://github.com/kira-bots/kirabot/issues/44): chats made with New chat were stored with a *user* title and never auto-named. |
| Rename, pin, archive, restore, trash, delete forever (with confirmation) | E2E, Android. Pin and options exist on macOS and Windows. | `organize.yaml` (rename and pin survive a restart), desktop `picker.yaml`. Fixed in [#41](https://github.com/kira-bots/kirabot/issues/41). |
| Export a chat or a space as Markdown or JSON | Chat E2E on Android, macOS, and Windows. Space tested in `ConversationManagementTest`. | Export copies to the clipboard. JSON includes version ancestry and an attachment manifest. |
| Move a chat between spaces | Logic | `ConversationManagementTest` verifies the move updates search visibility and retains attachments and message history. |
| Search: Arabic ignoring tashkeel, English prefix, open a hit at the matched message | E2E, Android | `workspace.yaml` (لخص finds لخّص; "Nativ" finds NativeCmpKit; the opened chat shows the match). Fixed in [#45](https://github.com/kira-bots/kirabot/issues/45): the hit's message was dropped. Logic: `SearchTest`, `SearchTextTest`. The ≤ 300 ms at 100k messages target was not measured. |
| Attachments (image, PDF, text) to capable routes | Logic | The UI shows a seeded attachment only. No upload flow. |
| Markdown and code rendering | Screenshot only | Populated tour screenshots. |

### Model selection in chat (#40)

| Requirement | Status | Evidence |
| --- | --- | --- |
| Chip in the chat header shows the current provider and model, or "Auto · <model>" | E2E, all five targets read it | Android and iOS `picker.yaml` ("Model: Auto · kira-fixture-alpha"); desktop and Linux `picker.yaml` |
| Opens from the chat; sections for OpenAI, Anthropic, Google Gemini, OpenRouter, OpenAI-compatible and local | E2E: all five targets | `picker.sheet`, `picker.section.*` on Android and iOS; desktop and Linux open it from the chip and read the OpenAI and Anthropic sections. |
| Search; filters for vision, tools, reasoning, audio, long context and ready-only | E2E (search); Logic (filters) | Search in all four interactive picker flows. While searching, sections without a match are hidden (Android and iOS assert it). Filters in `ModelPickerTest`. Fixed in [#46](https://github.com/kira-bots/kirabot/issues/46): empty provider sections pushed the matches below the fold. |
| Capability, availability and price indicators | E2E (visible); Logic (values) | Rows show the capability badges and price per 1M tokens from the signed catalog, plus availability pills ("Set up", "Not set up"). |
| Unconfigured or unavailable providers explained, setup from the picker | E2E: Android, iOS, macOS, Windows, Linux | "Set up provider" opens the provider form. |
| Models come from the catalog and live discovery, not a hard-coded list | E2E (fixture) and **live** | The fixture's `/v1/models` drives the list, and its embedding model is filtered out. Live: discovery listed 62 OpenAI chat models (§4). |
| Manual choice is used for the request | E2E (fixture) and **live** | `check-fixture-log.py` proves the answer request used `kira-fixture-beta`. Live: the selector resolved the manual `gpt-5-nano`, which answered. |
| Manual choice persists across navigation and restart | E2E, Android and iOS; live store reopen | `picker.yaml`; live §4 |
| No silent rerouting when the manual route is unavailable | Logic and **live** | `RouteSelector` returns `selected_route_unavailable`, and the chat shows "Choose model". Live: a disabled manual route was refused and did not fall back to the Auto route. |
| Auto versus Manual is clear; Auto keeps the smart routing | E2E | The Auto row explains "Kira picks the route…". Switching back to Auto is checked on the chip. |

### Memory and spaces

| Behavior | Status | Evidence |
| --- | --- | --- |
| Memories listed, forget one, others kept, deletion survives a restart | E2E, Android | `workspace.yaml` |
| Forget removes FTS, vectors, sources and history and writes a deletion log | Logic | `MemoryRepository.forget`, `MemoryEngineTest` |
| Isolated spaces never receive personal memories (#35 revalidation) | Logic, through the real controller | `KiraModulesTest.realConversationFlowRetrievesMemoriesAndNeverLeaksThemIntoIsolatedSpaces` passed in run 46265644146. No UI flow creates an isolated space. |
| Automatic extraction precision and recall (AT-AMEM-01/03/04) | Not measured | Needs the eval sets (EV). |

### Providers, orchestration, tools and budgets

| Behavior | Status | Evidence |
| --- | --- | --- |
| OpenAI: model list, streaming, strict tool call, planner JSON, picker route | **Live** | §4 |
| Anthropic, Gemini, OpenRouter, OpenAI-compatible adapters | Logic (fixtures) | `providers/*` tests. No live run: the keys are not provisioned. |
| OpenAI-compatible local server | E2E (fixture) | The Android and iOS flows configure one through Settings. |
| Planner, tool routing, step and token caps | Logic | `OrchestratorAndRouterTest`; evals (AT-ORCH-01/02) not run |
| Budgets warn at 80% and block at 100%; usage ledger | Logic | `UsageServiceTest`. A budget-blocked model shows as unavailable in the picker. |
| Prompt-injection red team (120 vectors) | Logic | `InjectionRedTeamTest` |

### T3 and MCP

| Behavior | Status | Evidence |
| --- | --- | --- |
| A rejected T3 action is never reported as successful | Logic | `T3McpTransportTest`: `isError` maps to failure for launch, send and interrupt. `T3ServicesTest`: an unknown outcome stays `OUTCOME_UNKNOWN` until reconciled. |
| Pairing, interrupt, notifications against a real T3 | **Not tested** | No T3 server in CI. AT-T3-01 is a hardware row. |
| MCP add server, allow/ask/deny, digest reset, taint | Logic | `McpServiceTest`, `McpClientTest`. The UI shows seeded servers and policy chips only. |
| Restored MCP servers and T3 machines are quarantined | Logic | `BackupAndDiagnosticsTest`; the restore message reports the count. |

### Voice

| Behavior | Status | Evidence |
| --- | --- | --- |
| Live voice opens; without a voice model it offers setup | E2E, Android and iOS | `tour.yaml` |
| Microphone denial shows a recovery path | Logic | `KiraModulesTest` asserts `VoiceIssue.MICROPHONE` |
| Recording, transcription, read aloud, live latency, barge-in, AEC | **HW** | Simulators and emulators have no real microphone path. See the [device matrix](r1-device-matrix.md). |

### Reminders, notifications, Inbox and background work

| Behavior | Status | Evidence |
| --- | --- | --- |
| Create a reminder from Inbox; it persists across a restart | E2E, Android | `workspace.yaml` |
| Quiet hours, redaction, past-time refusal, timezone and DST | Logic | `NotificationServicesTest` |
| Reminder fires with the app killed; Doze; APNs | **HW** | AT-REMIND-01 |

### Encrypted storage, security, backup and settings

| Behavior | Status | Evidence |
| --- | --- | --- |
| Encrypted store opens with OS key storage (Keystore, Keychain, DPAPI, Secret Service) | E2E (opens with data) and Logic | iOS smoke (no store banner); Linux `store-open.yaml` with an unlocked CI keyring; `integration.yml` secret-store jobs |
| Store failures are explained and never reset or expose data (#37 revalidation) | Logic | `StoreRecoveryTest`, `StoreRecoveryUiTest` (localized). A lost key reports `KeyLost` and leaves `kira.db` in place. |
| Encrypted backup: export, then wrong passphrase refused with nothing changed, then correct restore | E2E, Android; Logic | `workspace.yaml` and `LocalBackupVaultTest`. Fixed in [#43](https://github.com/kira-bots/kirabot/issues/43): the old button only counted rows. |
| Redacted diagnostics; failure shown as a failure | E2E, Android; Logic | `workspace.yaml`. #42 fixed a failure that showed as a success pill. |
| Egress only to configured destinations; SSRF vectors blocked | Logic | `integration.yml` security suites |
| App lock with biometrics | **HW** | AT-SEC-18 |

### UI, accessibility and localization

| Behavior | Status | Evidence |
| --- | --- | --- |
| Arabic and English text from resources, not code | Done | All screens use `composeResources` (`values`, `values-ar`). `KiraStringResourcesTest` checks key parity, placeholders and per-language resolution ([#42](https://github.com/kira-bots/kirabot/issues/42)). The debug component gallery and seeded sample data stay English. |
| RTL switch and navigation in Arabic | E2E, Android | `tour.yaml` |
| Light and dark themes | E2E, Android (switch); screenshots elsewhere | `tour.yaml`, `gallery.yaml` |
| TalkBack and VoiceOver semantics | Partial | The flows use the same semantics screen readers use. No real screen reader was run. |
| 200% dynamic type, reduced motion, tablet sizes | **Not tested** | AT-UI-03/04 have no flow yet. |

## 4. Live provider evidence

Run [46267364010](https://github.com/kira-bots/kirabot/actions/runs/46267364010) on `074a586`.

The requested model `gpt-4.1-nano` is not listed for this key, so the test used the cheapest listed text model, `gpt-5-nano`. Every check passed:

1. **Discovery:** `listModels` succeeded.
2. **Streamed text:** the reply was `pong`, stop reason END_TURN, usage reported.
3. **Strict tool call:** `get_weather` was called with stop reason TOOL_USE.
4. **Planner:** structured output had all 8 keys.
5. **In-chat picker:**
   - Discovery listed 62 chat models; `gpt-5-nano` came from discovery, with an unknown price tier because it is not in the catalog.
   - `ensureRoute` added the route, and the manual choice survived reopening the encrypted store.
   - Auto would have picked `gpt-4o-mini`. The selector resolved the manual choice to `gpt-5-nano`, which answered `picked`.
   - Disabling that route made the selector refuse it with `selected_route_unavailable`, with no fallback to `gpt-4o-mini`.

The key never appears in logs or artifacts: the report holds model output and token counts only.

## 5. Issues found and fixed in this qualification

| Issue | Root cause | Fix and regression |
| --- | --- | --- |
| [#40](https://github.com/kira-bots/kirabot/issues/40) No model picker; a manual route silently fell back | No UI for route choice. `RouteSelector` replaced an unusable explicit choice with the default. | In-chat picker with a strict manual mode. `ModelPickerTest`, picker flows on four targets, the fixture-log check and the live run. |
| [#41](https://github.com/kira-bots/kirabot/issues/41) Chat management missing | No rename, archive, trash, restore, delete or export in the UI | Chat options, version switching and edit branching. Covered by `organize.yaml`, `turns.yaml`, and the conversation tests. |
| [#42](https://github.com/kira-bots/kirabot/issues/42) Hard-coded EN/AR text; failed diagnostics shown as success; vacuous Linux check | Strings in Kotlin; one status pill for every outcome; an absent-check on text that never existed | All UI text in resources, `SettingsStatus` with a danger tone, the Linux check fixed |
| [#43](https://github.com/kira-bots/kirabot/issues/43) Backup reported success but wrote nothing | The controller only counted rows | Passphrase sheet, `LocalBackupVault`, `LocalBackupVaultTest`, `workspace.yaml` |
| [#44](https://github.com/kira-bots/kirabot/issues/44) New chats never auto-named | `chats.create(sid, "New chat")` stored a *user* title, which auto-titles may not replace | Untitled chats store no title; the UI shows the localized "New chat". `KiraModulesTest` and `organize.yaml`. |
| [#45](https://github.com/kira-bots/kirabot/issues/45) A search hit opened at the newest message | `onOpenHit` dropped the message ID | `KiraRoute.Chat.focusMessageId`; the chat scrolls to it. `workspace.yaml`. |
| [#46](https://github.com/kira-bots/kirabot/issues/46) Picker search buried the matches | `sections()` returned every family during a search | Sections without a match are hidden while searching; "No matching models." when nothing matches. `ModelPickerTest` and the mobile picker flows. |
| [#48](https://github.com/kira-bots/kirabot/issues/48) iOS capitalized model IDs and URLs | `KiraTextField` always used default keyboard options, so iOS applied sentence capitalization and auto-correct | URI/ASCII keyboards with no capitalization or auto-correct on the endpoint, model ID, live-voice model and picker search fields. iOS `picker.yaml` checks the exact lowercase ID. |
| [#49](https://github.com/kira-bots/kirabot/issues/49) Fast typing lost characters (picker search kept "te" of "kira-fixture") | The picker publishes its query a frame late, and each late echo reset the field | `TextFieldSync` in `KiraTextField` keeps the typed text and treats echoes of its own edits as echoes. `TextFieldSyncTest` and the iOS picker flow. |
| [#50](https://github.com/kira-bots/kirabot/issues/50) Load sample workspace stayed on an empty chat | A refresh read the active chat, an action chose another one, and the refresh wrote its stale choice back | The space, chat and branch are one selection updated atomically; a refresh replaces only the selection it read (compare-and-set). `KiraModulesTest.aChosenChatIsNotReplacedByARefreshThatWasAlreadyRunning`, Android `tour.yaml` |
| [#51](https://github.com/kira-bots/kirabot/issues/51) Diagnostics said "ready (0 chars)" | The status counted only the log text, which is empty on a healthy app | `RedactedDiagnosticsBundle.characters` counts the whole report. `BackupAndDiagnosticsTest`; `workspace.yaml` asserts it is never "0 chars" |
| Merge with `ui/redesign` | Both branches added `memory_forget_named`; the duplicate key failed every build | One key kept; caught by the first merged run before any result was recorded |
| Flow schema errors (test-side) | Expectations used states and timeouts the v4.3.2 replay rejects | Flows rewritten; `check-ui-flows.py` in the PR policy job |

Upstream ui-test-actions reports (duplicate check done first):
- [#39](https://github.com/ui-test-actions/ui-test-actions/issues/39): workflow replay ignores `selector.index` on clicks, and refuses `element.click` command steps. Workaround (passed on macOS and Windows): an `element.perform_action` step with `action: click`, commented on the issue.
- [#42](https://github.com/ui-test-actions/ui-test-actions/issues/42): feature request for a Linux click through the AT-SPI `Action` interface, because extents from the Java ATK Wrapper are unreliable.
- [#50](https://github.com/ui-test-actions/ui-test-actions/issues/50): on iOS a lost command response kept the session lock, so the next two workflows failed with 429 `session_busy` before running a step (run 46313968076, attempt 1). The rerun passed. Reported rather than retried silently.
- Both #39 and #42 were fixed in **v4.4.0**, which this report now uses. On Linux the AT-SPI click is turned on with `UI_TEST_LINUX_ATSPI_ACTION_CLICK=1`, because toolkit detection did not pick the Java ATK Wrapper path. Text focus there still uses coordinates, so the Linux flow focuses fields with a click action and then types.

## 6. Known limitations and open items

1. **Linux interaction.** `testing/ci/atspi-probe.py` showed the model chip at desktop x=673 while it is drawn near x=432. Centre-pane extents are offset by the pane's own x under the Java ATK Wrapper, so coordinate clicks miss. With v4.4.0 clicks go through AT-SPI `Action.doAction` instead, and the Linux picker flow passes. Typing still needs a coordinate focus click, so the flow focuses the search field with an action click first. Compose has no supported Linux accessibility ([#36](https://github.com/kira-bots/kirabot/issues/36)): the Java ATK Wrapper is a CI-only experiment, and Linux screen-reader support is not claimed.
2. **iOS selection state.** AXe trees carry no element states, so on iOS the picker's selected row is verified through the chip label and the "Answered by" line, not a selected flag.
3. **Desktop sends.** The macOS, Windows and Linux flows do not configure a provider or send a message; the desktop chat send path is covered by JVM tests only.
4. **Not implemented:**
   - saving an export or backup to a user-chosen file or another device (clipboard and app-private storage only);
   - showing deep-link `ResolvedLink.notice`.
5. **No outbox worker.** The 30-day trash purge runs at app start.
6. **Hardware and credentials.** Every row in [r1-device-matrix.md](r1-device-matrix.md) is pending: live voice latency and AEC, background recording, killed-app reminders, mobile T3 pairing, biometrics, store installs. Live Anthropic, Gemini and OpenRouter runs need owner keys. Signed release artifacts need owner store credentials.
7. **Not measured:**
   - performance targets: AT-ORCH-06 latency, AT-CHAT-05 search time at 100k messages, token benchmarks;
   - evaluation suites (EV rows).

   They stay hypotheses with their named proof gates.

## 7. Runs and commits

| What | Run | Commit | Result |
| --- | --- | --- | --- |
| PR gate | [46265644146](https://github.com/kira-bots/kirabot/actions/runs/46265644146) | `cfb0f9d` | 5/5 jobs; 342 JVM tests, 0 failed, 0 skipped |
| PR gate | [46310740514](https://github.com/kira-bots/kirabot/actions/runs/46310740514) | `d9b2e9d` | 5/5 jobs; 357 JVM tests, 0 failed, 0 skipped |
| UI, all five targets | [46310735590](https://github.com/kira-bots/kirabot/actions/runs/46310735590) | `d9b2e9d` | 19 of 19 flows passed |
| PR gate (final) | [46313971408](https://github.com/kira-bots/kirabot/actions/runs/46313971408) | `67bd138` | 5/5 jobs; 357 JVM tests, 0 failed, 0 skipped |
| UI, all five targets (final) | [46313968076](https://github.com/kira-bots/kirabot/actions/runs/46313968076) | `67bd138` | 19 of 19 flows passed: Android 9, iOS 3, macOS 2, Windows 2, Linux 3. Every report's step count equals its flow's. Fixture log: the manual request used `kira-fixture-beta` on Android and iOS. iOS passed on attempt 2 (upstream #50). |
| Redesign merge checks | [PR #47](https://github.com/kira-bots/kirabot/pull/47/checks) | See PR head | GitHub Actions build, functional and UI evidence |
| Live OpenAI (picker included) | [46267364010](https://github.com/kira-bots/kirabot/actions/runs/46267364010) | `074a586` | All checks passed |

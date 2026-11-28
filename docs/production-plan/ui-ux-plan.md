# UI/UX plan (deliverable H)

Author: Opus 5.5 (High). Date: 2026-11-28 (Africa/Cairo). Status: accepted planning input. The decision is [ADR-020](../decisions/production-phasing.md#adr-020-ui-nativecmpkit-first-with-a-kira-design-system). No screens have been built, and the descriptions below are specifications, not screenshots.

## 1. Design goals

1. **Calm and fast.** Content first, minimal chrome. Streaming feels instant. No spinners where a skeleton or optimistic state works.
2. **Native where it counts.** Controls the user touches often (buttons, switches, sheets, pickers, navigation bars, alerts) render natively through NativeCmpKit on iOS and Android. Desktop uses Material 3 styled by the Kira tokens.
3. **Honest states.** Every action shows its true state: sending, streaming, stopped, interrupted, waiting for approval, uncertain, offline.
4. **Bilingual from day one.** Arabic is a first-class layout, not a translation pass.
5. **Testable by design.** Every interactive element has a stable semantic identifier for ui-test-actions selectors ([§11](#11-testability-contract)).

## 2. Kira design system (`ui/designsystem`)

| Layer | Content |
| --- | --- |
| Tokens | Color roles (surface, surfaceVariant, primary, onPrimary, accent, success, warning, danger, outline, scrim) for light and dark. Spacing scale 4/8/12/16/24/32. Radius 6/10/16/24. Elevation 0–3. Motion durations 120/200/320 ms with standard easing. Reduced motion turns movement into fades. |
| Typography | Apple: SF Pro and SF Arabic (system). Android: Roboto and Noto Sans Arabic (system). Desktop: bundled Inter and Noto Sans Arabic (both OFL-1.1). Code: JetBrains Mono (OFL-1.1). Scale: display 28, title 20, body 16, label 14, caption 12. Arabic line height +15%. |
| Iconography | SF Symbols on Apple through `kira-cupertino-icons`. Material Symbols elsewhere. One `KiraIcon` enum maps to both. |
| Components | `KiraButton`, `KiraIconButton`, `KiraSwitch`, `KiraSlider`, `KiraSheet`, `KiraDialog`, `KiraTopBar`, `KiraNavBar`, `KiraScaffold`, `KiraTextField`, `KiraChip`, `KiraBanner`, `KiraListItem`, `KiraEmptyState`, `KiraSkeleton`, `KiraProgress`. Each wraps a NativeCmpKit adaptive control or a Compose primitive, so feature code never imports NativeCmpKit directly. |
| Domain components | `MessageBubble`, `StreamingText`, `MarkdownBlock`, `CodeBlock`, `AttachmentChip`, `ActivityTrail`, `ApprovalSheet`, `MemoryChip`, `MemoryConfirmCard`, `RouteBadge`, `CostMeter`, `VoiceOrb`, `WaveformRecorder`, `MachineStatusPill`, `ThreadStatusPill`, `InboxRow` |

## 3. NativeCmpKit component mapping

Status comes from the NativeCmpKit feature matrix at `v0.1.0-preview.1` (commit `6fac2815`, 2026-11-18).

| Kira need | NativeCmpKit module and API | Status there | Kira plan |
| --- | --- | --- | --- |
| Buttons, icon buttons | `kira-ui` `AdaptiveButton`, `AdaptiveIconButton` | Implemented | Wrap |
| Switches, sliders | `AdaptiveSwitch`, `AdaptiveSlider` | Implemented | Wrap |
| Alerts | `AdaptiveAlertDialog`, `AdaptiveBasicAlertDialog` | Implemented | Wrap. Destructive confirms. |
| Bottom sheets | `AdaptiveBottomSheet` | Implemented | Approval sheet, route picker, attachments |
| Date and time pickers | `AdaptiveDatePicker`, `AdaptiveTimePicker`, `AdaptiveCompactDatePicker`, `AdaptiveDateRangePicker` | Implemented | Reminders, "changed since" picker, search filters |
| Menus | `AdaptiveDropDownItem` | Implemented | Message actions, thread actions |
| Top bar, toolbar, navigation bar, scaffold | `AdaptiveTopBar`, `AdaptiveToolbar`, `AdaptiveNavigationBar`, `AdaptiveScaffold` | Implemented (iOS native bar via `TopBarManager`) | Phone shell |
| FAB | `AdaptiveExpandableFAB` | Implemented | New chat, voice, launch thread |
| Progress | `AdaptiveCircularProgressIndicator` | Implemented | Background operations only |
| File picking | `kira-file-picker` (+ `kira-file-picker-coil`) | Implemented | Attachments, backup destination, restore |
| Camera capture | `kira-camera-picker` | Implemented on mobile | Photo attachment |
| Share out | `kira-share` | Implemented | Export, share message |
| Runtime permissions | `kira-permissions` (camera, microphone, notifications and others) | Implemented on mobile. Desktop and web are stubs. | Microphone, notifications, calendar on mobile. Desktop uses Kira-local checks (macOS AVFoundation and TCC status). |
| Web content | `kira-webview` | Implemented | OAuth fallback only when the system auth session is unavailable (desktop), and the URL reader preview |
| Navigation | `kira-navigation` | Experimental, no native gestures | **Not used.** JetBrains `navigation-compose` (multiplatform) instead. Revisit in R2. |
| Media playback and recording | `kira-media` | Absent or stub | **Kira-local** `platform/audio` (AVAudioEngine, AudioRecord/AudioTrack/Oboe, Java Sound and CoreAudio bridge). Candidate for upstream contribution. |
| Local notifications | `kira-notifications` | Absent or stub | **Kira-local** `platform/notifications` (UNUserNotificationCenter, NotificationManager plus AlarmManager, macOS UN, Windows toast and Linux libnotify in CI-only builds). Candidate for upstream. |
| Maps, geo | `kira-maps`, `kira-geo` | Absent or incomplete | Not needed in R1 |
| Inbound share sheet | n/a | Not in NativeCmpKit | Kira-local: Android intent filter, iOS Share Extension, macOS Services |

**Contract with the library owner.** The user maintains NativeCmpKit, so Kira pins exact versions, wraps every API, and files gaps upstream. T-R1-UI-01 runs the integration spike and records any blocking defect. Its outcome is either a NativeCmpKit release with the fixes or a Kira-local component behind the same wrapper.

## 4. Information architecture and navigation

**Phone (compact width).** A bottom navigation with four destinations:

1. **Chats**: the space switcher at the top, the chat list, search.
2. **Machines**: T3 machines, threads, watched threads.
3. **Inbox**: reminders, T3 events, approvals waiting, memory confirmations, uncertain effects.
4. **You**: memory, providers and usage, MCP servers, settings, about.

A persistent voice entry (an orb in the chat composer, and a long-press on the Chats tab) starts live voice.

**Tablet and desktop (medium and expanded width).** A sidebar holds the same four destinations plus the space list. The layout is list-detail (chat list beside the open chat; thread list beside the thread). On expanded desktop windows an optional right pane shows the activity trail and memory context for the current chat.

**Desktop specifics.** A menu bar extra (macOS) or tray icon (Windows and Linux in CI builds) shows machine status and watched threads and offers a quick prompt. Keyboard shortcuts:

| Shortcut | Action |
| --- | --- |
| ⌘N | New chat |
| ⌘K | Search and command palette |
| ⌘⇧V | Live voice |
| ⌘. | Stop |
| ⌘1–4 | Destinations |

Routes are typed `navigation-compose` destinations. Deep links (`kira://`, plus `https` app links on the static domain) open chats, threads, inbox items and the T3 OAuth callback.

## 5. Screen inventory

| Screen | Key content | States to design |
| --- | --- | --- |
| Onboarding (5 steps) | Language, privacy summary, provider setup (key, OpenRouter sign-in, local server), voice test (optional), first prompt | Validation error, offline, skipped |
| Chat list | Space switcher, pinned, recent, archived filter, search entry | Empty, loading skeleton, offline banner |
| Search | Query field, filters (space, date, type), grouped results with snippets | No results, Arabic normalization hint |
| Chat | Messages, route badges, activity trails, memory chips, composer (text, attach, record, voice orb, route picker, quick actions) | Streaming, stopped, interrupted, offline queued, budget reached, approval pending |
| Message actions | Copy, read aloud, regenerate, versions, edit and branch, share, "never remember this", delete | |
| Route picker sheet | Accounts, models with capability icons and price hints, role defaults | Stale catalog, unavailable model |
| Approval sheet | Action title, target (machine, thread, server, tool), exact payload (rendered and raw), taint reason if any, approve once, always allow for this target (only when the tool and target allow it), deny | Expired, superseded |
| Live voice | Orb with listening, thinking and speaking states, live captions, mute, speaker or route, PTT toggle, cost meter, end | Reconnecting, cap warning, fallback offer, approval card overlay |
| Voice message recorder | Waveform, timer, slide-to-cancel, lock for hands-free, transcript review | Permission denied, transcription failed with retry |
| Machines | Machine cards (name, status, version, access level), add machine, all-threads view | Signed out, unreachable, version unsupported |
| Add machine wizard | URL entry or local discovery, connectivity check (`https` required, explained), OAuth hand-off, access level choice, per-capability toggles | Not `https`, T3 too old, approval timeout |
| Thread list | Status pills, project, last activity, unread, watch toggle | Empty, stale (last refreshed time) |
| Thread view | Messages and activity with paging, "What changed" button, composer (send mode), interrupt, open in T3, pending requests banner | Running (live), needs input, settled, error |
| Launch thread sheet | Project, prompt, agent and model choice, mode | Capability mismatch |
| Inbox | Grouped rows with actions | Empty |
| Memory | Search, type filters, list, detail (content, source link, history timeline, edit, forget), pause toggle, export | Paused, empty, isolated-space notice |
| Providers and usage | Accounts, roles, monthly usage chart, budgets | Over budget, key invalid |
| MCP servers | List, add (remote; desktop also stdio), detail (tools with allow, ask or deny, digest change notices, health) | Auth required, disabled after failures |
| Settings | Appearance, language, notifications and quiet hours, app lock, backup, privacy view, diagnostics, about and limitations | |

## 6. Key interaction flows

1. **Send with tools.** Typing and sending inserts the message instantly. A trail appears ("Searching memory…"), the reply streams, and the trail collapses into a summary chip.
2. **T3 send from chat.** "Tell the auth thread to add tests" makes Kira propose an approval sheet showing the machine, thread, exact message and mode. On approve, the thread status chip shows "sent" and Kira offers to watch it.
3. **Memory confirmation.** A contradicting statement places a card inline under the reply ("Earlier you said X. Update to Y?"), with Update, Keep both and Ignore.
4. **Live voice with barge-in.** The orb pulses while listening and animates while speaking. Speaking over it stops playback immediately; the caption marks the cut-off point.
5. **Approval during voice.** The voice says "I need your OK on screen". A card slides up, and the voice session continues while it waits.
6. **Add machine.** The wizard explains that an `https` address is required and offers three options (Tailscale HTTPS, T3 Connect, your own `https` proxy) with copyable commands. A system browser auth session opens; approve there with the pairing code; return to Kira automatically.

## 7. Feedback, errors and empty states

- Error copy states what happened, what Kira did, and what the user can do. Example: "OpenAI rejected the key (401). Nothing was sent. Update key".
- Uncertain effects use a distinct amber state with "Check status" (reconcile), never a retry button.
- Offline shows a top banner. Queued items show a clock badge.
- Every list has a designed empty state with one primary action.

## 8. RTL and localization

- All layouts use start and end, never left and right. Icons that imply direction mirror; media controls and code do not.
- Message bubbles align by author, not language. Mixed-direction text uses bidi isolation per paragraph and Markdown block. Code blocks are always LTR.
- Strings live in Compose resources (`composeResources/values` and `values-ar`) with ICU plurals (Arabic has six plural forms). There is no string concatenation for sentences.
- Numerals follow the locale setting (Latin by default, Arabic-Indic optional). Dates use the locale's calendar format with the Gregorian calendar.
- Pseudo-localization and RTL screenshot workflows run in CI (AT-UI-01).

## 9. Accessibility

- Every control has a role, a label and a state description. Custom components expose semantics (for example `ApprovalSheet` announces "Approval required: Send message to thread …").
- Touch targets are at least 44×44 pt (iOS) and 48×48 dp (Android).
- Text scales to 200% without truncation. Layouts reflow and switch to a vertical arrangement.
- Contrast is at least 4.5:1 for text and 3:1 for UI glyphs, checked in CI by token tests.
- Live voice has captions on by default and a visual "speaking" indicator. Every voice feature has a text equivalent.
- Desktop: full keyboard traversal, visible focus rings, and screen reader support through the Compose Desktop accessibility bridge (macOS AX, Windows UIA, Linux AT-SPI), which ui-test-actions also exercises.

## 10. Adaptive layout rules

| Width class | Layout |
| --- | --- |
| Compact (< 600 dp) | Bottom navigation, single pane, full-screen sheets |
| Medium (600–840 dp) | Navigation rail, list-detail where the list is ≤ 360 dp |
| Expanded (> 840 dp) | Sidebar, list-detail, optional context pane at ≥ 1,200 dp |

Window size classes are computed in common code, and the desktop window minimum is 720×520.

## 11. Testability contract

- Every interactive element has a `testTag` that is exported as the accessibility identifier: `resource-id` on Android, `accessibilityIdentifier` on iOS and macOS through the Compose interop flag, and the automation ID on Windows. Tags follow `screen.element[.qualifier]`, for example `chat.composer.send` or `approval.approve`.
- Dynamic lists expose stable tags with item keys (`chatlist.item.<chatId>`). No test relies on visible text alone, because text differs between Arabic and English.
- Debug builds have a hidden "test fixtures" entry point that can load a deterministic seed, for example a provider pointed at the recorded-fixture server. Release builds compile it out.
- The UI workflow YAML files live in `testing/ui-workflows/` and are replayed per platform by ui-test-actions ([CI §4](ci-and-testing.md#4-ui-qualification-with-ui-test-actions)).

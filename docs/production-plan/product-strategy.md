# Production-first product strategy (deliverable B)

Author: Opus 5.5 (High). Date: 2026-11-28 (Africa/Cairo). Status: accepted planning input. Decisions are recorded in [ADR-010 to ADR-021](../decisions/production-phasing.md).

## 1. Positioning

Kira is a **personal assistant that you own**. It remembers what matters to you, talks with you by text or voice in English and Arabic, and directs your coding agents on your own machines through T3 Code. Kira uses the AI providers you choose. It keeps your history encrypted on your device, and it needs no Kira account or Kira server.

Three differentiators, in order:

1. **Memory you can trust.** Kira remembers automatically. Every memory shows where it came from, and corrections keep their history. The user can see, edit or forget anything.
2. **Remote control of your coding agents.** Kira can check any thread on any of your machines, tell you what changed since you last looked, and start or steer work, all with approval and without duplicate sends.
3. **Your keys and your data.** Kira supports bring-your-own provider or local server, with no telemetry. Cost is visible and capped.

## 2. Principles that govern every release

| Principle | Consequence |
| --- | --- |
| Every release is a production product | No mock backends, no fake integrations behind real-looking UI, no "coming soon" buttons that do nothing. A feature that is not ready is absent, or present and labeled with its real limit. |
| One authority per data scope | Exactly one store writes a given space. In R1 that is the device itself. R2 adds a user-owned host as an alternative authority using the original transfer contract. |
| Durable before clever | Messages, approvals and effects are journaled before the UI acknowledges them. Ambiguous outcomes stay `outcome_unknown` until reconciled. |
| Evidence over claims | Support claims are per platform and per provider route. They are earned by recorded tests: CI for automation, and the physical-device matrix for hardware behavior. |
| Spend tokens deliberately | Every model call has a purpose, a role and a budget. Routing, extraction and summaries use small models. Prompt layout maximizes provider caching. |
| Privacy by construction | One egress choke point. Nothing leaves the device except to destinations the user configured. Logs are redacted. No analytics SDKs. |
| Plain language | The UI and the user docs avoid internal vocabulary. Formal contracts stay in the specs. |

## 3. Users and jobs (R1)

| Persona | Primary jobs | R1 surfaces |
| --- | --- | --- |
| Developer with several machines running T3 Code (primary) | "What did my agents do overnight?" "Tell thread X to also add tests." "Stop that run." "Remind me to review the PR at 4." | Phone and Mac. T3 machines and threads, voice messages, reminders, memory. |
| Bilingual knowledge worker (secondary) | Ask, draft, translate, summarize PDFs, talk through ideas while walking, remember preferences | Phone. Chat, live voice in Arabic and English, attachments, memory. |
| Privacy-minded power user | Use their own keys or a local server and see exactly what is sent | Settings, usage, disclosure panel, MCP servers |

## 4. Value metrics and R1 targets (hypotheses until measured)

| Metric | R1 target | Measured by |
| --- | --- | --- |
| Time from install to first useful answer | Median ≤ 3 min with a key ready | Usability test (AT-ONBOARD-01) |
| Messages lost or duplicated after a kill during streaming | 0 in 1,000 fault-injected runs | AT-CHAT-03 |
| Memory extraction precision | ≥ 0.90; invented memories = 0 | AT-AMEM-01 |
| Uncached input tokens per ordinary chat turn (excluding attachments) | Median ≤ 2,500 at turn 20 of a conversation | AT-TOK-01 |
| Live-voice p95 time from end of speech to first audio | ≤ 1.2 s on Wi-Fi, Tier A devices | AT-LIVE-01 |
| "What changed in thread X" correct and complete | ≥ 95% on the T3 eval set | AT-T3-03 |
| Crash-free sessions | ≥ 99.5% in beta, counted locally and reported by users | T-R1-REL-02 |

## 5. Business and distribution constraints

- **No publisher service**, except two static or minimal endpoints, each limited to one purpose:
  - The Play AI-report intake, which ADR-009 proposes.
  - A static domain serving the `apple-app-site-association` and `assetlinks.json` files and the release metadata manifest. It serves only static files and processes no user data ([ADR-017](../decisions/production-phasing.md#adr-017-t3-code-is-the-r1-external-agent-integration-read-and-control), [ADR-021](../decisions/production-phasing.md#adr-021-github-actions-only-build-qualification-and-release)).
- **Distribution in R1**: Google Play, the Apple App Store (iOS), and a Developer ID signed, notarized macOS DMG from GitHub Releases. Mac App Store distribution is evaluated in R2, because desktop `stdio` MCP needs a non-sandboxed build.
- **Pricing**: undecided and not part of this plan. Nothing in R1 depends on in-app purchase. Users pay providers directly.
- **Licensing**: Kira's own license is open per ADR-009. Dependencies are permissive (Apache-2.0, MIT, BSD), recorded in an SBOM with notices. ui-test-actions is CI-only and is not distributed.

## 6. What we will not do in R1

- Promise background execution on phones.
- Use consumer subscriptions in ways their issuers prohibit.
- Run arbitrary code on iOS.
- Ship an in-process LLM.
- Sync through any Kira server.
- Answer T3's own approval prompts from Kira. Kira deep-links to T3, which owns those prompts.
- Ship Gmail or other restricted-scope connectors.
- Label hardware behavior verified without a physical-device record.

## 7. Expansion path

R2 adds a user-owned **Kira Home** host. It is the original `kirad` design, now with a concrete job: always-on T3 monitoring, sync between the user's devices, push through the OS vendors, long-running tasks and Google connectors. R3 adds hands: direct coding agents, a desktop companion, workflows and more connectors. R4 adds in-process local models and open federation. See the [phased roadmap](phased-roadmap.md).

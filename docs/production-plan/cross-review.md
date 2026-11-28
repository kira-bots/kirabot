# Final critical self-review (deliverable L)

Author and reviewer: Opus 5.5 (High), sole owner. Date: 2026-11-28 (Africa/Cairo).

The directive's §17 assigned all work to one owner. This is therefore an adversarial **self**-review, not independent multi-agent review. Where independent review would normally catch a blind spot, this document lists the residual uncertainty instead of claiming it was resolved.

## 1. Method

1. Re-read every new document against the directive, section by section (§3).
2. Hunted for contradictions:
   - between the new documents themselves
   - between the new documents and ADR-001 to ADR-009
   - between the new documents and the feature catalog
3. Checked every number that appears in more than one place: counts, targets, versions and prices.
4. Ran the structural validation script (§4).
5. Listed what is unverified (§5) and what remains open (§6).

## 2. Contradictions found and resolved

| # | Problem found | Resolution |
| --- | --- | --- |
| 1 | The token target "≤ 2,500 input tokens per turn" was impossible under the specified prompt layout. Static prefix plus summary plus history comes to about 4–5k tokens. | Redefined AT-TOK-01 as ≤ 2,500 **uncached** input tokens, ≤ 5,000 total input at the median and ≤ 9,000 at p95. Aligned the strategy, spec and memory plan. |
| 2 | Binance was placed in R3 in some files and in R2 (with R-CONNECT-01) in others | Kept R-CONNECT-01 whole in R2. Fixed the architecture, assessment and ADR-008 amendment. |
| 3 | A planned new R-VOICE-04 duplicated the existing R-VOICE-01 (live voice) | Reused R-VOICE-01 and moved it to R1. Only R-VOICE-03 (voice messages) is new. |
| 4 | R-AGENT-01 (lite, per-space instructions in R1) had no R1 acceptance ID | Added AT-CHAT-09 and assigned it to T-R1-CORE-04 |
| 5 | The architecture demands "no mock functionality", but CI uses fixtures and a fake ACP agent | Clarified that the fixture server, the fake ACP agent and the `uiTest` flavor are test-only and compiled out of release builds. T3 in CI is the **real** T3 server. Release builds never reach a mock. |
| 6 | "No publisher infrastructure" (ADR-009 context) versus the new static link domain | The static domain serves only association files, a signed catalog and a signed manifest. It processes no user data. This is recorded in the ADR-009 amendment, including the bounded OAuth-code exposure when an App Link fails ([T3 report §5](t3code-integration.md#5-authentication-and-pairing)). |
| 7 | ADR-004's per-project journal file versus the one-store design | Recorded as an explicit amendment (ADR-014), with a review trigger for R2 authority moves |
| 8 | The original P3 read-only T3 recommendation versus R1 control | Superseded by ADR-017, with notes added to the T3 research and the service profile. The history is preserved. |
| 9 | The roadmap section order placed catalog coverage between R3 and R4 | Reordered. Inbound anchors updated. |
| 10 | Wait-on-run (`t3_thread_wait`) could become a token-burning polling loop | It is restricted to foreground user requests, bounded at ≤ 60 s, and never called inside the model loop (T3 report §8) |

## 3. Directive coverage

| Directive section | Covered in |
| --- | --- |
| §2 Review of the original plan (10 items) | [Assessment §2–§10](original-plan-assessment.md) |
| §3 Production quality in every phase | [Strategy §2](product-strategy.md#2-principles-that-govern-every-release), [standard DoD](phase-1-task-graph.md#2-standard-definition-of-done) |
| §4.1 Persistent chats | [Spec §2–3](phase-1-product-spec.md#2-conversations), [architecture §5, §8](phase-1-architecture.md#5-persistence-and-search) |
| §4.2 Three communication modes | [Spec §4](phase-1-product-spec.md#4-communication-modes), [architecture §9](phase-1-architecture.md#9-voice-areas-10-11), ADR-016 |
| §5 Providers and legitimate subscriptions | [Spec §5](phase-1-product-spec.md#5-providers-and-accounts), [architecture §7](phase-1-architecture.md#7-providers-authentication-configuration-and-capability-routing), ADR-019 |
| §6 Orchestrator vs executor | [Architecture §6](phase-1-architecture.md#6-orchestrator-and-routing), ADR-013 |
| §7 T3 Code (machines, agents, architecture) | [T3 report](t3code-integration.md), ADR-017 |
| §8 Memory (persistent, MCP vs native, automatic retrieval, contradictions, reminders) | [Memory plan](memory-and-token-efficiency.md), [spec §7, §10](phase-1-product-spec.md#7-memory-r-memory-0105), ADR-015 |
| §9 Low token use and benchmarks | [Memory plan §6–9](memory-and-token-efficiency.md#6-context-assembly-and-token-budget) |
| §10 MCP and integrations prioritization | [Spec §9](phase-1-product-spec.md#9-mcp-management-r-mcp-01), [architecture §16](phase-1-architecture.md#16-integration-prioritization-for-r1), ADR-018 |
| §11 UI | [UI/UX plan](ui-ux-plan.md), ADR-020 |
| §12 GitHub Actions and ui-test-actions | [CI and testing](ci-and-testing.md), ADR-021 |
| §13 Long-term expansion | [Architecture §1, §15](phase-1-architecture.md#15-stable-contracts-for-later-releases), [roadmap](phased-roadmap.md) |
| §14 Missing V1 features, classified | [Missing features §2](missing-features-and-risks.md#2-missing-v1-features-classified) |
| §15 Phases with all required fields | [Roadmap §2–5](phased-roadmap.md) |
| §16 The 26 technical areas and per-task fields | [Architecture §17](phase-1-architecture.md#17-coverage-of-the-26-required-technical-areas), [task packs](phase-1-task-graph.md) |
| §18 Deliverables A–L | [Plan index](README.md#reading-order-and-deliverables) |
| §19 Definition of Done | Items 1–11 and 13 are met on paper. Item 12 (multi-agent reviews) is replaced by this self-review, per §17. |

## 4. Validation performed

A checker script was written for this pass (kept outside the repository, consistent with the note in `CLAUDE.md`). It covered all 72 Markdown files (the 71 files under `docs/` plus `CLAUDE.md`) on 2026-11-28 after the final edits:

| Check | Result |
| --- | --- |
| Relative links resolve to existing files | Pass: 0 broken |
| Heading anchors resolve (GitHub slug rules) | Pass: 0 broken, including the historical reviews and handoffs |
| Every file reachable from `docs/README.md` | Pass: 0 unreachable |
| R1 DAG parses, is acyclic, and is all R1 | Pass: 71 tasks, 167 hard edges |
| Pack "Depends on" lines equal the canonical table | Pass: 0 mismatches, 0 missing or extra tasks (16 + 33 + 22) |
| Original DAG unchanged | Pass: 101 tasks, 240 hard edges |
| Acceptance IDs | 184 total. 74 new R1 IDs, none colliding with the 110 originals. Every new ID is assigned to at least one R1 task and appears in the R1 traceability table. |
| Requirements | 45 catalog rows, no duplicates. All are present in the R1 traceability table and in roadmap catalog coverage. |
| Retired terms outside reviews and handoffs | Pass. The only matches are `CLAUDE.md`'s own list of retired terms. |

Waves, the longest chain and the counts in the task graph were generated from the same task data that the checker re-parses.

## 5. Evidence quality and what was not verified

- **Primary sources read directly** (2026-11-28):
  - T3 Code `v0.1.13` source and docs
  - NativeCmpKit `v0.1.0-preview.1` source and feature matrix
  - ui-test-actions `v4.0.0` docs
  - MCP Kotlin SDK 0.16.0 source
  - OpenAI Realtime, voice, transcription and TTS documentation
  - GitHub release metadata for the library versions
- **Verified only through search-result summaries**, because direct page fetches were refused in this session:
  - the Anthropic Claude Code legal and compliance page
  - the Sign in with ChatGPT terms
  - the Gemini Live capabilities page
  - the Google consumer-subscription OAuth status

  These claims are marked for re-verification in T-R1-PROV-06 before RC.
- **Not verified at all; these are hypotheses with a named gate:**
  - every latency, cost, battery and performance number
  - the Arabic speech quality of any route
  - OpenAI realtime audio-token rates per minute
  - the exact `gpt-4o-mini-transcribe` price
  - the Gemini Live native-audio model ID (left to the signed catalog)
  - whether `ASWebAuthenticationSession` loopback works for T3 on iOS
  - Android App Link OAuth hand-off reliability
  - SQLCipher, SQLiter and FTS5 linkage on iOS
  - the macOS VPIO bridge from the JVM
- **Libraries named but not yet license- or version-checked** (to be chosen inside their tasks):
  - the KMP crypto library (Argon2id, XChaCha20, Ed25519)
  - Ksoup
  - the decimal math library
  - `multiplatform-markdown-renderer`
  - Coil 3
  - JetBrains `navigation-compose`
  - Roborazzi
  - pdfbox-android

## 6. Open issues and residual risks

| Issue | Why it remains open | Owner and gate |
| --- | --- | --- |
| ADR-009 acceptance (Play intake) | User decision | User, before T-R1-REL-01 |
| SIWC eligibility | External approval | User and OpenAI. Flag stays off otherwise. |
| Mobile T3 pairing redirect | Needs a real device and domain | T-R1-T3-01 (G-M0) |
| T3 approvals cannot be answered from Kira | Upstream API limit | Documented. Upstream proposal. |
| R2 push to iOS needs publisher APNs credentials (R2-D1) | Architectural tension with "no publisher backend" | Decide at R2 planning |
| Event-log retention (90 days in R1) versus R2 replication needing a base state | R2 needs a snapshot plus log tail | R2 design. R1 keeps the snapshot-capable logical export (backup format), so no R1 change is needed. |
| One-store layout versus per-space authority moves in R2 | Row-level authority moves are less isolated than file moves | ADR-014 review trigger |
| ui-test-actions has no LICENSE | Owner action | User, before T-R1-CI-02 DoD |
| Single-owner review depth | No independent reviewer | Recommend a human or independent review of ADR-013..017 before implementation starts |

## 7. Compatibility with the long-term architecture

No unresolved contradiction remains between R1 and the long-term vision:

- One authority per scope holds (the device in R1).
- User custody holds.
- No mandatory Kira backend exists.
- Effects, approvals and taint semantics are unchanged.
- Every deferred catalog row has a release.
- Every R1 shortcut that differs from the original design is recorded as an ADR amendment with a migration path: the single store, no presence signatures, provider embeddings, and WebSocket-only voice.

The residual tensions are listed in §6 with their decision points.

## 8. Explicit non-claims

- No code, repository, workflow, domain, store listing or account was created.
- No test, benchmark, eval or device run has happened. Every threshold here is a target.
- R1 is **not** production-ready. It is a plan for building a production-ready R1.
- Nothing is labeled verified on hardware.

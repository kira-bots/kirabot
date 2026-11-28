# Implementation dependency graph

101 defined tasks and 240 hard prerequisite edges from the [foundation](foundation.md) (65), [product](product.md) (16) and [edge](edge.md) (20) packs. This is a planning graph, with no tasks executed. The table under *Exact hard dependencies* is the canonical edge list; pack prerequisite cells use shorthand and must agree with it. Revised by the [full-plan reconciliation](../planning/reviews/full-plan-reconciliation.md) on 2026-11-23 (12 tasks added, 52 hard edges added, 3 removed, net +49).

## Scheduling and ownership

Each edge requires an upstream deliverable before the downstream task completes. Fixtures can start earlier. Waves express precedence with unlimited capacity. Release phases remain eligibility gates in the [roadmap](../roadmap/release-plan.md); a later-phase item with few dependencies cannot release early. Account eligibility, physical hardware and store approvals are external gates.

Opus owns core, authority, cryptography, engine and broker contracts. Astra owns product account, profile, context and workflow UX. Neon owns native surfaces, connectors, media and delivery. Sol coordinates cross-pack acceptance. Independent data, engine, OS, security and provider fixture lanes can run concurrently within worker limits. Serialize shared journal schema, approval and egress contract changes.

Normalization: licensing precedes model measurements. P0 product probes use fakes without depending on P1 services. P1 runtime receives the egress broker. Recurrence consumes P0 calendar and P1 timer contracts. P1 MVP consumes all baseline P1 product work; optional SIWC is independently gated. Conditional edges are listed after the exact table and are not counted. T-P2-NEON-01 (desktop shells) no longer depends on the host; `kirad` service wrappers are T-P2-NEON-09. Local media handles flow from T-P1-NEON-03 into T-P1-PROD-04. P1 MVP excludes optional T-P1-NEON-02, T-P1-PROD-02, and T-P1-RT-04. T-P1-NEON-04 qualifies the selected release channel separately. P4 host, relay and discovery require their explicit triggers.

## Earliest precedence waves

| Wave | Tasks |
| --- | --- |
| 0 | T-P0-DATA-01, T-P0-DATA-04, T-P0-NEON-01, T-P0-PLAT-03, T-P0-PLAT-04, T-P0-RT-01, T-P0-RT-02, T-P0-RT-03, T-P0-SCOPE-02, T-P0-SCOPE-03, T-P0-SCOPE-04, T-P0-SCOPE-05, T-P0-SEC-02, T-P0-SEC-03, T-P0-SEC-04 |
| 1 | T-P0-DATA-02, T-P0-DATA-03, T-P0-NEON-02, T-P0-PLAT-01, T-P0-PLAT-02, T-P0-PROD-01, T-P0-SEC-01, T-P1-SEC-06 |
| 2 | T-P0-SCOPE-01, T-P1-CORE-01, T-P1-NEON-01, T-P1-SEC-01 |
| 3 | T-P0-PROD-02, T-P0-SEC-05, T-P1-CORE-02, T-P1-DATA-01, T-P1-SEC-03, T-P2-NEON-01 |
| 4 | T-P1-DATA-02, T-P1-DATA-03, T-P1-DATA-04, T-P1-DATA-07, T-P1-EFF-01, T-P1-SEC-02, T-P1-SEC-05, T-P1-SEC-09, T-P2-NEON-02 |
| 5 | T-P1-DATA-05, T-P1-EFF-02, T-P1-EFF-03, T-P1-EFF-04, T-P1-NEON-03, T-P1-RT-01, T-P1-RT-02, T-P1-SEC-04 |
| 6 | T-P1-EFF-05, T-P1-NEON-02, T-P1-PROD-01, T-P1-PROD-03, T-P1-RT-04, T-P2-DATA-06, T-P2-DATA-08, T-P2-NEON-04, T-P3-RT-03 |
| 7 | T-P1-PROD-02, T-P1-PROD-04, T-P1-PROD-06, T-P2-NEON-05, T-P4-A2A-01 |
| 8 | T-P1-NEON-04, T-P1-PROD-05, T-P1-PROD-07, T-P2-NEON-06, T-P2-NEON-07, T-P2-PROD-02, T-P2-PROD-03, T-P3-PROD-01 |
| 9 | T-P1-PROD-08, T-P2-NEON-03, T-P2-PROD-01, T-P3-DELIV-01, T-P4-PROD-01, T-P4-PROD-02 |
| 10 | T-P1-MVP-01, T-P3-NEON-04 |
| 11 | T-P2-HOST-01 |
| 12 | T-P2-HOST-02, T-P2-NEON-09 |
| 13 | T-P2-HOST-03, T-P2-SEC-07, T-P2-SEC-10, T-P3-SEC-08 |
| 14 | T-P2-EFF-06, T-P2-HOST-04, T-P2-NEON-08, T-P3-NEON-01, T-P3-SYNC-01, T-P4-DELIV-02, T-P4-HOST-01, T-P4-HOST-02 |
| 15 | T-P2-HOST-05, T-P3-NEON-03, T-P3-SYNC-02, T-P3-SYNC-03 |
| 16 | T-P3-NEON-02 |
| 17 | T-P4-NEON-01 |

Phase counts: P0 = 25, P1 = 36, P2 = 22, P3 = 11, P4 = 7.

One longest chain contains **18 tasks**: T-P0-SEC-03 → T-P0-NEON-02 → T-P1-SEC-01 → T-P1-SEC-03 → T-P1-SEC-09 → T-P1-EFF-02 → T-P1-PROD-03 → T-P1-PROD-04 → T-P1-PROD-05 → T-P1-PROD-08 → T-P1-MVP-01 → T-P2-HOST-01 → T-P2-HOST-02 → T-P2-SEC-10 → T-P2-HOST-04 → T-P3-NEON-03 → T-P3-NEON-02 → T-P4-NEON-01. Other chains of the same length exist (for example through T-P0-SEC-02 → T-P0-PLAT-02 → T-P1-CORE-01). This counts tasks, not days. Device contention, paid-account eligibility and review delays are unmeasured.

## Exact hard dependencies

| Task | Required tasks |
| --- | --- |
| T-P0-DATA-01 | None within this graph |
| T-P0-DATA-02 | T-P0-DATA-01 |
| T-P0-DATA-03 | T-P0-DATA-01 |
| T-P0-DATA-04 | None within this graph |
| T-P0-NEON-01 | None within this graph |
| T-P0-NEON-02 | T-P0-SEC-03 |
| T-P0-PLAT-01 | T-P0-SCOPE-03 |
| T-P0-PLAT-02 | T-P0-DATA-01, T-P0-SEC-02 |
| T-P0-PLAT-03 | None within this graph |
| T-P0-PLAT-04 | None within this graph |
| T-P0-PROD-01 | T-P0-RT-01 |
| T-P0-PROD-02 | T-P0-PLAT-01, T-P0-PROD-01, T-P0-SCOPE-01, T-P0-SEC-01 |
| T-P0-RT-01 | None within this graph |
| T-P0-RT-02 | None within this graph |
| T-P0-RT-03 | None within this graph |
| T-P0-SCOPE-01 | T-P0-PLAT-01 |
| T-P0-SCOPE-02 | None within this graph |
| T-P0-SCOPE-03 | None within this graph |
| T-P0-SCOPE-04 | None within this graph |
| T-P0-SCOPE-05 | None within this graph |
| T-P0-SEC-01 | T-P0-DATA-01 |
| T-P0-SEC-02 | None within this graph |
| T-P0-SEC-03 | None within this graph |
| T-P0-SEC-04 | None within this graph |
| T-P0-SEC-05 | T-P0-SCOPE-01 |
| T-P1-CORE-01 | T-P0-PLAT-02 |
| T-P1-CORE-02 | T-P1-CORE-01 |
| T-P1-DATA-01 | T-P0-DATA-01, T-P0-DATA-02, T-P1-CORE-01 |
| T-P1-DATA-02 | T-P1-DATA-01 |
| T-P1-DATA-03 | T-P1-DATA-01 |
| T-P1-DATA-04 | T-P0-DATA-03, T-P1-DATA-01 |
| T-P1-DATA-05 | T-P0-SEC-02, T-P1-DATA-01, T-P1-DATA-07, T-P1-SEC-01 |
| T-P1-DATA-07 | T-P1-DATA-01, T-P1-SEC-01 |
| T-P1-EFF-01 | T-P1-DATA-01, T-P1-SEC-01, T-P1-SEC-03 |
| T-P1-EFF-02 | T-P1-EFF-01, T-P1-SEC-09 |
| T-P1-EFF-03 | T-P1-DATA-01, T-P1-DATA-07 |
| T-P1-EFF-04 | T-P1-EFF-01 |
| T-P1-EFF-05 | T-P1-EFF-04 |
| T-P1-MVP-01 | T-P0-PLAT-04, T-P1-CORE-01, T-P1-CORE-02, T-P1-DATA-01, T-P1-DATA-02, T-P1-DATA-03, T-P1-DATA-04, T-P1-DATA-05, T-P1-DATA-07, T-P1-EFF-01, T-P1-EFF-02, T-P1-EFF-03, T-P1-EFF-04, T-P1-EFF-05, T-P1-NEON-01, T-P1-NEON-03, T-P1-PROD-01, T-P1-PROD-03, T-P1-PROD-04, T-P1-PROD-05, T-P1-PROD-06, T-P1-PROD-07, T-P1-PROD-08, T-P1-RT-01, T-P1-RT-02, T-P1-SEC-01, T-P1-SEC-02, T-P1-SEC-03, T-P1-SEC-04, T-P1-SEC-05, T-P1-SEC-06, T-P1-SEC-09 |
| T-P1-NEON-01 | T-P0-NEON-01, T-P0-PLAT-02, T-P0-PLAT-04, T-P0-RT-03 |
| T-P1-NEON-02 | T-P0-NEON-02, T-P1-EFF-04, T-P1-SEC-01, T-P1-SEC-02 |
| T-P1-NEON-03 | T-P1-DATA-01, T-P1-NEON-01, T-P1-SEC-02 |
| T-P1-NEON-04 | T-P0-SCOPE-05, T-P1-NEON-01, T-P1-PROD-04, T-P1-SEC-02, T-P1-SEC-06 |
| T-P1-PROD-01 | T-P0-PROD-02, T-P1-EFF-03, T-P1-RT-01, T-P1-SEC-01, T-P1-SEC-02 |
| T-P1-PROD-02 | T-P1-NEON-02, T-P1-PROD-01 |
| T-P1-PROD-03 | T-P0-PROD-02, T-P1-DATA-01, T-P1-EFF-02 |
| T-P1-PROD-04 | T-P1-CORE-02, T-P1-DATA-01, T-P1-NEON-03, T-P1-PROD-03, T-P1-RT-01 |
| T-P1-PROD-05 | T-P1-DATA-04, T-P1-DATA-05, T-P1-EFF-01, T-P1-PROD-04 |
| T-P1-PROD-06 | T-P1-EFF-01, T-P1-EFF-05, T-P1-PROD-03, T-P1-SEC-03 |
| T-P1-PROD-07 | T-P1-DATA-05, T-P1-DATA-07, T-P1-PROD-04, T-P1-RT-02, T-P1-SEC-09 |
| T-P1-PROD-08 | T-P1-PROD-05 |
| T-P1-RT-01 | T-P0-PLAT-01, T-P0-RT-01, T-P0-RT-03, T-P1-CORE-02, T-P1-SEC-02 |
| T-P1-RT-02 | T-P0-SCOPE-03, T-P1-SEC-02 |
| T-P1-RT-04 | T-P1-RT-01 |
| T-P1-SEC-01 | T-P0-NEON-02, T-P0-SEC-01, T-P0-SEC-02, T-P0-SEC-03 |
| T-P1-SEC-02 | T-P0-SCOPE-01, T-P0-SEC-05 |
| T-P1-SEC-03 | T-P1-SEC-01 |
| T-P1-SEC-04 | T-P0-SCOPE-01, T-P1-SEC-01, T-P1-SEC-02 |
| T-P1-SEC-05 | T-P1-DATA-01 |
| T-P1-SEC-06 | T-P0-SCOPE-05 |
| T-P1-SEC-09 | T-P1-CORE-02, T-P1-SEC-03 |
| T-P2-DATA-06 | T-P0-DATA-04, T-P0-PLAT-03, T-P1-DATA-03, T-P1-EFF-02 |
| T-P2-DATA-08 | T-P0-DATA-03, T-P1-DATA-04, T-P1-RT-01 |
| T-P2-EFF-06 | T-P1-EFF-01, T-P1-EFF-04, T-P1-NEON-01, T-P2-HOST-03 |
| T-P2-HOST-01 | T-P0-NEON-02, T-P1-MVP-01 |
| T-P2-HOST-02 | T-P0-SEC-04, T-P1-SEC-09, T-P2-HOST-01 |
| T-P2-HOST-03 | T-P2-HOST-02 |
| T-P2-HOST-04 | T-P1-DATA-05, T-P1-DATA-07, T-P2-HOST-03, T-P2-SEC-10 |
| T-P2-HOST-05 | T-P2-DATA-06, T-P2-HOST-04, T-P2-NEON-09 |
| T-P2-NEON-01 | T-P0-NEON-01, T-P0-PLAT-03, T-P1-NEON-01 |
| T-P2-NEON-02 | T-P0-SCOPE-03, T-P0-SCOPE-05, T-P1-NEON-01, T-P2-NEON-01 |
| T-P2-NEON-03 | T-P0-SEC-05, T-P1-SEC-02, T-P2-NEON-02, T-P2-PROD-03 |
| T-P2-NEON-04 | T-P1-NEON-03, T-P2-NEON-02 |
| T-P2-NEON-05 | T-P0-SCOPE-04, T-P1-EFF-04, T-P1-NEON-02 |
| T-P2-NEON-06 | T-P2-NEON-05 |
| T-P2-NEON-07 | T-P1-SEC-02, T-P2-NEON-05 |
| T-P2-NEON-08 | T-P2-HOST-03, T-P2-NEON-05, T-P2-NEON-09 |
| T-P2-NEON-09 | T-P0-NEON-01, T-P0-NEON-02, T-P2-HOST-01 |
| T-P2-PROD-01 | T-P1-PROD-05, T-P2-DATA-08 |
| T-P2-PROD-02 | T-P1-PROD-06, T-P2-DATA-06 |
| T-P2-PROD-03 | T-P1-PROD-01, T-P1-PROD-04 |
| T-P2-SEC-07 | T-P1-SEC-01, T-P2-HOST-02 |
| T-P2-SEC-10 | T-P1-DATA-05, T-P2-HOST-02 |
| T-P3-DELIV-01 | T-P0-SCOPE-02, T-P2-PROD-02 |
| T-P3-NEON-01 | T-P2-HOST-03, T-P2-NEON-03 |
| T-P3-NEON-02 | T-P2-NEON-06, T-P2-NEON-07, T-P2-NEON-08, T-P3-NEON-03 |
| T-P3-NEON-03 | T-P2-EFF-06, T-P2-HOST-03, T-P2-HOST-04, T-P2-NEON-01, T-P2-NEON-05 |
| T-P3-NEON-04 | T-P0-SCOPE-02, T-P2-NEON-01, T-P2-PROD-02, T-P3-DELIV-01 |
| T-P3-PROD-01 | T-P1-PROD-03, T-P1-PROD-06, T-P3-RT-03 |
| T-P3-RT-03 | T-P1-EFF-03, T-P1-RT-01 |
| T-P3-SEC-08 | T-P2-HOST-02 |
| T-P3-SYNC-01 | T-P2-HOST-03 |
| T-P3-SYNC-02 | T-P1-EFF-03, T-P3-SYNC-01 |
| T-P3-SYNC-03 | T-P3-SYNC-01 |
| T-P4-A2A-01 | T-P1-CORE-02, T-P1-EFF-02, T-P3-RT-03 |
| T-P4-DELIV-02 | T-P0-SCOPE-02, T-P2-HOST-03, T-P2-PROD-02 |
| T-P4-HOST-01 | T-P1-DATA-05, T-P2-HOST-03 |
| T-P4-HOST-02 | T-P2-DATA-06, T-P2-HOST-03 |
| T-P4-NEON-01 | T-P3-NEON-02, T-P3-NEON-03, T-P4-DELIV-02 |
| T-P4-PROD-01 | T-P3-PROD-01, T-P4-A2A-01 |
| T-P4-PROD-02 | T-P1-PROD-03, T-P2-PROD-02 |

### Release leaves

A leaf has no hard downstream edge. Each leaf has a conditional consumer or a release gate in the [roadmap](../roadmap/release-plan.md).

| Leaf | Consumed by |
| --- | --- |
| T-P0-RT-02 | P0 exit (ADR-003 evidence record) |
| T-P1-NEON-04 | Applicable channel declarations and Play in-app reporting |
| T-P1-PROD-02 | Optional SIWC release; independently gated |
| T-P1-RT-04 | Claim of Anthropic or Gemini direct adapters (AT-ROUTE-01) |
| T-P2-HOST-05 | Host SLO hypotheses in UI estimates (AT-PERF-HOST-01); P2 host exit |
| T-P2-NEON-04 | P2 audio attachments (AT-MEDIA-01/02) |
| T-P2-PROD-01 | Optional semantic search |
| T-P2-SEC-07 | Credential handoff to `kirad` (AT-PLACE-04); P2 host exit |
| T-P3-NEON-01 | Optional self-hosted LiveKit voice |
| T-P3-NEON-04 | UnifiedPush and proactive trigger wiring |
| T-P3-SEC-08 | PAKE pairing and viewer role |
| T-P3-SYNC-02 | Delegated run lease; conditional consumer T-P3-PROD-01 (cross-node variant) |
| T-P3-SYNC-03 | Lineage conflict UX |
| T-P4-HOST-01 | Trigger-gated Postgres switch |
| T-P4-HOST-02 | Trigger-gated engine adapter |
| T-P4-NEON-01 | Trigger-gated relay client and compliance pack |
| T-P4-PROD-01 | External agent exchange |
| T-P4-PROD-02 | Discovery template study |

### Conditional edges (not counted above)

| Edge | Applies when |
| --- | --- |
| T-P1-NEON-04 → T-P1-MVP-01 | Qualifying an artifact that requires the selected store declarations. The Play reporting intake and AT-STORE-01 apply only to the Play artifact. |
| T-P2-HOST-03 → T-P2-PROD-02 | Host variant of recurrence and notification UX |
| T-P3-SYNC-02 → T-P3-PROD-01 | Workflows that span nodes |
| T-P2-EFF-06 → any connector or companion path that dispatches from a remote holder (T-P2-NEON-06, T-P3-NEON-02) | Remote-holder consequential dispatch; owner-local effects need no permit. The companion edge T-P2-EFF-06 → T-P3-NEON-03 is hard. |
| T-P0-SEC-05 → WebRTC on a target (T-P2-NEON-03, T-P3-NEON-01) | Per target; the WSS baseline needs only the hard edge into T-P2-NEON-03 |
| T-P0-PLAT-02b (substep of T-P0-PLAT-02) | Only if the KMP budget fails |
| T-P3-NEON-02 Jira adapter | Only if the personal-credential proof passes |

## Integration boundaries

P1 Tier A covers Android, iOS, and macOS through T-P1-NEON-01 and T-P1-NEON-03. T-P1-NEON-04 gates the applicable store artifact. P2 Tier B adds qualified Windows and Linux packaging. Product voice fixture/configuration T-P2-PROD-03 precedes provider media implementation T-P2-NEON-03; only joint promotion may claim live voice. Cross-node leases and optional push require their own authorization and freshness tests. A failed optional path cannot create a mandatory host or relay. Physical packaging, issuer and vendor evidence are gates independent of graph order. A bundle containing an optional host or SFU adapter never makes that service a prerequisite for end users.

### Cross-pack integration and conditional gates

| Work package | Relationship | Precise release interpretation |
| --- | --- | --- |
| P1 standalone | T-P1-NEON-01 and T-P1-NEON-03 feed T-P1-MVP-01. T-P1-NEON-04 qualifies the selected store artifact. T-P1-NEON-02 supports optional SIWC via T-P1-PROD-02. | Qualify Tier A Android, iOS and macOS with the bundled project note action. Account enrollment and store-external integrations are independently gated. |
| P2 voice | T-P2-PROD-03 defines capability/consent fixtures consumed by T-P2-NEON-03. T-P2-NEON-02 delivers local PTT. | Product configuration may be coded against fakes; live claims require the chosen adapter and physical audio gate. Voice (T-P2-NEON-02/03) and Tier B desktop apps (T-P2-NEON-01) have no host dependency. Media transport is brokered WSS; WebRTC needs T-P0-SEC-05 per target. |
| P2 connectors | T-P0-SCOPE-04 polling evidence → T-P2-NEON-05 → T-P2-NEON-06/07/08. | Each service, scope and jurisdiction is separate. Optional T-P2-NEON-08 public webhook ingress is never a runtime prerequisite of foreground polling. |
| P3 agents and devices | T-P3-RT-03 supplies branch scheduling to T-P3-PROD-01; only cross-node workflows add T-P3-SYNC-02. T-P3-NEON-03 owns the companion lease and process boundary. | Local and remote consequential work require separately eligible effect paths. Companion new dispatch fails closed until its bounded permit proof passes; a signed request is not a provider receipt. |
| P4 and conditional promotions | T-P4-A2A-01 supplies core mapping to T-P4-PROD-01; T-P4-DELIV-02 supplies a possible relay for T-P4-NEON-01. | Release the external workflow, relay, or provider integration only after its own compliance/consent, usage and ownership gates. No default SFU, relay, centralized custody or publisher-hosted runner. |

The foundation pack reuses unphased lane names across releases. Here, P1 DATA-01 depends on P0 DATA-01/02 (driver and crash gate); P1 SEC-01 depends on P0 SEC-03 (key classes); P1 RT-01 consumes P0 RT-01 (adapter comparison); P2 HOST-02 uses P0 SEC-04 (pairing transport); P2 DATA-06 uses P0 DATA-04 (timezone probe) and P1 DATA-03 (timers). Read the full-ID dependency rows for every remaining shorthand. The 20 edge task definitions and 16 product task definitions are distinct from 65 foundation definitions. Each phase count is a count of task definitions, not an estimate of shipped features.

Remote-holder consequential execution requires T-P2-EFF-06 in addition to the parent feature’s prerequisites. Until its freshness/replay proof and AT-API-08 pass, remote-holder dispatch remains blocked; owner-local effects need no such permit. A cross-node lease authorizes bounded execution, not use of a holder credential by itself.

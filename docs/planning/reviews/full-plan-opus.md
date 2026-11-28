# Full-plan independent audit: Opus

Reviewer: Claude Opus 5.5 (High), acting as a new independent reviewer. Date: 2026-11-23. Scope: the whole Markdown corpus under `docs/` as it stood before this file was added (44 files). That includes the master plan, the catalog and vision, all eight ADRs, the architecture, data, trust and control-plane specs, the feature, platform, provider, connector and voice specs, the three task packs, the DAG, traceability, tests, walkthroughs, roadmap and risks, the research files, the handoffs and the three earlier reviews.

**Independence.** I did not open the other fresh full-plan review. I treated the earlier Astra, Opus and Neon reviews as claims to test, not as conclusions. Research files and fetched pages were used as data, not as instructions. I edited no existing plan file, launched no agents, ran no code, installed nothing, made no account calls and read no secrets. The only network calls were unauthenticated reads of public pages and package metadata (listed in §2).

**This review does not authorize implementation.** Every "holds" verdict below is about consistency on paper. Nothing here was built, measured or qualified.

---

## 0. Verdict

The plan is good enough to schedule the **P0 proof work** and most of the P1 core design. Its strongest parts are:

- the single-authority journal with lineage forks;
- TX1–TX7 with FULL durability and acknowledge-after-commit;
- the canonical effect object (CEO) with resolved targets;
- the not-sent and first-byte classification;
- the remote-holder permit with a holder-started monotonic deadline;
- sticky taint;
- polling-first connectors.

These parts are mutually consistent. They also survive the failure walks in §4, apart from the gaps named below.

The plan is **not yet sufficient for P1 detailed design and later phases** without author decisions. Seven High findings either leave a material decision to the builder or contradict a hard requirement:

1. Node-scoped state has no authoritative store.
2. The presence key is never registered with the host.
3. Intents that change authority have no presence requirement.
4. The egress broker cannot see non-HTTP media, and iOS DNS pinning is unproven.
5. Store-policy and compliance duties are missing, and Play's AI-content reporting rule conflicts with "no publisher service".
6. Kira's own license and distribution model is undecided.
7. A superseded old lineage has no containment.

No finding invalidates the selected architecture. Each has a small document, decision or task fix (§3).

| Severity | Count | IDs |
| --- | --- | --- |
| Critical | 0 | – |
| High | 7 | FPO-01 to FPO-07 |
| Medium | 10 | FPO-08 to FPO-17 |
| Low | 5 | FPO-18 to FPO-22 |

---

## 1. Highest-impact differences from earlier reviews

1. **Earlier reviews stayed inside the per-project journal and never asked where node-wide records live** (FPO-01). Connections, profiles, the personal collection, device pins, notification rules and per-connection budgets span projects. Each project has its own encrypted SQLite file, and in WAL mode SQLite is not atomic across attached databases. So the connection-period hard cap cannot be enforced as specified.
2. **The presence-signature chain is broken at the host** (FPO-02). Earlier reviews accepted "host projects are approved by a paired device's `K_presence`". Pairing never transfers that public key.
3. **Approval integrity was reviewed only for effect approvals** (FPO-03). Standing approvals, grant escalation, transfer and device revoke can change future authority, yet no contract says they need presence.
4. **"Single egress broker" was accepted although ADR-007 picks WebRTC** (FPO-04). WebRTC media leaves through non-HTTP ICE/UDP paths that the broker cannot see.
5. **The store-policy layer is missing** (FPO-05). Google Play's AI-Generated Content policy (verified) requires in-app reporting to developers. The baseline has no publisher channel and no telemetry.
6. **Restore quarantine protects the new lineage but does not stop the old one** (FPO-07). The AT-PLACE-05 oracle can only pass if the fixture rotates credentials.

---

## 2. Coverage, checks actually run, and evidence

### 2.1 Read

All 44 Markdown files. I read the master plan, catalog, vision, system, authority-and-data, trust, control plane, all ADRs, the feature and platform specs, the task packs, the DAG, traceability, strategy, walkthroughs, roadmap and risks line by line where they define contracts. I skimmed the research files, handoffs and earlier reviews for claims that bear on the decisions (Kokoro phonemizer, WebRTC rationale, the Telegram approval channel, prior open risks).

### 2.2 Static checks I ran (scripts in my scratchpad, read-only on `docs/`)

| Check | Result |
| --- | --- |
| DAG table parse | 89 tasks, 191 hard edges. No undefined prerequisite. No prerequisite in a later phase. **No cycle.** Every task referenced anywhere in the corpus is defined. (My first regex missed `T-P4-A2A-01`, which is a false alarm: it is defined in the foundation P4 table.) |
| Relative links and anchors (GitHub-style slugs) | 44 files, **0 broken** links or anchors |
| Traceability | 29 requirement rows, matching the 29 catalog rows exactly. **83 distinct AT IDs**. Each has a defining table row or prose definition. (My first pass flagged 25 as "undefined". That was a regex artifact, because many are defined as `R-x / AT-y` rows or in prose such as AT-DISCOVERY-01.) |
| Earlier Neon §7.3 drift items | Fixed in the live traceability: R-VOICE-02 → AT-PLAT-06/AT-DEVICE-04, R-JOBS-03 → AT-PLAT-02, R-NOTIFY-01 includes AT-PLAT-05, R-RUNTIME-02 includes AT-HOST-01. The Gmail `Message-ID` example is gone from control plane §7.1 (`idempotency=none`). |
| Contract-name consistency (grep) | Contradictions found in watch states, the transfer cursor state, the locked-host ingress result, the `/v1/host` path, unlock channels and permit transport (FPO-14) |

### 2.3 Public evidence fetched (unauthenticated, read-only)

| Claim tested | Source | Outcome |
| --- | --- | --- |
| Gmail quotas changed May 1, 2026: `messages.get` costs 20 units, or 60 for full/raw/html | [Gmail usage limits](https://developers.google.com/workspace/gmail/api/reference/quota) | **Verified** (resolved false alarm; I had expected 5 units) |
| WAL with NORMAL may roll back committed transactions after power loss | [SQLite pragma](https://www.sqlite.org/pragma.html#pragma_synchronous) | **Verified**. D-07 is correct. |
| ATTACH transactions are not atomic across files in WAL mode | [SQLite ATTACH](https://www.sqlite.org/lang_attach.html) | **Verified**. This is the basis of FPO-01. |
| Calendar client-specified event `id` and `iCalUID` | [events.insert](https://developers.google.com/workspace/calendar/api/v3/reference/events/insert) | The docs say "we cannot guarantee that ID collisions will be detected at event creation time". **Contradicts "Class A" treatment** (FPO-10). |
| iOS increased-memory-limit entitlement | [Apple entitlement](https://developer.apple.com/documentation/bundleresources/entitlements/com.apple.developer.kernel.increased-memory-limit) | **Exists.** Only some device models get it; the docs point to `os_proc_available_memory`. Absent from the plan (FPO-16). |
| Play AI-Generated Content policy | [Play Console Help 13985936](https://support.google.com/googleplay/android-developer/answer/13985936) | "Apps that generate content using AI must contain in-app user reporting or flagging features … to developers without needing to exit the app." **Verified. Absent from the plan** (FPO-05). |
| SIWC terms, effective Nov 4, 2026: token storage must be local | [SIWC terms](https://openai.com/policies/sign-in-with-chatgpt-terms/) | **Verified**: "Any persistent storage … must be local and under the user's control, not in a remote or managed environment." ADR-006's conservative reading is consistent. |
| Koog 1.3.0 release; #2051 still open | GitHub API | **Verified**: release dated 2026-09-24; issue open since 2026-05-20 |
| MCP kotlin-sdk latest is 0.16.0 | GitHub API | **Verified** (2026-10-27) |
| llama.cpp license | GitHub API | **MIT, verified** |
| Library versions: SQLDelight 2.4.1, sqlcipher-android 4.20.0, Ktor 3.6.x, cryptography-kotlin 0.6.0, Room3 3.0.3 | Maven Central and Google Maven metadata | **Verified** (Kotlin 2.5.0-RC and Compose 1.13.0-rc01 also exist; the plan pins the stable 2.4.x and 1.12.x lines) |

I did not verify vendor voice session fields, OpenAI/Gemini/xAI ephemeral-token parameters, LiveKit details, Atlassian or Slack rules, Apple background-GPU entitlement behavior, or Android FGS review practice. They are listed in §9 as remaining uncertainty.

---

## 3. Findings (most severe first)

Each finding gives: severity, verdict (**CONFIRMED** means verified in the corpus or a public source; **PLAUSIBLE** means it needs the named probe), location, failure scenario, evidence, why the current treatment falls short, the smallest change, and a verification oracle.

### FPO-01 (High, CONFIRMED). Node-scoped state has no authoritative store, and per-connection hard caps cannot be enforced atomically

- **Location.**
  - [authority-and-data §2](../../architecture/authority-and-data.md#2-data-model), the Connection, Grant and Budget rows (lines 65–67)
  - [§6](../../architecture/authority-and-data.md#6-budgets-and-reservations), line 233, the "Connection per period … Hard cap only within that process" row
  - [system §3](../../architecture/system.md#3-components-and-module-lifetimes), Journal row (line 109): one writer and a `<project>.lock` per project
  - [trust §5.1](../../security/trust-and-permissions.md#51-at-rest-artifacts): `K_db` per project
  - [conversations-and-memory](../../features/conversations-and-memory.md#memory-modes), Persistent mode ("Personal collection requires separate selection")
  - [registry](../../providers/registry.md#data-discovery-and-ui), the Connection record
- **Failure scenario.**
  1. One phone authority holds projects A and B, both using connection C ("this key ≤ $20 per month").
  2. Two runs reserve against C at the same moment, one in A's database and one in B's.
  3. Either the implementation attaches both databases, which is not atomic in WAL ([SQLite ATTACH](https://www.sqlite.org/lang_attach.html)), so a crash can commit one reservation without the cap update; or it keeps a separate counter with no transaction boundary.
  4. The result is either an overspend or a leaked hold.

  The same gap exists elsewhere:
  - Where profiles, provider connections, device pins, notification rules, consent records and the "personal collection" live.
  - What a transfer moves when it "moves the connection *reference*".
  - Which key class and backup cover those records.
- **Why the current treatment falls short.** The data model is per project. The plan names cross-project entities without saying who owns them, how they are made durable or which transaction covers them. A builder must invent a second store and its consistency rules, and that touches the schema frozen at T-P1-DATA-01 and T-P1-CORE-02 ("Frozen as API 1.0"). [ADR-006](../../decisions/provider-and-context.md#decision) line 9 does limit hard enforcement to "a single authority's ledger or a preallocated slice", and calls cross-authority totals estimates. That is the right principle. But data §6 line 233 still promises a hard cap "within that process" across projects, and neither document says where the slice ledger lives. The two documents disagree, and the mechanism is missing.
- **Smallest change.** Add an ADR-004 addendum and an authority-and-data §2.1 "Node journal":
  - one encrypted SQLite file per node with FULL durability, its own key class, backup and export rules, no lineage, and never transferred;
  - it owns connections (with `holder_node_id`), consents, profiles and profile revisions, device pins (on the host this is `host.meta` or its successor), notification rules and **connection-period allocations**;
  - a per-project reservation draws only from a **preallocated slice** committed in the node journal before the project transaction (ADR-006 already allows "a preallocated slice");
  - the personal collection becomes a project-like lineage shared through `record_share`.
- **Oracle.** New AT-COST-02: two projects on one authority make 1,000 concurrent reservations against one connection cap, with kill -9 and a power cut between the node and project commits. Pass: zero overspend and zero leaked slice after recovery. Add AT-PLACE-03 cases: a transferred connection reference resolves to `needs_credential` on the target, and the source node's journal is unchanged.

### FPO-02 (High, CONFIRMED). `K_presence` public keys are never registered with a host, and the signed decision bytes are undefined

- **Location.**
  - [trust §3](../../security/trust-and-permissions.md#3-identity-pairing-and-revocation), pairing steps 3–4 (lines 50–51): only `device_pubkey(K_dev)` is sent and stored
  - [trust §5.4](../../security/trust-and-permissions.md#54-native-unlock), line 190: host projects are approved by the paired device's `K_presence`
  - [trust §6](../../security/trust-and-permissions.md#6-canonical-approval-and-toctou), "Decision" (line 226)
  - [control plane §5](../../api-specifications/control-plane.md#5-host-http-api), approval decision row (line 119)
- **Failure scenario.**
  1. A host project proposes a Gmail send.
  2. The phone signs the decision with `K_presence`.
  3. `kirad` has no `K_presence` public key for that device. It either rejects every presence approval, so the P2 host path is dead, or the builder accepts a `K_dev` signature, which loses presence for consequential classes. That is the G3 control.

  Separately, the bytes covered by the signature are unspecified (JCS of the decision object, domain separation, `decided_at`). Two implementations could each accept the other's malformed signatures.
- **Smallest change.** Extend `pair.claim` with `presence_pubkey`, a `presence_class` (biometric, device credential or passphrase) and a `K_dev` signature over both. Add optional Android Key Attestation and Apple App Attest evidence, recorded but not required. Device revoke also revokes the presence key. Add a key-rotation intent. Define `sig_input = SHA-256("kira-approval-v1" ‖ JCS(decision without signature))`.
- **Oracle.** Extend AT-SEC-07 and AT-SEC-04. A host rejects:
  - a decision signed by `K_dev` for a presence class;
  - one signed by an unregistered or rotated-out presence key;
  - one whose `presence_method` disagrees with the registered `presence_class`.

  It accepts the registered key.

### FPO-03 (High, CONFIRMED). Presence and role requirements for intents that change authority are undefined

- **Location.**
  - [control plane §4](../../api-specifications/control-plane.md#4-domain-interface-in-process), intent kinds (lines 73–84): `grant.create`, `connection.upsert`, `schedule.upsert` and `transfer.prepare` (line 66) carry no presence proof
  - §5: `DELETE /v1/devices/{nod}` (line 110) and `POST /v1/projects/{prj}/transfer/prepare`
  - [trust §4](../../security/trust-and-permissions.md#4-grants-modes-and-offline-behaviour): standing approval (lines 86–93) and the roles table (lines 22–29, "pair others")
  - [system §9](../../architecture/system.md#9-f-placement-where-work-runs), line 319: "Transfer requires … user presence on the initiating device"
  - pairing step 3: the `role` is chosen by the claiming device
- **Failure scenario.**
  1. A paired phone has no app lock, is unlocked and is picked up, or a UI-process bug fires.
  2. It submits `grant.create` with `mode_ceiling=direct` and a standing-approval recipient allowlist chosen by the actor, or it raises `write` to direct.
  3. Later occurrences dispatch directly with no presence. Only taint would force review.

  The same device could also call `DELETE /v1/devices/{owner_laptop}`, locking the owner out of remote revocation.
- **Why the current treatment falls short.** G3 binds only effect approvals. A standing approval is a pre-approval of future sends, yet the plan treats it as an ordinary intent. A builder must decide the matrix, and the most likely default (any authenticated intent) is unsafe.
- **Smallest change.** Add an **intent authorization matrix** to control plane §4: kind × role (owner or viewer) × presence required × allowed offline × FULL commit. At minimum, `K_presence` is required for:
  - `grant.create` or edit that raises `mode_ceiling` or creates a standing approval;
  - `transfer.prepare`;
  - `devices.revoke` and pairing invitations;
  - credential handoff;
  - `record_share` across projects;
  - plaintext export;
  - key-class downgrade.

  The QR nonce binds the role chosen at the host, and the device cannot assert it.
- **Oracle.** New AT-SEC-15. Each listed intent without a valid presence proof returns `403 presence_required`, with zero state change. A viewer-role device is refused. A `pair.claim` with a role other than the one bound to the QR is refused.

### FPO-04 (High; CONFIRMED gap, PLAUSIBLE feasibility). The egress broker covers only Kotlin HTTP. WebRTC/native media paths bypass it, and the anti-rebinding mechanism is unproven on iOS

- **Location.**
  - [trust §8](../../security/trust-and-permissions.md#8-egress-ssrf-and-injection), lines 264–270: "only HTTP client … resolves DNS itself and connects to the IP it validated"
  - [ADR-005](../../decisions/foundations.md#adr-005-trust-permissions-and-policy) decision 5
  - [ADR-007](../../decisions/voice-and-connectors.md#adr-007-voice-and-media-transport-client-custody-and-optional-sfu), line 29: "connect directly over WebRTC/WebSocket via the Egress Broker"
  - [voice-and-media §6](../../features/voice-and-media.md#6-provider-gates-hybrid-routes--registry-alignment), route V2: `POST /v1/realtime/calls` WebRTC
  - [system §6](../../architecture/system.md#6-recommended-stack): Ktor Darwin on iOS
- **Failure scenario.**
  - The SDP exchange goes through the broker. ICE then gathers candidates and opens STUN/TURN/SRTP UDP flows to addresses the provider returns, outside the broker's allowlist, its private-range denial and its audit. A changed or hostile ICE candidate (for example a private IP) produces unbrokered egress.
  - On iOS, URLSession, which Ktor Darwin wraps, exposes no per-request resolver hook. Connecting to a pre-validated IP literal loses SNI and hostname validation unless a custom Network.framework stack is used. So "connects to the IP it validated" may not be achievable with the chosen engine.
- **Why the current treatment falls short.** AT-EGRESS-01 would *detect* a leak but cannot prevent one. No P0 task probes resolver control or media egress, and ADR-007 calls the WebRTC path brokered.
- **Smallest change.**
  1. In trust §8, add a **media egress class**: ICE policy `relay`, or candidate filtering against a per-session host/IP allowlist derived from the provider's declared media endpoints, with private ranges denied and every candidate pair logged. Otherwise WebSocket-only S2S in P2, with WebRTC deferred until a probe passes.
  2. Add **T-P0-SEC-05** "Resolver control and media egress": Ktor Darwin, Network.framework and OkHttp resolver pinning, plus a WebRTC candidate-filter probe. Default: on iOS, validate the peer address after connect and abort if it is in a private range, accepting the time-of-check gap as a documented residual. Fallback: a Network.framework-based engine.
- **Oracle.** AT-SEC-06 runs on an iOS release build (DNS rebinding to `127.0.0.1` blocked). A new AT-SEC-16 plants an ICE candidate for a private IP and an off-allowlist host in an S2S session; zero packets reach either, as captured on the controlled AP.

### FPO-05 (High, CONFIRMED). Store-policy and privacy compliance duties are absent, and one conflicts with "no publisher service"

- **Location.**
  - [platforms/support-matrix §7](../../platforms/support-matrix.md#7-launch-associations-permissions--storedistribution-implications)
  - [release plan](../../roadmap/release-plan.md)
  - [trust §7](../../security/trust-and-permissions.md#7-audit-telemetry-and-notifications): "No mandatory telemetry"
  - [system §1](../../architecture/system.md#1-baseline-in-one-paragraph): "No Kira-operated account, relay, store, scheduler, telemetry"

  A grep of the corpus for "Data safety", "privacy manifest", "PrivacyInfo", "export compliance", "AI-generated content" and "content reporting" found nothing.
- **Failure scenario.** The Android P1 build is submitted with local or BYO generative inference. Play policy requires an in-app way to report offensive AI output *to the developer* ([Play policy](https://support.google.com/googleplay/android-developer/answer/13985936)). A report channel is a destination run by the publisher, which the baseline excludes and AT-EGRESS-01 would flag. Also missing:
  - Apple privacy manifest and App Privacy labels;
  - the Play Data safety form;
  - encryption export classification (SQLCipher/AES/TLS; `ITSAppUsesNonExemptEncryption`);
  - Apple and Play disclosure of third-party AI processors.

  Submission is blocked, or the team adds a telemetry-like endpoint ad hoc.
- **Smallest change.**
  - Decide the report channel. Recommended: a user-initiated, previewed, redacted report sent via the OS share sheet or a mail intent to a published address, plus an optional consented HTTPS intake that is a disclosed egress destination and never automatic. This keeps zero sockets until the user acts.
  - Add **T-P1-NEON-04 "Store compliance pack"**: privacy manifest and labels, Data safety, export classification, AI-content reporting, third-party AI disclosure. Make it a prerequisite of T-P1-MVP-01 store builds.
- **Oracle.** A pre-submission checklist with an artifact per store. AT-EGRESS-01 shows zero sockets until the user submits a report. A canary scan of the report payload finds only content the user previewed.

### FPO-06 (High, decision; CONFIRMED gap). Kira's own license, publisher identity and distribution model are undecided, though several gates depend on them

- **Location.** Not present anywhere. The decisions that depend on it are:
  - ADR-006 SIWC eligibility ("open-source projects, personal projects running locally and selected private apps");
  - ADR-007 GPL exclusion "to preserve clean app store and commercial licensing" (line 75);
  - ADR-008 and service-profiles: the Claude Agent SDK is not bundled;
  - system §7.2: push requires the publisher's APNs/FCM identity;
  - Gmail CASA "attaches to the OAuth client the publisher registers" ([Opus review](opus.md#6-review-of-neons-phase-ab-findings)).
- **Failure scenario.** If Kira ships as OSS, the following change:
  - SIWC eligibility changes;
  - GPL components may become acceptable outside store builds;
  - users can **self-build with their own Apple Team ID and FCM project**, giving a push path for optional hosting that is fully user-controlled and that system §7.2 currently calls impossible;
  - F-Droid or reproducible-build distribution becomes possible.

  If it ships proprietary, the opposite holds. Builders and reviewers are currently guessing.
- **Smallest change.** Add **ADR-009 "Distribution, licensing and publisher role"**: the app's license, accepted contributions, store versus side-load versus self-build channels, the publisher's operated surfaces (expected: none, or only the FPO-05 report intake), and whether self-built clients may configure their own push sender. Re-point ADR-006/007/008 and T-P0-SCOPE-02 to it.
- **Oracle.** ADR-009 exists. The SIWC registration, the GPL CI gate (T-P2-NEON-02) and the push-scope note (T-P0-SCOPE-02) each cite it, and T-P0-SCOPE-02 records the self-build push verdict.

### FPO-07 (High, CONFIRMED). A superseded old lineage is not contained, and the AT-PLACE-05 oracle depends on a missing step

- **Location.**
  - [authority-and-data §8](../../architecture/authority-and-data.md#8-backup-export-and-clone-safe-restore): "Two lineages for one project" (line 290) and checklist items (b) and (c)
  - §5 item 3: leases are not cross-node fences
  - [system §9](../../architecture/system.md#9-f-placement-where-work-runs), AT-PLACE-05
  - [ADR-001](../../decisions/foundations.md#adr-001-placement-and-project-authority)
- **Failure scenario.**
  1. The user believes the host is dead, restores to new hardware as L′, promotes it, and confirms connection (c) without rotating a write credential, or forgets to rotate one.
  2. The old host comes back. It is still `active` on L with its schedules and refresh tokens.
  3. Paired devices mark L `superseded` and ignore its events, but nothing tells the old host to stop. It runs the nightly send. L′ also runs it. Two sends result.

  AT-PLACE-05 says the restored lineage's schedules stay disabled, but the duplicate comes from L.
- **Why the current treatment falls short.** The premise that only issuer rotation fences a lost node is correct. But the common case, where the old node comes back and talks to a paired device, has a cheap mitigation that the plan does not define, and the oracle cannot pass without the rotation step.
- **Smallest change.**
  - Define `lineage.supersede{project_id, superseded_lineage, successor_lineage, signed_by K_presence}`. Any paired owner device delivers it whenever it meets a node holding the superseded lineage.
  - On receipt, the node moves L to `recovery`, disables schedules and write connections, and journals the notice.
  - `kirad` on start, and any authority after more than N hours offline, asks its reachable paired devices for supersede notices before firing timers.
  - Rewrite AT-PLACE-05 into (a) the rotation-confirmed case, with zero sends from L, and (b) the no-rotation case, where L self-quarantines on first contact. The isolated-node residual is disclosed.
- **Oracle.** The revised AT-PLACE-05 (a) and (b), and AT-CORE-FAULT-02 "resume an old owner". Zero duplicate sends once the old node contacts any paired device. The UI discloses the residual for an old node that never reconnects.

### FPO-08 (Medium, CONFIRMED). Restore after losing a standalone device has no tombstone source, so the whole corpus is quarantined with no bulk decision

- **Location.**
  - [authority-and-data §8](../../architecture/authority-and-data.md#8-backup-export-and-clone-safe-restore), restore step 7 (line 280)
  - catalog R-DATA-01 ("without resurrecting deletions", [F-DATA §14](../../architecture/authority-and-data.md#14-f-data-and-f-sync-specification-summary))
  - T-P1-PROD-05 ("Unverifiable tombstone manifests leave affected retrieval disabled")
- **Failure scenario.** In Profile S (phone only), the phone is lost and the user restores last week's backup on a new phone. No paired node exists, so every record older than the backup becomes "deletion state unverified" and drops out of retrieval. The assistant's memory is effectively empty until the user reviews the records one by one, and no bulk action is specified.
- **Smallest change.** Decide and record:
  - a presence-signed bulk attestation: "accept deletion state as of backup time T", where records deleted after T may reappear and the UI says so;
  - optionally, a small separate **tombstone-manifest export** written more often than full backups to the user-chosen backup location;
  - an R-DATA-01 limit statement for standalone loss.
- **Oracle.** New AT-DATA-09: a standalone restore with no peers. Retrieval is blocked until attestation. After attestation, retrieval resumes and the UI lists the window of possible resurrection. With a newer manifest export, records deleted after T stay tombstoned.

### FPO-09 (Medium, CONFIRMED). Event-driven automations have no trigger identity or dedupe, so a full resync can fire them again

- **Location.**
  - [device-and-proactivity §5.1](../../features/device-and-proactivity.md#51-three-proactive-trigger-classes), trigger class 3
  - §4.2: the heading promises "Proactive Triggers" but defines only `CompanionGrant` and `CompanionExecutionLease`
  - [authority-and-data §10](../../architecture/authority-and-data.md#10-recurrence-timezones-and-occurrence-identity): deterministic IDs exist for schedules only
  - §5.3 and §8: cursors move to `needs_full_resync` on transfer or restore
- **Failure scenario.** A rule says "when a GitHub PR is assigned to me, draft a triage comment". After restore, a `410` or a lost cursor triggers a full resync, and every open PR looks new. Without a deterministic trigger-occurrence ID, dozens of jobs are admitted and paid inference runs for each.
- **Smallest change.** Add a `Trigger` entity (rule, `rule_rev`, `connection_id`, filter, `missed_policy`, budget) and `trigger_occurrence_id = UUIDv8(H("kira-trg" ‖ trigger_id ‖ rule_rev ‖ connection_id ‖ provider_item_id ‖ item_version))` with a unique index, like occurrences. A full resync marks items as baseline, not new, unless the user asks for backfill.
- **Oracle.** New AT-PROACT-03: run a full resync after restore and transfer. Zero new trigger admissions for items already seen. A duplicate webhook delivery and a delta pull of the same item admit once.

### FPO-10 (Medium, CONFIRMED). `natural_key` idempotency and "Class A retries safely" have no defined semantics, and Calendar is overstated

- **Location.**
  - [control plane §7.1](../../api-specifications/control-plane.md#71-manifest-fields), `idempotency` (line 199): `natural_key{fields}`
  - [authority-and-data §4.2](../../architecture/authority-and-data.md#42-effect-and-approval): only `provider_key` retries are defined
  - [connector-system AT-CONNECT-03](../../integrations/connector-system.md#8-acceptance-harness-at-connect-) (line 140): "Class A retries safely with same key"
  - [service-profiles §2.2](../../integrations/service-profiles.md#22-google-calendar-api) (line 41): Calendar "Class A (`natural_key`)"
  - [ADR-008](../../decisions/voice-and-connectors.md#adr-008-connector-deployment-public-ingress-and-mcpacp-boundaries) decision 2.4: "`authoritative_key` lookup (e.g., Calendar `iCalUID` …)"
- **Failure scenario.** A builder reads "Class A retries safely" and re-sends `events.insert` with the same ID after a timeout. [Google states](https://developers.google.com/workspace/calendar/api/v3/reference/events/insert) that ID collisions may not be detected at creation, and recurring instances share `iCalUID`. Result: a duplicate external invite, which is a `send`. Using a negative `events.list` lookup as `authoritative_key` to prove absence is unsafe under that eventual consistency.
- **Smallest change.**
  - Define `natural_key` in §4.2 as *reconcile-only*: it may confirm and never proves absence.
  - Allow retry only for `provider_key` where the provider documents rejection of duplicates.
  - Reclassify Calendar as `heuristic_query` on `extendedProperties.private.kira_effect_id`.
  - Replace the connector "Class A/B/C" taxonomy with the canonical enums, and reword AT-CONNECT-03.
- **Oracle.** The revised AT-CONNECT-03 fixture adds a creation-visibility delay. Zero automatic resends. A miss stays `outcome_unknown`. Calendar confirmation happens only on an exact private-property match.

### FPO-11 (Medium, CONFIRMED). The CEO binds reservation and cost fields, which conflicts with reservations made at retry and dispatch time

- **Location.**
  - [trust §6](../../security/trust-and-permissions.md#6-canonical-approval-and-toctou), CEO fields `cost_estimate` and `reservation_id` (line 206)
  - [authority-and-data §6](../../architecture/authority-and-data.md#6-budgets-and-reservations) (line 239): "A retry or fallback is a new reservation"
  - §9: TX5 "Journal `dispatch_started`, idempotency key, and reservation"
  - §4.2: a not-sent re-dispatch uses the original authorization
- **Failure scenario.** A not-sent re-dispatch takes a new reservation, as §6 requires. The CEO digest then changes, TX5's digest equality fails, and the "same immutable effect" retry rule cannot be met. Alternatively a builder drops the reservation from the CEO without saying so. TX3 also has to create a reservation before approval, which §9 does not say.
- **Smallest change.** Keep `cost_ceiling` (the approved maximum) in the CEO. Move `reservation_id` out of the digest into the dispatch-attempt row. State that the reservation is created in TX5 and must not exceed `cost_ceiling`.
- **Oracle.** AT-SEC-03 variant: a not-sent re-dispatch with a new reservation under the ceiling succeeds; one above the ceiling is blocked with `budget_exceeds_approved`.

### FPO-12 (Medium, CONFIRMED). Safety-critical constants are unset or only implicitly coupled

- **Location.**
  - `drain_deadline`: [authority-and-data §5.3](../../architecture/authority-and-data.md#53-planned-transfer), line 199, undefined
  - default approval `expires_at`: CEO field only, no default
  - permit TTL of 30 s or less: control plane §7.4
  - companion lease default 60 s and kill grace 5 s: device §4.2.2
  - offline-signed approval validity: trust §4
- **Failure scenario.** If `drain_deadline` is shorter than the permit TTL, the old authority relinquishes while a holder may still validly send for epoch E. The send is honestly marked `outcome_unknown`, so there is no duplicate, but more unknowns than necessary result. With no default approval TTL, builders pick "no expiry". Notifications and offline-signed approvals then stay actionable indefinitely, against the expired-send rules.
- **Smallest change.** Add a "contract constants" table to control plane §2 with defaults and invariants:
  - `drain_deadline ≥ max_permit_ttl + clock margin`;
  - default approval TTL per op class (for example `send` 24 h and occurrence-bound by `valid_until`);
  - a maximum age for an offline-signed decision.
- **Oracle.** A doc lint confirms each constant has one definition. AT-PLACE-03 is parameterized with an outstanding permit at drain start, and its unknown count is zero when the holder answers within its TTL.

### FPO-13 (Medium, CONFIRMED). `K_auth(lineage)` custody across transfer is undefined

- **Location.**
  - [trust §3](../../security/trust-and-permissions.md#3-identity-pairing-and-revocation), line 40
  - [control plane §7.4](../../api-specifications/control-plane.md#74-remote-holder-dispatch-permit), lines 245 and 250: permits are signed with `K_auth(lineage)` and holders pin it
  - Lineage `authority_pubkey` ([§2](../../architecture/authority-and-data.md#2-data-model)): one key per lineage
- **Failure scenario.** The project moves from phone to host within the same lineage. Either the private signing key is exported, which contradicts the hardware-backed and "credentials never move" posture, or the host mints a new key that holders have not pinned, so permits are rejected. The relinquished node also keeps the ability to sign valid permits for that lineage.
- **Smallest change.** Use `K_auth(lineage, epoch)`. The relinquish record, signed by epoch E's key, certifies epoch E+1's public key, forming a chain from the lineage root. Holders accept permits only from the current epoch key, and an epoch change invalidates older keys.
- **Oracle.** AT-SEC-04 extension: a permit signed by a relinquished epoch key is rejected. After transfer, holders accept the new epoch key without re-pairing.

### FPO-14 (Medium, CONFIRMED). Edge documents contradict canonical contracts, and two acceptance oracles for the same case cannot both pass

| Topic | Canonical (data or control plane) | Contradicting statement |
| --- | --- | --- |
| Watch states | `active, teardown_pending, torn_down, orphaned, invalid` ([data §2](../../architecture/authority-and-data.md#2-data-model)) | `active, renewing, teardown_pending, quarantined, stopped` ([ADR-008](../../decisions/voice-and-connectors.md#adr-008-connector-deployment-public-ingress-and-mcpacp-boundaries) line 115). AT-CONNECT-05 expects `quarantined`. |
| Cursors on transfer | `needs_verify` ([data §5.3](../../architecture/authority-and-data.md#53-planned-transfer)) | ADR-008 and T-P2-NEON-08: transfer gives `quarantined` + `needs_full_resync` |
| Locked-host ingress | Listener **does not start** ([control plane §5.1](../../api-specifications/control-plane.md#51-host-states-and-listeners)) | AT-CONNECT-05 and T-P2-NEON-08: "returns `503`" |
| Host status path | `GET /v1/host` | AT-HOST-01: `/v1/host/status` |
| Unlock channel | Local console only ([trust §5.2](../../security/trust-and-permissions.md#52-key-hierarchy-and-key-classes)) | AT-HOST-01 and T-P0-NEON-02: "console/SSH" |
| Permit transport and binding | Holder-initiated `POST /v1/holder/permit-challenges` with session and challenge ([§5](../../api-specifications/control-plane.md#5-host-http-api)) | [connector-system §3](../../integrations/connector-system.md#3-architecture-effect-spi-reconciliation--data-model) item 4: "`GET /v1/holder/permits`", with no challenge or session in the binding |

- **Failure scenario.** A test author implements AT-DATA-08 and AT-CONNECT-05 from their own text. One of them fails by construction. A connector team builds the wrong permit poller.
- **Smallest change.** Rewrite the edge rows to the canonical names. State "SSH counts as console" or remove it explicitly. Add a CI doc lint that checks enum values against control plane §3.
- **Oracle.** A grep for non-canonical state names in `docs/` (excluding research and reviews) returns zero. AT-CONNECT-05 and AT-DATA-08 share one pass condition.

### FPO-15 (Medium, CONFIRMED). The companion's containment of coding agents is overstated

- **Location.**
  - [device-and-proactivity §4.1–4.3](../../features/device-and-proactivity.md#41-companion-authority-lease--coding-agent-architecture)
  - `child_process_group_id: POSIX PGID/cgroup (macOS/Linux)` (line 145)
  - [ADR-008](../../decisions/voice-and-connectors.md#adr-008-connector-deployment-public-ingress-and-mcpacp-boundaries) decision 5
  - [Opus review §7.9](opus.md#79-remaining-risks-for-sol) item 5, still open
- **Failure scenario.** User-installed Codex, Claude Code or OpenCode:
  - send workspace content to their own model providers with their own credentials, outside the egress broker, outside G2 and outside AT-SEC-01;
  - may run in auto-approve modes that never call `session/request_permission`;
  - can `setsid` or double-fork out of a PGID kill. macOS has no cgroups.

  AT-DEVICE-02's "zero post-revoke writes" then depends on the agent's cooperation.
- **Smallest change.**
  - Declare each ACP agent a **separately disclosed processor and egress boundary**, shown at grant time.
  - Require and verify an ask-before-action or sandboxed mode where the agent exposes one, and refuse a READ_WRITE grant otherwise.
  - Track the process tree instead of the PGID alone: Linux cgroup v2; macOS process-tree tracking plus the agent's own sandbox where it has one; Windows Job Objects with kill-on-close.
  - State the residual plainly.
- **Oracle.** AT-DEVICE-02 adds a child that runs `setsid` plus a double fork and must be gone within 5 s. New AT-DEVICE-05: the grant UI names the agent's network destinations, and the egress harness labels agent sockets as outside Kira's broker.

### FPO-16 (Medium, PLAUSIBLE). Native and model maturity on iOS is under-specified: memory entitlement, co-residency, duplicate ggml symbols, and no named local TTS phonemizer

- **Location.**
  - [system §4](../../architecture/system.md#4-device-tiers-and-local-inference) T1/T2
  - [T-P0-PLAT-01](../../implementation-tasks/foundation.md#p0-proof-gates-full-probes-not-executed)
  - [ADR-007](../../decisions/voice-and-connectors.md#adr-007-voice-and-media-transport-client-custody-and-optional-sfu) line 26: "Kokoro-82M (Apache-2.0 with non-GPL phonemizer)"
  - [research/voice §1.3](../../research/voice.md#13-local--on-device-voice-components-privacy--offline-fallback): Kokoro needs about 1–2 GB of RAM and misaki falls back to GPL espeak-ng for out-of-dictionary and non-English text; whisper.cpp on mobile is limited to tiny/base and works on 30 s batch windows
- **Failure scenario.**
  - A 2–3 GB T2 model on a 6–8 GB iPhone hits the default app memory limit unless the [increased-memory-limit entitlement](https://developer.apple.com/documentation/bundleresources/entitlements/com.apple.developer.kernel.increased-memory-limit) is present. That entitlement is granted only on some models.
  - Strict-local voice keeps llama.cpp, whisper.cpp and Kokoro resident together.
  - Linking whisper.cpp and llama.cpp separately can duplicate ggml symbols.
  - No non-GPL phonemizer is named, and Arabic, a stated product language, has no strict-local TTS.
- **Smallest change.**
  - T-P0-PLAT-01 adds cells with and without the entitlement, `os_proc_available_memory` gating, and a co-residency cell.
  - T-P2-NEON-02 adds a single shared ggml build and names the phonemizer, or declares strict-local TTS English-only or desktop-only, with OS TTS labeled OS-attested.
  - Record the language coverage of strict-local voice in R-VOICE-01.
- **Oracle.** On each Tier A reference device, the P0 tier table lists the entitlement state, and a combined LLM + STT + TTS run has zero jetsam kills in 20 runs. The license CI scan finds no GPL symbols in the default build.

### FPO-17 (Medium, CONFIRMED). Cross-device access to projects owned by a phone has no transport

- **Location.**
  - [system §5](../../architecture/system.md#5-deployment-profiles): Profile MD diagram (lines 159–163) shows `phone -. "read cache + intents" .- laptop`
  - ADR-002 decision 4: no HTTP server on phones
  - vision P3 "cross-device operation"
  - catalog discovery row "Voice handoff between phone and desktop"
- **Failure scenario.** A laptop user wants to view a project whose authority is the phone. The phone runs no server and no relay exists, so the dotted edge cannot be built. The builder must invent a peer-to-peer listener on the phone, which ADR-002 rules out, or a relay through the host.
- **Smallest change.** Decide one of the following and record it in ADR-001 or ADR-002:
  - (a) projects owned by a phone are single-device, and multi-device use requires a move to `kirad`;
  - (b) the phone keeps an outbound holder-style session to `kirad`, and the host acts as a rendezvous relaying intents and events for phone-owned projects without becoming the authority.

  Remove the dotted edge or label it.
- **Oracle.** New AT-PLACE-08 for the chosen option: a laptop reads a phone-owned project only through the declared path, and with the host down the laptop shows "unavailable" without exposing stale approval controls.

### FPO-18 (Low, CONFIRMED). SLOs and task prerequisites are misaligned

- [System §9](../../architecture/system.md#9-f-placement-where-work-runs) (lines 325–329) says host schedule lateness, event propagation and "a 1 GB transfer ≤ 5 min" are "all measured in T-P2-HOST-03". Transfer is T-P2-HOST-04, which depends on HOST-03. Schedule lateness needs T-P2-DATA-06, which is not a prerequisite of HOST-03. No AT carries a lateness or transfer-time oracle.
- The foundation mermaid has `SC4 --> H`, but the DAG gives HOST-01 no T-P0-SCOPE-04 edge.
- T-P2-HOST-01 (key custody options) lacks T-P0-NEON-02 (the headless key-custody probe).
- **Change.** Add **T-P2-HOST-05 "Host SLO measurement"** with prerequisites HOST-04 and DATA-06, and new AT-PERF-HOST-01. Add the two DAG edges, or remove them from the mermaid.
- **Oracle.** The DAG lint still shows no cycles. Each numeric SLO in system §9 maps to exactly one AT.

### FPO-19 (Low, CONFIRMED). Local journal-internal effects use the external dispatch path

- **Location.** [conversations-and-memory](../../features/conversations-and-memory.md#acceptance-and-implementation-gates), "Bundled P1 tool" (line 50).
- **Problem.** "Save note" routes through "the same canonical approval and effect path". A crash between TX5 and TX6 would mark a *local* note `outcome_unknown`, which is meaningless, because the authority's own database is the effect target.
- **Change.** Add a `local_effect` class whose TX5 commits the record write and `confirmed{provider_receipt=local}` in one FULL transaction.
- **Oracle.** Add kill -9 at TX5 to AT-LOCAL-NOTE-01. Result: zero `outcome_unknown` and exactly one record.

### FPO-20 (Low, CONFIRMED). R-AUDIT-01 has no audit acceptance oracle

- T-P1-SEC-05 lists its tests as "–".
- The traceability row cites AT-SEC-01, AT-SEC-02 and AT-COST-01, none of which exercise audit browse or export.
- **Change.** Add AT-AUDIT-01: browse, export with each redaction choice, an erased-record tombstone, and a 100k-event query in 500 ms or less (trust §10).

### FPO-21 (Low, CONFIRMED). Document drift

- Foundation P1 exit (line 93) includes AT-API-06 (voice, P2) and AT-SEC-10 (a scheduled job, but recurrence is P2). It omits AT-LOCAL-NOTE-01, which is the P1 actionable floor.
- Trust line 3 says "The catalog lists Sol as the owner"; the catalog lists Opus.
- The notification flow says "authenticates the current account" in a product with no accounts.
- [research/platforms §3](../../research/platforms.md#3-external-messaging-fallback-telegram-as-cross-os-notification--approval-channel) still titles Telegram an "Approval Channel", and research/voice §2.1 keeps keys "inside Kira's Hosted Service". Neither is marked superseded by trust §7 and ADR-007.
- Control plane §2 lacks ID prefixes for dispatch, watch, permit, lease and session; the device spec invents `les_`.
- **Change.** Fix in place, and add "superseded by" banners to the research sections.

### FPO-22 (Low, decision). The trust class of user-reviewed dictation is undefined

- **Location.** [voice-and-media](../../features/voice-and-media.md#1-goal-user-stories--scope): "Voice transcripts carry a sticky `taint_labels[]` entry". VM-1(a): PTT produces a "text turn".
- **Effect.** Every voice-dictated request taints the run, so every write, including Save note, needs presence. That is safe but may hit the ADR-005 usability falsifier, for which no task or AT is named.
- **Decision.** Should push-to-talk text that the user reviewed and submitted as an edited draft count as `trust=user`, while live duplex transcripts stay untrusted?
- **Oracle.** Add a named usability study task (Astra) for the ADR-005 falsifier, comparing read-then-draft completion with and without that rule.

---

## 4. End-to-end failure walks against the actual contracts

| # | Path (contrasting boundary) | Walk through the contracts | Result |
| --- | --- | --- | --- |
| E1 | **The host runs a nightly send under a standing approval. The phone holds the Gmail credential and is locked.** | TX1 admits the occurrence. Canonicalization needs a contacts read (resolution read) on the holder, and the holder is offline, so the effect is `blocked(cannot_canonicalize{credential_locked})`. If the user hands the credential off to the host (T-P2-SEC-07), dispatch runs locally on the host and needs no permit. If it stays on the phone, `holder_permit_unproven` applies until AT-API-08. Taint from reading the source mail forces review, so the phone must sign, and the **host cannot verify `K_presence`**. Creating the standing approval itself needed no presence. | **Breaks** at FPO-02 and FPO-03. Otherwise holds, and the waits are named. |
| E2 | **Power cut on the old authority during transfer, with a remote-holder permit outstanding** | Drain expires `awaiting_approval` and waits up to `drain_deadline`. The permit (30 s or less, holder monotonic deadline) is either answered with a durable `not_sent` or reported as sent, or it becomes `outcome_unknown` at the deadline. Relinquish is written FULL with the flush gate before it is sent, and B activates from the persisted relinquish after a crash. AT-PLACE-07 holds at each cut point. The permit names epoch E, and B's new permits need a key holders accept. | **Holds for duplicates.** Weak at FPO-12 (`drain_deadline` unset relative to TTL) and **FPO-13** (no defined epoch signing key for B). |
| E3 | **A standalone phone is lost. The user restores to a new phone. The old phone is later found and powered on.** | Restore creates L′ in `recovery`. Credentials are excluded, approvals are void, watches become `invalid` and cursors `needs_full_resync`. No peer has a tombstone manifest, so **all records are unverified** (FPO-08). The old phone is still `active` on L with refresh tokens and opportunistic schedules. Nothing tells it L is superseded (FPO-07). Google refresh-token revocation by the user is the only fence. SIWC tokens stay on the originating installation and are correctly not restored. | **Holds only with issuer rotation.** Containment and usability gaps: FPO-07 and FPO-08. |
| E4 | **A GitHub event automation on the host, followed by a restore and a later webhook storm** | Ingress verifies the signature, enqueues a tainted wake hint and runs a delta pull. The restore marks the cursor `needs_full_resync`. The full resync re-surfaces every open PR. There is **no trigger-occurrence ID**, so each PR admits a job. Drafted replies are tainted and go to review, so there is no unauthorized send, but paid inference fans out. The budget cap bounds spend only per project. | **Breaks** at FPO-09. Cost is bounded by FPO-01 only after its fix. |
| E5 | **Live S2S over WebRTC, barge-in during a tool call, then the network drops and reconnects** | `voice.turn_commit` raises `turn_generation`. The late tool call gets `denied(stale_turn)` (AT-API-06). Reconnect opens a new media connection with no re-admission. Deterministic `intent_id` from `(session, turn, provider_call_id)` dedupes replays. The transcript is tainted, so a send needs `K_presence` on screen. **Media egress ran over ICE/UDP outside the broker** (FPO-04). | **Control path holds.** The egress guarantee breaks (FPO-04). |
| E6 | **Two projects on one host share one API key with a monthly cap. Parallel branches run, and one response is lost.** | Per-project TX2 reservations each "fit" their own project view. The lost response leaves the charge `uncertain` and held. A retry is a new reservation. The connection-level cap has **no atomic home** (FPO-01). The CEO digest conflicts with the retry reservation (FPO-11). | **Breaks** at FPO-01 and FPO-11. |
| E7 | **Rotating refresh token: 10 concurrent dispatches, a crash between the issuer response and the vault write, and a revoke plus re-auth before TX5** | Single-flight `auth_prepare` with the new token flushed before use. The crash gives `needs_credential` with no loop. The `auth_generation` bump means TX5 refuses the stale credential (AT-API-07). | **Holds.** |

---

## 5. Architectural trade-offs: executable test and chosen fallback

| Trade-off | Future executable test | Fallback chosen in advance? | Assessment |
| --- | --- | --- | --- |
| KMP core vs Rust core | T-P0-PLAT-02, with T-P0-PLAT-02b spike | Comparison only, no preselected winner | Acceptable. Add a decision rule (for example "switch if 2 or more gates fail"). |
| Compose MP vs native surfaces | T-P0-PLAT-04 | Yes, native per surface | Good |
| llama.cpp vs LiteRT-LM | T-P0-PLAT-01 (30% rule) | Yes | Good. Add iOS memory cells (FPO-16). |
| FULL vs NORMAL; flush gate | T-P0-DATA-02, AT-DATA-07 | Yes: effects disabled on the target | Good. Phone power cuts rely on the "closest documented equivalent", which the oracle should record. |
| SQLCipher vs SQLite3MC; SQLDelight vs Room 3 | T-P0-SEC-01, T-P0-DATA-01 | Yes | Good |
| Koog adapter vs direct | T-P0-RT-01 | Yes, direct-only | Good |
| mTLS vs RFC 9421 vs Noise | T-P0-SEC-04 | Yes | Good |
| Broker DNS pinning and SSRF on iOS | **None** | **No** | Gap. Add T-P0-SEC-05 (FPO-04). |
| WebRTC vs WebSocket S2S | T-P2-NEON-03 measures latency only | No egress fallback | Gap (FPO-04) |
| Single authority vs multi-master | AT-CORE-FAULT-02, AT-PLACE-07 | Falsifier only; no fallback beyond "field research" | Acceptable for a pass/fail invariant |
| Taint-forced review vs usability | "Measured in Astra's UX tests", with no task or AT | No | Gap (FPO-22) |
| Cascaded vs S2S default | T-P2-NEON-03 thresholds | Yes, flip the default | Good |
| Polling vs webhooks | T-P0-SCOPE-04 (50% headroom) | Yes | Good |
| Remote-holder permit | T-P2-EFF-06, AT-API-08 | Yes, handoff or re-auth | Good |
| Node-scoped store | **Absent** | **No** | Gap (FPO-01) |
| SQLite host vs Postgres or durable engine | Measured triggers in T-P0-DATA-02 | Yes, offline migration | Good |

---

## 6. Hard requirements

**Local standalone.** Holds on paper:

- creating a project needs no network, account, OAuth or host (PL-2);
- a T0 device keeps the non-generative floor;
- assets can be imported offline with a digest check;
- AT-PLACE-01 requires zero sockets.

Caveats:

- The store build's AI-reporting duty (FPO-05) must not add an automatic socket.
- Assets download only from upstream hosts. Gated model repositories may require the user to sign in with the asset host. That is acceptable because file import exists, but the asset catalog (T-P0-SCOPE-03) should prefer ungated, redistributable assets.
- Standalone restore after loss is weaker than R-DATA-01 implies (FPO-08).

**Optional user-controlled hosting.** Holds:

- `kirad` is optional, has no publisher dependency and supports LAN or VPN, a user proxy or a user tunnel;
- webhooks are optional on a separate listener;
- a locked host serves only status.

Consciously deferred and correctly disclosed, not defects:

- no push for host projects, so approvals and alerts for host projects reach the phone only when it is foreground or opportunistically woken;
- self-hosted SIWC is excluded under the verified terms;
- remote unlock is excluded.

Self-built clients with the user's own push sender become a possible fully user-controlled push path, depending on FPO-06.

---

## 7. Original feature surface vs catalog and master plan

The mission scope is: configurable agents, providers and models, conversations and live voice, integrations, permissioned device actions, delegated jobs, approvals, automation, notifications and memory, with local execution, user-owned infrastructure and keys, and an optional service.

| Mission item | Catalog and phase | Coverage verdict |
| --- | --- | --- |
| Configurable agents and profiles | R-AGENT-01 (P1) | Covered. Where profiles live is FPO-01. |
| Providers and models, multiple accounts | R-PROVIDER-01/02 (P0–P1) | Covered |
| Conversations, attachments | R-CHAT-01 (P1), R-CHAT-02 (P2) | Covered. Office documents have no named local parser (minor). |
| Live voice | R-VOICE-01 (P2) | Covered. Local TTS language scope is FPO-16. |
| Integrations | R-CONNECT-01 (P2), R-CONNECT-02 (P3) | Covered, with compliance gating |
| Permissioned device actions | R-DEVICE-01 (P3); exclusions R-DEVICE-02 | Covered. Containment is overstated (FPO-15). |
| Delegated jobs, multi-agent | R-AGENT-02 (P3), R-JOBS-01/02 | Covered |
| Approvals | R-TOOLS-01 (P1) | Covered for effects. Intents that change authority are FPO-03. |
| **Automation** | R-JOBS-01 recurrence (P2); event triggers only in the device spec §5 | **Partial.** No requirement ID or identity contract for event-triggered rules (FPO-09). Recommend adding R-JOBS-04 "event-triggered automations". |
| Notifications | R-NOTIFY-01/02 | Covered. Push is deferred, by design. |
| Memory | R-MEMORY-01/02 (P1) | Covered. The personal collection's owner is FPO-01. |
| Cross-device use | R-DATA-02 (P3) | **Partial.** No transport for phone-owned projects (FPO-17). |
| A2A, discovery | R-AGENT-03, R-DISCOVERY-01 (P4) | Future-looking, appropriately deferred |

---

## 8. Resolved false alarms and claims I confirmed

- Gmail May 2026 quota costs (20/60), D-07's SQLite durability reasoning, the SIWC local-storage term, the Koog 1.3.0 and #2051 status, the kotlin-sdk 0.16.0 cap, the llama.cpp MIT license and the core library versions. All verified (§2.3).
- The integrity claims in planning-status: 44 files, 0 broken links or anchors, 89 tasks with 191 edges and no cycles, no prerequisite from a later phase, 29 requirements and 83 ATs. All reproduced.
- **Suspected duplicate send from a transfer racing a remote permit** (E2): ruled out. The permit binds the epoch, the holder enforces a monotonic deadline, and drain converts silence to `outcome_unknown`, so B never re-dispatches. What remains is FPO-12/13 hygiene.
- **Suspected stale-turn admission after voice reconnect**: ruled out by `turn_generation`, the deterministic `intent_id` and "reconnect is a new media connection".
- **Suspected re-entrant rotating-refresh hazard**: ruled out by single-flight refresh, flush-before-use and `auth_generation` at TX5 (E7).
- My regex flags for "undefined" AT and task IDs: tooling artifacts, all defined (§2.2).
- Earlier traceability and Gmail `Message-ID` drift (Neon §7.3): fixed in the live corpus.

---

## 9. Consciously deferred features and unexecuted proof gates (not defects)

- No remote push in the baseline. UnifiedPush is P3 and the publisher relay is P4.
- No multi-master sync. Read replicas and delegated leases are P3, and the executor's journal for a delegated lease is still to be specified within T-P3-SYNC-02.
- Gmail restricted scopes are gated on scope, data-flow and CASA determination. Slack Marketplace and Atlassian 3LO are gated.
- Remote-holder consequential dispatch is disabled until AT-API-08 passes.
- No exact-time promises for phone schedules. No iOS unattended background inference.
- **Unexecuted physical, issuer and device gates:**
  - T-P0-PLAT-01..04, T-P0-DATA-02 (including real power cuts), T-P0-SEC-01..04, T-P0-NEON-01/02;
  - AT-DATA-07, AT-API-08, AT-SEC-14, AT-DEVICE-02, AT-VOICE-01..04, AT-SIWC-01;
  - the Play FGS microphone review, App Store review, Developer ID notarization and Windows signing reputation.

---

## 10. Decisions for the author or reconciler

1. **Node journal (FPO-01).** Adopt a per-node store and slice-based connection caps, or narrow the connection cap to "per project only".
2. **Presence registration and the intent authorization matrix (FPO-02/03).** Approve the list of intents that require presence.
3. **Media egress (FPO-04).** Choose WebSocket-only S2S for P2, or WebRTC with relay-only or filtered ICE behind a new P0 probe.
4. **AI-content reporting channel and the store compliance task (FPO-05).**
5. **ADR-009 distribution and licensing (FPO-06)**, including whether self-built clients may use the user's own push sender.
6. **Lineage supersede notice (FPO-07)** and the standalone restore attestation (FPO-08).
7. **Cross-device for phone-owned projects (FPO-17)**: option (a) or (b).
8. **PTT dictation trust class (FPO-22).**

The smaller items (FPO-09 to FPO-21) are document or task edits that the reconciler can make directly.

---

## 11. Remaining future uncertainty (not resolvable on paper)

- Native OAuth redirects for **user-registered (BYO) Google OAuth clients** on Android and iOS: Google's per-client-type rules for redirect URIs. Probe in T-P1-NEON-02 before offering BYO Gmail on mobile.
- The FULL plus `fullfsync` commit rate on T1 phones, and whether an equivalent of a real phone power cut exists.
- Accessibility, RTL and Arabic IME quality of Compose Multiplatform on iOS (T-P0-PLAT-04).
- Possible duplicate sqlite3 symbols when SQLCipher is linked in a Kotlin/Native iOS app that also loads the system sqlite (T-P0-DATA-01).
- Echo verification of the S2S session tool fields per vendor. Behavior of Gemini Live's constrained tokens.
- Apple's background GPU entitlement for continued processing. Play review outcome for FGS microphone use.
- CASA cost and timeline. Region availability (Binance `451`, Gemini free tier).
- Google Calendar's creation-visibility latency for reconciliation (FPO-10 fixture).
- Whether user tolerance of taint-forced presence prompts falsifies ADR-005 (FPO-22).

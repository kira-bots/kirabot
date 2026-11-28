# Requirements-driven verification program

Future work only. No tests were run as part of this document. The [catalog](../product/feature-catalog.md) defines requirements; the [phase gates](../planning-status.md) determine which decisions are still open. Record applicability, source revision, platform, build, credential mode, dataset/fixture version, result and residual uncertainty for every release claim. Evidence from one host, emulator, account or transport supports only that combination.

## Evidence layers and entry conditions

| Layer | Scope and oracle | When to use |
| --- | --- | --- |
| Hermetic contracts | Fake clock, task scheduler, credential holder, memory store, transport, provider, connector, media device and push service. Deterministic seeded event schedules and synthetic secrets. Assert authoritative journal, effect counter, ledger and observed egress independently of UI. | Per change; every supported adapter must pass the same applicable contract suite. No accounts or external costs. |
| Local integration | Actual local database and native secret store, real release artifact and local inference asset; user-owned local service/companion where applicable. Force process death, disk full, lock, reboot, dropped reply, version migration and restore. | Before claiming a supported target, native custody or recovery. Use synthetic data and fixtures. |
| Authorized external sandbox | Dedicated test tenant, narrowly scoped test grants, disposable fixture targets, explicit spend ceiling, regional endpoint, cleanup/revocation procedure and auditable receipts. Use official read-only test data where a vendor lacks isolated mutation support. | Separately authorized gate for each claimed provider, connector, remote agent, voice or push combination. No production personal data; omit unsupported live assertions when no test surface exists. |
| Release devices and distribution | Signed, optimized release candidate on physical hardware and store-equivalent packaging. User flows, assistive technology, battery/network changes and unlock semantics observed by a tester. | Conditional rollout by OS/version/architecture and provider surface. Record artifact digest, install/upgrade path, device/accessory and dates. |

## Fault injection and invariants

Generate traces using randomized interleavings plus minimal deterministic examples. Persist random seed and minimized failing trace. Include two executors, independently delayed grant and result channels, duplicate/reordered/lost events, clock reversal/DST, stale snapshots, abrupt power loss and exhausted quotas. Compare an independent reference model with the journal projection and actual side-effect counter.

| Requirements / gate IDs | Fault or exercise | Required evidence |
| --- | --- | --- |
| R-JOBS-01/02, R-TOOLS-01 / AT-CORE-FAULT-01 | Terminate before and after approval consumption, dispatch-start, provider receipt and commit. Repeat with parallel branches and an idempotency-capable or incapable connector. | One consumed canonical approval per dispatched effect; uncertain status survives restart; no blind retry; confirmed sibling never repeats. Capture discrepancy between provider success and local unknown. |
| R-RUNTIME-02, R-DATA-02 / AT-CORE-FAULT-02 | Partition owner and restored clone; transfer ownership and expire a grant concurrently. Resume an old owner and schedule on both nodes. | Distinct read-only/recovery lineage or externally effective fencing, one eligible logical occurrence, safe handling of stale approvals. Local counters alone cannot pass. |
| R-PROVIDER-01/02, R-AGENT-02 / AT-COST-01 | Concurrent branch reservations, provider retries after lost result, cache-hit mismatch, paid audio overrun and unpriced tool. | Bound admission by reserved maximum or explain inability to promise a hard cap. Record uncertain charges separately from confirmed usage. No unapproved payer, region or upstream change. |
| R-CHAT-01/02, R-VOICE-01, R-AGENT-01 / AT-VOICE-FAULT-01 | Reorder audio/text chunks and tool IDs across barge-in, Bluetooth disconnect, headset/device switch, network handover and token expiry. | Stale turn cannot admit work. Existing separately admitted job persists. Observe mic state, accessible text alternative, partial stream and distinct external references. |
| R-MEMORY-01/02, R-DATA-01/02 / AT-PRIVACY-01 | Delete/expire a source between retrieval and dispatch; reconnect a stale peer; restore an older backup with a partial index; corrupt an attachment. | No future disclosure from withdrawn records; encrypted recovery rejects corruption; derived summaries/index are invalidated or rebuilt; explain residual offline or third-party copies. |
| R-IDENTITY-01, R-NOTIFY-01/02 / AT-NOTIFY-FAULT-01 | Lock and switch account, deliver old/duplicated push, withdraw permission, coalesce progress near approval expiry and change time zone. | No sensitive lock-screen data, refetch/reauthorize before action, stale request cannot dispatch, durable inbox survives delivery failure and keeps expiry visible. |
| R-CONNECT-01/02, R-DEVICE-01 / [connector-owned AT-CONNECT-01](../integrations/connector-system.md) | Revoke credentials during refresh, expire cursor/watch, duplicate webhook, remove shared resource or change workspace grants. Probe only authorized synthetic targets. | No expansion of scopes or roots, no cross-account reads/writes, bounded resync, status/owner shown. Validate idempotency and provider reconciliation per operation. |
| R-RUNTIME-01, R-PROVIDER-01, R-AUDIT-01 / AT-EGRESS-01 | Run standalone offline with preinstalled assets; monitor DNS, socket destinations and payload canaries through fallback, monitoring, imports and crash capture. | Local interaction completes on declared target; zero unapproved egress and zero synthetic secrets/prompt canaries in logs or external diagnostics. Unknown model/backend origins fail strict local-only. |

Complement these gates with [chat and memory fixtures](../features/conversations-and-memory.md) and [task and notification fixtures](../features/tasks-and-notifications.md). A model’s prose confirmation is never an oracle for a real effect.

## Usability gate

| ID | Exercise | Pass (proposed) |
| --- | --- | --- |
| AT-UX-01 | Moderated study, 10 participants, Tier A builds (T-P1-PROD-08): read an untrusted email, then draft and send a reply; dictate and review a PTT request; resolve one `outcome_unknown` effect. | ≥ 8 of 10 finish each task unassisted, predict the destination and payer, and make no bypass attempt. Fewer triggers the [ADR-005](../decisions/foundations.md#adr-005-trust-permissions-and-policy) falsifier review; the taint rules do not relax silently. |

## Release matrix and performance

| Surface | Minimum representative coverage to declare support |
| --- | --- |
| Android | Oldest supported, latest stable and an intermediate API level with changed permissions; arm64 physical low/mid-memory device, release shrinking and signing enabled. Deny/revoke mic, notifications and file access; rotate, lock, background, kill, reboot and update. |
| iOS | Minimum and latest supported iOS, arm64 physical device and simulator for nonhardware UI only. Test audio route, native permission denial, keychain availability under lock, interrupted network, suspension, termination and signed distribution. |
| Windows / macOS | Declared OS minimum and current, packaged installs and upgrades, each supported architecture. Test sleep/session unlock, native credential storage, denied automation/mic, companion lifecycle and stale notifications. |
| Linux | Each promised packaging form, architecture and session protocol. Exercise Wayland/portal consent and revocation; verify X11 separately only if claimed. Test a missing portal, disabled notification daemon and stopped user service. |
| Optional node and paired devices | Declared node OS/architecture; encrypted backup/restore and migration; phone plus node with phone offline, locked or revoked. Two peers, concurrent attempts and partitioned authority transfer. |
| Accessibility and RTL | Screen reader (TalkBack, VoiceOver or platform equivalent), keyboard-only, large type, reduced motion, high contrast, Arabic/English mixed account names, RTL navigation and interrupted voice. Verify action, recipient, expiry and unknown-effect labels audibly and visually. |

Record cold/warm startup, added package size, p50/p95 latency to first token, tool proposal, UI/reconnect and voice first audio; peak resident memory, CPU, battery/thermal load, disk growth, data transfer, per-run charges and local model footprint. Run paired direct-adapter/framework measurements on the same hardware with fixed model, input, codec and network fixture. Measure local keyword retrieval and inbox update against feature hypotheses; measure real push latency separately from local processing. Archive raw samples, environment, confidence range and outliers. Propagate unset thresholds as open gates, not release successes.

## Release decision protocol

P0 proves the smallest standalone interaction, one constrained remote path, unknown-write recovery and product-owned routing. P1 requires local storage migration and deletion, scope/approval integrity, accessible primary flows and redacted diagnostics. P2+ adds each connector, user-host, voice or notification claim separately with its own account, device and entitlement evidence. Repeat affected gates after model alias, transport, SDK, OS, database, signing or scope changes. Distinguish passing hermetic logic from validated live behavior, blocked testing, unsupported surface and explicitly deferred features in every release report. A failure of local isolation, effect authorization or data separation blocks the affected release path.

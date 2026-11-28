# F-JOBS, F-NOTIFY — task monitoring, recovery and delivery

Draft UX for R-JOBS-01/02/03 and R-NOTIFY-01/02 from the [catalog](../product/feature-catalog.md). Authoritative intent, approval, effect and schedule semantics belong to the core architecture owner under [planning status](../planning-status.md). The UI consumes owner-confirmed events and explicitly labels stale views. Every flow must work locally within OS eligibility. Optional user-host execution and push supply additional capabilities only when configured.

## Task flows and states

| User action or state | Product contract |
| --- | --- |
| Create now or schedule | Preview intent, executor, credential holder, current grants, required data, cost limit, recurrence, time zone, start/end, DST behavior and missed-run choice. Show upcoming occurrences, including skipped or ambiguous local times. Give each occurrence a stable identity. |
| Close a phone app | Persist accepted job and latest confirmed step. Explain whether the owning device, optional user host or credential holder must stay available. Mobile wake is opportunistic. A job still needing a local key becomes blocked, with unlock/reconnect or explicit reassignment options when permitted. |
| Monitor and resume | Show queued, running, waiting for approval/input/credentials/executor, partial, completed, failed and cancelled states with owner, freshness and timeline. Pausing a schedule prevents future admissions according to the owner’s policy. Existing runs remain visible. |
| Missed run or expiry | Apply the selected skip, coalesce or bounded catch-up rule. At resume recheck end time, action and approval expiry, current grants and remaining budget. Explain a skipped occurrence. Never catch up an expired send under an old approval. |
| Cancel or revoke | Show request pending on another device until owner acknowledgement. Stop new dispatches once observed; preserve sunk costs and outstanding effects. Revoking a connector may remove the read grant needed to reconcile an earlier write. |
| Lost write receipt | Show “Outcome unknown” with account, target, timestamp, executor and available reconciliation path. Where supported, offer a read-only status check. Otherwise allow a user to record their observation separately from provider confirmation. A new send needs a fresh, explicit intent and approval. |

## Inbox and delivery policy

The local project inbox is a durable view of task events and actionable items. A local system notification is delivered by the device when its policies allow. Optional remote push requires a supported OS transport, configured sender and explicit user consent. A push is a redacted wake/navigation hint carrying an opaque, expiring event reference. Do not place names, message bodies, credentials, approval content or raw connector errors in lock-screen payloads. Tapping it unlocks the app (local app lock or presence, since there is no Kira account), confirms the current node and project, fetches the current request from its owner and rechecks authorization. If offline, show receipt time and pending status and withhold consequential approval. A denied notification permission leaves the inbox usable.

| Priority bucket | Default candidate policy | Example and override |
| --- | --- | --- |
| Critical | Add to the inbox immediately. Offer an interrupt only under an explicit user rule and OS permission. | An imminent deadline the user chose to track. This priority governs Kira's policy. |
| High | Add to the inbox immediately. Use enabled local or push delivery outside quiet hours. | An approval or missing credential with an expiry visible in the app. |
| Medium | Coalesce related events and notify on configured terminal outcomes. | Three branches complete. The inbox preserves individual history and uncertain effects. |
| Low | Summarize at the next configured time and zone. | Routine progress and informational items stay searchable if delivery is skipped. |

Users set defaults and rules per project, agent, service, task, event class, and delivery channel. “Only important notifications” can restrict interrupts to Critical and High while keeping the full inbox. Natural-language editing produces a **draft** rule. “After 9 pm only tell me if I need to approve something” previews the time zone, end of quiet hours, selectors, channels, exceptions, and sample matches. Resolve missing fields before confirmation or keep the prior rule. Evaluate saved rules deterministically with explicit precedence. Persist author, version, redacted diff, and effective time. Provide undo as a new revision and a “Why was I notified?” explanation. OS approval still governs every interrupt.

Deduplicate by event ID and channel, and coalesce by project, job and policy class. Respect configured quiet hours through timezone changes. Coalescing must retain an actionable approval and its expiry even if a later low-priority event arrives. Separate event persistence, inbox read state and per-device delivery attempts. A delivered push does not prove it was read; marking a notification read does not resolve an approval. After permission denial or transport failure retry only the notification as eligible, with bounded backoff and expiry. Never rerun work to redeliver a notification.

## Interfaces, privacy and validation

| Interface | Fields and constraints |
| --- | --- |
| Schedule view / edit intent | Project, schedule ID/version, owner, timezone/DST policy, missed-run policy, next/last occurrence, expiry and expected change version. Reject stale concurrent edits; surface differences. |
| Job projection | Run/attempt IDs, schedule occurrence, state, blocking reason, last sequence, executor and credential-holder label, redacted cost and effect summary. Resynchronize on gaps; remote cached data displays its as-of time. |
| Action request | Request ID, expiry, effect digest, account and grant epoch plus authorization requirement. Receipt of a notification cannot satisfy request identity or consent. |
| Delivery policy and receipt | Project/user/device, preference revision, optional agent/service/task selectors, event class, priority (`critical`, `high`, `medium`, `low`), channel, quiet period, coalescing key, delivery status, redacted reason, and expiry. Export user-selected receipts only and purge tokens on unpair. |

| Requirement / scenario | Acceptance condition |
| --- | --- |
| R-JOBS-01 / AT-JOBS-01 | Schedule across a DST boundary with explicit missed-run policy, close the UI, reopen after expiry. Exactly one stable occurrence record per eligible logical time and an explanation for each skipped one. |
| R-JOBS-02 / AT-JOBS-02 | Lose a write receipt, cancel remotely and revoke authorization before reconnect. No duplicate dispatch; distinguish unknown write, pending cancellation, acknowledged cancellation, failed reconciliation and manual observation. |
| R-JOBS-02 / AT-JOBS-03 | A user host stays online while the required key remains on a locked phone. Show who is needed and why, avoid credential export, and recheck current rights and expiry before resuming. |
| R-JOBS-03 / AT-JOBS-04 | On a suspended or force-stopped supported phone, confirm the UI provides no exact-time execution promise. Show last known state and eligible recovery on return. |
| R-NOTIFY-01 / AT-NOTIFY-01 | Preview and confirm an ambiguous natural-language quiet-hours rule. Test Critical/High/Medium/Low, a Critical-and-High-only filter, per-agent/service/task overrides, DST, permission denial, coalesced results, failed push, and expired events. The inbox retains actionable state without duplicate work. |
| R-NOTIFY-02 / AT-NOTIFY-02 | Tap a stale lock-screen alert after another device resolves the request. Inspect payload for sensitive fields, unlock, refetch and show the terminal state with no approval control. Repeat offline and after unpairing. |

Initial target hypotheses on declared hardware: commit an inbox event and update an open local view within 500 ms at p95; collapse 100 ordinary progress events in a minute to at most one interrupt per job under the default updates rule. Record all relevant durable transitions. Push latency and mobile wake timing remain best-effort. Templates should require no paid inference for rule evaluation after confirmation. Sequence later work through durable event fixtures and inbox, schedule projections/expired actions, local notification permission, rule simulation and audit, then opt-in push and cross-device reconciliation. Target-specific entitlements, consistent occurrence identity, grant freshness and effect reconciliation remain release gates.

**Baseline delivery and recovery.** Standalone and user-host profiles supply inbox, local notifications when eligible and a foreground/woken event stream. Stock iOS APNs delivery and Firebase push to a publisher’s app require authorized publisher-side sender credentials; a user host cannot supply those credentials merely by being paired. Optional UnifiedPush/distributor is a separately validated Android candidate (P3). An opaque publisher wake relay is an optional separately consented P4 path. Neither relay nor external messaging grants approval. During project transfer expire pending approvals, carry uncertain dispatched effects forward, and require a new approval at the new epoch. A restored clone keeps schedules disabled and consequential connections quarantined until signed relinquish or issuer revocation/rotation and reauthorization. [Placement](../architecture/system.md), [journal](../architecture/authority-and-data.md)

Time Sensitive delivery remains conditional on platform eligibility, user settings and Focus behavior. Priority names express product policy only. A disabled or delayed interrupt leaves the canonical event and approval in the inbox.

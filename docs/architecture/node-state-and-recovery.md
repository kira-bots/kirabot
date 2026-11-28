# Node state, connection caps and lineage recovery

Owner: Opus 5.5 (core data), with Astra (product surfaces) and Neon (platform transport). Date: 2026-11-23. Status: **planning contract added by the [full-plan reconciliation](../planning/reviews/full-plan-reconciliation.md)** (FPO-01, FPO-07, FPO-08, FPO-17). Nothing here has been built or tested. It extends [authority and data](authority-and-data.md) and [ADR-004](../decisions/foundations.md#adr-004-data-durable-jobs-and-sync) without changing the single-authority project journal.

## 1. Why a second store exists

Each project has its own encrypted SQLite journal ([authority and data §1](authority-and-data.md#1-principles)). Some records span projects on one node: connections, consents, agent profiles, paired-device pins, notification rules and the per-connection spending allocation. [SQLite documents](https://www.sqlite.org/lang_attach.html) that, in WAL mode, a transaction over several attached database files stays atomic within each file but not across them after a crash. Kira therefore never relies on an `ATTACH` transaction for a cross-file invariant.

## 2. Node journal

| Property | Rule |
| --- | --- |
| File and writer | One encrypted SQLite file per node (`node.db`), WAL with `synchronous=FULL`, one writer enforced by a file lock, the same flush gate as project journals ([§9](authority-and-data.md#9-transaction-boundaries-and-crash-recovery)) |
| Key | `K_nodedb`, random 256-bit, wrapped under `K_wrap(background)` so scheduled work can open it after first unlock. It holds metadata, never record content or credential plaintext. |
| Lineage | None. The node journal identifies its node (`nod_`), is never transferred and never merged. |
| Backup | Each project backup carries an encrypted *node manifest* section. Restoring it on any node imports connection and profile records as `needs_credential` and drafts, never as active grants, pins or allocations. |
| Cross-file rule | No transaction touches both `node.db` and a project journal. A cross-file change is a two-step protocol with idempotent receipts keyed by a single ID (§3). Recovery compares both files, which is possible because both are local to the node. |

**Owned records.**

| Record | Notes |
| --- | --- |
| Project registry | `project_id`, current local role (`authority`, `client`, `replica`), lineage, key class, `archived`/`deleted` state (§4) |
| Connection metadata | `connection_id`, kind, account label, `holder_node_id`, `consent_rev`, `auth_generation`, scopes. The secret stays in the holder's vault ([trust §5.3](../security/trust-and-permissions.md#53-credential-placement-and-handoff)). A project journal references the connection by ID and copies the consent revision it relied on into the CEO. |
| Consent records | Per connection and data class ([ADR-006](../decisions/provider-and-context.md)) |
| Agent profiles and revisions | Projects pin a profile revision digest. Import and attestation follow [trust §4.1](../security/trust-and-permissions.md#41-sticky-taint-and-source-lineage). |
| Device registry | Own keys' public halves, paired devices, `device_epoch`, presence-key registrations ([presence and intent authorization](../security/presence-and-intent-authorization.md)). On `kirad` the pre-unlock subset stays in `host.meta`. |
| Notification rules | Quiet hours, priority routing and lock-screen alias policy |
| Connection allocations | The slice ledger in §3 |
| Asset acceptance | Which asset catalog entries the user accepted |

The **personal collection** is not a node record. It is a project-like lineage with its own journal (`kind=personal_collection`). Other projects reach it only through an explicit `record_share` grant ([authority and data §7](authority-and-data.md#7-memory-provenance-and-deletion)).

## 3. Connection-period caps

| Option | Atomicity | What the user can be promised | Verdict |
| --- | --- | --- | --- |
| Per-project caps only | One project journal, one FULL transaction | "Project P spends ≤ $X." A connection-wide promise is impossible. | Kept for run, job, branch, schedule and project caps |
| Recoverable slice allocations | FULL transactions with receipts in separate files | A node-wide admission cap for eligible operations across projects sharing a connection | **Selected** after AT-COST-02. Use per-project caps until then. |
| A global cross-node cap | Requires a shared ledger between owners that can be offline from each other | Nothing honest | Rejected. Each node receives a user-assigned allocation. The provider's own spend limit is the only global backstop, and the UI says so. |

**Slice protocol.** `slice_id` is a UUIDv7 with the prefix `slc`.

1. **Allocate (node TX, FULL).** For the connection and period, count each open slice at its full grant and each closed slice at its settled spend plus unresolved maximum liability. Issue a new slice only if that total plus the new grant fits the node allocation. Commit `slice_id`, `connection_id`, `project_id`, `lineage_id`, period, unit, amount and state in the node transaction.
2. **Accept (project TX, FULL).** Record `slice_accepted{slice_id, amount}` for the exact lineage and period. Reservations draw only from the slice's remaining usable amount. [Reservation rules](authority-and-data.md#6-budgets-and-reservations)
3. **Close (project TX, then node TX).** Freeze new reservations on the slice. Normally the project commits one `slice_return{slice_id, settled, uncertain_held, unused}` whose amounts sum to the grant. The node applies this receipt once by `slice_id`, converting the full-grant hold into period spend and an unresolved hold. Only `unused` becomes available again. When provider evidence settles an uncertain charge, an idempotent adjustment replaces that hold with the verified amount. If evidence shows an overrun, record the full charge with zero unused allowance. Freeze further admissions for the route and review its hard-cap eligibility.

**Recovery on node open**, idempotent, and always before any project on the node accepts a new slice:

- Serialize recovery with grant and acceptance work on the node. Release an `allocated` slice only after checking the current project journal and fencing the original acceptance path so no delayed acceptance can commit. If the journal is locked or unavailable, retain the entire allocation and show why.
- A `slice_return` recorded in a project journal but not yet in `node.db` is applied by `slice_id`.
- A project journal never accepts a slice whose `lineage_id` differs from its own, or one that `node.db` already shows as released.

**Movement.** Before relinquish, close project slices and apply the close receipts to the source node journal. Settled charges and unresolved liabilities remain charged to the source period. The target allocates from its own allowance. A restored lineage cannot reuse a slice from its backup. Show the unknown spending interval and require a fresh allocation. Carry open receipts across any period reset until the provider can assign them to the correct period. Unpriced operations cannot draw from a monetary slice. [Reservation rules](authority-and-data.md#6-budgets-and-reservations)

## 4. Project registry, archive and deletion

| Operation | Presence | Effect |
| --- | --- | --- |
| `projects.rename` | No | New `rev` of the registry row and the project header |
| `projects.archive` / `unarchive` | No | Archive makes the project read-only, pauses schedules and triggers, closes slices under §3, and expires approvals with `expire_reason=archived`. |
| `projects.delete` | **Yes** ([intent matrix](../security/presence-and-intent-authorization.md#4-intent-authorization-matrix)) | Preview residual backups, exports, provider retention, and offline replicas. Expire approvals, disable schedules and write paths, and attempt watch teardown. Close slices and persist their minimal billing receipts on the node before destroying project and blob keys. Delete the files and retain a project tombstone. Replicas purge on their next contact. Preserve the status of unknown effects in the final receipt and keep them ineligible for retry. |

A deleted `project_id` can come back only through an explicit `backup.restore`, which creates a new lineage in `recovery`. A host project is deleted by a presence-signed intent from an owner device. `kirad` itself has no presence key.

## 5. Cross-device access to a phone-owned project

ADR-002 keeps phones free of servers. ADR-001 keeps one authority per project.

| Transport for another device to reach a **phone-owned** project | Eligible? |
| --- | --- |
| The phone's own UI and OS wake hooks | Yes. This is the authority. |
| Move the project to `kirad` (P2), then any paired device is a client | **Yes, the supported multi-device path** |
| The phone as a remote credential holder or companion for a project owned elsewhere, over its outbound holder session ([control plane §5](../api-specifications/control-plane.md#5-host-http-api)) | Yes, as holder or executor only, never as authority for that project |
| A phone outbound "rendezvous" session through a user's `kirad`, relaying intents and events for a phone-owned project | **Deferred.** Not in P1–P3. A future ADR must show the relay holds no authority and stale approvals cannot render. |
| An inbound listener on the phone (LAN, Bluetooth or peer-to-peer) | No (ADR-002) |
| A publisher relay or cloud sync | No baseline. Any P4 relay carries opaque wake hints only. |
| Copying the database or a backup to another device | No. That creates a clone. Restore makes a new lineage in `recovery`. |

The Profile MD diagram in [system §5](system.md#5-deployment-profiles) shows device-to-device traffic only for projects owned by `kirad`. Phone-owned projects are single-device until moved. The catalog item "Voice handoff between phone and desktop" stays a P4 hypothesis.

## 6. Superseded lineage containment

A local authority **cannot fence an isolated old owner**. Only issuer-side credential rotation stops a node that never reconnects ([authority and data §5](authority-and-data.md#5-leases-fencing-and-single-writer)). Kira adds a containment path for the common case where the old node comes back.

**Supersede notice.** `lineage.supersede{project_id, superseded_lineage_id, successor_lineage_id, successor_epoch, issued_at, signer_node_id, presence_key_id, signature}` with the `kira-supersede-v1` domain ([signing rules](../security/presence-and-intent-authorization.md#3-signature-format-and-domains)). The old node accepts it only if it verifies the signature against a presence key registered on that old node. Delivery paths:

1. any paired owner device that meets a node holding the superseded lineage (P2, `kirad` and paired phones);
2. a local presence-confirmed action on the old device itself ("This project was restored elsewhere"), which needs no peer and covers standalone phones;
3. a paired host refusing the old lineage on reconnect, which already happens ([§8](authority-and-data.md#8-backup-export-and-clone-safe-restore)), now followed by the notice.

**On receipt** the node journals the notice FULL, sets the lineage `superseded`, disables schedules, triggers and write connections, and expires pending approvals. It preserves `outcome_unknown` effects and may reconcile them read-only. It never creates an undo, a replacement or a replay of an unknown effect.

**Pre-wake check.** Phones and desktop apps run no server, so the old node cannot ask them; paired devices deliver held notices as their first call after `GET /v1/host` ([control plane §8](../api-specifications/control-plane.md#8-versioning-compatibility-and-reconnect)). `kirad` on start, and any authority with paired owner devices that has had no owner contact for longer than `supersede_check_after`, holds timers for consequential occurrences for up to `supersede_check_wait` while it waits for an owner device to connect. If none connects, it proceeds and audits `wake_unverified`. Standing-approval sends on a node without owner contact for `unattended_send_owner_contact_max` wait in `waiting(approval)`. All three constants are in the [control-plane table](../api-specifications/control-plane.md#21-contract-constants). A standalone phone has no peers, so the residual is disclosed in the restore checklist.

**Persistent clone residual.** A backup file can be restored again elsewhere at any time. Every restore creates a new lineage in `recovery`. Only issuer rotation, the promotion checklist and supersede notices limit what a clone can do.

## 7. Standalone restore without peers

Restore step 7 ([authority and data §8](authority-and-data.md#8-backup-export-and-clone-safe-restore)) needs a tombstone manifest from a paired node. A standalone user has none.

- **Optional tombstone-manifest export.** The user may choose a folder (OS picker grant). Kira writes a small encrypted manifest (IDs and deletion times only, under `K_bak`) after each deletion batch. Restore applies the newest valid one it finds.
- **Bulk attestation.** Otherwise the restore checklist offers one presence-signed action: "Accept deletion state as of the backup time T". Retrieval then resumes. Records deleted after T may reappear, and the UI lists that window. Without the attestation, records older than the backup stay excluded from retrieval as today.
- **Limit statement.** R-DATA-01's "without resurrecting deletions" holds only with a reachable peer or a newer manifest. Otherwise it holds up to T and is disclosed.

## 8. Acceptance

| ID | Scenario | Pass |
| --- | --- | --- |
| AT-COST-02 | Use two projects and 1,000 concurrent reservations. Fully spend and close one slice, partially spend another with an uncertain charge, duplicate the close receipt, then retry allocation in the same period. Cut power between the two journals' commits and repeat while locked, transferring, restoring, and changing periods. | Budget counts open grants, settled spend and unresolved maximum liability exactly once. Only known unused allowance is restored. Delayed acceptance cannot outlive release. Source retains liabilities on transfer, and a restored lineage reuses no slice. |
| AT-DATA-09 | Standalone restore with no peer, then with a newer tombstone-manifest export | Retrieval blocked until attestation. After attestation it resumes and the UI shows the resurrection window. With the manifest, records deleted after the backup stay tombstoned. |
| AT-DATA-10 | Delete a project with schedules, an active watch, held slices, an `outcome_unknown` effect and a paired replica | Presence required. Project content is unreadable. The node retains the billing receipt and tombstone needed for accounting and replica purge. The watch is torn down or listed as orphaned. Unknown effects remain visible in the final receipt and ineligible for retry. |
| AT-PLACE-08 | A laptop paired to `kirad` tries to reach a phone-owned project, then the project moves to `kirad` | Before the move the laptop has no path to it. After the move it reads and submits intents only through `kirad`. With `kirad` down it shows "unavailable" and no approval control. |

AT-PLACE-05 now has a rotation-confirmed case and a no-rotation case that uses the supersede notice ([system §9](system.md#9-f-placement-where-work-runs)). Tasks: [T-P1-DATA-07](../implementation-tasks/foundation.md#p1-standalone-mvp) (node journal, registry, slices, deletion), [T-P2-SEC-10](../implementation-tasks/foundation.md#p2-core-optional-host-recurrence) (supersede notice and pre-wake check), T-P1-DATA-05 (manifest export and attestation).

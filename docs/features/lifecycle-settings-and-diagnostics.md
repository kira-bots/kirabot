# Project lifecycle, settings, recovery kit and diagnostics

Owner: Astra (product surfaces), with Opus 5.5 for state and Neon for platform hooks. Date: 2026-11-23. Status: **planning contract added by the [full-plan reconciliation](../planning/reviews/full-plan-reconciliation.md)** (NEON-AUD-11, NEON-AUD-12, FPO-20). Nothing has been built.

## 1. Project lifecycle

The state and deletion rules are in [node state §4](../architecture/node-state-and-recovery.md#4-project-registry-archive-and-deletion). The product surface:

| Surface | Behaviour |
| --- | --- |
| Project list | Active and archived sections. Each row shows authority placement (this device or `kirad`), key class and last activity. |
| Rename | Inline. Old names stay in audit only. |
| Archive | Confirmation lists what pauses: schedules, triggers, pending approvals and held budget slices |
| Delete | Two steps. (1) A preview of residuals: backups and exports Kira knows about, provider-side retention per destination, offline replicas and unknown effects. (2) A presence-signed confirmation. The final receipt lists what Kira could not erase. |
| Account and data deletion for store declarations | "Delete all Kira data on this device": delete every project as above, purge `node.db`, the vault entries and caches, then return to first run. No server-side account exists, which the store declaration says ([ADR-009](../decisions/distribution-and-licensing.md)). |

## 2. Recovery kit and key loss

| Situation | Path |
| --- | --- |
| Setup | After the first project, Kira offers a **recovery kit**: an encrypted backup destination (OS picker) and a printed or saved passphrase reminder. The passphrase never leaves the device. Skipping is allowed and shown as a standing warning. |
| Biometric re-enrolment invalidates `K_presence` | Local projects stay readable through `K_wrap` ([presence §2](../security/presence-and-intent-authorization.md#2-key-set-and-lifecycle)). Kira generates a new presence key after device-credential authentication and audits `presence_key_rotated`. Paired hosts require re-pairing that device. |
| Device lost | Another owner device or the host CLI revokes it. Connections it held are listed for issuer rotation. Local projects on the lost phone are recoverable only from a backup (new lineage). |
| Backup passphrase lost | Not recoverable by design. The setup screen says so. |

## 3. Local model download and import

- Downloads use the broker, resume by HTTP range with the catalog digest checked per chunk and for the whole file, and stop on a metered network unless the user allows it.
- Interrupted downloads survive app restarts (a resumable partial file under the asset store, encrypted at rest like other blobs).
- A changed digest or licence text aborts with `digest_mismatch` or `license_changed`. Nothing partial is ever loaded.
- GPU use (Metal, Vulkan or OpenCL) is selected at **runtime** from a probed capability. A missing GPU driver falls back to CPU with the measured tier, never a crash.

## 4. Settings map

| Section | Contents |
| --- | --- |
| Projects | §1 |
| Models and providers | Routes, accounts, local assets and downloads, assurance labels |
| Connections | Per-connection holder, scopes, consent revision, slice allocation and spend ([node state §3](../architecture/node-state-and-recovery.md#3-connection-period-caps)) |
| Devices and host | Pairing, presence class, rotation, revoke |
| Notifications | Priorities, quiet hours, lock-screen alias |
| Privacy | Memory modes, retention, exports, AI-content report drafts (Play flavour only) |
| Diagnostics | §5 |
| About | Version, build flavour (store, side-load or self-built), notices generated from the SBOM ([native dependencies](../platforms/native-dependencies-and-notices.md)) |

**Bidirectional text.** Every user- or provider-supplied string in settings, approval cards, receipts and notifications is isolated (`FSI…PDI` or the platform equivalent), so an Arabic label cannot reorder an address or an amount ([support matrix FR-PLAT-01](../platforms/support-matrix.md#4-accessibility-rtl-keyboard-interruption--lifecycle-requirements)).

## 5. Diagnostics without telemetry

| Element | Rule |
| --- | --- |
| Correlation tuple | Every log line and audit event carries `{project_id, lineage_id, epoch, job_id?, run_id?, attempt_id?, effect_id?, dispatch_id?, connection_id?, route_id?}` with no content |
| Local logs | Redacted at source ([trust §5.1](../security/trust-and-permissions.md#51-at-rest-artifacts)). A ring buffer with a size cap. |
| Diagnostic bundle | User-initiated. Includes logs, the correlation tuples for the chosen time window, engine and tier status, and build and SBOM IDs. The canary scan runs before save. The user sees the file list and saves it through the OS picker. Kira never uploads it. |
| OTLP export | **Deferred** past P2. If added, it uses the broker and strips content attributes ([trust §7](../security/trust-and-permissions.md#7-audit-telemetry-and-notifications)). |
| Audit | Security-class events per [trust §7](../security/trust-and-permissions.md#7-audit-telemetry-and-notifications), with the added classes `presence_key_rotated`, `lineage_superseded`, `wake_unverified`, `project_deleted` and `report_sent` |

## 6. Acceptance

| ID | Scenario | Pass |
| --- | --- | --- |
| AT-LIFE-01 | Rename, archive, unarchive and delete a project with schedules and pending approvals, then "delete all data" | Archive pauses everything listed. Delete needs presence and shows residuals. After "delete all", a container scan finds zero project canaries and the app is at first run. |
| AT-LIFE-02 | Re-enrol biometrics on a device with local projects and a paired host | Local projects open after device-credential authentication. A new presence key is audited. Host decisions from the old key are rejected until re-pairing. |
| AT-LIFE-03 | Kill the app at 10%, 50% and 99% of a model download, corrupt one chunk, change the catalog digest, and start on a device with no GPU driver | Resume without re-download of verified chunks. The corrupt chunk is re-fetched. The digest change aborts. The no-GPU device falls back to CPU with its measured tier. |
| AT-DIAG-01 | Produce a diagnostic bundle after a fixture run with planted canaries in prompts, records, credentials and provider errors | Zero canaries in the bundle. Every log line in the window carries the correlation tuple. No network traffic is caused by creating the bundle. |
| AT-AUDIT-01 | Exercise each security-class event, then export the audit with each redaction choice | Every class appears once with its correlation tuple. Each redaction choice removes exactly the stated fields. The export is canary-clean. |

Tasks: [T-P1-PROD-07](../implementation-tasks/product.md) (surfaces), [T-P1-DATA-07](../implementation-tasks/foundation.md#p1-standalone-mvp) (registry and deletion), T-P1-SEC-05 (audit and diagnostics), T-P1-RT-02 (resumable chunk-verified downloads for AT-LIFE-03).

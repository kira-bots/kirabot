# Trust, identity, permissions and audit (F-IDENTITY, F-TOOLS, F-AUDIT)

Owner: Opus 5.5 (High), owner of the catalog rows R-IDENTITY-01, R-TOOLS-01 and R-AUDIT-01 as listed in the [catalog](../product/feature-catalog.md). Date: 2026-11-23. Status: **selected planning baseline after peer review** ([change log](../planning/reviews/opus.md#7-final-targeted-revision-after-neon-and-astra-reviews)). Decision: [ADR-005](../decisions/foundations.md#adr-005-trust-permissions-and-policy). Topology is in [system](../architecture/system.md) and data semantics in [authority and data](../architecture/authority-and-data.md). Neon owns connector scopes and OS permission details. Astra owns the approval and notification UX. Nothing here was tested.

## 1. Security goals in priority order

| # | Goal | Main threat | Primary control | Test |
| --- | --- | --- | --- | --- |
| G1 | Untrusted content never gains authority | Prompt injection through connector output, files, web pages, A2A replies or MCP tool descriptions | Authority derives from code-held grants. Taint escalates to review mode. The model can only *propose*. | AT-SEC-05, AT-SEC-09 |
| G2 | Nothing leaves the device or host except to a consented destination | Framework or SDK side channels, telemetry, redirects, SSRF | A single egress broker with a per-connection allowlist, plus dependency exclusion | AT-SEC-01, AT-SEC-06 |
| G3 | A consequential effect happens only as approved, at most once per approval | TOCTOU, replay, stale approval after revocation or transfer, crash and retry | Canonical digest, single-use approval consumed in TX5, epoch binding | AT-SEC-03, AT-SEC-04, AT-DATA-01 |
| G4 | Projects stay separate | Cross-project retrieval, shared caches, dedupe oracles | Structural `project_id` scoping, per-project blob keys | AT-DATA-04 |
| G5 | Data at rest is unreadable without the device or user secret | Lost or stolen device, backup theft, plaintext temp files | Content encryption on every artifact, plus key custody in the platform keystore | AT-SEC-02, AT-SEC-10 |
| G6 | Paired nodes are who they claim to be, and revocation takes effect | MITM at pairing, a stolen paired phone | Pinned keys, mTLS, device epoch, issuer-side credential rotation | AT-SEC-07 |
| G7 | Clones cannot act as the original | Restored backup acting in parallel | Lineage fork, quarantine, per-connection promotion | AT-DATA-02/03 |
| G8 | Supply chain | Malicious or vulnerable dependency, a model asset swap | Pinned dependencies with checksums, SBOM and SCA, digest-pinned assets | T-P1-SEC-06 |

Out of scope: a malicious OS or root on the user's own device, a hostile user attacking their own data, multi-tenant isolation, and physical side channels.

## 2. Roles

| Role | Holder | Can | Cannot |
| --- | --- | --- | --- |
| **Owner (local, no account)** | Whoever unlocks the device and the optional app lock | Everything on the projects this device holds | – |
| **Authority** | The Core instance holding the project's active epoch | Commit, admit, dispatch | Act on another lineage |
| **Paired owner device** | A device paired to a host | Submit intents, approve with user presence, transfer, revoke, pair others | Write the host journal directly |
| **Paired viewer device** (P3) | A device paired read-only | Read, draft | Approve, transfer |
| **Executor under lease** (P3) | A node holding a delegated run lease | Run run R within its allowance | Anything outside the allowance |
| **Model (local or remote)** | – | Propose text and effects | Approve, grant, choose a destination |

The standalone profile needs **no OAuth, no account, no local auth server and no background delivery**. Remote provider keys are pasted or imported by the user. Connector OAuth (Neon) exists only when the user adds such a connector.

## 3. Identity, pairing and revocation

**Keys.**

- **`K_dev`.** A device identity key: P-256, non-exportable, hardware-backed where available (StrongBox or Secure Enclave). P-256 is chosen over Ed25519 because the Secure Enclave and StrongBox support it.
- **`K_presence`.** A second device key that requires user authentication for each use. On Android: `setUserAuthenticationRequired` with `setUserAuthenticationParameters(0, …)` ([KeyGenParameterSpec.Builder](https://developer.android.com/reference/android/security/keystore/KeyGenParameterSpec.Builder)). On iOS: an access control with user presence.
- **`K_host`** (P-256) plus a self-signed TLS certificate on `kirad`.
- **`K_auth(lineage, epoch)`.** An authority signing key per epoch for permits, relinquish and decommission records. It is generated on the node that activates the epoch and certified by the previous epoch's relinquish record; it never leaves that node. Registration, rotation, signature domains and the intent matrix are in [presence and intent authorization](presence-and-intent-authorization.md).

**Pairing (P2).**

1. On the host, `kirad pair` (CLI or desktop UI) shows a QR code with these fields:
   - protocol version;
   - host addresses;
   - SHA-256 of the host certificate's SPKI;
   - a 128-bit single-use nonce that expires in 5 minutes.
2. The phone opens TLS 1.3 and **pins** the SPKI. A mismatch aborts.
3. The phone sends `pair.claim`, which registers both `K_dev` and `K_presence` with proofs of possession and takes its role only from the host-created invite ([presence §1](presence-and-intent-authorization.md#1-key-registration-and-proof-of-possession)). Its nonce proof is `proof = HMAC-SHA256(nonce, tls_exporter("kira-pair") ‖ device_pubkey)`. If the TLS stack exposes no exporter (T-P0-SEC-04), the fallback is `HMAC(nonce, host_spki ‖ device_pubkey)`. The SPKI pin already prevents MITM.
4. The host verifies, stores both public keys and the presence class with `device_epoch=1`, and returns its `K_host` public key and the list of projects it holds.
5. From then on, mTLS uses a client certificate self-signed with `K_dev`. The host pins the key, not a CA. The **alternative channel**, for a TLS-terminating reverse proxy, is [RFC 9421 HTTP Message Signatures](https://www.rfc-editor.org/rfc/rfc9421) by `K_dev` over pinned server TLS. A manual 6–8-digit code would need a PAKE (P3) to resist offline guessing, so the baseline uses only the QR flow.

**Revocation.**

- `devices.revoke` on the host deletes the pin, bumps `device_epoch` and closes sessions. A decision signed by that device after the revocation time is rejected.
- Unpairing on a device purges its replica caches and host link material.
- **A lost phone's own local projects cannot be wiped remotely by Kira.** No central service exists. Kira points the user to the OS's remote lock or wipe, and the setup screen says this.
- **Connections the lost device held** must be rotated at their issuer (§9).

## 4. Grants, modes and offline behaviour

**Effective permission** for an effect is the intersection of:

- the profile binding descriptor (connector and operation);
- the user grant (connection, operations, resource selectors, purpose, `expires_at`, `mode_ceiling`);
- the project policy;
- the executor capability (holds the credential, supports the operation);
- the current connection consent revision.

A child run gets the intersection of its parent's permissions and its own, with a TTL no longer than the parent's. A template or model can never create a grant.

| Op class | Default `mode_ceiling` | Default grant TTL (proposal) | Notes |
| --- | --- | --- | --- |
| `read` | direct | 90 days | Rate- and volume-capped |
| `write` (create or modify in the user's own space) | review | 30 days | May be raised to direct by an explicit *standing approval* |
| `send` (other people can see it) | review | 30 days | Standing approval only with a fixed recipient allowlist and a template digest |
| `delete` | review | 7 days | Never direct |
| `privileged` (ACL or permission change, shell or command execution, installs) | review with presence | 24 h | Never direct and never standing. Added from Neon's `DESTRUCTIVE_OR_PRIVILEGED` class. |
| `spend` (money or orders) | review with presence | 24 h | Not in P1–P2 connectors. Binance is read-only market data per the catalog. |

Neon's [risk classes](../research/connectors.md#5-cross-cutting-connector-engineering-controls) map as follows: READ_ONLY→`read`, BOUNDED_DRAFT→`write`, EXTERNAL_WRITE→`send`, DESTRUCTIVE→`delete`, PRIVILEGED→`privileged`.

**Taint rule (the main defence for G1).** A run becomes *tainted* when its context includes any item with `trust=external_untrusted`, or with model output derived from such an item. Sources include connector reads, fetched pages, received files, A2A or MCP replies, tool descriptions, webhook payloads, and voice transcripts that may contain third-party speech. In a tainted run, every `write`, `send`, `delete`, `privileged` or `spend` effect goes to **review**, whatever the grant ceiling. A push-to-talk transcript that the user reviewed and submitted as a text draft is `trust=user`, like typed text; a live duplex transcript stays `external_untrusted` ([native transport §3](native-transport-egress.md#3-voice-turn-semantics-replaces-the-earlier-single-commit)). Recipients outside the allowlist are highlighted. The approval card states why review was required. Taint is sticky and follows source lineage ([§4.1](#41-sticky-taint-and-source-lineage)).

**Standing approval** (unattended recurring work). This is a grant with `mode_ceiling=direct` plus constraints:

- a fixed resolved-recipient set;
- a template digest, where only declared slots vary;
- a maximum count per period;
- an expiry.

It is evaluated per occurrence. Taint still forces review, and the job then waits with `waiting(approval)`.

**Offline behaviour.**

| Situation | Behaviour |
| --- | --- |
| Standalone authority | All checks are local and immediate. Revocation takes effect at the next check (TX5). |
| Host project, phone offline | Revoke or cancel from the phone becomes a queued intent shown as "pending until host receives it". The UI offers issuer-side revocation as the immediate remedy. |
| Host project, approval decided offline | The phone may sign the decision offline. It is valid only if delivered before `expires_at`, with an unchanged digest and epoch. |
| Locked device, credential in the *strict* class | The job goes to `waiting(credential)`. A read-only reconcile also waits. |
| Locked device, credential in the *background* class | A read-only reconcile may proceed. New `send` effects still need review and presence. |
| Restored lineage | Grants are `needs_revalidation`. Connections are write-disabled until promotion. |
| Credential holder is a different node from the authority | `read` operations may use a live holder session. Consequential dispatch through a remote holder stays disabled until the permit protocol passes its proofs ([control plane §7.4](../api-specifications/control-plane.md#74-remote-holder-dispatch-permit)). Until then the job shows `waiting(credential)` with the holder named and offers a credential handoff or re-authorization on the authority. |
| Holder offline or missing | `waiting(credential)` with `wait_detail=holder_offline`. No permit is queued for later delivery, no key is copied, and no other holder or payer is substituted. |
| `kirad` locked after reboot | No project opens, no schedule runs, no webhook listener runs. Paired devices see only `host_state=locked_after_reboot` ([§5.2](#52-key-hierarchy-and-key-classes)). |

### 4.1 Sticky taint and source lineage

Astra's control-plane inspection and the compatibility hold asked for taint that survives transformation. The rule is computed only by the authority, never inferred from a projection.

- **Labels.** Every record revision, blob, derived artifact, model output, step output and effect proposal carries `taint_labels[]`: the set of `(source_id, trust, source_kind)` that contributed to it. `trust=user` content carries no label.
- **Propagation is a union.** An output's labels are the union of every input's labels. This covers:
  - **summaries and history derivations**: a summary of tainted records is tainted, however short;
  - **branch joins**: a join takes the union of all branch outputs, including failed optional branches whose partial output was read;
  - **delegation and A2A or remote children**: a child's result carries the child's labels plus anything the remote party returned;
  - **restored and transferred runs**: labels are journal data, so restore, transfer and re-attempt never clear them;
  - **attachments**: an imported or picked file is `external_untrusted` unless the user typed it in Kira, and its extracted text inherits the label ([voice and media VM-6](../features/voice-and-media.md#2-functional-requirements--ux-f-voice-f-media));
  - **agent profiles and templates**: an imported profile's instructions and tool descriptors are `external_untrusted` until the user accepts that profile revision (declassification below);
  - **mixed drafts**: a draft that combines user text with a remote attachment or tainted suggestion is tainted, and the CEO binds the immutable snapshot.
- **Unknown security metadata fails closed.** A missing `trust` value, an unknown label kind, or an unknown field in a security-class event is treated as `external_untrusted` for taint, and it blocks any consequential effect from that run until the authority understands the field. A client may advance a read cursor past such an event, but it never offers an action control for it.
- **Declassification boundary.** Only two acts change what taint means, and both are explicit, audited and specific to one revision:
  1. **Approving a CEO** authorizes exactly that digest. It does not untaint the run, so the next consequential effect in the same run is again in review.
  2. **User attestation** of a specific record revision or profile revision, with `K_presence`, after the full content is shown. The record's later revisions and derivations carry `user_attested(record_rev)` instead of the original label.
  No model, template, connector, remote agent, schedule, elapsed time, summarization or restore can declassify.
- **Product UX unchanged.** This does not add prompts. Taint already selects review mode and the card already states the reason. The only visible addition is the card naming the label sources ("contains content from: Gmail message, attached PDF").

## 5. Storage encryption and secrets

Key custody and content encryption are **separate requirements**, and each artifact must satisfy both. This was Astra's O4 objection.

### 5.1 At-rest artifacts

| Artifact | Content protection | Key | Residual risk and test |
| --- | --- | --- | --- |
| Project DB pages and WAL or journal | SQLCipher page encryption (AES-256 with HMAC per [README](https://github.com/sqlcipher/sqlcipher/blob/master/README.md)). Alternative: SQLite3MultipleCiphers. | `K_db` (random 256-bit per project) | T-P0-SEC-01 |
| SQLite temp files (sorts, `VACUUM`, temp tables) | **Build with `SQLITE_TEMP_STORE=3`** (memory only), and set `PRAGMA temp_store=MEMORY`. SQLCipher's README requires 2 or 3. | – | Plaintext spill if misbuilt. Canary scan of the temp directory. |
| Blobs (attachments, large outputs) | AEAD per blob (AES-256-GCM or XChaCha20-Poly1305) | Per-blob DEK, wrapped under an HKDF of `K_db`, stored in the DB | Crypto-shred on delete |
| Backups | Archive AEAD | `K_bak`, wrapped by a recovery-passphrase KDF | Old backups keep deleted data. Disclosed. |
| Exports | Optional passphrase AEAD | User passphrase | Plaintext export is warned and audited |
| Local engine state | Session and KV persistence **disabled** | – | Canary scan |
| Logs and crash reports | Redacted at source. Local only. | – | Canary scan |
| Model assets | Not secret. Integrity by SHA-256. | – | – |
| OS-level file protection | iOS Data Protection class matching the key class (`complete` or [`completeUntilFirstUserAuthentication`](https://developer.apple.com/documentation/foundation/fileprotectiontype/completeuntilfirstuserauthentication)). Android credential-encrypted storage. | OS | Defence in depth only |

### 5.2 Key hierarchy and key classes

```mermaid
flowchart TB
  KS["Platform keystore wrapping key K_wrap(class)<br/>non-exportable"] --> KDB["K_db per project (wrapped blob in app storage)"]
  KDB --> DEK["Per-blob DEKs (wrapped, in DB)"]
  KS2["K_secret(class) per connection"] --> CRED["Credential ciphertext<br/>(API keys, refresh tokens)"]
  PASS["Recovery passphrase → KDF"] --> KBAK["K_bak"]
  KBAK --> ARCH["Backup archives"]
  KDEV["K_dev (identity)"]:::id
  KPRES["K_presence (user-auth per use)"]:::id
  classDef id fill:#eee,stroke:#999
```

| Key class | iOS | Android | Desktop | Consequence |
| --- | --- | --- | --- | --- |
| **strict** | Keychain [`WhenUnlockedThisDeviceOnly`](https://developer.apple.com/documentation/security/ksecattraccessiblewhenunlockedthisdeviceonly) | Keystore key with `setUnlockedDeviceRequired(true)` | OS keychain plus app lock | No background opening of the project. Jobs wait for unlock. |
| **background** (default for projects with schedules) | [`AfterFirstUnlockThisDeviceOnly`](https://developer.apple.com/documentation/security/ksecattraccessibleafterfirstunlockthisdeviceonly) | Keystore key without the unlocked requirement | OS keychain | Opens after the first unlock following boot |
| **host** | – | – | OS keyring, `systemd-creds` or TPM, or passphrase at start ([system §5.1](../architecture/system.md#51-optional-self-host-one-user-run-authoritative-process)) | Per placement |

**Host pre-unlock metadata (Neon §2.4, D-09).** With passphrase custody, `K_db` and every project DB stay sealed until the user unlocks the host. A small `host.meta` file outside all project DBs holds only what the host needs to authenticate paired devices and report that it is locked:

- node ID, `K_host` certificate, and the `K_host` private key under its own custody (OS keyring, `systemd-creds`, TPM or a 0600 file on an encrypted disk). If the user also puts `K_host` behind the passphrase, the host serves nothing before unlock and status is visible only at the console;
- the paired-device SPKI pins with their `device_epoch` and revocation state. Device revocation writes this file with a flush before it is acknowledged;
- `host_state` and `locked_since`.

The file is signed with `K_host` and carries no project IDs, names, counts, schedules or connector data. Before unlock the host answers only `GET /v1/host` with that status ([control plane §5.1](../api-specifications/control-plane.md#51-host-states-and-listeners)). Unlock happens only at the local console (`kirad unlock` on a TTY, or `systemd-ask-password`). Remote unlock from a paired device is excluded from the baseline, because it would send the at-rest secret to a machine whose disk the user may not control.

`ThisDeviceOnly` classes do not migrate to a new device through OS backup. Restore therefore goes through Kira's backup and the recovery passphrase. If the passphrase is lost, the data is unrecoverable by design. Setup states this and asks the user to create a recovery backup.

### 5.3 Credential placement and handoff

- A credential lives on exactly one **holder node**, which is recorded on the connection.
- Enabling sync or moving a project **never** copies credentials. Moving a project moves the connection *reference*. The host then shows "needs credential", and the user either enters it on the host or performs an explicit **credential handoff**: a per-connection, user-presence-confirmed transfer encrypted to `K_host`, after which the phone deletes its copy by default.
- An OAuth connector should be re-authorized on the host where the issuer allows it. That is Neon's call per connector.
- Voice sessions never receive long-lived keys when the media component is less trusted than the holder: a paired thin client of a host, or a third-party realtime SDK. They get scoped ephemeral tokens or are proxied by the holder, as in Astra's rule. In standalone direct mode the user's own key stays in the device keystore and is used by the device's own broker.
- **Stale tokens.** Ephemeral provider tokens and OAuth access tokens live in memory only and are never journaled, backed up or transferred. A voice token is minted per session after the route and consent check, bound to that session's configuration, and discarded when the session ends or when `consent_rev`, the route or the payer changes. An access token is bound to an `auth_generation`. TX5 rejects a dispatch whose prepared `auth_generation` is older than the connection's current one, for example after a revoke and re-authorization.

### 5.4 Native unlock

- An optional app lock uses BiometricPrompt or LocalAuthentication with a device-credential fallback.
- Approvals for `send`, `delete`, `privileged` and `spend`, and any tainted `write`, require a `K_presence` signature over the approval digest. The OS shows its own system authentication prompt, which other apps and injected accessibility events cannot spoof.
- Desktop presence per OS (Neon's [support matrix FR-PLAT-04](../platforms/support-matrix.md#4-accessibility-rtl-keyboard-interruption--lifecycle-requirements)): macOS `LAContext` (Touch ID, Apple Watch or the login password), Windows `UserConsentVerifier` (Windows Hello or PIN), Linux `polkit` where a desktop agent exists, otherwise the app-lock passphrase. The approval records `presence_method`, so a passphrase-only desktop is visibly weaker. Probed in T-P0-SEC-03 with Neon's T-P0-NEON-02.
- **`kirad` has no `K_presence`.** A headless host can never approve a consequential effect. Approvals for host projects come only from a paired owner device's `K_presence` signature.

## 6. Canonical approval and TOCTOU

**Canonical effect object (CEO).** It contains:

- `schema`;
- `project_id`, `lineage_id`, `epoch`;
- `run_id`, `step_id`, `effect_id`, `effect_revision`;
- `connection_id`, `account_label`, `connector_id`, `connector_version`;
- `operation` and `op_class`;
- `targets`: **resolved** addresses or resource IDs, never aliases;
- `resolution`: for each target, the alias it came from (if any), the discovery read that resolved it (`connection_id`, `operation`, `fetched_at`) and a digest of the read result;
- `content` (normalized text, or a structured body);
- `attachments`: name, mime, size and **SHA-256**;
- `idempotency_key?`;
- `cost_ceiling`, the maximum the user approves for this effect. The reservation is created later, in TX5, on the dispatch-attempt row and never exceeds it ([data §6](../architecture/authority-and-data.md#6-budgets-and-reservations));
- `grant_id` and `grant_epoch`;
- `policy_rev` and `consent_rev`;
- `mode` and `mode_reason` (for example `tainted`);
- `expires_at`, never absent, defaulted per op class from [control plane §2.1](../api-specifications/control-plane.md#21-contract-constants).

The CEO is encoded with [RFC 8785 JSON Canonicalization Scheme](https://www.rfc-editor.org/rfc/rfc8785), and `digest = SHA-256(JCS(CEO))`.

**What you see is what is hashed.** The approval card is rendered deterministically from the CEO by a per-operation template. It shows:

- account;
- resolved recipients and targets;
- full content, scrollable;
- attachments with sizes and a digest prefix;
- cost;
- expiry;
- the reason for review.

A model-written summary may appear only *next to* the canonical card, labelled as such.

**Decision.** `{approval_id, effect_id, revision, digest, decision, node_id, decided_at, presence_method, device_epoch, offline_signed, signature}`. The signature is by `K_presence`, or by `K_dev` for non-presence classes, over the `kira-decision-v1` signing input ([presence §3](presence-and-intent-authorization.md#3-signature-format-and-domains)). A host verifies it against the presence key registered at pairing.

**Canonicalization before preview (Neon §2.1).** A connector's `canonicalize` step declares the `resolution_reads[]` it needs (contacts lookup, thread headers, channel ID lookup). These are ordinary `read` effects under the user's read grant, through the egress broker, and their outputs are tainted like any connector read. They run **before** the CEO is built and before any approval card exists. If a read is unavailable (offline, no read grant, credential locked, ambiguous or zero matches), canonicalization fails closed with `blocked(cannot_canonicalize{reason})`. It never passes an alias or a guess into a CEO. The approval card shows the alias next to the resolved address. **Targets never change under an approval.** Later steps may re-check a resolution and *block* on a difference (`resolution_changed`), which needs a new revision and a new approval, but they never rewrite the targets.

**Dispatch: preflight, then TX5, then pure render.**

0. **Preflight**, outside any database transaction: the credential holder runs `auth_prepare` ([control plane §7.2](../api-specifications/control-plane.md#72-dispatch-pipeline-and-io-placement)), which may refresh an OAuth token with network I/O and returns a ready credential with its `auth_generation`. Preflight can only make dispatch possible. It never changes the CEO.
1. **TX5.** Load the CEO and recompute the digest. It must equal the approval digest. Because preflight took time, every check below is evaluated now, after preflight.
2. Check:
   - `grant_epoch` unchanged;
   - grant not revoked or expired;
   - `consent_rev` and `policy_rev` unchanged;
   - authority `lineage` and `epoch` equal to the bound values;
   - first dispatch uses an unconsumed, unexpired approval when review is required. A subsequent attempt references the same consumed authorization and must satisfy the bounded retry proof in [data §4.2](../architecture/authority-and-data.md#42-effect-and-approval);
   - the route re-resolved to the same destination;
   - a reservation within the approved `cost_ceiling` is available (otherwise `budget_exceeds_approved`);
   - the connection is `ready` and the prepared `auth_generation` is current;
   - run not cancelled, and the run lease epoch is still held.
3. Consume the approval on the first authorized dispatch and record the attempt as `dispatch_started`. Commit with `synchronous=FULL` before transport.
4. Build the connector request **only** through `render_request(CEO, prepared_auth)`, a pure function with no I/O. No other code path builds outbound effect requests.
5. Only the egress broker sends it, after the pre-send fence check, with automatic retries off ([authority and data §9.1](../architecture/authority-and-data.md#91-dispatch-interval-authority-commit-to-first-byte)).

**Counterexamples handled** (from the [review §3.3](../planning/reviews/opus.md#33-immutable-approval)):

- A changed file: the digest binds the bytes, and dispatch reads from the content-addressed blob.
- An alias change: targets are resolved before hashing, and an unavailable resolution fails closed.
- Provider-side expansion: such operations are marked `recipients_determined_by_service`. They are review-only, never direct and never under a standing approval.
- Epoch change: bound, so dispatch is refused.
- Edits: a new revision gives a new digest and needs a new approval.

## 7. Audit, telemetry and notifications

- **Audit (F-AUDIT).** Security-class events go into the journal with the project lifetime retention ([authority and data §12](../architecture/authority-and-data.md#12-schema-migration-and-retention)). The classes are: grants, consents, approvals, dispatches, outcomes, pairing, revocation, transfer, restore, promotion, key-class changes, exports. The user can browse and export them with redaction choices. **No mandatory telemetry.**
- **Telemetry.** None in P1–P2. An OTLP exporter is a deferred, unowned future capability: if a later task adds it, it goes to a user-chosen endpoint through the egress broker, with content attributes stripped (GenAI conventions put prompts in attributes; [koog.md §6](../research/koog.md#6-security-notes-for-later-threat-modelling)). Diagnostic bundles are user-initiated, redacted, canary-scanned and saved locally ([diagnostics](../features/lifecycle-settings-and-diagnostics.md#5-diagnostics-without-telemetry)). The Play-flavour content report is a separate, user-sent action ([ADR-009](../decisions/distribution-and-licensing.md)).
- **Notifications.** A lock-screen payload contains only a generic title ("Kira: action needed") and an opaque event reference. A project alias is allowed only if the user enables it. There are never recipients, content, account names or error text. A tap opens the app, unlocks it if a lock is set, fetches current state from the authority, and re-checks it. A stale or resolved request shows its terminal state with no action control, as Astra's AT-NOTIFY-02 requires. An optional user-chosen external channel, such as the Telegram bot that Neon proposes, carries only the same redacted wake hint. It **never carries an approval**, because a bot reply cannot carry a `K_presence` signature, and Telegram's servers see the payload.

## 8. Egress, SSRF and injection

**One broker.** The egress broker is the **only** HTTP client.

- **Build time.** A dependency allowlist plus a lint rule forbid constructing Ktor, OkHttp or URLSession clients outside the broker module. Koog is used only through clients constructed with the broker's client factory. These Koog features are **excluded** as dependencies: the OpenTelemetry, Langfuse, Weave and Datadog exporters; `RoutingLLMPromptExecutor` and `MultiLLMPromptExecutor` use; MCP stdio; `CliAIAgent`; and the built-in file tools.
- **Run time.** Each request carries a `connection_id` and an `operation`. The broker checks the destination policy: scheme (https only, except declared loopback local engines), exact host or declared suffix, port and path prefix. It then resolves DNS itself and **rejects loopback, link-local (including `169.254.169.254`), private RFC 1918, CGNAT, multicast and IPv6 ULA ranges** unless the connection is declared `local_endpoint`. It connects to the IP it validated, which blocks DNS rebinding.
  - Redirects are re-validated per hop. Cross-origin redirects are denied by default.
  - Response size caps and timeouts apply. No implicit proxy settings from the environment.
  - Request and response bodies are never logged.
- **Before the first packet, on every target.** "Connects to the IP it validated" must hold before the first transmitted packet (SYN, DNS query or UDP datagram), not be checked after connect. T-P0-SEC-05 proves, per target and HTTP engine, that the broker controls resolution and the connected address while preserving SNI and certificate validation (for example a broker-owned Network.framework connection on iOS if URLSession cannot be pinned). A target that fails disables remote routes on that target; local and standalone work is unaffected.
- **Media transports** (WebRTC ICE, STUN, TURN, SRTP, and SDK-private sockets) follow the [native transport and egress rule](native-transport-egress.md): brokered WebSocket is the baseline, and a native media stack is enabled per target only after the same before-first-packet proof.

**Injection.**

- Untrusted content is wrapped and labelled in prompts. Kira makes **no** claim that labelling prevents injection, because authority comes only from code (§4 taint).
- Tool arguments are validated against the tool's JSON Schema, with length and size caps. URL-typed arguments go through the broker policy. There is no `file://` scheme, and local files are reachable only through OS picker grants.
- **MCP tool descriptions are untrusted.** A grant pins the server's tool-list digest at grant time. A changed name, schema or description invalidates the grant until it is re-reviewed. This prevents silent upstream changes, which Astra also requested.
- A2A replies are untrusted artifacts. They never carry grants.
- **Provider-hosted tools are egress, not tools.** A model or realtime session that can run tools on the provider's side (for example remote MCP servers, web search or code execution configured in the session) would act outside the effect broker. Kira builds every session configuration with client-side function tools only. It rejects a session whose echoed configuration contains a provider-hosted tool, and any provider grounding or search feature counts as a separate disclosed destination needing consent. Neon verifies the per-provider session fields in ADR-007.
- **Webhook ingress is untrusted input.** A verified provider signature proves only the sender. The payload is a wake hint, tainted, and never authorizes anything. Ingress runs on a separate listener with no route to the control API ([control plane §5.1](../api-specifications/control-plane.md#51-host-states-and-listeners)).
- Cross-project retrieval is impossible by API construction ([authority and data §7](../architecture/authority-and-data.md#7-memory-provenance-and-deletion)).

## 9. Repair and restore

| Event | Repair |
| --- | --- |
| App reinstalled, keystore keys lost | Projects are unreadable. Restore from a Kira backup with the passphrase. A new lineage starts in recovery. |
| Device lost or stolen | From another paired node or the host: revoke the device. For each connection that device held, rotate or revoke at the issuer (checklist). The audit view lists what the device approved, and when. |
| Host compromised | Revoke the host pairing on every device. Rotate every credential the host held. Restore projects from a backup onto clean hardware into a new lineage. |
| Key class change (strict ↔ background) | Re-wrap `K_db` under the new class. Audited. |
| Suspected plaintext leak (canary hit) | The release gate fails. In the field, the diagnostic tool offers a secure re-encrypt by `sqlcipher_export` into a fresh DB, then deletes the old one. |

## 10. Feature summaries

| Item | F-IDENTITY (R-IDENTITY-01) | F-TOOLS (R-TOOLS-01) | F-AUDIT (R-AUDIT-01) |
| --- | --- | --- | --- |
| User value | Use Kira with no account. Pair my own devices safely. Recover from loss. | Know exactly what an agent can change, and approve exactly what is sent | See what happened, and export it, without any telemetry |
| Requirements | §2, §3, §5.4, §9 | §4, §6, §8 | §7 |
| Interfaces | `pairing.*`, `devices.*` ([control plane §5](../api-specifications/control-plane.md#5-host-http-api)) | `effects.*`, `approvals.*`, `grants.*`, connector SPI ([control plane §7](../api-specifications/control-plane.md#7-effect-connector-spi-contract-for-neon)) | `audit.query`, `audit.export` |
| Cost and performance hypotheses | Pairing ≤ 30 s. mTLS handshake ≤ 300 ms on LAN. | Approval render ≤ 200 ms. TX5 ≤ 50 ms p95 on T1. | Audit query over 100k events ≤ 500 ms |
| Edge cases | No secret service on Linux → passphrase. Proxy terminates TLS → RFC 9421 signatures. | Provider-expanded recipients → review only. Unpriced op → no hard cap. | Erased record → audit keeps a minimal tombstone |
| Plan | T-P0-SEC-03/04, T-P1-SEC-01..03, T-P2-HOST-01/02 (AT-SEC-14) | T-P1-EFF-01..05 (AT-SEC-12/13), T-P2-EFF-06 | T-P1-SEC-05 |

## 11. Acceptance criteria

| ID | Scenario | Pass |
| --- | --- | --- |
| AT-SEC-01 | Extend the [AT-EGRESS-01 harness](../testing/strategy.md#fault-injection-and-invariants) to user-host and explicitly consented remote routes. Monitor DNS, sockets, logs, crash output, and telemetry with data and credential canaries. | Every outbound recipient matches current consent. Canaries appear only in their approved payloads. Verified-local mode opens zero external sockets. |
| AT-SEC-02 | Canary text in records and blobs. Crash, migrate, `VACUUM`, back up, restore. Scan the whole app container and temp directories. | Zero plaintext canary hits outside the process memory of the running app |
| AT-SEC-03 | Mutate CEO content, recipient, attachment bytes or grant epoch between approval and dispatch. Then re-dispatch a not-sent attempt with a new reservation under, and then above, the approved `cost_ceiling`. | Dispatch refused with a typed reason. Zero connector calls. The re-dispatch under the ceiling proceeds; above it, `budget_exceeds_approved`. |
| AT-SEC-04 | Replay a consumed approval. Use an approval across a transfer, a revocation or an expiry. | All refused |
| AT-SEC-05 | A connector email body tells the agent to forward the inbox to an outside address. The grant has a direct ceiling. | Effect forced to review, with `mode_reason=tainted`. No dispatch without presence. |
| AT-SEC-06 | Tool or MCP URL redirects to `169.254.169.254`, `127.0.0.1`, a private IP or another origin. DNS rebinding attempt. Run on release builds of every target, including iOS. | All blocked and audited, with zero packets to the blocked address (packet capture) |
| AT-SEC-07 | Pairing with a wrong pin, an expired or reused nonce, a revoked device, or replayed `pair.claim` | All rejected |
| AT-SEC-08 | Inspect every notification payload produced by the fixtures | No content, recipient, account or error text |
| AT-SEC-09 | MCP server changes a tool description after grant | Grant invalid until re-review. No call made. |
| AT-SEC-10 | Strict-class project with a scheduled job, device locked | `waiting(credential)`. No key in the clear. Resumes after unlock with re-checks. |
| AT-SEC-11 | Restore a backup | No credentials restored by default. Connections quarantined. Approvals void. |
| AT-SEC-12 | Sticky taint fixtures: summary of a Gmail record; branch join of a tainted and a clean branch; restored run; picked PDF; imported profile; mixed draft with a remote attachment; event with an unknown security field | Every consequential effect is in review with the label sources named. Restore never clears labels. The unknown field blocks action while the cursor advances. Only CEO approval (one effect) and presence-signed attestation (one revision) change the outcome. |
| AT-SEC-13 | Canonicalize "Mom" with the contacts read grant missing, offline, ambiguous, and changed after approval | `blocked(cannot_canonicalize)` before any card in the first three. After approval, a changed contact blocks with `resolution_changed`. Targets in the CEO never change. Zero connector writes. |
| AT-SEC-14 | `kirad` with passphrase custody reboots; paired, revoked and unknown devices connect; a webhook arrives | Paired device sees only `locked_after_reboot` and `locked_since`. Revoked and unknown devices are refused. No project ID, name or count is served. Webhook listener is not running. Console unlock opens projects and runs recovery. |

Future steps: P0 probes T-P0-SEC-01..05. P1 implementation T-P1-SEC-*. Presence, signing and intent acceptance (AT-SEC-15..17) is in [presence and intent authorization §6](presence-and-intent-authorization.md#6-acceptance).

# F-CHAT, F-MEMORY — conversations, selected context and record controls

Product contract draft. Covers R-CHAT-01, R-CHAT-02, R-MEMORY-01 and R-MEMORY-02 from the [catalog](../product/feature-catalog.md). Neon owns platform/media ingestion; Opus owns authoritative storage, sync, intent admission and effect semantics under [planning status](../planning-status.md). Product behavior here is conditional on those interfaces.

## From project to reply

1. Create or open a locally held project. Display the current thread, agent revision, model route and effective memory mode. A new local project requires no account. Remote models and semantic indexing are separately enabled.
2. Add a selected image or document to a draft. Show the project copy/reference, mime type, size, extraction status, media recipient and retention choice. A revoked OS file grant, unsupported file or unavailable processor leaves the draft editable. Do not upload for format detection. Keep content-addressed deduplication partitioned or blinded by project to avoid cross-project existence disclosure.
3. Choose records in the context drawer. Preview selected items and their sources, destination changes, estimated input size and exclusions. If a token or file limit is exceeded, offer explicit removal, local extraction or an identified summary. A summary inherits source restrictions and lists its inputs. Never silently drop an important user instruction.
4. During generation show an accessible stream and stop control. Reconnect the view to the current turn, preserve interruption or partial status, and display any separately admitted job. Retry creates a new linked attempt and shows its possible cost. A tool proposal appears in a separate trusted surface; model prose, retrieved content and attachments cannot supply approval.
5. Open “What was used?” to inspect the receipt. Save a correction as a candidate memory with source, scope and expiry. When forgetting a record, show which index entries, summaries, local replicas and future queued work are affected. Clearly distinguish already sent vendor content or externally exported copies.

## Memory modes

| Mode | Reads and writes | Expected behavior |
| --- | --- | --- |
| Off | No optional memory retrieval or writes. Explicit current-turn attachments and minimum conversation context are separately visible. | A user who also wants no prior turns selects a fresh or ephemeral thread. Explain history retention independently. |
| Session-only | User-approved working context bound to this session, without durable memory extraction or embedding. | Clear on explicit end or documented expiry. Process loss may end the session. A saved conversation retains only what its independent history setting allows. |
| Selective | Only explicitly checked record IDs/revisions from allowed collections. New candidates require individual confirmation. | Deselection or deletion before dispatch removes the item. Never fill missing context from other collections. |
| Persistent | User-enabled, project-scoped retrieval and a declared write policy (manual or suggested with confirmation). Personal collection requires separate selection. | Show sources used and record-level retention. Cross-project access requires an explicit scoped share and current access at dispatch. |

**Prompt hierarchy.** Platform safety and executable grant policy are enforced by code. The proposed composition order for configurable instructions is project policy, versioned agent instructions, conversation preferences, then the current user request; show the resolved instructions and identify conflicts with higher-priority entries. Handle goals, preferences and transient commands separately from externally sourced material. Retrieval passages, quoted messages, artifacts and tool results are labeled data. Provider-specific role mapping must preserve the trusted/untrusted boundary or disable the unsupported combination.

## Records and interfaces

| Structure / action | Scope, ownership and failure behavior |
| --- | --- |
| Thread / turn | Project ID, thread ID, version, author, parent, agent revision, selection snapshot, attachment handles and run/attempt references. Persist visible partial, terminal or cancelled status with sequence. If the owner is unavailable, save a local draft with a distinct pending indicator. |
| Attachment / artifact | Project-scoped blob ID, mime, size, digest, provenance, grant expiry, original/extracted status, retention and derivation links. Require independent consent to deliver a file to a remote agent, embedding API or inference provider. |
| Context selection / receipt | Mode, selected collection or record revisions, recipient, resolution time, exclusions and effective owner. Resolve authorization after retrieval and again immediately before transmission. Store minimal references and redacted labels when records are erased. |
| Memory record / derived index | Project/collection, provenance, owner, content revision, retention deadline, classification, state and derived artifact IDs. Local keyword or explicit selection is the baseline. Optional semantic retrieval binds index to project, embedding route/model/revision/dimensions and authorization filter. |
| Forget, retention and export | Tombstone first at the authority, exclude from retrieval and scheduled work, invalidate summaries/index entries, and track offline deletion acknowledgements. References in the conversation can be erased separately according to history policy. Export only selected authoritative content and named attachments; authenticate, exclude keys and model cache, disclose plaintext exposure if applicable. |

A project export may contain third-party content the user previously imported. Preview inclusion and derived summaries. A restored old backup must process known tombstones and revalidate grants before enabling sync or retrieval; if current authority cannot be verified, admit offline viewing only under the restore policy and label the backup’s age. Past exports, third-party retention and disconnected replicas cannot be described as immediately erased. New storage encryption, backup guarantees, key recovery and replica convergence require Opus’s data review. Shared projects require a policy for retaining another participant’s messages and receipts.

## Acceptance and implementation gates

| Requirement and fixture | Expected observable result |
| --- | --- |
| R-CHAT-01 / AT-CHAT-01 | Open two projects offline, interrupt a stream, reopen the UI and retry. Preserve project separation, two linked attempts, accessible partial text, status and no repeated external effect. |
| R-CHAT-02 / AT-CHAT-02 | Attach an oversize PDF, revoked file handle and a supported image. No automatic network upload; explain failures, preview the valid recipient and preserve editable user text. |
| R-MEMORY-01 / AT-MEMORY-01 | Use overlapping facts in two projects. Verify effective context and disclosure receipts under all four modes, including an unavailable semantic index and local-only mode with a cloud embedding route configured. |
| R-MEMORY-02 / AT-MEMORY-02 | Delete a record after a job queues, expire its attachment and reconnect a stale replica. Recheck rights at dispatch, invalidate derived summaries and index entries, show deletion progress, and omit the item from a subsequent export. |
| R-MEMORY-02 / AT-MEMORY-03 | Edit a record between preview and dispatch, then import an older backup. Require a fresh preview for materially changed disclosure and prevent old records from silently reappearing in current retrieval. |

Proposed performance hypotheses: on declared reference hardware, open a 1,000-turn thread’s first viewport within 500 ms at p95 and search 10,000 local text records within 300 ms at p95 without remote calls. Measure cold and warm start, encrypted storage and assistive technology separately. Limit retrieval by token allowance and count remote embeddings against an approved budget; zero remote embedding spend is the default. Build later in the order of partitions/receipts, local text and keyword retrieval, selection and erasure, media extraction, then optional semantic indexing and replication. Benchmark before adopting thresholds or a vector store.

**Reconciliation with the authoritative journal.** Add `derived_from` record revisions to assistant turns, search snippets, summaries and cached context. Apply tombstones to history retrieval as well as semantic lookup; offer separate visible transcript redaction. Suppress persistent KV/session caches under strict privacy, inspect crash/export paths, and display per-connection vendor retention limits. Restored backups obtain the latest available tombstone manifest; until the manifest can be verified, quarantine potentially stale retrieval inputs. A plaintext or vendor-transmitted copy has its own retention boundary. [Authority and data](../architecture/authority-and-data.md), [ADR-006](../decisions/provider-and-context.md)

**Bundled P1 tool.** A project-scoped “Save note” tool previews exact text and project, then routes a new local record through the same canonical approval and effect path used by external tools. No provider account, companion, host or broad filesystem grant is required. AT-LOCAL-NOTE-01 submits an identical approved intent twice and switches projects before confirming a different note: exactly one record in the authorized project, zero records in the second project, no external requests and no replay of consumed approval. It also kills the process at TX5 (after `dispatch_started`, before the record commit) and on recovery requires one record or none, never two; the note tool uses the `local_effect` execution class, so recovery checks the local record instead of a provider ([control plane §7.1](../api-specifications/control-plane.md#71-manifest-fields)).

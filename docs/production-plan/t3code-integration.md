# T3 Code integration feasibility and design (deliverable F)

Author: Opus 5.5 (High). Date: 2026-11-28 (Africa/Cairo). Status: accepted planning input. The decision is [ADR-017](../decisions/production-phasing.md#adr-017-t3-code-is-the-r1-external-agent-integration-read-and-control). This report updates the 2026-11-23 [T3 reuse research](../research/t3code-reuse.md), which was based on v0.1.11.

**Verdict.** Every requested R1 operation is feasible through T3's documented outside-agent MCP API, except **answering T3's own approval prompts**, which T3 does not expose to outside agents. The integration needs **no bridge, fork or UI automation**. The hard constraints are networking (OAuth needs `https` or localhost) and mobile OAuth redirects (custom schemes are refused). Both have workable designs, listed below, and spike T-R1-T3-01 proves them before M4.

## 1. Evidence base

- Source: `pingdotgg/t3code` tag `v0.1.13` (stable, 2026-11-26, commit `bc0f04da94f64b5e487c598761a43b4cf06b2ac9`). The nightly `v0.1.14-*` exists and is not relied on.
- User docs: `docs/user/outside-agents.md`, `remote-access.md`, `permission-modes.md`.
- Contracts: `packages/contracts/src/orchestratorMcp.ts`, `auth.ts`, `milestones.ts`, `providerPolicy.ts`.
- Server: `apps/server/src/mcp/McpHttpServer.ts`, `McpOAuth.ts`, `McpInvocationContext.ts`, `milestones/MilestoneEvents.ts`, `toolkits/environment/tools.ts`, `auth/EnvironmentAuth.ts`.
- The source clone was read as data only. No T3 code was executed.

"Verified" below means confirmed in source or official docs at v0.1.13. It does **not** mean tested against a running server; that happens in T-R1-T3-01 and T-R1-QA-02.

## 2. Requested capability matrix

| Request (directive §7) | T3 mechanism (v0.1.13) | Kira R1 plan |
| --- | --- | --- |
| Discover or configure environments | Manual URL ("Copy MCP URL"). Localhost on the same desktop. T3 Connect or Tailscale addresses. No mDNS or Bonjour advertisement for outside agents was found. | Manual add, plus probing `https://localhost` and `http://127.0.0.1:<port>` on desktop. Discovery limits are documented (§6). |
| Identify machines | `t3_environment_read` → `environmentId`, `label`, `serverVersion`, `platform` | Machine identity = `environmentId`, pinned at pairing (§6) |
| List machines and status | Kira-side list, with health from `t3_environment_read` and HTTP reachability | Machines screen |
| Project or conversation → machine | Each thread belongs to one environment. Linked environments (Labs beta) can proxy others. | Kira caches per machine. Linked environments are not used in R1. |
| Switch machines | Kira-side selection | Per-chat binding and a global filter |
| List projects and threads | `t3_project_list`, `t3_thread_list` (`projectId` or `allProjects`, `statuses`, `cursor`, `limit` ≤ 100) | Read model (§7) |
| Read messages | `t3_thread_read` (`view` messages or activity, `afterPosition`/`beforePosition`, `limit` ≤ 100, `maxCharsPerItem` ≤ 20,000) → items with `position`, `nextPosition`, `hasMore`, `recentRuns` | Paged read and cache |
| Recent events and progress | MCP Events `events/poll` with `cursor`. Milestones `thread.run_settled`, `thread.needs_input`, `thread.input_resolved` and others. | Monitor (§9) |
| Create conversations | `t3_thread_launch` (project, prompt, provider and model, modes, `clientRequestId`) | Effect plus approval |
| Send and continue | `t3_thread_send` (`mode`: `auto`/`queue`/`steer`/`restart`, optional `outputSchema`, `clientRequestId`) → `runId`, delivery | Effect plus approval |
| Monitor active agents | `t3_thread_list` statuses plus events, and `t3_thread_wait` (`runId`, `timeoutMs`, `untilOutput`, `untilDelegatedWorkSettled`) | Watchers plus a bounded wait |
| Completion and failure | `thread.run_settled` outcome (completed, failed, interrupted, cancelled). `recentRuns` in reads. | Inbox and notifications |
| Structured results | `outputSchema` on send, returned by wait and read | Result cards |
| Cancel or interrupt | `t3_thread_interrupt` (`runId`, or `stop: true` for all work) | Interrupt by run ID only |
| Search | `t3_thread_search` | Search inside a machine |
| Pending approvals or inputs | `t3_pending_request` (read). Answering is **not available** to outside agents. | Show the pending request and deep-link to T3 (§11) |
| Efficient updates | Events poll with cursor, and delta reads by position | §7, §9 |

## 3. Options evaluated

| Option | Assessment | Decision |
| --- | --- | --- |
| **Outside-agent MCP API (`/mcp`)** | Official and documented for third-party agents. OAuth with scoped access levels. Includes events. Protocol `2025-06-18` is supported by the Kotlin MCP SDK 0.16.0. | **Chosen** |
| T3 WebSocket RPC used by T3's own apps | Internal contract, browser-session auth, and it changes with app releases | Rejected (undocumented for third parties) |
| `t3 thread` host CLI over SSH | It needs no auth on the host (it trusts the local user), so it bypasses T3's access levels. It also needs an SSH key on the phone. | Rejected for R1. A possible R3 companion path, with the user's explicit consent. |
| UI automation of the T3 app | Brittle and against the brief | Rejected |
| Kira bridge process on each machine | Not needed, because `/mcp` covers the operations. It would add install burden. | Not needed. R2 Kira Home may proxy for background monitoring. |
| Webhook subscriptions (`events/subscribe`) | They need a public `https` receiver. That conflicts with R1's no-server topology. | R2 (Kira Home receiver) |

## 4. Integration architecture

```
Kira Core
 └─ domain/t3 (T3Service: machines, read model, effects, watchers, summaries)
     └─ integrations/t3code
         ├─ T3Client (typed wrappers per tool; DTOs from orchestratorMcp.ts schemas)
         ├─ T3Projection (cache writer: projects, threads, items, cursors)
         ├─ T3EffectAdapter (launch/send/interrupt → effect broker; reconciler)
         ├─ T3Monitor (events/poll loop, fallback list polling, notification mapping)
         └─ T3Summarizer (delta summaries with checkpoints)
     └─ integrations/mcp-client (session per machine, OAuth, raw JSON-RPC for events/*)
         └─ core/net egress broker (Ktor; allowlisted machine origins only)
```

- **One MCP session per machine.** It uses `StreamableHttpClientTransport` and negotiates protocol `2025-06-18`. T3 also offers `2026-07-28` (stateless), which Kira adopts when the SDK supports it. Kira sends no `Origin` header, because T3 returns 403 to requests that carry one.
- **Header on every request:** `T3-Mode-Limit: <runtimeMode>/<interactionMode>`. Its value is derived from the per-machine setting, with default `approval-required/default`. T3 only narrows from this header, so it is a second guard beside the OAuth grant.
- **Typed DTOs** are generated by hand from the Effect schemas in `orchestratorMcp.ts`. A contract test validates them against recorded responses from a pinned T3 (T-R1-QA-02). Unknown fields are ignored and missing required fields fail closed.

## 5. Authentication and pairing

T3 behavior verified in `McpOAuth.ts` and `EnvironmentAuth.ts` at v0.1.13:

- OAuth 2.1 authorization code with PKCE S256. Dynamic client registration at `/oauth/mcp/register`. No client secret.
- Grant type `authorization_code` only: no refresh token. MCP client sessions last 30 days, and users revoke them in **Settings → Sharing & access**.
- Redirect URIs must be `https` (exact match) or loopback `http` (`127.0.0.1` or `localhost`, port ignored). **Custom URL schemes are rejected.**
- The environment address must be `https` or `localhost` for OAuth to complete. Plain `http` LAN or Tailscale IP addresses cannot complete OAuth (stated in `outside-agents.md`).
- Approval happens on T3's sign-in page, through a T3 Connect account, an already-authorized browser, or a one-time pairing code (`t3 auth pairing create`). The code prefix encodes the access level (`READ-`, `SUPERVISED-`, `EDITS-`, `AUTO-`, `FULL-`).
- Scopes are `orchestration:read` (read-only), plus `orchestration:operate` (Supervised, Auto-accept edits, Auto), plus `settings:write` and `source-control:write` (Full access). There is no per-project grant.

Kira flows:

| Platform | Redirect | Flow |
| --- | --- | --- |
| macOS desktop (and the CI-only Windows and Linux builds) | `http://127.0.0.1:<ephemeral>/t3/callback` | Kira starts a one-shot loopback listener bound to 127.0.0.1, then opens the system browser. The listener accepts exactly one request whose `state` matches, then closes (timeout 5 min). |
| iOS | Primary: `https://links.<kira-domain>/t3/callback` as a Universal Link (AASA path `/t3/callback`). Alternative under test: loopback inside `ASWebAuthenticationSession`. | `ASWebAuthenticationSession` with `callback: .https(host:path:)` (iOS 17.4+). On iOS 17.0–17.3 the Universal Link opens the app. |
| Android | Primary: `https://links.<kira-domain>/t3/callback` as a verified App Link (`assetlinks.json`). Alternative: loopback listener while Custom Tabs is open. | Custom Tabs, with the App Link intent filter `autoVerify="true"` |

Notes on the static link domain:

- It serves only `/.well-known/apple-app-site-association`, `/.well-known/assetlinks.json`, a human-readable fallback page, and the release manifest and catalog.
- If the OS fails to hand the link to the app, the browser loads the fallback page. The authorization `code` then appears in that host's access log. The exposure is bounded: the code is single use, expires in 60 s, and is useless without the PKCE verifier, which never leaves the device. The fallback page also tells the user to retry.
- The domain is hosted as static files (for example GitHub Pages) with access logs disabled where the host allows it.

The redirect URI is registered per machine through DCR, so each machine knows Kira as a distinct client named "Kira on <device name>".

Token custody:

- The access token goes into the platform keystore, keyed by `machine_id`. It never enters the store DB, logs or backups (unless the user opts in).
- Expiry is tracked. Seven days before the 30-day expiry, the inbox shows "Re-approve Kira on <machine>". When it expires, Kira shows "Signed out" and offers re-pairing. There is no silent re-auth, because a refresh grant does not exist.

Revocation:

- **Kira side:** Remove machine deletes the token, cache, cursors and watchers, and best-effort calls nothing on T3 (T3 has no client self-revoke endpoint for outside agents). Kira then shows how to revoke in T3's Sharing & access settings.
- **T3 side:** a revoked session returns 401 or 403 on the next call, and Kira marks the machine signed out (AT-T3-07).

## 6. Machine identity, discovery and management

- **Identity.** `machine_id` is a Kira ULID. It is bound at pairing to the tuple:
  - `environmentId` (from `t3_environment_read`).
  - The canonical origin (scheme, host, port).
  - The OAuth client ID.
- **Identity check on connect.** If `environmentId` differs for the same URL (a reinstall, or a different machine behind the address), Kira refuses to use the cache and asks the user to confirm "This looks like a different machine". It never merges caches.
- **Labels.** The display name defaults to T3's `label` and can be overridden in Kira. `serverVersion` and `platform` are shown.
- **Discovery.**
  - Desktop probes `https://localhost` and the default T3 local port for `/mcp` (with the user's consent at onboarding).
  - Users paste a URL (from T3's "Copy MCP URL"), scan a QR code containing it, or choose T3 Connect and paste the environment address.
  - No network-wide scanning happens.
  - mDNS discovery is not available from T3 for outside agents (none found in v0.1.13), so Kira does not invent it.
- **Status.** `online` means the last call succeeded within 2 min. Kira also shows `unreachable` (network), `signed_out` (401/403), `incompatible` (version below the minimum, or a missing required tool from `tools/list`) and `degraded` (events unavailable, polling only).
- **Per-machine permissions in Kira** are a subset of the T3 grant: read, launch, send, interrupt. Default when the grant is Supervised: read, launch and send with approval, and interrupt with confirm. A Full-access grant is shown in red and requires an extra confirmation during pairing.
- **Switching.** Chats can bind to a machine and project. The machine list has an "All machines" aggregate view. Every T3 item is shown with its machine name so identities are never ambiguous.

## 7. Read model, cache and deltas

The read model is held in these tables:

- `t3_project_cache(machine_id, project_id, name, path_hint, updated_at)`
- `t3_thread_cache(machine_id, thread_id, project_id, title, status, updated_at, last_position, last_seen_position, watched)`
- `t3_item_cache(machine_id, thread_id, position, kind, role, text_excerpt ≤ 4 KB, run_id, created_at)`, a bounded rolling window of the latest 500 items per watched thread, encrypted like everything else
- `t3_cursor(machine_id, events_cursor, events_ok_at)`
- `t3_summary_checkpoint(machine_id, thread_id, upto_position, summary_json, model_route, created_at)`

How deltas work:

1. "What changed since I last looked" reads `t3_thread_read(threadId, view=messages, afterPosition=last_seen_position, limit=100)` and pages while `hasMore`.
2. Activity is read with `view=activity` when the user asks about tool or file work.
3. "Since yesterday" maps the time to a position using the cached `created_at` of items. If the window is not cached, Kira reads backwards with `beforePosition` until it passes the time.
4. `last_seen_position` advances only when the user actually views the summary or the raw items.

Size control:

- `maxCharsPerItem` is set to 4,000 for summarization reads. Raw view uses the default.
- Items larger than that are summarized from their excerpt plus T3's own metadata. Kira never fetches more than the summary needs.

## 8. Operations: read, create, send, interrupt

| Operation | Call | Kira safeguards |
| --- | --- | --- |
| List | `t3_thread_list(allProjects: true, statuses?, limit: 100, cursor)` | Cached for 30 s for status queries. Refreshed by events. |
| Read | `t3_thread_read(...)` | Results are **tainted** in the orchestrator |
| Launch | `t3_thread_launch(projectId, prompt, provider/model?, runtimeMode: "approval-required" (default), interactionMode, clientRequestId)` | Effect `t3.launch`: CEO → approval → dispatch. The modes never exceed the per-machine setting, and the header guards them too. |
| Send | `t3_thread_send(threadId, message, mode: auto, outputSchema?, clientRequestId)` | Effect `t3.send`. A standing allow per thread is possible but never applies in a tainted run. |
| Wait | `t3_thread_wait(runId, timeoutMs ≤ 60000, untilOutput)` | Only in the foreground on user request ("send and wait"). Never in a model loop. |
| Interrupt | `t3_thread_interrupt(threadId, runId, clientRequestId)` | Effect `t3.interrupt`, confirmed with one tap. `stop: true` (all work) only from an explicit "Stop everything on this thread" action with a second confirm. |
| Pending request | `t3_pending_request(threadId)` | Shown read-only, with "Open in T3" |

Idempotency:

- `clientRequestId = "kira:" + effect_id + ":" + revision`.
- T3 replays a request with the same ID instead of duplicating it. That is verified in the contracts as "clientRequestId replay" and is proven against a real server in T-R1-QA-02.
- After `outcome_unknown`, Kira first reads the thread for a run or message tagged by the replay. If it is not found, the user may resend with the **same** ID, which is safe by replay semantics (AT-T3-04).

## 9. Monitoring and events

- **Primary path: `events/poll`.** Kira sends raw JSON-RPC through the MCP session: `cursor`, `maxEvents: 200`, `maxAgeMs`, with filters `threadIds` (watched) or `projectIds`. It handles `truncated: true` (the buffer of 1,000 milestones overflowed, or the server restarted) by doing a full `t3_thread_list` resync. The new cursor is persisted after each batch is applied, in the same transaction.
- **Cadence.** 5 s while a watched thread is running and the app is foreground. 30 s when idle and foreground. The desktop menu-bar monitor uses 10 s when running and 60 s when idle. On phones, background refresh is opportunistic (WorkManager ≥ 15 min, `BGAppRefreshTask`).
- **`events/stream`** (long-lived) may replace polling on desktop if the spike shows it is stable through the SDK transport. Polling remains the fallback.
- **Fallback when events are unavailable** (older server, or a disabled extension): poll `t3_thread_list` and compare `status` and `updatedAt`.
- **Mapping:**
  - `thread.run_settled` (completed or failed or interrupted or cancelled) → inbox item, plus a notification if the thread is watched, then an "auto-summary on open" flag.
  - `thread.needs_input` (approval or user input) → a high-priority notification ("Agent on studio-mac needs your approval in T3"). The inbox item has an "Open in T3" action.
  - `thread.input_resolved` → clears that item.
  - Other milestones (guest requests, PR watch, workflow) are stored but not notified in R1.
- **De-duplication.** Each milestone carries a stable ID. Kira keeps a 7-day seen-set per machine, so a re-delivered event never produces a second notification.

## 10. Summaries ("meaningful, not dumps")

- **Input:** the delta items (excerpts), `recentRuns` and thread metadata, plus the previous `t3_summary_checkpoint` for that thread, which serves as "what we already know".
- **Model:** the Fast route, with a fixed JSON output schema:

  ```json
  { "headline": "", "done": [], "in_progress": [], "changed_files": [], "tests": {}, "blockers": [], "needs_you": [], "next_suggested": [] }
  ```

  The schema is rendered as a card, and a "Read raw" link is always present.
- **Incremental.** A new checkpoint = previous checkpoint + delta, so long threads never get resummarized from the start (the directive's "since yesterday" example). The checkpoint stores `upto_position`. A full resummary happens only when the user asks or when the checkpoint is older than 7 days and the delta exceeds 400 items.
- **Accuracy rules.** Every claim in `done`, `blockers` and `needs_you` must cite an item position, and the UI links each bullet. Claims without a citation are dropped. The T3 eval set (AT-T3-03) scores correctness.
- **Multi-machine status** ("which agents are still working?") is answered **without a model** whenever possible. It is a deterministic aggregation of cached statuses, rendered as a table. The model is used only to phrase an answer when the user asked conversationally, and it receives the compact table, not transcripts.

## 11. Permissions, safety and the approval gap

- Kira never exceeds the OAuth grant and normally narrows it, through the per-machine toggles and `T3-Mode-Limit`.
- **T3 approval prompts are answered only in T3.** Outside agents cannot answer them (no tool exists, and the thread-bound tools are excluded). Kira's design:
  - Surface `needs_input` quickly.
  - Show the request details from `t3_pending_request`.
  - Offer "Open in T3" (the T3 desktop app, `app.t3.codes`, or the T3 mobile app with the thread link).

  This keeps T3's security boundary intact. Proposal for upstream: a scoped `t3_pending_request_respond` for outside agents with a separate scope. Kira would adopt it only through a T3-sanctioned API.
- T3 transcripts are untrusted input. A thread's text cannot cause Kira to send, launch or interrupt without user approval (AT-T3-08).
- No secrets are ever sent to T3 by Kira (`request_secret` is thread-bound and not callable by outside agents anyway).

## 12. Errors, reconnection and degradation

| Condition | Behavior |
| --- | --- |
| Network unreachable | Machine `unreachable`. Cached views show "as of". Effects stay `proposed` until online. Nothing is queued silently: the user chooses "send when online". |
| 401 or 403 | Machine `signed_out`. Watchers stop. Inbox prompt to re-pair. |
| 429 or 5xx | Exponential backoff with jitter (1 s to 5 min). Status shows the delay. |
| A required tool is missing in `tools/list` | Machine `incompatible` for that feature only. Read-only operation continues if the read tools exist. |
| Events `truncated` | Full resync of the thread list, then a delta read for watched threads |
| `environmentId` mismatch | Block and confirm (§6) |
| Session expiry at 30 days | Re-pair flow, with a reminder 7 days before |

## 13. Compatibility and versioning

- Minimum T3 `v0.1.13`. The tested range is recorded in `t3-compat.json` inside the app, updated by the CI contract job.
- On connect, Kira reads `serverVersion` and `tools/list`, and checks the required tool names and argument schemas through digest comparison against known-good digests.
- Unknown newer versions are allowed if the required tools are present and their schemas validate. A schema mismatch puts that feature in a degraded state and raises a "T3 updated, Kira update may be needed" notice.
- CI (T-R1-QA-02) runs the contract suite nightly against the latest T3 stable and nightly, using a deterministic fake ACP agent as the provider inside T3. The fake agent echoes prompts, emits scripted tool activity, can request approval and can run long. Its results go to a compatibility dashboard artifact.
- Linked environments (Labs beta) are not used in R1. They are re-evaluated when stable.

## 14. Limitations and credible alternatives

| Limitation | Impact | Plan |
| --- | --- | --- |
| Cannot answer T3 approvals | The user must open T3 to approve | Deep-link. Propose a scoped upstream API. |
| OAuth needs `https` or localhost | LAN-only setups cannot pair a phone | Wizard paths: Tailscale HTTPS (`t3 serve --tailscale-serve`), T3 Connect, or the user's `https` proxy. Desktop Kira on the same machine uses localhost. |
| No refresh token, 30-day sessions | Monthly re-approval | Proactive reminder. One-tap re-pair. |
| Phones cannot monitor continuously | Delayed alerts on phones | Desktop monitor in R1. Kira Home with webhooks plus push in R2. |
| T3 Connect is a third-party relay with a 3-host free limit | Privacy and limit disclosure | Shown in the wizard. Tailscale is the recommended self-hosted alternative. |
| No mDNS discovery | Manual add | URL, QR and localhost probe |

## 15. Test plan summary

- **Contract tests** (T-R1-QA-02) run against a real T3 server installed from the pinned npm package in CI, with the fake ACP agent. They cover: pairing via DCR and pairing code (automated by driving T3's sign-in page with the pairing-code path), list, read with positions, launch, send, replay idempotency, interrupt by run ID, events poll with truncation (forced by generating more than 1,000 milestones), revocation, and an environment ID mismatch.
- **UI workflows:** add a machine (desktop: real; mobile: up to the browser hand-off, then a recorded callback injection in debug builds), thread list, what-changed, send with approval, and an inbox notification.
- **Hardware:** mobile pairing through App Links and Universal Links on physical devices (AT-T3-01 HW evidence).

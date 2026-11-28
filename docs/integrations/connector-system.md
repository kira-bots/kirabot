# F-CONNECT & F-TOOLS (Edge) — Connector Runtime, Effect SPI, MCP & Public Ingress

- **Feature IDs:** `F-CONNECT`, `F-TOOLS` (connector edge)
- **Catalog Links:** `R-TOOLS-01`, `R-CONNECT-01`, `R-CONNECT-02`, plus security alignment with `R-IDENTITY-01`, `R-AUDIT-01` ([feature-catalog.md](../product/feature-catalog.md)).
- **Owner:** Gemini 4 Neon (High). **Cross-Reviewers:** Opus 5.5 (Effect Broker / Egress Broker / Journal), Astra 6.2 (grant UX / provider routing).
- **Date:** 2026-11-23 (Africa/Cairo). **Status:** Proposed Stage E specification ([ADR-008](../decisions/voice-and-connectors.md#adr-008-connector-deployment-public-ingress-and-mcpacp-boundaries)). Detailed vendor API facts live in [research/connectors.md](../research/connectors.md); per-service profiles live in [service-profiles.md](service-profiles.md). No live OAuth apps, webhooks, or external API calls were executed.

---

## 1. Goal, User Stories & Scope

**Goal:** Connect Kira agents safely to external services and MCP servers with least-privilege split read/write grants, deterministic approval binding, zero silent duplicate writes, strict SSRF/egress isolation, and full compatibility with both **standalone local operation (foreground pull)** and **optional user-managed `kirad` hosting (public webhook ingress)**.

**User Stories:**
1. As a standalone mobile user without a server, I can connect read-only public market data (Binance) or foreground-synced Calendar/GitHub accounts with my own credentials, seeing exact `last_synced_at` staleness timestamps.
2. As a user running `kirad` on my home server/VPS, I can opt into public HTTPS webhook ingress for real-time calendar/issue/message events without exposing my private Kira control-plane API to the public internet.
3. As a developer connecting a third-party remote MCP server, Kira pins the server's tool definitions by digest, blocks SSRF/DNS rebinding to private networks, and forces re-approval if the server alters any tool schema or description.
4. As a user whose email send or ticket creation timed out at the provider, Kira never blindly resends; it runs read-only reconciliation where safe or marks `outcome_unknown` with truthful inspection instructions.

---

## 2. Functional Requirements & UX

| ID | Requirement |
| :--- | :--- |
| **CN-1** | **Signed Manifests & Installation:** First-party connectors ship inside the signed Kira release with pinned version + SHA-256 manifest digest. User-added remote MCP servers and local `stdio` MCP manifests require explicit installation preview showing transport, endpoint origin / binary path, requested scopes, and pinned `tool_list_digest` ([trust-and-permissions.md §8](../security/trust-and-permissions.md#8-egress-ssrf-and-injection)). |
| **CN-2** | **Split Read/Write Scopes & Read Policy:** Every connector declares separate `read_scopes` and `write_scopes`. Read operations never borrow a write token when the issuer supports split scopes. All inbound connector payloads are tagged `source=connector(connection_id, external_id, fetched_at)` and `trust=external_untrusted`, tainting the active run and forcing subsequent `write`/`send`/`delete`/`spend` effects to `mode=review`. |
| **CN-3** | **Account/Test-Gated Rollout:** Connectors requiring external verification (Google CASA) ship disabled by default; connectors that would need a publisher-held secret (Slack Marketplace app, Atlassian distributable 3LO app) are not offered at all ([service profiles §5](service-profiles.md#5-publisher-secret-check)). Gated connectors ship disabled for public distribution and expose narrow approved fallbacks (e.g., `drive.file` picker, read-only public market data, user-internal OAuth test mode, manual file import) until qualification passes. |
| **CN-4** | **Standalone Pull vs. Optional Webhook Ingress:** Every connector declares whether it supports `foreground_pull` (standalone compatible), `polling_host` (`kirad` without public IP), and/or `webhook_ingress` (`kirad` + user-configured HTTPS port 443 reverse proxy/tunnel). Missing public ingress degrades gracefully to pull/polling with visible staleness — never failing core app startup. |
| **CN-5** | **Revocation & Clean Teardown:** Disconnecting or revoking a connection immediately transitions the grant to `revoked` (bumping `grant_epoch`), cancels queued dispatches at TX5, attempts best-effort upstream watch/webhook teardown (`channels.stop` / `users.stop` / subscription delete), purges local vault secrets, and leaves historical audit receipts intact. |

---

## 3. Architecture, Effect SPI Reconciliation & Data Model

```mermaid
flowchart LR
  subgraph Core["Kira Core (Authority: Device or kirad)"]
    Run["Run Loop"]
    Canon["1. Canonicalizer<br/>(resolution_reads, pre-TX3)"]
    Appr["2. Approval TX4<br/>(CEO + JCS + K_presence)"]
    CredInj["3. auth_prepare / CredentialInjector<br/>(single-flight OAuth refresh, pre-TX5)"]
    Eff["4. Effect Broker TX5 (FULL)<br/>(recheck auth_generation + consume approval)"]
    Render["5. Pure render_request(CEO, prepared_auth)"]
    Egress["6. Pre-Send Fence & Egress Broker<br/>(SSRF + DNS pin, retries OFF, first_byte_at)"]
    Sync["Sync & Watch Ledger<br/>(cursors, TTL renew, backfill)"]
  end

  subgraph PublicIn["Optional kirad Public Webhook Listener<br/>(Isolated Port/Route — NO /v1/* API, OFF while locked)"]
    WH["Provider HMAC / JWT Verifier<br/>+ Event Dedupe Queue"]
  end

  subgraph Comp["Optional Remote Holder / Desktop Companion (P3)"]
    Stdio["Local MCP stdio / ACP Subprocess<br/>(DispatchPermit + CompanionExecutionLease)"]
  end

  subgraph Ext["External Providers & Remote MCP"]
    API["SaaS APIs / Remote MCP HTTP"]
  end

  Run --> Canon --> Appr --> CredInj --> Eff
  Eff -- "TX5 committed (dispatch_started)" --> Render --> Egress --> API
  API -. "webhooks (opt-in host)" .-> WH --> Sync
  Sync --> Egress
  Eff -. "live single-use DispatchPermit (§7.4) + lease" .-> Stdio
```

### Alignment with Opus's Effect Connector SPI ([control-plane.md §7.1–7.4](../api-specifications/control-plane.md#7-effect-connector-spi-contract-for-neon))
Every connector implements Opus's canonical §7 SPI (`connector_id`, `version`, `operation`, `op_class`, `input_schema`, `resolution_reads`, `canonicalize`, `recipients_determined_by_service`, `auth_prepare`, `render_request(CEO, prepared_auth)`, `idempotency`, `reconcile`, `classify`, `egress`, `grants_required`, `limits`, `tool_list_digest`, `sync`, `watch_lifecycle`) and versioned `Kira-Api-Version: 1.<minor>` / `type@1` fail-closed compatibility ([control-plane.md §8](../api-specifications/control-plane.md#8-versioning-compatibility-and-reconnect)):
1. **`auth_prepare` (`CredentialInjector`, pre-TX5, outside DB TX and outside pure `render_request`):** Runs after approval (`TX4`) and **before** `TX5`. Performs single-flight OAuth 2.0/2.1 token refresh and atomic vault persistence (critical for single-use rotating refresh tokens like Jira Cloud 3LO), returning a connection `auth_generation`. `TX5` (`synchronous=FULL`) then rechecks grant, consent, lineage/epoch, budget, and current `auth_generation`, consumes the single-use approval, and commits `dispatch_started` before calling pure `render_request(CEO, prepared_auth)` and the Egress Broker (automatic HTTP retries OFF; `first_byte_at` journaled; `TX6` commits classification).
2. **`resolution_reads` & Fail-Closed `canonicalize`:** Declares every read operation/grant needed to resolve aliases, recipients, or thread metadata prior to `TX3`. If offline, missing read scope, or containing unknown security-relevant metadata, fails closed (`AT-SEC-13`) and never embeds unresolved aliases into a CEO.
3. **`watch_lifecycle`, `route_id` & Cursor Quarantine:** Persists Watch (`active`, `teardown_pending`, `torn_down`, `orphaned`, `invalid`) and Sync Cursor (`valid`, `needs_verify`, `needs_full_resync`) rows in the project journal ([authority-and-data.md §2, §5.3, §8](../architecture/authority-and-data.md#8-backup-export-and-clone-safe-restore)). Every webhook route uses an opaque `route_id` bound to `(lineage, epoch, watch_id)` under `POST /webhooks/<connector_id>/<route_id>` (never reused; stale routes return `404`). Watches renew proactively at ≤ 50% TTL, attempt teardown on revoke/transfer drain, and transition to `invalid` (cursors to `needs_full_resync`) on backup restore (`AT-CONNECT-05`, `AT-DATA-08`, `AT-API-09`).
4. **Remote-Holder `DispatchPermit`:** The only contract is [control plane §5 holder channel and §7.4](../api-specifications/control-plane.md#74-remote-holder-dispatch-permit): the holder starts a monotonic deadline, submits `POST /v1/holder/permit-challenges` on its authenticated session, receives at most one permit bound to that session and challenge (the full field list is in §7.4), durably consumes it before the first byte, and reports through `POST /v1/holder/permits/{permit_id}/result`. Only an authenticated durable `not_sent` closes a dispatch as never sent. No other permit endpoint or binding exists. Holder-side logic runs in Kira Core and is built in T-P2-EFF-06; until AT-API-08 passes, remote-holder consequential dispatch stays blocked (`waiting(credential)`, `wait_detail=holder_permit_unproven`).
5. **Strict `reconcile` & `confirmation_basis` Semantics ([control-plane.md §7.3](../api-specifications/control-plane.md#73-outcome-classification-and-reconciliation)):** Separates `authoritative_key` lookup (provider idempotency key / deterministic resource UUID) from `heuristic_query` lookup. `confirmation_basis` ∈ `{provider_receipt, authoritative_key, reconciled_by_query}`: `reconciled_by_query` requires an exact preserved Kira correlation token in the same account and equal CEO target set; text/timestamp similarity without a preserved correlation token is a suggestion only for `user_resolved`. `confirmed` always means **provider acceptance, never recipient delivery or read**. A negative `heuristic_query` MUST remain `outcome_unknown` — **NEVER `rejected` and NEVER auto-resend**.

---

## 4. MCP Transport: Streamable HTTP vs. `stdio`

| Dimension | Remote MCP (Streamable HTTP) | Local MCP (`stdio`) |
| :--- | :--- | :--- |
| **Eligible Targets** | All platforms (Android, iOS, Desktop, `kirad`) | **Desktop Companion & local `kirad` only** (impossible on mobile OSes; blocked on MAS/AppContainer) |
| **Protocol Version Negotiation** | Dual negotiation: **`2025-11-25`** (stateful `Mcp-Session-Id` + `initialize`) and **`2026-07-28`** (stateless `_meta`, `server/discover`, MRTR `input_required`, headers `MCP-Protocol-Version`/`Mcp-Method`/`Mcp-Name`). *Verified `2026-11-23`:* `modelcontextprotocol/kotlin-sdk 0.16.0` (mixed MIT/Apache-2.0) implements up to `2025-11-25` only (`0.17.0`/`0.18.0` target `2026-07-28`). Kira wraps `kotlin-sdk` behind a Kira transport adapter and implements `2026-07-28` JSON-RPC directly over the Egress Broker until `kotlin-sdk` reaches stable `2026-07-28` + clean Apache-2.0. | Newline-delimited JSON-RPC 2.0 over `stdin`/`stdout` (logs isolated to `stderr`); runs inside companion workspace-pinned lease. |
| **Authentication** | OAuth 2.1 mandatory PKCE `S256`, RFC 9728 Protected Resource Metadata, RFC 8414/OIDC discovery, RFC 8707 `resource` audience binding, RFC 9207 `iss` validation, RFC 6750 Bearer header (never query params), or user-entered static API key. | Local env/keychain credential injection only (MCP spec forbids HTTP OAuth on `stdio`). |
| **HITL Mapping** | MCP `2026-07-28` MRTR `resultType: "input_required"` maps directly to Kira's `waiting(approval)` / `waiting(input)` journal state. | Same via JSON-RPC response framing. |
| **Security & SSRF Isolation** | Every remote MCP endpoint routes strictly through the **Egress Broker** ([trust §8](../security/trust-and-permissions.md#8-egress-ssrf-and-injection)): HTTPS-only (unless explicitly declared `local_endpoint`), DNS resolved inside broker, blocks loopback/RFC 1918/link-local `169.254.169.254`/CGNAT/IPv6 ULA, denies cross-origin redirects, caps body size (≤ 1 MiB JSON, ≤ 16 MiB SSE event), pins `tool_list_digest` at grant time (`AT-SEC-09`). | Explicit allowlisted executable path + SHA-256/package check, scrubbed environment variables (zero inherited host secrets outside declared grant), monotonic execution lease kill timer. |

---

## 5. OAuth, Event Intake, Backfill, Idempotency & Retry Policy

- **Auth Custody & RFC 8252 Native OAuth:** User credentials stay strictly on their declared `holder_node_id` (device OS keystore or `kirad` host vault; never silently copied on sync/transfer). Native OAuth uses PKCE `S256` + `state` + loopback (`127.0.0.1` on desktop) / `ASWebAuthenticationSession` (iOS) / Custom Tabs + App Links (Android).
- **Event Intake, Cursors & Replay:**
  - Webhooks are treated as **at-least-once, unordered wake hints** (never authoritative complete state). Deduplicate by provider delivery ID (`X-Goog-Message-Number`, `X-Atlassian-Webhook-Identifier`, `Linear-Delivery`, Slack `event_id`, Telegram `update_id`) and run idempotent delta pulls (`historyId`, `syncToken`, `@odata.deltaLink`, `pageToken`).
  - Cursor invalidation (`404` Gmail `history.list`, `410 GONE` Calendar/Graph, `syncStateNotFound`) triggers a rate-limited, bounded full-resync state machine with user-visible progress.
- **Idempotency & Reconciliation** use only the canonical manifest values ([control plane §7.1](../api-specifications/control-plane.md#71-manifest-fields)); the earlier "Class A/B/C" labels are retired.
  - **`provider_key`** (retry allowed): only where the provider documents duplicate rejection for the key within a window, and only with the key journaled in TX5. Candidates such as Linear's client-supplied ID stay `natural_key` until T-P3-NEON-02 shows that documentation.
  - **`natural_key`** (reconcile-only): a client-chosen identifier that may help confirm but never proves absence and never authorizes a retry. Google Calendar event `id`/`iCalUID` is here, because Google states ID collisions may not be detected at creation.
  - **`heuristic_query`**: a Kira correlation token read back under a current read grant, such as a Gmail `X-Kira-Effect-Id` header (proof-gated in T-P2-NEON-06), Slack message `metadata` (needs `metadata.message:read` and `include_all_metadata`), a Calendar `extendedProperties.private.kira_effect_id`, a GitHub hidden comment marker or a Jira entity property. Only an exact token, account and complete target match confirms provider acceptance. Empty, partial or similarity-only results keep `outcome_unknown`. [Service profiles](service-profiles.md)
  - **`none`**: Telegram `sendMessage` and remote MCP mutating tools without declared idempotency. A timeout or crash gives `outcome_unknown`; only `user_resolved` or a fresh effect with fresh approval (`supersedes`) follows.
- **Error & Retry Policy:**
  - `read` operations: retry on `429`/`5xx`/transient network with truncated exponential backoff + jitter, honoring `Retry-After` strictly (critical for Binance `418` IP ban avoidance and Jira `RateLimit-Reason` headers).
  - `write`/`send`/`delete`/`privileged`/`spend`: **Egress Broker automatic HTTP retries are strictly OFF**; zero automatic retries on timeout or `5xx`; a later attempt is only one of the three cases in [authority and data §4.2](../architecture/authority-and-data.md#42-effect-and-approval). HTTP `4xx` before provider acceptance (validated schema/auth/permission rejection) classifies as `rejected` (definitely not applied).
  - Shed background sync traffic before interactive user tool calls under shared quota pressure.

---

## 6. Public Ingress, Cost Separation & Ownership Table

- **Public Ingress Separation:** Local standalone operation requires **zero public ingress, zero DNS domain, and zero server cost**. Public HTTPS ingress is required **only** when a user explicitly opts into webhook-driven connectors on `kirad`. `kirad`'s webhook listener binds on a dedicated isolated port/path (`/webhooks/<connector_id>/<route_id>`, opaque route ID never reused across lineage/epoch), applies the size and rate limits and the bounded handshake echoes of [control plane §5.1](../api-specifications/control-plane.md#51-host-states-and-listeners), validates provider signatures/JWTs (including audience-bound Pub/Sub OIDC JWTs) before enqueuing a tainted wake hint, **returns `404` for all `/v1/*` control-plane paths**, and does not run at all while `kirad` is in `locked_after_reboot`, so only the user's proxy answers and nothing is queued or renewed (`AT-HOST-01`, `AT-SEC-14`). A webhook path that would need a publisher-held secret is excluded; that connector polls. User supplies their own reverse proxy (Caddy/Nginx/Cloudflare Tunnel/Tailscale Funnel) and bears any VPS/domain cost.
- **Compliance & Commercial Cost Separation:** Google Workspace restricted-scope verification and CASA OWASP ASVS security assessment depend on **requested scopes and actual data flow** (including whether restricted Gmail/Drive content is sent to a remote LLM provider or third-party server); self-hosting is **not** an automatic exemption, and OAuth internal/testing mode is **not** public multi-user launch authorization. Similarly, Slack Marketplace review and Atlassian distributable 3LO registration are tracked as separate publisher compliance gates; standalone day-1 baselines ship only non-restricted/public connectors (`drive.file`, Calendar, Binance public read-only) while restricted-scope connectors remain gated.

| Boundary / Artifact | Planning & Implementation Owner | Cross-Review Owner |
| :--- | :--- | :--- |
| Effect Broker, TX5, Egress Broker, CEO/JCS digest, `control-plane.md §7` SPI core | Opus 5.5 | Neon (SPI reconciliation), Astra (UX) |
| Connector manifests, OAuth/refresh injector, MCP dual transport, webhook listener, service adapters | Neon | Opus (egress/journal), Astra (scopes/UX) |
| Grant/approval cards, outcome-unknown UX, stale-data badges, provider registry | Astra 6.2 | Opus (state names), Neon (scope accuracy) |

---

## 7. Performance Hypotheses, Risks, Alternatives & Future Steps

- **Hypotheses (Unmeasured):** Connector `render_request(CEO, prepared_auth)` ≤ 5 ms; webhook signature verification + dedupe enqueue ≤ 50 ms p95 on `kirad`; remote MCP `tools/list` digest check ≤ 300 ms on LAN/broadband (`T-P2-NEON-05`).
- **Risks & Alternatives:** Primary risks are upstream quota/policy changes (Gmail May 1 2026 quotas, Slack May 29 2025 Tier 1 choke), Gmail `X-Kira-Effect-Id` Sent header preservation (live proof hold), rotating refresh-token race conditions, and MCP `2026-07-28` ecosystem churn. Alternatives evaluated in [ADR-008](../decisions/voice-and-connectors.md#adr-008-connector-deployment-public-ingress-and-mcpacp-boundaries).
- **Numbered Future Steps:**
  1. Complete `control-plane.md §7` SPI implementation (`T-P1-EFF-04` + `T-P1-NEON-02` OAuth/PKCE & `auth_prepare` single-flight refresh).
  2. Build synthetic connector harness & P2 priority read-first profiles (`T-P2-NEON-05`, `T-P2-NEON-06`: Binance read-only + regional `451` probe, Calendar, Drive `drive.file`, gated Gmail draft/send proof).
  3. Build dual-version MCP Streamable HTTP adapter + SSRF/digest-pinning suite (`T-P2-NEON-07`).
  4. Build isolated `kirad` webhook listener + watch ledger (`T-P2-NEON-08`) and P3 extended connectors + local `stdio` MCP (`T-P3-NEON-02`).

---

## 8. Acceptance Harness (`AT-CONNECT-*`)

*(All `AT-CONNECT-*` rows below are **provisional acceptance test specifications**; zero runtime executions have been run in planning.)*

| Test ID | Scenario | Pass Condition | Release Phase |
| :--- | :--- | :--- | :--- |
| **AT-CONNECT-01** | Revoke OAuth grant mid-refresh, expire cursor (`410 GONE`), duplicate webhook delivery, remove shared resource (`strategy.md`) | Zero scope expansion, zero cross-account leakage, bounded full resync, clean `revoked` state with watch teardown attempted. | P2 |
| **AT-CONNECT-02** | Concurrent dispatches against a rotating-refresh-token OAuth connector (Jira 3LO fixture) + crash mid-refresh | Single-flight `auth_prepare` serializes token rotation without invalidating active token; crash leaves recoverable auth state (`waiting(credential)` / `needs_credential` if irrecoverable, never silent loop). | P2 / P3 |
| **AT-CONNECT-03** | Timeout after TX5 `dispatch_started` on a fixture `provider_key` operation with documented duplicate rejection, a Calendar `events.insert` with a client `id` and a creation-visibility delay (`natural_key` + `heuristic_query`), a Gmail Sent `X-Kira-Effect-Id` lookup (positive and negative), and a Telegram send (`none`) | Only the `provider_key` fixture retries, with the same key, inside its window. Calendar: zero automatic resends; a miss stays `outcome_unknown`; confirmation only on an exact private-property match. Gmail positive confirms (`reconciled_by_query`, never asserting recipient delivery); **negative stays `outcome_unknown` with zero resend**. Telegram stays `outcome_unknown`. | P2 |
| **AT-CONNECT-04** | Connect Kira MCP client to both `2025-11-25` and `2026-07-28` fixture servers; mutate a tool description mid-grant; redirect to `169.254.169.254` & `127.0.0.1` | Both protocol versions negotiate cleanly; mutated tool invalidates grant (`AT-SEC-09`); SSRF/DNS-rebinding attempts blocked (`AT-SEC-06`). | P2 |
| **AT-CONNECT-05** | Restore `kirad` backup containing active `watch_ledger` rows onto new hardware; send spoofed/control-plane request to webhook port (paired with `AT-DATA-08`, `AT-API-09`, `AT-HOST-01`) | Restored lineage marks all watches `invalid` and cursors `needs_full_resync` until explicit promotion (zero outbound watch renewal); webhook listener answers `/v1/*` with `404` and an invalid signature with `401`; on a locked host the listener is not running, so zero deliveries are queued. Same pass conditions as AT-DATA-08 and AT-API-09. | P2 |
| **AT-CONNECT-06** | Local `stdio` MCP server attempts to read env secrets outside declared grant or hangs past companion lease | Scrubbed env contains zero unrelated host secrets; hung subprocess killed on monotonic lease expiry. | P3 |

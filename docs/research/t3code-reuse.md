# T3 Code reuse and gap assessment

> **Update (2026-11-28, Opus 5.5 High).** T3 Code `v0.1.13` (stable, 2026-11-26, commit `bc0f04da`) was re-checked. Changes since the `v0.1.11` evidence below:
>
> - MCP Events (`events/poll`, `events/stream`, webhook subscriptions, a buffer of 1,000 milestones) are now in **stable**.
> - The outside-agent docs state that OAuth requires `https://` or `localhost`.
> - Redirect URIs must be `https` or loopback `http`.
> - Access levels map to `orchestration:read` and `orchestration:operate` (plus settings and source-control scopes for Full access).
>
> The read-only P3 recommendation in this file is **superseded** by [ADR-017](../decisions/production-phasing.md#adr-017-t3-code-is-the-r1-external-agent-integration-read-and-control): T3 read **and control** ship in R1. See the [T3 integration report](../production-plan/t3code-integration.md). The analysis below is kept as the historical record.


Research by Opus 5.5 High, reviewed by Sol 6.2. **Planning only.** The [optional service profile](../integrations/service-profiles.md#34-t3-code-coding-work-monitor) records the adoption decision and release conditions. The proposed proof remains outside the committed task graph.
Planning date: 2026-11-23 (Africa/Cairo). Evidence comes only from public, unauthenticated reads of the canonical upstream repository, its docs, and the npm registry. Nothing was cloned, installed, built, or run. No T3 service, environment, account, or private machine was contacted. Every "proof" below was checked against docs and source only. Every live proof is marked **future**.

> **Do not confuse T3's tools with a Kira access surface.** This report was written inside a T3-hosted agent session, so T3's thread-bound tools (`delegate_task`, `create_threads`, `t3_thread_*`, …) were visible to the author. None was called. These tools are not a Kira interface. Kira can reach T3 only through what T3 exposes to **outside agents** (§3), and that set is smaller.

## 1. Executive recommendation

1. **Use T3 Code as an external integration.** T3 Code is an MIT-licensed TypeScript/Effect/Node/Electron control plane for user-installed coding agents. Its private workspace packages do not offer a supported Kotlin Multiplatform library. Bundling the server would add Node, native dependencies and the proprietary Claude Agent SDK. Kira owns the run loop under [ADR-003](../decisions/foundations.md#adr-003-agent-runtime-adapters-koog-optional-no-fork) and keeps user-installed coding tools outside its distribution under [ADR-008](../decisions/voice-and-connectors.md#adr-008-connector-deployment-public-ingress-and-mcpacp-boundaries). T3 supports direct connections. T3 Connect is an optional relay.
2. **Adopt T3's outside-agent MCP API as an optional connector alongside direct ACP.**
   - **Read-only monitoring, P3.** Kira mirrors the selected T3 threads, runs and waits as tainted metadata and inbox items. The OAuth grant carries only `orchestration:read` and covers the T3 environment. Stable releases in this assessment use polling.
   - **Approved launch, later candidate.** The T3 grant for launch is environment-wide and approval of individual T3 tool calls takes place in T3. Launch would be a `privileged` effect. It stays disabled until §9 proves an enforceable resource boundary, verified scope and replay behavior. Direct ACP retains Kira's permission bridge for declared calls and its companion containment gates. [T-P3-NEON-03](../implementation-tasks/edge.md#6-phase-p3-advanced-edge-tasks-self-hosted-sfu-companionacpidebrowser-p3-connectors-unifiedpush)
3. **Reuse runtime designs and evaluate narrow UI extracts.** Use T3's provider traps, launch replay and checkpoints as fixture cases for Kira-owned Kotlin implementations. Separately evaluate native editor and diff code at the view boundary in [§12](#12-ui-source-reuse). Keep the MIT notice for copied source and review dependencies individually. [Distribution and licensing](../decisions/distribution-and-licensing.md) · [Native notices](../platforms/native-dependencies-and-notices.md)
4. **Fit with Kira.** The integration sits alongside the standalone Kotlin/Compose core, optional user-owned `kirad`, user credentials, and the Kira journal and effect broker. The connector is usable as a source of external status while the user's T3 environment is available.

## 2. Provenance and pinned baseline

| Item | Observed value (2026-11-23) | Evidence |
| --- | --- | --- |
| Canonical repo | `pingdotgg/t3code`. It is not a fork (`fork:false`, no parent). Default branch is `main`. Created 2026-02-08, about 74.3k stars, about 3.7k open issues and PRs. Homepage `t3.codes`. | GitHub REST `repos/pingdotgg/t3code` |
| Licence | MIT, "Copyright (c) 2026 T3 Tools Inc." Workspace packages carry no separate licence field, so the root licence applies. The published npm package `t3` declares MIT. | [LICENSE](https://github.com/pingdotgg/t3code/blob/6aad800ecfe268c158af60d1102c3ec4acc9bab9/LICENSE), npm `t3` |
| Latest stable release | **v0.1.11**, 2026-11-20, commit [`59651c1`](https://github.com/pingdotgg/t3code/tree/59651c1761f6c63e9b6056839067066968e6a406). npm `t3@latest = 0.1.11`. | Releases API, npm registry |
| Latest nightly | `v0.1.12-nightly.20261123.5151`, commit [`856b105`](https://github.com/pingdotgg/t3code/tree/856b105fa23f9cb9fdd49a8f102cb66a71b78265). Roughly three nightlies a day. | Releases API |
| `main` pinned for this report | [`6aad800`](https://github.com/pingdotgg/t3code/tree/6aad800ecfe268c158af60d1102c3ec4acc9bab9), 2026-11-23 17:53Z (PR #41553). Stable-contract corrections also cite the `v0.1.11` tag. | Commits API |
| Shape | pnpm monorepo, about 33.4k blobs. Main parts: `apps/server` (npm `t3`, CLI `t3`), `apps/desktop` (Electron), `apps/web`, `apps/mobile` (Expo/React Native), `packages/contracts` (Effect `Schema` wire types), `packages/client-runtime`, `packages/provider-*` (ACP, Cursor, OpenCode, Pi, …), `packages/effect-acp`, `packages/source-control-*`, and `infra/relay` (T3 Connect). | Tree API |
| Publishability | `@t3tools/contracts`, `@t3tools/client-runtime`, `@t3tools/provider-acp` and the workspace `effect-acp` are all `private: true` and **not on npm**. The npm name `effect-acp` (0.1.0) belongs to an **unrelated** maintainer and repository. Don't confuse the two. | Package manifests, npm registry |
| Server dependencies that matter | npm `t3` depends on `@anthropic-ai/claude-agent-sdk` (proprietary terms, see [ADR-008](../decisions/voice-and-connectors.md#adr-008-connector-deployment-public-ingress-and-mcpacp-boundaries)), `@cursor/sdk`, `@muse-code/sdk`, `node-pty`, `ffi-rs`, `@napi-rs/keyring`, `playwright-core` and `effect`. | `apps/server/package.json` at `6aad800` |

**Which features ship in which build.** Outside-agent MCP with OAuth access levels is in stable **v0.1.11**: `outside-agents.md` and `McpOAuth.ts` both exist at `59651c1`. **MCP Events (milestones), event webhooks and Workflows are nightly/`main` only.** `milestones.ts`, `McpWebhookTransport.ts` and `workflows.md` return 404 at `59651c1`. Milestones first landed 2026-11-22 (#40774) and workflow UI on 2026-11-23 (#38884). Workflows are also a Labs toggle that is off by default ([workflows.md L9](https://github.com/pingdotgg/t3code/blob/6aad800ecfe268c158af60d1102c3ec4acc9bab9/docs/user/workflows.md)). Kira must treat any event-driven path as **unavailable on stable** and implement polling first.

**Stable source verification.** `v0.1.11` advertises MCP `2025-06-18` and `2026-07-28`. The latter overlaps with Kira's planned stateless adapter. The OAuth token response returns `scope`. The server maps read-only to `orchestration:read` and adds `settings:write` and `source-control:write` for Full access. Intermediate write levels share scopes, so the scopes alone cannot identify Supervised. A launch key is namespaced by the OAuth client session ID, and a new sign-in creates a new ID. These are tagged source findings. Negotiation, grant enforcement and replay on a running release remain future proofs. [MCP protocol list](https://github.com/pingdotgg/t3code/blob/v0.1.11/apps/server/src/mcp/McpHttpServer.ts#L175-L176) · [OAuth token response](https://github.com/pingdotgg/t3code/blob/v0.1.11/apps/server/src/auth/McpOAuth.ts#L563-L584) · [Scope mapping](https://github.com/pingdotgg/t3code/blob/v0.1.11/packages/contracts/src/auth.ts#L270-L290) · [OAuth namespace](https://github.com/pingdotgg/t3code/blob/v0.1.11/apps/server/src/auth/McpOAuth.ts#L619-L635) · [Session allocation](https://github.com/pingdotgg/t3code/blob/v0.1.11/apps/server/src/auth/SessionStore.ts#L727-L736)

## 3. The external surface Kira can actually use

| Surface | What it is | Use by Kira |
| --- | --- | --- |
| `/mcp` outside-agent server (Streamable HTTP, OAuth 2.1 PKCE, stateless dynamic client registration, Bearer header) | Tools for projects and threads, capabilities, search, workflows. Access levels: Read only, Supervised, Auto-accept edits, Auto, Full access. A sign-in lasts 30 days, after which the client signs in again; revoking it takes effect immediately. | **Only candidate.** [outside-agents.md](https://github.com/pingdotgg/t3code/blob/6aad800ecfe268c158af60d1102c3ec4acc9bab9/docs/user/outside-agents.md), [McpOAuth.ts L55–L128](https://github.com/pingdotgg/t3code/blob/6aad800ecfe268c158af60d1102c3ec4acc9bab9/apps/server/src/auth/McpOAuth.ts#L55-L128) |
| Thread-bound tools (`delegate_task`, `create_threads`, `task_*`, `request_secret`, preview/device/HTML, worktree handoff) | These act **as the calling T3 thread**. Outside clients see them listed, but a call returns an error. | **Not available.** [outside-agents.md L85–L97](https://github.com/pingdotgg/t3code/blob/6aad800ecfe268c158af60d1102c3ec4acc9bab9/docs/user/outside-agents.md#what-outside-agents-can-call) |
| `t3 thread …` / `t3 workflow …` CLI on the host | Runs as the OS user **with no sign-in**. | **Rejected.** It would be an unbounded shell path ([R-DEVICE-02](../features/device-and-proactivity.md#13-scope-boundaries)). |
| App RPC/WebSocket, T3 Connect relay, guest links, peer links | These are T3's own clients and federation. Non-`/mcp` routes reject `mcp-client` sessions. | Not a Kira surface ([04_environment-auth.md L40](https://github.com/pingdotgg/t3code/blob/6aad800ecfe268c158af60d1102c3ec4acc9bab9/docs/internals/04_environment-auth.md)). |

**Scope is decisive.** `mcpClientScopes` maps every level except Read only to `orchestration:read` plus `orchestration:operate`. Full access adds `settings:write` and `source-control:write` ([auth.ts L270–L290](https://github.com/pingdotgg/t3code/blob/6aad800ecfe268c158af60d1102c3ec4acc9bab9/packages/contracts/src/auth.ts#L270-L290)). No scope names a project.

- The user docs say Supervised and above "start, message and stop threads in **every project**" ([outside-agents.md L80](https://github.com/pingdotgg/t3code/blob/6aad800ecfe268c158af60d1102c3ec4acc9bab9/docs/user/outside-agents.md)).
- The internals say `orchestration:operate` "already grant[s] OS-user execution" ([04_environment-auth.md L14](https://github.com/pingdotgg/t3code/blob/6aad800ecfe268c158af60d1102c3ec4acc9bab9/docs/internals/04_environment-auth.md)), and that "Projects are organizational boundaries, not filesystem sandboxes" (same doc, L65).
- Only **peer links** below full access are fenced, by `linkOrigin` ([05_remote.md L31](https://github.com/pingdotgg/t3code/blob/6aad800ecfe268c158af60d1102c3ec4acc9bab9/docs/internals/05_remote.md)). Ordinary outside clients are not.
- A client can narrow only its **runtime and interaction mode** for each request, using `T3-Mode-Limit` ([McpInvocationContext.ts `clientModeCeiling`](https://github.com/pingdotgg/t3code/blob/6aad800ecfe268c158af60d1102c3ec4acc9bab9/apps/server/src/mcp/McpInvocationContext.ts)). It cannot narrow the project.

**Consequence:** outside-agent control across projects **cannot be scoped tightly**. Per the brief, launch is gated, and the fallback is read-only opt-in or direct ACP (§5, §7).

**T3's permission prompts cannot be gated over MCP.** `t3_pending_request` "cannot approve a permission request", and delegate results expose `pendingApproval` that "grants no approval rights" ([thread/tools.ts L132](https://github.com/pingdotgg/t3code/blob/6aad800ecfe268c158af60d1102c3ec4acc9bab9/apps/server/src/mcp/toolkits/thread/tools.ts#L132), [orchestratorMcp.ts L249](https://github.com/pingdotgg/t3code/blob/6aad800ecfe268c158af60d1102c3ec4acc9bab9/packages/contracts/src/orchestratorMcp.ts#L249)). T3 also makes **Full access** the initial default mode for new threads ([permission-modes.md L10](https://github.com/pingdotgg/t3code/blob/6aad800ecfe268c158af60d1102c3ec4acc9bab9/docs/user/permission-modes.md)). However, an MCP-started thread is capped at the caller's level ([McpToolAccess.ts `startsThreads`](https://github.com/pingdotgg/t3code/blob/6aad800ecfe268c158af60d1102c3ec4acc9bab9/apps/server/src/mcp/McpToolAccess.ts)).

**Consequence:** with T3, Kira's canonical approval covers the **launch** only. Per-command gating happens in T3's own UI. This is the main functional difference from the ACP path, where each `session/request_permission` becomes a Kira CEO ([FR-DEV-05](../features/device-and-proactivity.md#2-functional-requirements--ux-contract), AT-DEVICE-03).

## 4. Feature-by-feature reuse table

Methods:

- **Adopt API**: an optional Kira connector over T3's `/mcp`, with T3 run by the user.
- **Port design**: re-implement in Kotlin from documented behaviour or tests. MIT notice applies if text or code is copied.
- **Direct ACP**: keep the [service-profiles §3.3](../integrations/service-profiles.md#33-explicit-external-coding-agents-desktop-companion-only) plan.
- **Kira-owned**: Kira builds it, and T3 has nothing reusable.

Effort uses the task packs' S/M/L/XL.

| Feature | T3 evidence | Method | Phase / effort / gate | Remaining Kira work |
| --- | --- | --- | --- | --- |
| Outside-agent MCP endpoint and OAuth | [Stable outside-agent guide](https://github.com/pingdotgg/t3code/blob/v0.1.11/docs/user/outside-agents.md), [McpOAuth.ts](https://github.com/pingdotgg/t3code/blob/v0.1.11/apps/server/src/auth/McpOAuth.ts), [McpHttpServer.ts](https://github.com/pingdotgg/t3code/blob/v0.1.11/apps/server/src/mcp/McpHttpServer.ts) | Adopt API | P3, M. Needs T-P2-NEON-07 (MCP transport, AT-CONNECT-04) and a live read-only proof. | Add a `t3code` connector manifest ([control plane §7.1](../api-specifications/control-plane.md#71-manifest-fields)), prove native PKCE and client registration, vault the Bearer token and pin the tool-list digest. Use a broker-approved HTTPS origin. A private or loopback route needs explicit endpoint policy and per-target proof. Confirm live `2026-07-28` negotiation. |
| Access levels and scopes | [Stable auth.ts](https://github.com/pingdotgg/t3code/blob/v0.1.11/packages/contracts/src/auth.ts#L270-L290), [stable token response](https://github.com/pingdotgg/t3code/blob/v0.1.11/apps/server/src/auth/McpOAuth.ts#L579-L584) | Kira-owned policy over T3 | P3, S. The user accepts the read grant's environment-wide visibility. | Accept exact read-only scope for monitoring. Filter reads to the selected project IDs after discovery. Refuse missing or unexpected scopes and Full access. A future writing profile uses a proven resource boundary and an explicit mode ceiling. |
| Thread launch | [project/tools.ts L131–L160](https://github.com/pingdotgg/t3code/blob/6aad800ecfe268c158af60d1102c3ec4acc9bab9/apps/server/src/mcp/toolkits/project/tools.ts#L131-L160), [project/handlers.ts L174–L290](https://github.com/pingdotgg/t3code/blob/6aad800ecfe268c158af60d1102c3ec4acc9bab9/apps/server/src/mcp/toolkits/project/handlers.ts#L174-L290) | Adopt API (gated) | P3+, M. Gate: §9 proof, then T-P3-NEON-03, then T-P2-EFF-06 if the holder is not the authority. | Add effect operation `t3code.thread.launch` (`privileged`). Canonicalize via `t3_project_read` and `orchestrator_capabilities`. Set `clientRequestId = kira:<effect_id>:<rev>` and put a correlation token in the title. Classify per §7.2. |
| Send, steer and queue | `t3_thread_send` ([orchestratorMcp.ts L553–L583](https://github.com/pingdotgg/t3code/blob/6aad800ecfe268c158af60d1102c3ec4acc9bab9/packages/contracts/src/orchestratorMcp.ts#L553-L583)) | Adopt API (gated) | Same gate as launch. | Allow only `mode: queue`, never `restart`. Each send is a separate approved effect carrying `clientRequestId`. |
| Read and wait | `t3_thread_read` position paging and `t3_thread_wait` for a selected run. [Stable thread tools](https://github.com/pingdotgg/t3code/blob/v0.1.11/docs/orchestration-v2/orchestrator-mcp-server.md#t3_thread_read) | Adopt API | P3, S after read-only qualification. | Build a bounded poller with backoff. The desktop polls while open and `kirad` can poll while available. Map allowed items to tainted records. Store only redacted references in events. [Control plane §6](../api-specifications/control-plane.md#6-event-stream-cursors-gaps-and-ordering) |
| Interrupt | `t3_thread_interrupt` accepts `runId` when `stop` is absent or false. [Stable interrupt contract](https://github.com/pingdotgg/t3code/blob/v0.1.11/packages/contracts/src/orchestratorMcp.ts#L604-L626) | Adopt API (gated) | Same gate as launch. | Interrupt an exact mapped run and confirm via a settled status. Test cancellation while the run is preparing. |
| Milestone events (MCP Events, SEP-3415) | [milestones.ts](https://github.com/pingdotgg/t3code/blob/6aad800ecfe268c158af60d1102c3ec4acc9bab9/packages/contracts/src/milestones.ts), [McpHttpServer.ts L1548–L1570](https://github.com/pingdotgg/t3code/blob/6aad800ecfe268c158af60d1102c3ec4acc9bab9/apps/server/src/mcp/McpHttpServer.ts#L1548-L1570), [outside-agents.md L138–L153](https://github.com/pingdotgg/t3code/blob/6aad800ecfe268c158af60d1102c3ec4acc9bab9/docs/user/outside-agents.md) | Adopt API (optional accelerator) | P3/P4, S–M. **Gate: a stable release that contains it.** It is nightly-only on 2026-11-23. | Add an events extension to `McpTransportAdapter`, or keep polling. Deduplicate on the stable milestone `id`. Resnapshot when T3 reports that events may be missing (a 1,000-item in-memory window). **Don't use webhooks:** they need a public `https` receiver and conflict with the standalone baseline. |
| `delegate_task`, `create_threads`, `task_*` | Thread-bound ([outside-agents.md L85–L97](https://github.com/pingdotgg/t3code/blob/6aad800ecfe268c158af60d1102c3ec4acc9bab9/docs/user/outside-agents.md#what-outside-agents-can-call)) | None (unavailable) | None | Exclude these from the manifest. Kira delegation stays Kira-owned ([agent lifecycle](../runtime-agents/agent-lifecycle.md#sequential-parallel-and-remote-work)). |
| Workflows (durable TS runs, keyed start, step memoization, retries at 5/20/80 min, signals) | [workflows.md](https://github.com/pingdotgg/t3code/blob/6aad800ecfe268c158af60d1102c3ec4acc9bab9/docs/user/workflows.md) | Port design. Read-only monitoring optional. | P3/P4, S as design input. | Kira's run loop and journal stay the only resume source ([ADR-004](../decisions/foundations.md#adr-004-data-durable-jobs-and-sync)). Copy into Kira fixtures: "same key returns same run", "an agent failure pauses rather than auto-retrying", and "a cancelled run cannot resume". |
| Scheduled tasks and triggers | T3 schedules coding prompts on its host. The stable contract distinguishes schedules bound to a current thread from schedules that launch a fresh thread. [Scheduled tasks](https://github.com/pingdotgg/t3code/blob/v0.1.11/docs/orchestration-v2/orchestrator-mcp-server.md#scheduled-tasks) | Kira-owned | No change | Keep recurrence and missed-run policy in Kira. The monitoring manifest exposes only read operations. [Authority and data §10](../architecture/authority-and-data.md#10-recurrence-timezones-and-occurrence-identity) |
| Durable intent and effect worker | [01_architecture.md L33–L47](https://github.com/pingdotgg/t3code/blob/6aad800ecfe268c158af60d1102c3ec4acc9bab9/docs/internals/01_architecture.md) (events, projections, receipts and outbox in one transaction; an acknowledgement means intent was committed) | Port design (validation only) | No new work | This matches Kira's TX5/TX6 split ([authority and data §9](../architecture/authority-and-data.md#9-transaction-boundaries-and-crash-recovery)). One difference: T3 retires lost-process effects instead of replaying them, so Kira maps those to `outcome_unknown` for the T3 child. |
| Provider drivers (Claude SDK, Codex app-server, ACP v1/v2 preview, Cursor, OpenCode, …) | [03_providers.md](https://github.com/pingdotgg/t3code/blob/6aad800ecfe268c158af60d1102c3ec4acc9bab9/docs/internals/03_providers.md), [providers-acp.md L12–L17](https://github.com/pingdotgg/t3code/blob/6aad800ecfe268c158af60d1102c3ec4acc9bab9/docs/user/providers-acp.md), `packages/provider-acp`, `packages/effect-acp` | Direct ACP. Port design and fixture ideas. | P3, within T-P3-NEON-03 | Keep `agentclientprotocol/kotlin-sdk`. Add T3's traps as synthetic ACP mock cases: early Stop before turn start, settling every terminal path, lazy config advertisement, `"Default"` model sentinel, `usage_limit` classification, symlinked cwd. Record Kira's own replay fixtures rather than copying T3's recorded vendor transcripts. Track the ACP v2 preview, which T3 already negotiates. |
| Checkpoints, worktrees, diffs | Hidden Git refs; reject a revert when the provider cannot roll back ([01_architecture.md L50–L58](https://github.com/pingdotgg/t3code/blob/6aad800ecfe268c158af60d1102c3ec4acc9bab9/docs/internals/01_architecture.md)) | Port design | P3, M, within T-P3-NEON-03 | A Kotlin git snapshot before each ACP turn, already required in [service profiles §3.3](../integrations/service-profiles.md#33-explicit-external-coding-agents-desktop-companion-only). Use hidden refs. Never revert files when the conversation cannot roll back. |
| Source control, PRs, multi-forge | [source-control.md](https://github.com/pingdotgg/t3code/blob/6aad800ecfe268c158af60d1102c3ec4acc9bab9/docs/user/source-control.md), `pr.watch_wake` milestone | Kira-owned (GitHub connector). Read-only monitor optional. | P3 via T-P3-NEON-02 | No T3 code. Optionally surface `pr.watch_wake` as an inbox item. |
| Remote access (LAN pairing, Tailscale, SSH, T3 Connect relay with Clerk and DPoP bootstrap) | [remote-access.md](https://github.com/pingdotgg/t3code/blob/6aad800ecfe268c158af60d1102c3ec4acc9bab9/docs/user/remote-access.md), [05_remote.md](https://github.com/pingdotgg/t3code/blob/6aad800ecfe268c158af60d1102c3ec4acc9bab9/docs/internals/05_remote.md), [06_t3-connect.md](https://github.com/pingdotgg/t3code/blob/6aad800ecfe268c158af60d1102c3ec4acc9bab9/docs/internals/06_t3-connect.md) | Port design. Don't adopt transport. | None | Kira pairing stays mTLS / RFC 9421 ([control plane §5](../api-specifications/control-plane.md#5-host-http-api)). Patterns worth reusing: pairing secret in the URL fragment, "routes are untrusted hints", never downgrade `https` to `http`. A **T3 Connect** address is a third-party cloud destination: off by default, disclosed separately, and the user's own choice. |
| Browser, device, terminal, preview, HTML render | Thread-bound tools and app UI | None | None | Kira's bounded browser bridge stays as specified ([FR-DEV-06](../features/device-and-proactivity.md#2-functional-requirements--ux-contract)). |
| Notifications and mobile push | T3 mobile app ([mobile-notifications.md](https://github.com/pingdotgg/t3code/blob/6aad800ecfe268c158af60d1102c3ec4acc9bab9/docs/user/mobile-notifications.md)) | Kira-owned | None | Kira outbox and priority rules ([FR-DEV-08](../features/device-and-proactivity.md#2-functional-requirements--ux-contract)). T3's `needs_input` maps to High. |
| Usage and cost | App Usage page; "estimated API-equivalent cost… not your subscription bill" ([usage.md L12](https://github.com/pingdotgg/t3code/blob/6aad800ecfe268c158af60d1102c3ec4acc9bab9/docs/user/usage.md)). The MCP contracts carry no usage fields. | Kira-owned | P3, S | Record T3-driven spend as `charge_state = uncertain`, payer = the user's provider account behind T3. Bound it with turn and time caps (§7.2). |
| Secrets (1Password, `request_secret`) | Thread-bound and T3-host-owned | None | None | Kira `K_secret` placement is unchanged ([trust §5.3](../security/trust-and-permissions.md#53-credential-placement-and-handoff)). |
| Client runtime and UI | Private client runtime, React web renderer, Expo mobile app and native editor and diff modules | Presentational reference and selective native extraction | [§12](#12-ui-source-reuse) | Use Compose components for common screens. Assess native helpers within Android and iOS interop. Keep domain state and approval rules in Kira. |
| Managed policy (mode ceiling) | [managed-policy.md](https://github.com/pingdotgg/t3code/blob/6aad800ecfe268c158af60d1102c3ec4acc9bab9/docs/user/managed-policy.md) | Port design (reference) | None | Already covered by Kira grants and `mode_ceiling` ([trust §4](../security/trust-and-permissions.md#4-grants-modes-and-offline-behaviour)). |

## 5. Three options compared

| | A. Optional T3 adapter over MCP, next to direct ACP | B. Reuse isolatable T3 source or libraries | C. Use T3's backend or a fork as Kira's coding host |
| --- | --- | --- | --- |
| What | A Kira connector speaks to the user's own T3 `/mcp`. It is read-only first, with launch gated. ACP stays the gated delegation path. | Import or port `contracts`, `effect-acp`, `provider-acp`, `client-runtime` or `orchestration-v2`. | Ship or require T3's server (or a fork) on the desktop or `kirad`, and let Kira drive it. |
| Fit with baseline | Uses the egress broker for MCP and keeps credentials on the holder. The user installs and runs T3 separately. [ADR-008](../decisions/voice-and-connectors.md#adr-008-connector-deployment-public-ingress-and-mcpacp-boundaries) | TypeScript, Effect, Node-native bindings and Electron limit portable code reuse. The packages are private and lack a supported distribution. | Adds a Node host and proprietary provider dependencies, and moves core execution outside Kira's authority model. T3 can run directly without its optional relay. Its mobile clients still depend on a T3 environment. |
| Cost | **M** for read-only plus the manifest. **+M** for gated launch, the §9 proof and UX. Ongoing: tool-list digest re-consent on T3 changes. | **L–XL** per subsystem, with permanent drift against three releases a day. | **XL** initial, plus unbounded fork maintenance. Monorepo of about 33k blobs and over 41k PRs. |
| Risk | Environment-wide grants. Approvals Kira cannot gate. Events nightly-only. Retry-key namespace unproven. | Licence notices only (MIT); the main risk is architectural. | Licence, custody, trust-boundary and product-identity risk. |
| **Decision** | **Adopt** as an optional P3 connector. Read-only by default. Launch is `privileged`, off until P-T3 passes. Never a prerequisite. | **Reject the runtime package import.** Use designs and test ideas for Kira fixtures. Evaluate leaf UI source independently in [§12](#12-ui-source-reuse). | **Reject.** A user running T3 independently is the premise of A, not a Kira dependency. |

## 6. Portability, licensing and credential custody

**Portability.** The supported external runtime boundary for this integration is MCP JSON over HTTP. Kira consumes the advertised JSON Schemas through its Ktor-based adapter. Effect `Schema` types serve as reference material for Kotlin DTOs. ACP stays on the Apache-2.0 Kotlin SDK. Track T3's ACP v2-preview negotiation for protocol planning. [Upstream thread contracts](https://github.com/pingdotgg/t3code/blob/6aad800ecfe268c158af60d1102c3ec4acc9bab9/packages/contracts/src/orchestratorMcp.ts)

**Keep four things separate:**

1. **MIT T3 source and features.** These may be studied or ported with the notice kept. Kira's own project licence is still undecided ([full-plan reconciliation §7](../planning/reviews/full-plan-reconciliation.md#7-open-documentary-gaps)), and MIT is compatible with any outcome.
2. **Provider contracts.** Claude Code, Codex, Cursor and the others are governed by their own terms. T3's server *depends on* the proprietary Claude Agent SDK, which is one more reason Kira never redistributes T3. Kira's ACP path uses user-installed `claude-agent-acp` instead.
3. **Native cloud services.** T3 Connect relay and tunnels, Clerk identity, a T3 Chat plan cap (3/10/100 machines, [remote-access.md L81](https://github.com/pingdotgg/t3code/blob/6aad800ecfe268c158af60d1102c3ec4acc9bab9/docs/user/remote-access.md)), and the hosted web app. These are third-party services the user may choose. Kira never depends on them, and treats them as disclosed egress.
4. **UI assets and brand.** Logos, product names and screenshots are not offered for reuse. Third-party notices such as gemoji and opencode viewers carry their own terms (`third-party-licenses.config.json`).

**Credential custody.**

- T3 keeps provider credentials on *its* host. It uses Claude config directories, Codex login, and the agents' own sign-ins. Credentials are routed per provider instance, and ambient credentials are stripped ([03_providers.md L11](https://github.com/pingdotgg/t3code/blob/6aad800ecfe268c158af60d1102c3ec4acc9bab9/docs/internals/03_providers.md)).
- Kira never sees or copies those credentials. This is consistent with [ADR-006](../decisions/provider-and-context.md)'s rule that plan credentials stay on their originating installation.
- Kira holds exactly one secret: the T3 MCP Bearer token. It lasts 30 days with no refresh flow; the client signs in again ([McpHttpServer.ts L1511–L1514](https://github.com/pingdotgg/t3code/blob/6aad800ecfe268c158af60d1102c3ec4acc9bab9/apps/server/src/mcp/McpHttpServer.ts#L1511-L1514)).
- That token lives in `K_secret` on the holder node. It is never journaled, backed up or transferred. Revocation happens in T3's Sharing & access and is reflected in Kira as the connection state `needs_credential`.

## 7. Worked flows

### 7.1 Monitoring flow (read-only, Phase 1)

1. **Connect.** The user enables "T3 Code (read-only)" on the Kira desktop or `kirad` and registers a broker-approved HTTPS endpoint for a separate T3 process. A private address needs the explicit endpoint policy and proof. A T3 Connect address needs separate destination consent.
   - Kira registers itself through `/oauth/mcp/register` and opens the T3 approval page. The user approves **Read only**.
   - Kira validates the token response's exact read-only scope, stores the token on the holder and pins the tool-list digest.
   - The grant screen says: *"Read-only access covers every T3 project on this machine. Kira keeps only the projects you select."*
2. **Discover.** Use `t3_project_list` for explicit selection. Once selected, call `t3_thread_list{projectId}` for that project and read only its watched `threadId` values.
   - The user maps the selected T3 project to a Kira project. Discard unrelated project metadata after selection.
3. **Map and deduplicate.**
   - Each T3 thread becomes an external-work record with key `(connection_id, environmentId, threadId)`.
   - Each run becomes a sub-record keyed by `runId`.
   - Each milestone becomes a trigger occurrence ([authority and data §10.1](../architecture/authority-and-data.md#101-event-triggers-and-trigger-occurrence-identity)). Its ID is deterministic over `(trigger_id, environmentId, milestone.id)`, where `milestone.id` is "stable for one transition" ([milestones.ts L33](https://github.com/pingdotgg/t3code/blob/6aad800ecfe268c158af60d1102c3ec4acc9bab9/packages/contracts/src/milestones.ts#L33)).
   - Polling updates one projection per connection, environment, thread and run. Use the source item ID or position to deduplicate new activity. When only a snapshot is available, show current status and avoid synthesizing unobserved transitions.
   - All content is tainted `external_untrusted` ([trust §4.1](../security/trust-and-permissions.md#41-sticky-taint-and-source-lineage)) and fetched by ID at read time, never inline.
4. **Observe.**
   - On stable builds, use paced `t3_thread_list` and `t3_thread_read` with its activity cursor. Qualify `t3_thread_wait` with an exact `runId` as an optional optimization.
   - On builds that have MCP Events, subscribe to `thread.run_settled`, `thread.needs_input`, `thread.input_resolved`, `pr.watch_wake` and `workflow.*`, narrowed to the selected projects.
   - `needs_input{kind: approval}` becomes a High inbox item that says "Approve in T3 Code on <host>". Kira cannot answer it.
5. **Reconnect and resnapshot.** Any of these triggers a resnapshot:
   - T3 says events may be missing (it keeps an in-memory window of 1,000 milestones, [outside-agents.md L146](https://github.com/pingdotgg/t3code/blob/6aad800ecfe268c158af60d1102c3ec4acc9bab9/docs/user/outside-agents.md));
   - the server restarts;
   - the token changes or the user signs in again (subscriptions end on sign-out);
   - the poller has a gap.

   On resnapshot, Kira re-reads `t3_thread_list` and `t3_thread_read{activity}` for watched threads. It writes synthesized transitions with basis `resnapshot` and **never** infers that a missed approval was resolved. This mirrors Kira's own `410 → snapshot` rule ([control plane §6](../api-specifications/control-plane.md#6-event-stream-cursors-gaps-and-ordering)).
6. **Costs.** T3 reads cause no provider spend. If Kira summarizes T3 transcripts with an LLM, that is a normal Kira inference whose route receives code content. It needs the usual route disclosure and budget ([ADR-006](../decisions/provider-and-context.md)).

### 7.2 Approved delegation flow (Phase 2, gated)

**Preconditions:**

- P-T3 proves the launch and revocation gates (§9).
- The token scope is checked. The user authorizes the **Supervised** ceiling and the separately contained T3 environment. Use an upstream project-scoped grant if one becomes available, or prove a dedicated T3 environment whose OS permissions restrict the process to the intended workspace. A Kira-side project filter alone cannot enforce this boundary.
- The user runs T3 on a desktop or host as a separate service. It may share a machine with `kirad`.

If any precondition fails, Kira offers **direct ACP** ([T-P3-NEON-03](../implementation-tasks/edge.md#6-phase-p3-advanced-edge-tasks-self-hosted-sfu-companionacpidebrowser-p3-connectors-unifiedpush)) or stays read-only.

| Step | Kira action and T3 call | Safeguard |
| --- | --- | --- |
| 1. Propose | A run proposes "Fix flaky test in repo X via T3/Codex". Kira resolves `projectId` (`t3_project_read`), the provider instance and model (`orchestrator_capabilities`), and `workspaceStrategy:{type:"worktree", baseRef:"origin/main", startFromOrigin:true}`. | Canonicalization failure leads to `blocked(cannot_canonicalize)` ([control plane §7.2](../api-specifications/control-plane.md#72-dispatch-pipeline-and-io-placement)). |
| 2. CEO and approval | Targets: environment, project and workspace root, worktree base, provider and model, `runtimeMode: approval-required`, digest of the message and attachments, plus an expected-spend disclosure ("billed to your Codex plan via T3; Kira cannot meter it"). `op_class = privileged`, TTL 15 min, `K_presence` ([trust §6](../security/trust-and-permissions.md#6-canonical-approval-and-toctou)). | Approval is consumed atomically with `dispatch_started`. The approval covers launch only. The card says that later commands are approved in T3. |
| 3. Dispatch | Only the authority's holder node calls `t3_thread_launch{projectId, title:"… [kira:eff_…]", modelSelection, runtimeMode:"approval-required", interactionMode:"default", workspaceStrategy, message, clientRequestId:"kira:<eff>:<rev>"}` with header `T3-Mode-Limit: approval-required/default`. A remote holder uses `DispatchPermit` ([control plane §7.4](../api-specifications/control-plane.md#74-remote-holder-dispatch-permit)). | Single-flight per effect. `create_threads`, `delegate_task` and `send{mode:"restart"}` are not in the manifest. |
| 4. Classify | A durable acceptance receipt confirms the T3 launch effect and records the `threadId` plus the `runId` if returned. Track a preparation failure and the latest run outcome separately. A timeout, reset or 5xx remains `outcome_unknown`. [T3 journal and receipts](https://github.com/pingdotgg/t3code/blob/6aad800ecfe268c158af60d1102c3ec4acc9bab9/docs/internals/01_architecture.md#L33-L47) | Kira observes the selected run to determine whether work completed. |
| 5. Unknown receipt | Keep the exact launch request digest and originating auth generation. Retry a possibly-sent launch only after P-T3 proves provider-key behavior for the same session, while the original authorization, first-byte evidence and all TX5 retry checks still hold. A new sign-in changes the namespace. After re-sign-in or an unprovable session change, do read-only reconciliation. Use the title token as a search hint and require durable matching acceptance evidence. A missing or ambiguous result stays `outcome_unknown`. [Control plane §7.3](../api-specifications/control-plane.md#73-outcome-classification-and-reconciliation) | Treat the token as a reconcile-only natural key until the same-session replay proof passes. |
| 6. Child mapping | A Kira `delegate` step records a remote child `(environmentId, threadId, runId)`, like A2A mapping ([agent lifecycle](../runtime-agents/agent-lifecycle.md#sequential-parallel-and-remote-work)). Progress comes from §7.1. | Late events are kept for reconciliation and never drive superseded turns. |
| 7. T3 approvals | `thread.needs_input{approval}` puts the Kira child in `waiting(input)` with a deep link to T3. | Kira never auto-answers. If T3 shows the thread's mode was raised outside Kira, flag `mode_raised_outside_kira`. T3 refuses MCP writes above the caller's ceiling ([McpToolAccess.race.test.ts L171–L172](https://github.com/pingdotgg/t3code/blob/6aad800ecfe268c158af60d1102c3ec4acc9bab9/apps/server/src/mcp/McpToolAccess.race.test.ts#L171-L172)). |
| 8. Cancel | Once the Kira cancellation is admitted, interrupt the exact mapped run via `t3_thread_interrupt{threadId, runId, clientRequestId}`. Exclude `stop:true`, which ignores `runId` and affects queued work and other thread activity. If the current run is still starting, keep the request pending and check the same run before any retry. Surface lack of acknowledgement separately from the canonical run state. Terminate observation using the confirmed terminal result if it arrives. [Tagged interrupt contract](https://github.com/pingdotgg/t3code/blob/v0.1.11/packages/contracts/src/orchestratorMcp.ts#L604-L626) | Workspace changes remain visible in T3. Cancelling a run does not reverse them. |
| 9. Cost | The observed MCP contracts carry no billable usage receipt. Label the payer and uncertain charge. Admit an unpriced launch only where the user explicitly permits it. A Kira deadline requests interruption and may leave the remote outcome pending. | Keep monetarily capped tasks on a route with a verified bound. [Budget contracts](../architecture/authority-and-data.md#6-budgets-and-reservations) |
| 10. Host restart | Re-read the mapped thread and run. Project a terminal state only when T3 confirms it. For a missing receipt or missing run, keep the outcome unresolved. | A deliberate relaunch is a fresh effect and approval. |

**Double-start and over-broad grant safeguards, summarized:**

- One `clientRequestId` per effect revision.
- Dispatch only from the authority or its holder.
- A title correlation token for read-only reconciliation after a session change. An unconfirmed launch stays unresolved.
- Thread-bound and restart tools excluded.
- Verify the OAuth scope and explicitly request the Supervised ceiling. Refuse Full access and credentials with missing or unexpected scopes.
- The mode-limit header on every request.
- Project-allowlist filtering for reads and an independently enforced workspace boundary for launch.
- Monitoring of the T3 thread's mode.
- A tool-list digest change invalidates the grant.
- T3 Connect is off unless the user chooses it.
- A kill switch revokes the Kira connection and tells the user to revoke the T3 session too.

## 8. Replay and idempotency: what was desk-checked

| Claim | Evidence | Status |
| --- | --- | --- |
| A launch retried with the same `clientRequestId` replays the first one | Thread ID derived from `sha256(JSON[namespace, key])` ([project/handlers.ts L174–L183](https://github.com/pingdotgg/t3code/blob/6aad800ecfe268c158af60d1102c3ec4acc9bab9/apps/server/src/mcp/toolkits/project/handlers.ts#L174-L183)). Replay detected from the persisted thread shell, with a retry into a different project refused (L278–L290). Tests at [handlers.test.ts L472, L539](https://github.com/pingdotgg/t3code/blob/6aad800ecfe268c158af60d1102c3ec4acc9bab9/apps/server/src/mcp/toolkits/project/handlers.test.ts#L472). | Desk-checked. **Live proof is future work** (P-T3-01). |
| A retry key is scoped to the caller | Stable outside OAuth clients use `requestNamespace = client:<sessionId>`. A new authorization issues a new session. The launch handler derives its command identifier from the namespace and caller-provided request key. [OAuth namespace](https://github.com/pingdotgg/t3code/blob/v0.1.11/apps/server/src/auth/McpOAuth.ts#L619-L635), [session allocation](https://github.com/pingdotgg/t3code/blob/v0.1.11/apps/server/src/auth/SessionStore.ts#L727-L736), [launch handler](https://github.com/pingdotgg/t3code/blob/v0.1.11/apps/server/src/mcp/toolkits/project/handlers.ts#L208-L218) | Verified in tagged source. Re-sign-in changes the retry namespace. Live same-session replay across restart still needs P-T3-01. |
| Interrupt and stop are retry-safe | `clientRequestId` exists on the interrupt input. A repeated stop repeats only the stops that failed ([OrchestratorMcpService.ts L3813](https://github.com/pingdotgg/t3code/blob/6aad800ecfe268c158af60d1102c3ec4acc9bab9/apps/server/src/mcp/OrchestratorMcpService.ts#L3813)). | Desk-checked. Live proof is future work. |
| Read-only clients cannot write | `refuseReadOnlyClient` runs before every write declaration ([McpToolAccess.ts L121–L143](https://github.com/pingdotgg/t3code/blob/6aad800ecfe268c158af60d1102c3ec4acc9bab9/apps/server/src/mcp/McpToolAccess.ts#L121-L143)). Thread-only tools still refuse outside callers in their handlers ([04_environment-auth.md L40–L46](https://github.com/pingdotgg/t3code/blob/6aad800ecfe268c158af60d1102c3ec4acc9bab9/docs/internals/04_environment-auth.md)). | Desk-checked. Live proof is future work (P-T3-02). |
| Access replay limits | Authorization code TTL is 60 s. Redirects must be `https` or loopback, with exact match for `https` ([McpOAuth.ts L55, L109–L128](https://github.com/pingdotgg/t3code/blob/6aad800ecfe268c158af60d1102c3ec4acc9bab9/apps/server/src/auth/McpOAuth.ts#L55)). An approval code is single-use and lasts 5 minutes; a sign-in lasts 30 days; revocation is immediate (outside-agents.md L21, L188). Webhook callbacks are pinned to public addresses ([McpWebhookTransport.test.ts](https://github.com/pingdotgg/t3code/blob/6aad800ecfe268c158af60d1102c3ec4acc9bab9/apps/server/src/mcp/McpWebhookTransport.test.ts)). | Desk-checked. Live proof is future work. |
| Milestones deduplicate | "Stable for one transition, so publishing it twice is one milestone" ([milestones.ts L33](https://github.com/pingdotgg/t3code/blob/6aad800ecfe268c158af60d1102c3ec4acc9bab9/packages/contracts/src/milestones.ts#L33)). Kept in memory only (L16–L19). | Desk-checked, nightly only. |
| Workflow start deduplicates | "starting twice with the same key returns the same run" ([workflows.md L61](https://github.com/pingdotgg/t3code/blob/6aad800ecfe268c158af60d1102c3ec4acc9bab9/docs/user/workflows.md)) | Documentation only. Not used for launch. |

## 9. Suggested future proof task (proposal only; the DAG is not edited)

**P-T3 "T3 outside-agent adapter proof" (proposed ID `T-P3-T3-01`).**

- **Prerequisites.** T-P2-NEON-07 for MCP transport and AT-CONNECT-04. A future launch also needs the P3 companion trust boundary review and T-P2-EFF-06 where the credential is held remotely.
- **Complexity:** M.
- **Setup:** run it against a disposable T3 **stable** release on a test machine with fake provider instances. Use no real accounts.
- **Fallback.** Use the qualified read-only profile, or direct ACP.

| Proof | Pass condition |
| --- | --- |
| P-T3-01 launch replay | Kill the connection after the launch request bytes and before the response, then retry with the same key: exactly one thread. Restart T3 between the attempts: still one thread. Retry the same key into a different project: refused. |
| P-T3-02 grant breadth | Read-only cannot launch, send or stop. It reads selected threads only after project selection. Reject unexpected or missing scopes and test token revocation. For launch, demonstrate that the server or OS sandbox denies work beyond the selected workspace and that Full access is refused. A Kira-only filter fails this launch gate. |
| P-T3-03 namespace | After a potentially sent launch, sign in again. The Kira adapter performs a read-only check and submits zero additional launch calls. A negative or ambiguous result stays `outcome_unknown`. |
| P-T3-04 cancel | Interrupt an explicit `runId` during start and after start. Drop the response. Show the request as pending until authoritative confirmation. Queued and unrelated runs are untouched. |
| P-T3-05 gap and resnapshot | Restart T3 and exceed 1,000 milestones (nightly) or create poll gaps (stable): the final Kira projection equals T3's thread list for the selected projects, and no approval is inferred as resolved. |
| P-T3-06 protocol and drift | On an authorized test fixture, negotiate `2026-07-28`, complete PKCE on the proposed target and enforce negotiated tool schemas. A changed tool list or schema invalidates the grant (AT-SEC-09). |

Map the acceptance results onto the existing **AT-CONNECT-04** (MCP), **AT-SEC-09** (tool-list digest), **AT-API-01** (intent idempotency analogue), **AT-API-03** (cancel ordering analogue) and **AT-DELEGATE-01** (remote child, cancellation and uncertainty, [agent lifecycle](../runtime-agents/agent-lifecycle.md#reconciled-approvals-delegation-and-discovery)). Any new `AT-T3-*` IDs need a traceability update through the normal planning process.

## 10. What Kira still needs regardless of T3 (Kira-only features and tests)

T3 provides none of these, so they stay Kira-owned:

- the per-project authority journal and lineage/epoch fencing;
- canonical, payload-bound, single-use approvals with `K_presence`;
- the effect states, including `outcome_unknown` and reconciliation;
- `DispatchPermit` for remote holders;
- budgets and reservations with uncertain charges;
- sticky taint, the egress broker with first-packet enforcement, and project-scoped memory and retrieval;
- local inference tiers;
- voice;
- the SaaS connectors (Gmail, Calendar, Drive, …);
- standalone mobile operation without any host;
- backup and restore with superseded-lineage quarantine;
- `CompanionGrant` and `CompanionExecutionLease` process containment;
- a **per-permission CEO for coding agents** through ACP.

The tests that remain decisive include AT-DEVICE-02, -03 and -05, AT-API-01, -03 and -08, AT-SEC-09, AT-CONNECT-04 and AT-DELEGATE-01. T3's provider-trap list and its "replay real provider recordings through the real adapter" practice ([03_providers.md L65–L67](https://github.com/pingdotgg/t3code/blob/6aad800ecfe268c158af60d1102c3ec4acc9bab9/docs/internals/03_providers.md), [15_testing.md](https://github.com/pingdotgg/t3code/blob/6aad800ecfe268c158af60d1102c3ec4acc9bab9/docs/internals/15_testing.md)) should be added to the T-P3-NEON-03 fixture plan when that task is next revised.

## 11. Blockers and open questions

1. **No project-scoped outside-agent grants in T3.** This is the decisive blocker for an unrestricted launch, so launch stays gated. A trigger to revisit: an upstream T3 change that fences OAuth clients by project, or by `linkOrigin` as it already does for peer links.
2. **Approvals cannot be gated over MCP.** By design, Kira cannot be the per-command approval authority for T3 threads.
3. **Events are nightly-only** as of 2026-11-23. Stable needs polling.
4. **Outside launch keys are scoped to the OAuth session in stable source.** Keep retries inside the original verified session and require live replay and no-relaunch fixtures (P-T3-01 and P-T3-03).
5. **The stable source advertises MCP `2026-07-28`.** A live handshake, grant scopes and endpoint pinning still need qualification on the supported target paths.
6. **Churn.** The tool list and schemas change often, so expect frequent digest re-consent. Pin to a stable release, not to nightly.
7. **T3 Connect** is a third-party cloud path. It is allowed only as an explicit user choice with disclosure.

## 12. UI source reuse

Source inspection of stable `v0.1.11` on 2026-11-23. [ADR-002](../decisions/foundations.md#adr-002-client-and-local-engine-split) uses a shared Compose UI with native escape hatches. A task view can link to the user's existing T3 UI for full coding history, review and approvals. Kira can use standard Material 3 controls for shared screens and reuse native code where the port saves work. [Compose libraries](https://kotlinlang.org/docs/multiplatform/compose-multiplatform-jetpack-libraries.html) · [T3 service profile](../integrations/service-profiles.md#34-t3-code-coding-work-monitor)

| Surface | Code to evaluate | Boundary and remaining work |
| --- | --- | --- |
| Multiline input and attachment chips | `t3-composer-editor` has an Android `EditText` implementation and a UIKit editor with text attachments. The mobile `ComposerEditor.tsx` imports T3 draft atoms and contextual attachment state. [Native editor](https://github.com/pingdotgg/t3code/tree/v0.1.11/apps/mobile/modules/t3-composer-editor) · [React wrapper](https://github.com/pingdotgg/t3code/blob/v0.1.11/apps/mobile/src/components/ComposerEditor.tsx) | Use Compose text input for the base composer. Evaluate native selection, paste and chip logic for advanced input. Extract from the Expo wrapper, replace T3 draft models, and connect only text, selection and attachment events to Kira. Compare IME, RTL and accessibility behavior with the base composer. |
| In-app diff preview | `t3-review-diff` has native Kotlin and Swift diff layout and geometry tests. The layout source uses Android text and UIKit APIs. [Native diff module](https://github.com/pingdotgg/t3code/tree/v0.1.11/apps/mobile/modules/t3-review-diff) | Candidate for P3 read-only review if Kira needs to render the diff locally. Extract layout or drawing code, supply Kira-authorized diff rows and review renderer dependencies. Keep fetching, comments and approval in Kira-owned actions. Open the review in T3 when the connector only has a thread reference. |
| Transcript, progress and approval screens | Mobile `ChildThreadApprovals.tsx` pulls T3 environment scopes and responds through T3 thread state. Web `ChatMarkdown.tsx` includes T3 file links and access checks. [Approval screen](https://github.com/pingdotgg/t3code/blob/v0.1.11/apps/mobile/src/features/threads/ChildThreadApprovals.tsx) · [Markdown renderer](https://github.com/pingdotgg/t3code/blob/v0.1.11/apps/web/src/components/ChatMarkdown.tsx) | Reuse interaction patterns and standalone helpers where portable. Render from Kira turn and run projections. Bind Kira decisions to its effect digest and current permissions. Present external T3 approval as a link to that thread. |
| React components | The web renderer has Base UI button and dialog primitives and uses `@pierre/diffs`. Mobile is a separate Expo client. [Web dependencies](https://github.com/pingdotgg/t3code/blob/v0.1.11/apps/web/package.json) · [Mobile dependencies](https://github.com/pingdotgg/t3code/blob/v0.1.11/apps/mobile/package.json) · [Pierre diff library](https://diffs.com/) | The primitives are candidates for an independently justified React surface. Import a standalone upstream library where it meets the requirement. A wholesale UI switch entails a native bridge to Kira Core, a desktop renderer and new product screens. |

Android can host an extracted `View` through `AndroidView`. iOS can host an extracted UIKit view through `UIKitView` and a Swift factory. Keep the adapter at the view boundary and the T3 server outside the render path. For any extraction, compare the number of required source files and dependencies against a shared Compose component, preserve applicable notices, and qualify native lifecycle, RTL, screen readers and packaged builds. Extraction feasibility and savings remain unmeasured. [Android interop](https://developer.android.com/develop/ui/compose/migrate/interoperability-apis/views-in-compose) · [UIKit interop](https://kotlinlang.org/docs/multiplatform/compose-uikit-integration.html) · [T3 license](https://github.com/pingdotgg/t3code/blob/v0.1.11/LICENSE)

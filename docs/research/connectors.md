# Connectors Research (Phase A/B)

- **Owner:** Gemini 4 Neon (High)
- **Planning Date / Source Access Date:** 2026-11-23 (Africa/Cairo)
- **Status:** Phase A/B Discovery & Feasibility (no full specifications or ADRs yet; no live provider calls or device tests performed)
- **Scope:** Official API contracts, scopes, quotas, error models, auth/webhooks/sync, packaging/extension boundaries, and governance constraints for Gmail, Google Calendar, Binance public market data (read-only; no trading assumption), VS Code and verified external coding agents, productivity/communications/storage/dev tools, MCP, local companions, and bounded browser interactions.

> **Upstream Feasibility vs. Kira Readiness:** Every capability documented below reflects **upstream vendor documentation** checked on `2026-11-23`. None of these connectors are verified end-to-end inside Kira yet; OAuth app verification, CASA audits, Marketplace reviews, tenant admin approvals, and live quota/webhook soak tests remain **pre-implementation proof gates**.

---

## 1. Trust & Failure Boundaries for Connectors

Following `docs/planning-status.md`, Kira evaluates connectors across four distinct trust and failure boundaries:

```mermaid
flowchart LR
    subgraph Local["Local Device (Mobile / Desktop)"]
        UI["Kira UI & HITL Approval Prompt"]
        LocalCred["OS Keychain / Token Cache"]
    end

    subgraph Companion["Local Companion (Desktop Host / IDE / Browser Ext)"]
        MCPStdio["Local MCP (stdio / UDS / Pipe)"]
        ACPSub["ACP Agent Subprocess (stdio)"]
        VSCodeExt["VS Code Extension / Agent Plugin"]
        BrowserExt["MV3 Extension / Opt-in CDP"]
    end

    subgraph Hosted["Kira Hosted Service (Control Plane)"]
        AuthBroker["OAuth 2.1 / Token Vault & Policy Engine"]
        WebhookIn["Webhook & Pub/Sub Ingress + Dedupe"]
        SyncWorker["Durable Watch Renewal & Backfill Worker"]
        MCPHttp["Remote MCP Gateway (Streamable HTTP)"]
    end

    subgraph Provider["External Provider (Google / MS / Slack / GitHub / Binance)"]
        API["Provider REST / GraphQL / WS APIs"]
        Push["Webhooks / Cloud Pub/Sub / Event Grid"]
    end

    UI <--> AuthBroker
    UI <--> Companion
    LocalCred -.-> UI
    AuthBroker --> API
    SyncWorker --> API
    Push --> WebhookIn
    WebhookIn --> SyncWorker
    MCPHttp <--> API
    Companion <--> API
```

### Boundary Evaluation Matrix

| Boundary | Credentials Held | User Grants / Policy | Durable Task Ownership | Tool Effect Scope | Memory / Data Scope | Notifications |
| :--- | :--- | :--- | :--- | :--- | :--- | :--- |
| **Local Device** | Short-lived session tokens; local-only API keys if BYO local profile | Per-action HITL approval UI; OS runtime consent | Ephemeral UI state only (OS kills background mobile apps) | Read-only local preview or user-triggered action dispatch | Encrypted local cache / user-consented transcript | Receives OS push (APNs/FCM/WNS) from Hosted Service |
| **Local Companion** | Local env/keychain tokens for `stdio` MCP, local coding CLIs, native messaging host | Workspace Trust (VS Code), explicit ACP `session/request_permission`, Chrome opt-in debug dialog | Survives editor close only if detached daemon/Agent Host; stops on machine sleep/offline | Local filesystem, git, terminal, IDE buffers, explicitly attached browser tab | Local workspace context; must **not** exfiltrate to Hosted Service without consent | Desktop notifications or relays status to Hosted Service |
| **Hosted Service** | Encrypted OAuth refresh tokens (Google, MS, Slack, GitHub, Notion, Linear); webhook signing secrets | Central grant registry, scope minimization, per-tool risk policy, revocation tombstones | **Owns durable state:** watch renewals, backfill cursors (`historyId`/`syncToken`/`deltaLink`), retries | Server-to-server cloud API calls; gated by HITL for side-effecting writes | Normalized connector metadata + user-scoped sync cursors (minimal retention) | Delivers normalized alerts to Mobile/Desktop push channels |
| **External Provider** | Provider-issued access tokens, installation tokens, HMAC signing secrets | Tenant/workspace admin consent, Marketplace approval, CASA/OAuth verification | Owns upstream event log (with finite TTLs: Gmail ~7d, Telegram 24h, Graph cache-evicted) | Authoritative state mutation (mail send, PR comment, issue create) | Source of truth; enforces rate limits, geo-blocks, and revocation | Emits webhooks, Pub/Sub messages, or WebSocket events |

---

## 2. Core Priority Connectors

### 2.1 Gmail API

- **Primary Sources (accessed 2026-11-23):**
  - [Gmail API Usage Limits](https://developers.google.com/workspace/gmail/api/reference/quota) (directly fetched `2026-11-23`)
  - [Choose Gmail API Scopes](https://developers.google.com/workspace/gmail/api/auth/scopes)
  - [Gmail Push Notifications (`users.watch`)](https://developers.google.com/workspace/gmail/api/guides/push)
  - [Synchronize Clients with Gmail (`history.list`)](https://developers.google.com/workspace/gmail/api/guides/sync)
  - [Google Workspace User Data & Restricted Scope Policy / CASA](https://developers.google.com/workspace/workspace-api-user-data-developer-policy)
- **Scopes & Verification Tiers:**
  - **Non-sensitive** (basic verification): `gmail.labels`, Workspace add-on current-message scopes.
  - **Sensitive** (extended verification, up to ~10 days): `gmail.send`, `gmail.addons.current.message.metadata`.
  - **Restricted** (strict review + **CASA** annual third-party OWASP ASVS security assessment depending on requested scopes and actual data flow — including whether restricted Gmail content is transmitted to a remote LLM provider or any external server, developer-funded): `gmail.readonly`, `gmail.modify`, `gmail.compose`, `gmail.insert`, `gmail.metadata`, `https://mail.google.com/` (permanent delete bypassing trash — avoid unless strictly justified).
  - **Disallowed use cases:** Mobile keyboards, one-time manual export tools, storing non-email data in Gmail, multi-account abuse, spam/unsolicited commercial email.
- **Quotas & Billing (Updated May 1, 2026):**
  - Applies to Cloud projects created on or after **May 1, 2026** (projects active Nov 2025–Apr 2026 retained legacy quotas).
  - **Per minute / project:** `1,200,000` quota units.
  - **Per minute / user / project:** `6,000` quota units.
  - **Daily billing threshold:** `80,000,000` quota units/day/project (free below threshold; cannot be increased; Google documented plans for overage Cloud billing later in 2026 with ≥90 days' notice — **unresolved pricing detail to re-verify before launch**).
  - **Selected method costs (post–May 1, 2026 adjustments):** `getProfile`/`labels.list` = `1`; `history.list` = `2`; `messages.list`/`messages.modify` = `5`; `messages.trash`/`messages.get` (metadata/minimal) = `20`; `messages.get` or `drafts.get` with `format=full|raw|html` = **`60` units**; `watch`/`messages.send`/`drafts.send` = `100`. Max `500` recipients per message.
- **Sync, Push & Renewal Contract:**
  - Requires Google Cloud Pub/Sub topic in the **same Cloud project** as the OAuth client, with `Pub/Sub Publisher` granted to `gmail-api-push@system.gserviceaccount.com`.
  - `users.watch` supports `labelIds` + `labelFilterBehavior` (`INCLUDE`/`EXCLUDE`; replaces deprecated `labelFilterAction`). Watch expires in **7 days**; Google recommends renewing **daily** (100 quota units/user/day).
  - Webhook delivers Base64URL JSON `{emailAddress, historyId}` only (no body). Worker calls `users.history.list(startHistoryId)` (2 units/page) and advances `historyId` only after final page (`nextPageToken` absent).
  - **Backfill & Failure Mode:** `historyId` is typically valid ≥1 week (rarely only a few hours). HTTP `404` on `history.list` mandates a **full mailbox resync**. Quota errors (`403`/`429`) require truncated exponential backoff with ≤1,000 ms jitter up to 32–64s.
- **Kira Implications:**
  - **Commercial/Compliance Gate (Gate F clarification):** Requesting `gmail.readonly` or `gmail.modify` triggers Google restricted-scope verification and **CASA Tier 2/3 annual third-party security assessment** based on **requested scopes and actual data flow** (including forwarding restricted Gmail content to a remote LLM provider). Self-hosting is **not** an automatic CASA exemption, and OAuth internal/testing mode (limited test users) is **not** public launch authorization. Day-1 standalone baselines therefore ship without restricted Gmail scopes enabled by default.
  - **Quota Optimization:** Never fetch `format=full` (60 units) in bulk scans; fetch `metadata` (20 units) or `history.list` (2 units) first and hydrate bodies on demand.

---

### 2.2 Google Calendar API

- **Primary Sources (accessed 2026-11-23):**
  - [Google Calendar API Push Notifications](https://developers.google.com/workspace/calendar/api/guides/push)
  - [Google Calendar API Synchronize Resources](https://developers.google.com/workspace/calendar/api/guides/sync)
  - [Google Calendar API Usage Limits](https://developers.google.com/workspace/calendar/api/guides/quota)
  - [Google Calendar API Scopes](https://developers.google.com/workspace/calendar/api/auth)
- **Scopes:** Prefer narrowest scope: `calendar.events.readonly` (read events), `calendar.events` (read/write events), `calendar.freebusy` (availability only). Avoid full `calendar` scope unless managing ACLs/secondary calendars. Sensitive scopes require OAuth verification for public apps (not CASA-restricted like Gmail, though subject to Google API Services User Data Policy).
- **Quotas (Updated May 1, 2026):**
  - **Per minute / project:** `10,000` requests (sliding window).
  - **Per minute / user / project:** `600` requests.
  - Subject to a non-increasable daily per-project billing threshold + dynamic operational limits on rapid successive writes to a single calendar.
- **Watch, Incremental Sync & Failure Modes:**
  - `POST /calendar/v3/calendars/{calendarId}/events/watch` registers an HTTPS webhook channel (`type: "web_hook"`), optionally filtered by `eventTypes` (`default`, `focusTime`, `outOfOffice`, `workingLocation`, `birthday`, `fromGmail`). Default/typical max TTL is `604800`s (**7 days**; capped by Google's internal limit).
  - Initial callback arrives immediately (sometimes before the `watch` HTTP response returns!) with `X-Goog-Resource-State: sync` and `X-Goog-Message-Number: 1`. Payloads carry metadata headers only (`X-Goog-Channel-ID`, `X-Goog-Channel-Token`, `X-Goog-Resource-ID`).
  - **Stopping channels:** `channels.stop` requires the **same OAuth user + client ID** that created the channel — persist `{channelId, resourceId}` per grant so revocation/disconnect cleans up cleanly.
  - **`syncToken` restrictions:** Initial `events.list` returns `nextSyncToken` only on the last page. Incremental sync always returns deleted/cancelled items (`showDeleted=false` is disallowed) and **cannot** be combined with `iCalUID`, `orderBy`, `privateExtendedProperty`, `q`, `sharedExtendedProperty`, `timeMin`, `timeMax`, or `updatedMin`.
  - **`410 GONE`:** Expired/invalid `syncToken` requires wiping the local calendar collection state and performing a full resync.

---

### 2.3 Binance Spot Market Data (Read-Only; No Trading Assumption)

- **Primary Sources (accessed 2026-11-23):**
  - Binance Spot API Documentation (`https://developers.binance.com/docs/binance-spot-api-docs/`) — *Source-check note:* Direct HTTP fetch returned HTTP `202` (WAF/JS challenge); verified via indexed `developers.binance.com` official pages on `2026-11-23`.
- **Strict Scope Assumption:** **Public read-only market data only.** No API keys, no `/api/v3/order` endpoints, no user data streams, no custody, and no trading execution.
- **Dedicated Market-Data-Only Endpoints (Preferred for Kira):**
  - **REST:** `https://data-api.binance.vision` — unauthenticated (`NONE` security type), serving `ping`, `time`, `exchangeInfo`, `depth`, `trades`, `aggTrades`, `klines`, `uiKlines`, `avgPrice`, `ticker`, `ticker/24hr`, `ticker/price`, `ticker/bookTicker`.
  - **WebSocket Streams:** `wss://data-stream.binance.vision` — public streams (`<symbol>@aggTrade`, `@kline_<interval>`, `@depth<levels>`, `!miniTicker@arr`, etc.); User Data Streams are unavailable here by design.
  - **Standard endpoints** (`api.binance.com`, `api-gcp.binance.com`, `stream.binance.com:9443`) are unnecessary for read-only market data and carry higher geo-block exposure.
- **Weights, Rate Limits & Ban Escalation:**
  - **IP Weight Pool:** `6,000` request weight / minute **per IP** across `/api/*` (authoritative rules published dynamically in `GET /api/v3/exchangeInfo` `rateLimits`). Every response returns `X-MBX-USED-WEIGHT-1M`.
  - **Key endpoint weights:** `ping` (1), `klines`/`avgPrice`/`ticker/price` single (2), `aggTrades` (4), `trades` (25), `depth` (5 for ≤100; 25 for ≤500; 50 for ≤1000; 250 for ≤5000), `ticker/24hr` (2 for 1–20 symbols; 40 for 21–100; 80 for all). Request timeout is 10s (`-1007`).
  - **Error & Ban Model:** HTTP `403` (WAF violation), HTTP `429` (rate limit hit — back off immediately using `Retry-After`), HTTP **`418`** (automated IP ban from ignoring `429`, scaling from **2 minutes to 3 days**!).
  - **WebSocket Limits:** Max **24-hour** connection lifetime (must proactively reconnect before 24h and handle `serverShutdown` events); server sends **ping every 20s** and disconnects if no **pong within 1 minute**; max **5 incoming control messages/sec** per connection; max **1,024 streams/connection**; max **300 connection attempts / 5 min / IP**.
- **Geographic & Commercial Constraints:**
  - Governed by Binance Product Terms of Use; restricted jurisdictions trigger IP/country errors (`-5009 IP_COUNTRY_BLACK`, `-5005 BLACK_COUNTRY`) and cloud egress IPs in restricted regions (e.g., US regions on `api.binance.com`) are routinely blocked.
  - **Kira Implications:** Because IP bans (`418`) affect an entire hosted egress IP, a **shared hosted proxy** must cache/fan-out popular tickers (`!miniTicker@arr` over 1 WS connection rather than N per-user REST polls), enforce strict weight budgeting well below 6,000/min, and verify regional legality/availability of `data-api.binance.vision` from target cloud regions (pre-implementation proof gate).

---

### 2.4 VS Code & Independently Verified External Coding Agents

> **Boundary Discipline:** Kira MUST NOT invent undocumented remote controls for VS Code or external coding agents, scrape IDE DOMs, or bypass Workspace Trust / permission prompts. All coding integrations must target official extension APIs, ACP, MCP, or vendor-documented SDKs/CLIs.

#### A. Visual Studio Code Extension & Harness APIs
- **Primary Sources (accessed 2026-11-23):**
  - [Integrate MCP Servers with Copilot](https://code.visualstudio.com/api/extension-guides/ai/mcp) (directly fetched `2026-11-23`)
  - [VS Code Language Model API](https://code.visualstudio.com/api/extension-guides/ai/language-model) & [Extension Host Architecture](https://code.visualstudio.com/api/advanced-topics/extension-host)
- **Critical 2026–2027 Deprecation Findings:**
  - The **Chat Participant API** (`vscode.chat.createChatParticipant`) is **deprecated** and unsupported in the Copilot harness.
  - The legacy **Local harness** (running chat agents inside the VS Code extension host, where closing the editor window kills work) is **deprecated and scheduled for removal in February 2027**, replaced by the **Copilot harness** running in the **Agent Host** (which supports persistent background sessions).
- **Current Official Integration Surfaces:**
  1. **Native MCP Configuration / Agent Plugins (Recommended for editor-independent tools):** `.mcp.json` / `~/.copilot/mcp-config.json` or Agent Plugins bundling skills, custom agents, MCP servers, and interactive MCP Apps. Works across editor and standalone Agent Host.
  2. **Extension-Registered MCP Providers (`vscode.lm.registerMcpServerDefinitionProvider`):** Supports `stdio`, Streamable HTTP, Unix sockets (`unix://`), and Windows named pipes (`pipe://`). **Caveats:** Requires an open editor + extension host; when forwarded to the Copilot harness, `${input:...}` / `${command:...}` variables are rejected, `envFile` and `SecretStorage` header injection are unsupported, and `dev.watch`/`dev.debug` do not transfer.
  3. **Language Model Tools API:** Runs inside the extension host when live editor state (open tabs, diagnostics, selections, workspace symbols) is genuinely needed.
  4. **Language Model API (`vscode.lm.selectChatModels`):** Subject to user consent, Copilot subscription/enterprise BYOK policies, per-extension quota tracking (`LanguageModelError`), and **no system message support**; unsuitable for automated CI/headless use.
- **Extension Host Security & Runtime Limits:**
  - Desktop/Remote hosts run single-threaded Node.js with **no OS sandbox and no inter-extension isolation** (a blocking extension freezes all extensions) and full OS user permissions governed only by Workspace Trust.
  - Web Extension Host (`vscode.dev`) runs in a browser WebWorker with no Node.js or local filesystem access.

#### B. Independently Verified External Coding Agents & Protocols
- **Primary Sources (accessed 2026-11-23):**
  - [Agent Client Protocol (ACP) Introduction & Spec](https://agentclientprotocol.com/get-started/introduction) (directly fetched `2026-11-23`)
  - [ACP GitHub Organization & Registry](https://github.com/agentclientprotocol) (`typescript-sdk`, `python-sdk`, `rust-sdk`, `kotlin-sdk`, `claude-agent-acp`, `codex-acp`)
  - [Anthropic Claude Agent SDK (`@anthropic-ai/claude-agent-sdk`)](https://github.com/anthropics/claude-agent-sdk-typescript)
  - [OpenAI Codex SDK & Codex App Server](https://github.com/openai/codex)
- **Protocol & Adapter Landscape:**

| Agent / Protocol | Official Contract & Transport | Capabilities & Approval Model | Entitlement / Licensing / Limits |
| :--- | :--- | :--- | :--- |
| **Agent Client Protocol (ACP)** (Zed + JetBrains, Apache-2.0) | Line-delimited JSON-RPC 2.0 over `stdio` (HTTP/WS remote transport in active development); wire **v1 stable**, **v2 draft** | `initialize`, `authenticate`, `session/new`, `session/load`, `session/prompt`, streaming `session/update`, explicit **`session/request_permission`**, `session/cancel`, MCP-over-ACP | Open standard with official **Kotlin**, TS, Python, Rust SDKs. Local subprocess only in v1 stable (requires Kira Desktop Companion on user machine). |
| **Claude Code (Anthropic)** | 1) ACP adapter: `@agentclientprotocol/claude-agent-acp` (npm/binary)<br>2) **Claude Agent SDK** (TS/Python)<br>3) Headless CLI `claude -p` | Structured tool permissions, hooks, subagent transcripts, session resume, MCP-over-ACP | Requires user's Anthropic API key or Claude subscription entitlement; subject to Anthropic API/plan rate limits and terms. |
| **Codex CLI (OpenAI)** | 1) ACP adapter: `agentclientprotocol/codex-acp`<br>2) **Codex App Server** (`codex app-server` JSON-RPC over `stdio` or `ws://`)<br>3) `@openai/codex-sdk` (Node 18+) | Persistent threads, approvals, diffs, mid-turn steering, MCP-over-ACP | Requires user's OpenAI API key or eligible ChatGPT/Codex entitlement; local workspace execution. |
| **Gemini CLI / Cursor / JetBrains Junie** | Native ACP modes documented in ACP Registry / JetBrains docs (e.g., Gemini CLI, Cursor `agent acp`) | Standard ACP v1 session + permission prompts | Each agent retains its own vendor auth, model entitlements, and usage limits; exact CLI flags require version pinning per release. |

- **Key Architectural Finding for Kira:** **ACP** is the cleanest, non-proprietary contract for Kira's Desktop Companion to orchestrate verified local coding agents (with official **Kotlin SDK** synergy if Opus 5.5 selects a Kotlin/JVM stack!), cleanly separating Kira's orchestration/approval UI from vendor-specific agent internals. Remote execution from mobile MUST route through the user's authenticated Desktop Companion with explicit approval — never via undocumented remote shell hacks.

---

## 3. Productivity, Communications, Cloud Storage & Dev Tools (Discovery Matrix)

All facts below were verified from official vendor documentation on `2026-11-23`:

| Service / Suite | Auth & Permissions Model | Primary Rate Limits & Quotas | Webhooks / Events / Sync | Deployment, Commercial & Security Constraints |
| :--- | :--- | :--- | :--- | :--- |
| **Microsoft Graph** (Outlook Mail/Cal, Teams, OneDrive) | OAuth 2.0 Delegated (`Mail.Read`, `Calendars.ReadWrite`, `Chat.Read`, `Files.Read`) vs Application (admin consent). Fine-grained scoping: **Exchange RBAC for Applications**, **Teams RSC** (`ChatMessage.Read.Chat`), **OneDrive Selected Permissions** (`Sites.Selected`). | Outlook: **10,000 req / 10 min** + **4 concurrent req** per app+mailbox.<br>Teams: 4 dimensions (app, app/tenant, resource, user; sustained ~83% of burst).<br>OneDrive/SP: SharePoint throttling rules.<br>`429` + `Retry-After`. | HTTPS webhooks (3s ack, 4h retry), Event Hubs, Event Grid. Rich payloads need `encryptionCertificate`. Max TTL: Mail/Cal **<7d** (<1d rich), Teams **3d** (needs `lifecycleNotificationUrl` if >1h; 10k org quota), OneDrive **<30d** (Business: root only). Pair with **Delta Query** (`410 Gone` / `syncStateNotFound` → full resync). | Enterprise tenants frequently require Azure AD / Entra ID Admin Consent; Outlook mailbox concurrency cap (4) requires strict per-mailbox request queuing; Teams rich/metered APIs may require Azure billing linkage (verify per API). |
| **Google Drive** | OAuth 2.0. **Non-sensitive:** `drive.file` (picker/app-created files — strongly preferred), `drive.appdata`. **Restricted (CASA):** `drive`, `drive.readonly`, `drive.metadata`. | Updated **May 1, 2026**: `1,000,000` units/min/project; `325,000` units/min/user; `1 TB`/day egress billing threshold. `403`/`429` backoff. | `changes.watch` (max **7d**) / `files.watch` (max **24h**) send empty-body `X-Goog-*` headers → call `changes.list(pageToken)`. Or **Workspace Events API** via Cloud Pub/Sub. | Avoid restricted `drive.readonly` if `drive.file` + Google Picker satisfies user workflow (avoids CASA scope expansion). |
| **Slack** | OAuth v2 granular scopes: Bot (`xoxb-`), User (`xoxp-`), App-level (`xapp-` with `connections:write`). Scopes are additive on reinstall. | Per-method/workspace/app: Tier 1 (1+/m), Tier 2 (20+/m), Tier 3 (50+/m), Tier 4 (100+/m), posting ~1/s/channel, Events **30,000/hr**.<br>**Critical May 29, 2025 change:** Non-Marketplace commercial apps dropped to **Tier 1 (1 req/min, max 15 msgs)** on `conversations.history` & `conversations.replies`. | **Events API (HTTP):** 3s ack, 3 retries (immediate, 1m, 5m; optional 24h Delayed Events), disabled if <5% success (>1k events/hr).<br>**Socket Mode:** WebSocket (max **10 conns/app**), great for local/firewall, **banned from public Slack Marketplace**. | **Major product gate:** Public commercial Kira distribution on Slack requires HTTP Events API + **Slack Marketplace approval** to avoid the 1 req/min / 15-msg history choke. |
| **Telegram** | Bot API token (`@BotFather`) vs direct MTProto (`api_id` + `api_hash` + `auth.importBotAuthorization`). | Free: **1 msg/s** private chat, **20 msg/min** group, **~30 msg/s** global bulk. Paid Broadcasts: up to **1,000/s** at 0.1 Stars/msg (requires 100k Stars balance + 100k MAU). Text ≤4,096 chars. | Mutually exclusive **Webhook** (Cloud: IPv4 only, ports 80/88/443/8443, ≤100 conns; Local Bot API Server: any port/IP, ≤100k conns) vs **`getUpdates`** long polling (≤100/call). Updates expire after **24h**. | Cloud Bot API file caps: **50 MB upload / 20 MB download** (Local Bot API Server lifts to **2 GB upload / unlimited download**). Ideal lightweight messaging/approval channel for Kira, but 24h server queue TTL means outages lose unpolled updates. |
| **GitHub** | **GitHub Apps** (recommended: fine-grained permissions, repo-level install, short-lived installation/user tokens) vs OAuth Apps (broad `repo` scope). | **REST:** 5k/hr scaling +50/repo & +50/user up to **12.5k/hr** (15k/hr GHEC).<br>**GraphQL:** 5k–12.5k pts/hr (10k GHEC), max 500k nodes/query.<br>**Secondary:** 100 concurrent, 900 REST / 2k GraphQL pts/min, 80 content-creates/min, 2k OAuth token gens/hr. | GitHub Apps include a **single centralized webhook** across all installed repos/orgs (OAuth Apps require manual per-repo webhooks). | Always choose GitHub App over OAuth App for least privilege, org-admin auditability, and independent rate limit pools. |
| **Notion** | OAuth / Connection capabilities (`Read/Update/Insert content`, `Read/Insert comments`, user PII tiers, Agent capabilities); Enterprise Org Bot tokens use `resource:capability`. API version **`2026-03-11`**. | Fixed 60s window: **180 req/min** (standard plans) or **600 req/min** (Business/Enterprise) per connection; data source query ~3 req/s; shared per-workspace budget. | UI-configured HTTPS webhooks with `verification_token` & `X-Notion-Signature` HMAC (`verifyWebhookSignature()`). Metadata-only payloads; frequent content edits are batched/aggregated. | Webhook creation is UI-only (not programmatically provisioned per tenant); changing callback URL requires recreating subscription. |
| **Linear** | OAuth 2.0 (`actor=user` or `actor=app`) with granular scopes (`read`, `write`, `issues:create`, `comments:create`, `app:mentionable`, `app:assignable`, `admin`). | **OAuth:** 5,000 req/hr **and** 2,000,000 GraphQL complexity pts/hr (API Key: 2,500 req/hr & 3M pts/hr). Single query cap: **10,000 pts**. | Full GraphQL entity payloads; `Linear-Signature` HMAC-SHA256 + `webhookTimestamp` replay check (≤60s). 5s ack timeout; 3 retries (1m, 1h, 6h) before auto-disable. App-actor supports agent session events. | `actor=app` + `app:mentionable`/`app:assignable` maps cleanly to Kira's delegated agent model without impersonating a user. |

*Canonical docs accessed `2026-11-23`: [Microsoft Graph Docs](https://learn.microsoft.com/en-us/graph/), [Google Drive API](https://developers.google.com/workspace/drive/api/guides/limits), [Slack Developer Docs](https://docs.slack.dev/apis/web-api/rate-limits), [Telegram Bot API](https://core.telegram.org/bots/api), [GitHub Apps Docs](https://docs.github.com/en/apps), [Notion API](https://developers.notion.com/), [Linear Developers](https://linear.app/developers).*

---

## 4. Protocol, Companion & Browser Interaction Surfaces

### 4.1 Model Context Protocol (MCP) — Spec `2026-07-28`

- **Primary Source (accessed 2026-11-23):** [MCP Specification `2026-07-28`](https://modelcontextprotocol.io/specification/2026-07-28) (directly fetched `2026-11-23`).
- **Breaking & Architectural Shifts in `2026-07-28`:**
  - **Stateless Core:** Removed stateful `initialize`/`notifications/initialized` handshake, `Mcp-Session-Id`, standalone `GET` SSE stream, and SSE `Last-Event-ID` resumption. Any replica behind a load balancer can serve any request.
  - **Self-Describing Requests & Routing Headers:** Protocol version, client info, and capabilities travel in `_meta` on every request; Streamable HTTP mandates mirrored headers (`MCP-Protocol-Version`, `Mcp-Method`, `Mcp-Name`) so API gateways/WAFs can enforce policy without parsing JSON bodies.
  - **Discovery & Multi Round-Trip Requests (MRTR):** Servers implement `server/discover`. Server-initiated requests (elicitation, sampling, roots) are replaced by MRTR: a server returns `resultType: "input_required"` and the client retries with `inputResponses`. This aligns cleanly with Kira's HITL approval pause/resume!
  - **Caching & Formal Extensions:** List/read endpoints return `ttlMs` and `cacheScope`; long-running **Tasks**, **MCP Apps** (UI), and **OAuth Client Credentials** (RFC 7523 JWT assertions for M2M) are opt-in extensions.
  - **OAuth 2.1 Authorization (HTTP transport only):** Mandatory PKCE (`S256`), RFC 9728 Protected Resource Metadata (`401 WWW-Authenticate`), RFC 8414 / OIDC Discovery, RFC 8707 `resource` indicator, RFC 9207 `iss` validation, OAuth Client ID Metadata Documents / RFC 7591 DCR, RFC 6750 Bearer headers (never query params).
  - **`stdio` transport:** Local child process over newline-delimited JSON-RPC 2.0 (`stdin`/`stdout`, logs on `stderr`). MUST NOT use HTTP OAuth; credentials come from local environment / keychain.
- **Compatibility Risk:** Many third-party MCP servers in the ecosystem still implement `2025-03-26` or `2025-11-25` (stateful `Mcp-Session-Id` + `initialize`). Kira's MCP client layer MUST negotiate version compatibility across `2025-11-25` and `2026-07-28` during transition.

### 4.2 Bounded Browser Interactions (Contracts vs. UI-Only)

- **Primary Sources (accessed 2026-11-23):**
  - [Chrome Native Messaging](https://developer.chrome.com/docs/extensions/develop/concepts/native-messaging), [MV3 Service Worker Lifecycle](https://developer.chrome.com/docs/extensions/develop/concepts/service-workers/lifecycle), [Offscreen API](https://developer.chrome.com/docs/extensions/reference/api/offscreen), [Debugger API](https://developer.chrome.com/docs/extensions/reference/api/debugger)
  - [Chrome 155 Enterprise Policy for `chrome.debugger`](https://developer.chrome.com/blog/chrome-debugger-enterprise-policy-chrome-155)
  - [Chrome 136 Remote Debugging Profile Restriction](https://developer.chrome.com/blog/remote-debugging-port)
  - [Playwright Chrome Extensions & CDP Docs](https://playwright.dev/docs/chrome-extensions)
  - [Chrome DevTools MCP Repository](https://github.com/ChromeDevTools/chrome-devtools-mcp) (Apache-2.0)
  - [WebMCP — Chrome for Developers](https://developer.chrome.com/docs/ai/webmcp) & [W3C WebML CG WebMCP](https://github.com/webmachinelearning/webmcp)
- **Strict Constraints & Non-Goals (No Unbounded Browser Automation):**
  1. **API-first hierarchy:** Always prefer official SaaS APIs/MCP over browser control. Browser interaction is a **bounded fallback** for local desktop workflows or pages without APIs.
  2. **Chrome MV3 Extension + Native Messaging:**
     - Native messaging payload caps: **1 MB** Host → Chrome, **64 MiB** Chrome → Host (length-prefixed UTF-8 JSON over `stdin`/`stdout`).
     - MV3 service workers terminate after **30s idle** / **5 min max event**, *except* an open `connectNative()` port or active `debugger` session keeps the worker alive.
     - `offscreen` documents are capped at **1 per profile** and only have access to `chrome.runtime`.
  3. **`chrome.debugger` & CDP Fragility:**
     - `chrome.debugger` is explicitly **best-effort for developer tools only** (end-user automation is unsupported), blocks restricted CDP domains, and in **Chrome 155+** is completely blocked if enterprise `runtime_blocked_hosts`, `DisableScreenshots`, or DLP policies apply.
     - Since **Chrome 136**, `--remote-debugging-port` is ignored on the default user profile (cookie-theft mitigation); isolated automation requires a dedicated `--user-data-dir` / **Chrome for Testing**.
     - **Chrome 144+** provides an opt-in user-consent flow via `chrome://inspect/#remote-debugging` (leveraged by `--autoConnect` in Google's official `chrome-devtools-mcp`).
     - Playwright warns that `connectOverCDP()` has **significantly lower fidelity** than Playwright's native protocol, and branded Chrome/Edge removed `--load-extension` sideloading flags.
  4. **Emerging Contract — WebMCP (2026):**
     - W3C WebML Community Group draft (not yet W3C Standards Track); **Origin Trial** in **Chrome 149** and **Edge 150**.
     - Sites expose structured client-side tools via `document.modelContext.registerTool()` or declarative HTML `<form toolname="..." tooldescription="...">` with safety hints (`readOnlyHint`, `untrustedContentHint`, `consequentialHint`) and `Permissions-Policy: tools=()`.
     - **Kira stance:** Track WebMCP as a future **contract-based** browser tool surface (zero DOM scraping), but do not depend on it for Phase 1 because Firefox/Safari lack shipping implementations and adoption is early.

---

## 5. Cross-Cutting Connector Engineering Controls

1. **Contracts vs. UI-Only Interactions:** Classify every action as **Contract-Backed** (typed REST/GraphQL/MCP/ACP/WebMCP with versioned schema & auth) vs. **UI-Mediated Fallback** (bounded Playwright isolated profile or opt-in tab bridge). UI-mediated actions MUST default to read-only or mandatory per-step HITL confirmation and never silently reuse the user's primary authenticated browser profile.
2. **Packaging & Update Extension Points:**
   - **Tier 1 (Core Hosted Connectors):** First-party adapters inside Kira Hosted Service for high-governance OAuth + webhook/watch connectors (Gmail, Calendar, MS Graph, Slack, GitHub, Telegram, Linear, Notion, Binance market-data cache).
   - **Tier 2 (Remote MCP `2026-07-28` / `2025-11-25`):** User- or org-registered Streamable HTTP MCP servers with OAuth 2.1 + PKCE + RFC 8707 audience binding, isolated per tenant/user grant.
   - **Tier 3 (Local Companion Bridges):** Signed local companion hosting `stdio` MCP servers, ACP coding-agent adapters, and optional MV3 Native Messaging host; independently versioned with manifest signature verification and capability declarations.
3. **Policy, Grants & Revoked Consent:**
   - Every grant binds `{userId, connectorId, accountId, grantedScopes, trustBoundary, expiresAt, riskPolicy}`.
   - On revocation (user disconnect in Kira OR upstream `401 invalid_grant` / `403` / Slack `tokens_revoked` / GitHub `installation.deleted`): (a) immediately mark grant `REVOKED`, (b) attempt best-effort upstream channel teardown (`users.stop`, `channels.stop`, Graph subscription delete), (c) purge access/refresh tokens from vault, (d) drop queued retries, and (e) trigger user-configured cache/memory tombstone policy.
4. **Watch Renewal, Backfill & Deduplication:**
   - Maintain a durable watch ledger storing `{watchId, resourceId, expiresAt, cursor, lastVerifiedAt}`. Schedule proactive renewal at ≤50% TTL (e.g., daily for 7-day Gmail/Calendar/Drive/Graph watches; every 12h for 24h `files.watch`).
   - Treat all webhooks as **at-least-once, unordered wakeups** (never rely on webhook payload completeness). Deduplicate on provider event IDs (`Linear-Delivery`, `X-Goog-Message-Number`, Slack `event_id`, Telegram `update_id`) and run idempotent delta pulls (`historyId`, `syncToken`, `@odata.deltaLink`, `pageToken`). Handle `404`/`410 GONE`/`syncStateNotFound` via rate-limited full resync state machine.
5. **Quotas, Backpressure & Fairness:**
   - Separate per-user token buckets from shared project/IP buckets (critical for Gmail `1.2M/min`, Calendar `10k/min`, Binance `6,000 weight/min/IP`, and Slack non-Marketplace `1 req/min`).
   - Always honor `Retry-After` and truncated exponential backoff with jitter; shed low-priority background sync before interactive user tool calls.
6. **Sandbox & Human-in-the-Loop (HITL) Approval:**
   - Tag every connector action with a risk class: `READ_ONLY` (auto-allow within grant), `BOUNDED_DRAFT` (e.g., Gmail draft, local git branch — configurable), `EXTERNAL_WRITE` (send email, post Slack/GitHub, create calendar invite — **default HITL approval**), `DESTRUCTIVE_OR_PRIVILEGED` (permanent delete, permission/ACL change, shell exec — **mandatory explicit HITL + step-up confirmation**).
   - Map MCP `2026-07-28` MRTR (`resultType: "input_required"`) and ACP `session/request_permission` directly onto Kira's unified approval queue.

---

## 6. Candidate Connector Architecture Comparison

| Criterion | Candidate A (Primary): **Hybrid Hosted Control Plane + Standard MCP/ACP Local Companion** | Candidate B (Scored Second Choice): **Device-First Direct OAuth & Local Sync (No Hosted Control Plane)** |
| :--- | :--- | :--- |
| **Mechanism** | Hosted Service owns OAuth vaults, webhooks/Pub/Sub, watch renewals, Binance ticker cache, and remote MCP; Desktop Companion runs `stdio` MCP + ACP coding agents + opt-in browser bridge. | Mobile and Desktop apps hold OAuth tokens directly, poll APIs locally, and run MCP/ACP locally without a central cloud control plane. |
| **Strengths** | Reliable 24/7 webhooks & watch renewals; single Binance WS fan-out; mobile works when laptop sleeps; clear central revocation/audit; compatible with Slack/GitHub/Graph webhook contracts. | Avoids Hosted CASA server transmission for Gmail (if strictly on-device — *must be verified against Google CASA local-only exemptions*); lower cloud infra cost; strict local data residency. |
| **Weaknesses** | Triggers Google **CASA** annual audit for restricted Gmail/Drive scopes; requires public HTTPS ingress & multi-tenant secret vault security; single cloud IP must carefully manage Binance limits. | **Breaks webhook-driven connectors** (Gmail Pub/Sub, Calendar, Graph, Slack Events, GitHub, Linear, Notion all require public HTTPS endpoints); mobile OS kills background polling (see `platforms.md`); poor cross-device sync; high per-device quota burn. |
| **Fit Score (1–5)** | **4.6 / 5** (Best fit for multi-device personal assistant with durable automation & notifications) | **2.9 / 5** (Viable only for a **desktop-only local/BYOK profile**, not cross-device mobile+desktop) |

- **Disconfirming Result (for Candidate A):** If CASA compliance costs/timelines or enterprise zero-server-custody mandates block hosted OAuth storage for early launch, or if self-hosted single-user deployment is the primary v1 target.
- **Reversal / Fallback Path:** Package the **exact same Hosted Control Plane** as a **self-hosted single-user container/daemon** (user supplies own OAuth app / local tunnel or Telegram/Socket Mode) while preserving the identical internal connector interface and MCP/ACP contracts. For Gmail specifically, launch with Workspace-internal/testing OAuth or a user-hosted bridge until CASA certification is funded, or scope v1 to Calendar + non-restricted connectors (`drive.file`, GitHub App, Linear, Telegram, Binance `data-api.binance.vision`, ACP).

---

## 7. Open Gaps & Verification Experiments

1. **Gmail Post–May 1, 2026 Overage Billing:** Google documented that exceeding `80M` units/day will incur Cloud billing later in 2026 with ≥90 days' notice; exact $/unit overage pricing was not published on the accessed quota page. *Experiment:* Re-check `developers.google.com/workspace/gmail/api/reference/quota` before Phase E cost modeling.
2. **CASA Tier & Local-Only Exemption Nuances:** Verify with Google Cloud Trust & Safety / CASA FAQ whether a self-hosted single-user binary or strictly on-device OAuth client avoids CASA when using `gmail.readonly`, vs. multi-tenant Kira Cloud.
3. **Binance `data-api.binance.vision` Regional Availability:** Direct fetch of `developers.binance.com` returned HTTP `202` WAF challenge; exact cloud-region geo-blocking behavior of `data-api.binance.vision` vs `api.binance.com` (especially from US/EU/MENA cloud egress regions) is undocumented in a public country table. *Experiment:* Test unauthenticated `GET /api/v3/ping` and `wss://data-stream.binance.vision` from candidate hosting regions prior to infrastructure selection.
4. **Slack Marketplace Timeline vs. Socket Mode Fallback:** Verify Slack Marketplace review duration and privacy requirements before committing to public multi-workspace Slack history search (given the May 29, 2025 Tier 1 choke for unlisted apps).
5. **MCP `2026-07-28` vs. `2025-11-25` Ecosystem Adoption:** Audit target third-party MCP servers and Koog's MCP client version (dependency on Opus 5.5) to confirm dual-version protocol negotiation.
6. **ACP v1 vs. v2 & Remote Transport Stability:** Track `agentclientprotocol.com` for v2 stabilization (`session/resume`) and standardized remote HTTP/WS transport before designing mobile-to-remote-coding-agent flows.

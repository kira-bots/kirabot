# Phase 1 (R1) technical architecture (deliverable E)

Author: Opus 5.5 (High). Date: 2026-11-28 (Africa/Cairo). Status: accepted planning input. It implements the R1 decisions in [ADR-010 to ADR-021](../decisions/production-phasing.md) and stays compatible with ADR-001 to ADR-009, as amended there. Interface sketches are contracts for planning, not code that exists. Version numbers were checked on 2026-11-28, and T-R1-PLAT-01 re-checks them when it creates the version catalog.

[§17](#17-coverage-of-the-26-required-technical-areas) maps the 26 required technical areas to sections and tasks.

## 1. Topology and the split between core and host

```
┌──────────────── User's devices (each is its own authority in R1) ────────────────┐
│  Kira app (Android / iOS / macOS; Win/Linux CI-only)                              │
│  ┌──────────────────────────── Kira Core (KMP, commonMain) ─────────────────────┐ │
│  │ Conversation engine · Orchestrator · Tool registry · Effect broker · Memory  │ │
│  │ Provider adapters · Voice session · T3 adapter · MCP client · Scheduler      │ │
│  │ Store (SQLCipher) · Secret store · Egress broker (single Ktor client)        │ │
│  └──────────────────────────────────────────────────────────────────────────────┘ │
│  Platform layer: audio, notifications, keystore, calendar, background, share      │
└───────────────┬───────────────────────┬───────────────────────┬──────────────────┘
                │ HTTPS/WSS             │ HTTPS (MCP)           │ HTTPS (MCP+OAuth)
        AI providers / local      User's MCP servers     User's T3 Code machines
        OpenAI-compatible server  (desktop: also stdio)  (/mcp, Tailscale HTTPS,
                                                          T3 Connect, or localhost)
```

- **R1 has no host.** Every device runs a complete Kira Core and owns its own data (one authority per device). That is a degenerate but valid case of the original one-authority-per-project rule ([ADR-011](../decisions/production-phasing.md#adr-011-r1-topology-standalone-devices-with-direct-t3-connections)).
- **The desktop app is the R1 always-on surface.** It runs in the menu bar or tray, keeps T3 monitoring alive while the computer is awake, and fires local notifications.
- **Future host (R2 Kira Home).** It is the same Kira Core compiled for JVM and run headless as `kirad`. It adds the control-plane API ([control plane](../api-specifications/control-plane.md)) and becomes the authority for spaces moved to it. Phones become clients of those spaces. The core modules gain no host-specific branches: the host is another composition root. This settles the "client core vs. companion runtime" question. **All domain logic lives in the KMP core.** The host only adds transport, scheduling and push edges.

## 2. Repository structure and project initialization (area 1)

One Gradle monorepo using the Kotlin DSL, convention plugins in `build-logic/`, and a version catalog in `gradle/libs.versions.toml`.

```
kira/
  build-logic/                  # convention plugins: kmp-library, kmp-compose, android-app, quality
  gradle/libs.versions.toml     # Kotlin 2.4.21, CMP 1.12.2, Ktor 3.6.2, SQLDelight 2.4.1, Koin 4.2.2,
                                # kotlinx.serialization 1.13.0, MCP kotlin-sdk 0.16.0, NativeCmpKit 0.1.0-preview.1
  core/
    model/        common/       database/     crypto/      secrets/
    net/          (egress broker, Ktor client factory, SSRF policy)
    logging/      (Kermit with redaction)      testing/     (shared fakes for unit tests only)
  domain/
    conversations/  orchestrator/  tools/  memory/  providers/  voice/
    t3/             mcp/           notifications/   backup/     usage/
  providers/
    openai/  anthropic/  gemini/  openai-compatible/
  integrations/
    t3code/      (MCP-based T3 adapter, DTOs, projections)
    mcp-client/  (kotlin-sdk wrapper, OAuth, events extension)
  platform/
    audio/  notifications/  calendar/  keystore/  background/  share-in/  pdf/
  ui/
    designsystem/  feature-onboarding/  feature-chat/  feature-search/  feature-voice/
    feature-machines/  feature-inbox/  feature-memory/  feature-settings/  feature-mcp/
  app/
    shared/     (composition root, navigation graph, Koin modules)
    android/    ios/ (Xcode project + KMP framework)    desktop/ (Compose Desktop, jpackage)
  testing/
    fixtures/        (recorded provider/MCP/T3 transcripts, seeded stores)
    fake-acp-agent/  (deterministic ACP agent for running real T3 in CI)
    ui-workflows/    (ui-test-actions YAML per platform)
    eval/            (memory, routing, token, T3-summary, Arabic voice suites)
  .github/workflows/
  docs/  (user docs, limitations, privacy policy, release notes)
```

Targets: `androidTarget`, `iosArm64`, `iosSimulatorArm64`, `jvm("desktop")`. There is no Intel iOS simulator, and no wasm or JS in R1.

Dependency rules, enforced by a Gradle check in `build-logic`:

- `ui/*` may depend on `domain/*` and `ui/designsystem`, never on `core/database` or `providers/*`.
- `domain/*` depends on `core/*` and on SPI interfaces only. Adapters are bound in `app/shared`.
- `providers/*` and `integrations/*` depend on `core/net` for HTTP, never on Ktor engines directly.
- Only `core/net` creates `HttpClient` instances. A lint rule forbids `HttpClient(` elsewhere, which enforces the single egress choke point.

Initialization (T-R1-PLAT-01):

- Create the repository.
- Add the Gradle wrapper with checksum verification.
- Turn on dependency verification metadata (`verification-metadata.xml`).
- Add Renovate or Dependabot for updates (reviewed, never auto-merged).
- Add the root license (per ADR-009), NOTICE and a CODEOWNERS file.
- Configure branch protection (main protected, required checks).

## 3. Shared Kotlin Multiplatform architecture (area 2)

| Concern | Choice | Reason |
| --- | --- | --- |
| Layering | `ui` (Compose) → `domain` (use cases and services, pure Kotlin) → `core` (store, net, secrets) and SPIs → adapters | Testable without UI or network |
| State | Unidirectional: the screen ViewModel (`androidx.lifecycle` KMP ViewModel) exposes `StateFlow<UiState>` and accepts intents. Domain services expose `Flow` from SQLDelight queries. The store is the single source of truth. | The UI never holds authoritative state, so restoration after a kill is free. |
| Concurrency | Coroutines. Each domain service owns a `SupervisorJob` scope. Long work (streams, voice, T3 polling) runs in services, not ViewModels. | Survives screen changes |
| DI | Koin 4.2.2, with modules per layer and the composition root in `app/shared` | KMP-native and light |
| Serialization | kotlinx.serialization 1.13.0. JSON with `ignoreUnknownKeys` for external APIs and strict for internal records. | |
| Errors | `sealed interface KiraError` (Network, Auth, RateLimit, Quota, InvalidRequest, ProviderUnavailable, Cancelled, Storage, Permission, Policy, Unknown) carrying `retryable` and a user message key. External calls return `Result`-like `Outcome<T>`. Exceptions are only for bugs. | Uniform error UI |
| Time and IDs | `kotlinx-datetime`. IDs are ULIDs, generated with a monotonic factory per process. | Sortable and collision-safe |
| Platform access | Interfaces in `domain`, implementations in `platform/*` with `expect`/`actual` factories only at the edge | Keeps `expect` surfaces small |
| Logging | Kermit with a redaction formatter (keys, tokens, emails, message content). Release builds log only metadata. | Privacy |

## 4. UI, navigation and conversation management (areas 3, 4)

These are specified in the [UI/UX plan](ui-ux-plan.md):

- NativeCmpKit-first components wrapped by `ui/designsystem`.
- `navigation-compose` typed routes.
- Adaptive list-detail layouts.

Conversation management maps to the `domain/conversations` services:

- `ChatService`: create, rename, pin, move, archive, trash, restore, purge, auto-title.
- `MessageService`: send, retry, regenerate, edit-branch, versions.
- `SearchService`.
- `ExportService`.

Trash purge runs at app start and through the platform background scheduler. It is idempotent.

## 5. Persistence and search

Covers areas 5 and 22. The decision is [ADR-014](../decisions/production-phasing.md#adr-014-one-encrypted-store-per-device-with-scoped-rows).

### 5.1 Engine per platform

| Platform | Driver | Cipher |
| --- | --- | --- |
| Android | SQLDelight `AndroidSqliteDriver` over `net.zetetic:sqlcipher-android` 4.20.0 (`SupportOpenHelperFactory`) | SQLCipher 4 |
| iOS | SQLDelight `NativeSqliteDriver` (SQLiter 1.4.0) linked against SQLCipher 4.20.0 instead of the system SQLite. The SQLCipher amalgamation is built in CI with `SQLITE_ENABLE_FTS5` and `SQLCIPHER_CRYPTO_CC` (CommonCrypto). | SQLCipher 4 |
| Desktop JVM | SQLDelight `JdbcSqliteDriver` over `io.github.willena:sqlite-jdbc` with SQLite3MultipleCiphers 2.7.1, configured with `cipher=sqlcipher&legacy=4` | SQLCipher-4-compatible |

> **Amendment (2026-11-28, from the [DATA-01 spike](../dev/spikes/data-01.md)).** The resolved versions are SQLite3MC 2.4.0 (bundled in `io.github.willena:sqlite-jdbc` 3.53.4.0) and SQLiter 1.3.3 (pulled in by SQLDelight 2.4.1), not 2.7.1 and 1.4.0. `unicode61` does not fold Arabic harakat, so Kira normalizes indexed text and queries itself (`SearchText.normalize`). **iOS uses SQLite3MultipleCiphers 2.7.1 in SQLCipher-4 mode**, not a SQLCipher amalgamation. It is built from a pinned source archive and embedded through cinterop, matching the JVM engine.

Spike T-R1-DATA-01 must prove the following on all three platforms:

- `PRAGMA cipher_version`, FTS5 availability, and `trigram` or `unicode61` tokenizer behavior.
- WAL with `synchronous=FULL`.
- A power-loss simulation (kill -9 during write loops; 1,000 iterations; no corruption, every acknowledged write present).
- Cross-platform file compatibility. A backup made on one platform must restore on another, either as a logical export (the backup format below) or by opening the raw file, which is not relied on.

On the iOS link order: if another dependency pulls in the system `libsqlite3`, the build fails a check that `cipher_version` is non-empty at startup. The app refuses to run unencrypted.

### 5.2 Keys

- A random 256-bit store key is generated on first run. It is wrapped by a platform key:
  - Android Keystore AES-GCM key, StrongBox where available.
  - iOS and macOS Keychain item with `kSecAttrAccessibleAfterFirstUnlockThisDeviceOnly`. When app lock is on, access control requires user presence.
  - Windows DPAPI and Linux Secret Service in CI-only builds.
- The raw key is passed to SQLCipher as a raw-key PRAGMA, so no KDF runs per open.
- Provider API keys, OAuth tokens and T3 or MCP credentials are **not** in the database. They are separate keystore items, referenced by `secret_ref`, so a copied database file alone reveals no credentials.

### 5.3 Schema (v1 core tables)

Every authoritative table carries:

- `space_id` (scope).
- `created_at` and `updated_at`.
- `lineage_id` and `epoch` (constant in R1; used by R2 authority moves).

Abbreviated:

| Table | Key columns | Notes |
| --- | --- | --- |
| `space` | id, name, color, instructions, default_route_id, memory_scope (`shared`/`isolated`), archived | "Personal" seeded |
| `chat` | id, space_id, title, title_source, pinned, state (`active`/`archived`/`trashed`), trashed_at, t3_binding (machine_id, project_id, nullable), incognito | |
| `message` | id (ULID), chat_id, parent_id, branch_root_id, version_of, role, state (`queued`/`sending`/`streaming`/`complete`/`stopped`/`interrupted`/`failed`), route_id, client_msg_id UNIQUE, error_code, created_at | The `client_msg_id` uniqueness is the duplicate guard. |
| `message_part` | message_id, idx, kind (`text`/`reasoning_summary`/`tool_call`/`tool_result`/`attachment`/`audio`/`citation`), body, ref | Streaming appends parts and updates the last text part. |
| `attachment` | sha256 PK, mime, bytes, enc_path, width, height, pages, extracted_text_ref | Content-addressed blobs in app storage, AES-GCM with a per-blob key derived from the store key (HKDF) |
| `run` | id, chat_id, trigger_message_id, state, steps, tokens_in, tokens_cached, tokens_out, audio_seconds, cost_micros, route_ids | One orchestrator run per user turn |
| `tool_call` | id, run_id, tool, args_json, status, tainted, result_part_ref, duration_ms | |
| `effect` | id, kind, target, ceo_json, ceo_hash, state (`proposed`/`approved`/`dispatching`/`succeeded`/`failed`/`outcome_unknown`/`reconciled_*`), client_request_id, attempt, last_error | The original effect lifecycle ([effect states](../architecture/authority-and-data.md)) |
| `approval` | id, effect_id, ceo_hash, decision, decided_at, consumed_at, standing_rule_id, signature (NULL in R1) | Single use: `consumed_at` is set in the same transaction as `dispatching`. |
| `standing_rule` | id, tool, target_selector, created_at, expires_at | For example "allow `t3_thread_send` to thread X" |
| `memory_item`, `memory_source`, `memory_history`, `embedding` | see [memory plan §3](memory-and-token-efficiency.md#3-data-model) | |
| `provider_account`, `route`, `usage_record`, `budget` | | `secret_ref` only |
| `reminder`, `inbox_item`, `notification_log` | | |
| `t3_machine`, `t3_project_cache`, `t3_thread_cache`, `t3_item_cache`, `t3_cursor`, `t3_summary_checkpoint` | see [T3 report §7](t3code-integration.md#7-read-model-cache-and-deltas) | |
| `mcp_server`, `mcp_tool`, `mcp_tool_policy` | | |
| `event_log` | seq INTEGER PK AUTOINCREMENT, space_id, entity, entity_id, op, payload_json, created_at, lineage_id, epoch | Append-only. Written in the same transaction as every authoritative change. Kept 90 days in R1 (compacted). It is the R2 replication source. |
| `outbox` | id, kind, payload, state, next_attempt_at | Local side effects that must happen after commit: schedule notification, index embedding. |
| `schema_meta` | version, app_version, migrated_at | Downgrade guard |

### 5.4 Durability rules

1. The user message is inserted with state `sending` and its `client_msg_id` **before** any network call (`synchronous=FULL`).
2. The assistant message is created as `streaming`. Partial text is checkpointed at most every 1.5 s and at every tool boundary. Checkpoints use `synchronous=NORMAL` within WAL, and a final `FULL` commit happens on completion.
3. On start, any `streaming` or `sending` message from a previous process becomes `interrupted`, with Retry. Nothing auto-resends.
4. Effects follow the original rule: an effect without a trustworthy receipt is `outcome_unknown` and is reconciled (§6.5).

### 5.5 Migrations

- SQLDelight `.sqm` files with `verifyMigrations` in CI against every shipped schema (AT-CI-04).
- Before migrating, the store file is copied to a snapshot in app storage, kept until the next successful start.
- A schema version newer than the app refuses to open and tells the user to update, which blocks downgrades.
- Long migrations (re-embedding, FTS rebuild) run as resumable outbox jobs, not in the open transaction.

### 5.6 Full-text search with Arabic

- FTS5 external-content tables: `message_fts(text_norm)` and `memory_fts(text_norm)`, with the `unicode61 remove_diacritics 2` tokenizer.
- The `text_norm` column is produced in Kotlin by `ArabicNormalizer`. It:
  - Strips tashkeel (U+064B–U+0652, U+0670).
  - Strips tatweel (U+0640).
  - Maps أ إ آ ٱ → ا, ى → ي, ة → ه (search only), ؤ → و and ئ → ي.
  - Folds Arabic-Indic digits to ASCII.
  - Applies NFKC and lowercasing for Latin.
- The same normalizer runs on queries. A prefix query is used for the last token as the user types.
- Ranking: `bm25()` combined with a recency boost.
- Snippets come from the original text using offsets mapped from the normalized text (a mapping table built during normalization).
- Light Arabic stemming (prefix ال and the conjunction و) is an R1 candidate, decided by the search eval (AT-CHAT-05). Without it, prefix matching covers most cases.

### 5.7 Backup format (T-R1-DATA-04)

`kira-backup-v1.kbk` is a ZIP container that holds:

- `manifest.json`: schema version, app version, created_at, counts, SHA-256 per entry.
- `records.jsonl.enc`: logical export of all tables except caches.
- `blobs/<sha256>.enc`.

Encryption is XChaCha20-Poly1305 with a key from Argon2id (m=64 MiB, t=3, p=1) over the user's passphrase.

- Restore writes into a fresh store, then swaps it in atomically.
- T3 and MCP connections are marked `quarantined` and need re-auth. Credentials are excluded unless the user opts in; when included, they are encrypted under the same passphrase.
- Restore never merges into existing data in R1. It replaces after confirmation, or the user can cancel.

## 6. Orchestrator and routing

Covers areas 8, 12 and 13. The decision is [ADR-013](../decisions/production-phasing.md#adr-013-kira-orchestrator-with-tiered-routing).

### 6.1 Roles

- **Main assistant**: the user's Main route. It converses, plans and calls tools.
- **Lightweight tools**: native Kotlin functions with typed schemas that run in-process.
- **External agents**: T3 Code, via `ExternalAgentAdapter`. ACP and A2A arrive in R3 and R4.
- **Fast model**: a cheap route for classification, extraction, titles and summaries.

### 6.2 Tiered decision per user turn

```
T0  Deterministic pre-router (no model):
      - slash/quick actions, UI-initiated operations (rename, search, set reminder via form)
      - pattern intents with high precision: "stop", "cancel that", explicit "/t3 status"
      - pure tools answerable locally: time/date/math when the whole message is such a query
T1  Context planner (Fast model, only when needed; ≤ 300 output tokens, JSON schema):
      - decides retrieval: {memory: bool, history: bool, t3: [machine?], mcp: [server?]} and query strings
      - skipped when the turn is short chit-chat (heuristic) or the conversation already has
        fresh retrieval for the same topic (topic hash cache)
T2  Main model with tools:
      - receives the assembled context (memory-and-token plan §6) and only the tool schemas the
        planner/space enables (tool subsetting keeps schemas small and cacheable)
      - may call native tools, MCP tools, T3 tools; loop bounded by step cap (8) and token cap
T3  Delegation:
      - T3 writes (launch/send/interrupt) become effects → approval → dispatch → monitor;
        the main model is told "delegated, will report" and the run ends; results arrive later as
        inbox items / chat follow-ups (no model polling loop)
```

A per-space setting can disable T1. In that case the main model gets `memory_search` and `history_search` as tools plus the always-on profile block, and decides for itself. The routing eval (AT-ORCH-01/02) compares the two modes. The default is T1 on, because it makes retrieval deterministic, cacheable and cheap.

### 6.3 Tool registry contract

```kotlin
interface KiraTool {
  val name: String                 // stable, snake_case
  val schema: JsonObject           // JSON Schema for args (strict)
  val effectClass: EffectClass     // PURE, READ, LOCAL_WRITE, EXTERNAL_READ, EXTERNAL_WRITE
  val scope: ToolScope             // spaces/routes where enabled
  suspend fun invoke(ctx: ToolContext, args: JsonObject): ToolResult   // structured result + display text
}
// ToolResult carries: data (JSON, size-capped), display summary, taint flag, provenance refs.
```

`EXTERNAL_WRITE` tools never execute directly. `invoke` returns `ProposedEffect(ceo)`, and the effect broker takes over.

### 6.4 Effect broker and approvals

The canonical effect object (CEO) is canonical JSON ([RFC 8785 JCS](https://www.rfc-editor.org/rfc/rfc8785)) with these fields:

- `kind`, `target` (machine/thread or server/tool), `args`.
- `space_id`, `run_id`, `taint`.
- `created_at`, `expires_at` (10 min).

The approval binds `SHA-256(ceo)`. It is single use and is consumed in the transaction that moves the effect to `dispatching`. Standing rules match on kind, target and tool, but **taint always forces fresh approval**. The approval record has a nullable `signature` for the R2 presence-signed path ([ADR-005](../decisions/foundations.md#adr-005-trust-permissions-and-policy)). The voice session can never approve: the approval sheet is the only approver.

### 6.5 Reconciliation

- A dispatch timeout, process death or ambiguous network error sets `outcome_unknown`.
- Reconcilers are per adapter. For T3, read the thread after the last known position and look for the `clientRequestId` replay or a new user message whose text hash matches. For MCP, reconciliation is generally impossible, so the user sees "Unknown. Check the target" with the payload.
- Resend requires a fresh approval and reuses the same `clientRequestId` where the target supports replay (T3 does), so even a resend is safe.

### 6.6 Taint

Results from `url_read`, `web_search`, MCP tools, T3 transcripts and attachments are tainted. Taint propagates to the run once tainted content enters the model context. In a tainted run:

- `EXTERNAL_WRITE` always needs approval.
- `memory_save` with content derived from tainted text is refused.
- The approval sheet states the reason.

### 6.7 Budgets and limits

- Per run: step cap 8, wall-clock 5 min, input-token cap (route-dependent, default 60k), output cap 8k.
- Per month: budgets per provider ([§7](#7-providers-authentication-configuration-and-capability-routing)).
- When a limit is hit, the run stops with a structured summary of what was done.

## 7. Providers: authentication, configuration and capability routing

Covers areas 7, 8 and 9. The decision is [ADR-019](../decisions/production-phasing.md#adr-019-r1-provider-set-and-authentication-methods).

### 7.1 InferencePort

```kotlin
interface InferencePort {
  val dialect: Dialect  // OPENAI_RESPONSES, OPENAI_CHAT_COMPAT, ANTHROPIC_MESSAGES, GEMINI
  suspend fun listModels(account: AccountRef): Outcome<List<RemoteModel>>
  fun stream(req: InferenceRequest): Flow<InferenceEvent>   // cold; cancellation closes the HTTP stream
  suspend fun embed(req: EmbedRequest): Outcome<EmbedResult>
}
sealed interface InferenceEvent {
  TextDelta, ReasoningSummaryDelta, ToolCallStart, ToolCallArgsDelta, ToolCallEnd,
  Citation, Usage(input, cachedInput, cacheWrite, output, audioIn, audioOut), Completed(stopReason), Failed(KiraError)
}
```

`InferenceRequest` is provider-neutral: messages with parts, tools, tool choice, max tokens, a cache plan (`CacheBreakpoint` markers), a response schema and an attachment manifest. Each adapter maps it to its dialect:

| Adapter | Endpoint | Notes |
| --- | --- | --- |
| OpenAI | `POST /v1/responses` (SSE) | `store: false` by default. Native tools: `web_search`. Files via `input_file`. Usage includes `cached_tokens`. Prompt caching is automatic for prefixes; `prompt_cache_key` is set to the chat ID. |
| Anthropic | `POST /v1/messages` (SSE) | `cache_control` breakpoints on the system prompt, the tools and the last stable history block. PDF `document` blocks. `web_search` server tool. Extended thinking optional per route. |
| Gemini | `POST /v1beta/models/{m}:streamGenerateContent?alt=sse` | Implicit caching. Explicit `cachedContents` only for long stable prefixes (> 32k). `googleSearch` grounding tool. Inline PDF and audio. |
| OpenAI-compatible | `POST /v1/chat/completions` (SSE) | OpenRouter (headers `HTTP-Referer` and `X-Title` per OpenRouter docs), Ollama, LM Studio, `llama.cpp` server, vLLM. Capabilities come from `/v1/models` plus the catalog override plus user declaration. |

These adapters are Kira-owned, built on Ktor in `commonMain`. The official Java SDKs are JVM-only and do not reach iOS. Their request and response fixtures are recorded from the real APIs (T-R1-CI-03), and contract tests replay them.

### 7.2 Accounts and authentication

| Method | Flow | Storage |
| --- | --- | --- |
| API key (OpenAI, Anthropic, Gemini, OpenRouter, compatible) | Paste, validate with `listModels`, save | Keystore item per account |
| OpenRouter PKCE | System browser (`ASWebAuthenticationSession` on iOS and macOS, Custom Tabs on Android, desktop browser plus loopback) → `https://openrouter.ai/auth?callback_url=…&code_challenge=…&code_challenge_method=S256` → exchange `POST /api/v1/auth/keys` → user-controlled key | Keystore |
| Sign in with ChatGPT (flagged) | OpenAI's documented flow once registration is approved. Tokens are stored locally only, as its terms require. | Keystore. Feature flag `siwc` is off by default. |
| Local server | URL plus optional key. An `http` LAN address is allowed only for user-declared local servers, after a warning. | Keystore when a key is present |

### 7.3 Signed model catalog

- `catalog.json` lists, per model: capabilities, context window, maximum output, prices, deprecation dates and voice languages, with evidence dates. It is bundled in the app, and an updated copy is fetched from the static Kira domain.
- The catalog is signed with an Ed25519 key whose public half is pinned in the app. If the signature is invalid, the bundled copy is kept.
- If prices are stale (more than 45 days), costs are labeled as estimates.
- This keeps ADR-006's "signed static catalog" without any server logic.

### 7.4 Routing

`RoutePolicy.select(role, requirements)` filters routes by these capabilities:

- vision, pdf, tools, audio_in, audio_out, json_schema, long_context(n), web_search.

It then ranks by:

1. The user's explicit choice.
2. The space default.
3. The role default.
4. The cheapest route that meets the requirements, when the user enables "auto".

The fallback list is user-defined and empty by default. A fallback never crosses to a provider the user has not configured, and each message shows the route that produced it. An automatic fallback creates a visible notice ("Anthropic returned overloaded. Answered with OpenAI gpt-…").

### 7.5 Usage and cost

`usage_record` rows are written per model call from the `Usage` events: tokens, cache reads and writes, audio seconds, route and price version. Costs are computed with integer micro-dollars. Budgets are checked before each call, using an estimated maximum cost.

## 8. Text streaming and conversation execution (area 9)

Turn state machine:

```
compose → [persist user msg: sending] → orchestrator run starts
  → T1 planner (optional) → retrieval → context assembly
  → stream main model → (tool calls → tool results → continue)* → complete
  → post-turn async: memory extraction, title, summary refresh, embeddings (outbox jobs)
cancel at any point → stream closed, undispatched tool calls cancelled, message = stopped
network loss mid-stream → message = interrupted (keeps partial), Retry continues as a new attempt
```

- Each step's streaming is a cold `Flow`, collected in the run's scope. The UI observes the store, not the flow, so a rotation or screen change never drops tokens.
- Retry uses the same `client_msg_id` for the user message and a new assistant version.
- Rendering: a Markdown incremental parser over the growing text. Code blocks highlight after closing, and the UI is throttled to 30 fps.
- Measured overhead targets (AT-ORCH-06): Kira-added latency before the first provider byte is ≤ 150 ms at p50 without T1, and ≤ 600 ms at p50 with T1 on a Fast route.

## 9. Voice (areas 10, 11)

The decision is [ADR-016](../decisions/production-phasing.md#adr-016-r1-voice-voice-messages-and-live-native-speech-to-speech).

### 9.1 Platform audio layer (`platform/audio`)

| Platform | Capture and playback | Voice processing |
| --- | --- | --- |
| iOS | `AVAudioEngine` with `AVAudioSession` category `.playAndRecord`, mode `.voiceChat`, `setVoiceProcessingEnabled(true)` on the input node | Apple VPIO: AEC, AGC, NS |
| Android | `AudioRecord` with source `VOICE_COMMUNICATION`, `AudioTrack` with usage `VOICE_COMMUNICATION`, `AcousticEchoCanceler` and `NoiseSuppressor` when available. Oboe through JNI only if spike latency requires it. | Platform AEC (device-dependent, hence the HW matrix) |
| macOS | `AVAudioEngine` voice processing (VPIO) via Kotlin/JVM → a Swift bridge library loaded by JNA | VPIO |
| Windows and Linux (CI builds) | Java Sound | None (headphones recommended). Not distributed. |

The common interface `AudioIO` provides:

- `capture(format) → Flow<PcmFrame>`.
- `play(Flow<PcmFrame>)`.
- `stopPlaybackNow()`, which returns the played-out duration.
- Route-change events and interruption events (calls, Siri).

Recording for voice messages uses `MediaRecorder` (AAC) on Android and `AVAudioRecorder` (AAC) on iOS and macOS. Desktop CI builds use WAV.

### 9.2 Voice messages pipeline

1. Record to a file in app storage (the file exists from the first second).
2. Create a message with an audio part and state `transcribing`.
3. Run the `TranscriptionPort`:
   - On-device: iOS and macOS 26 `SpeechAnalyzer`, or Android `SpeechRecognizer` with `EXTRA_PREFER_OFFLINE` where supported.
   - OpenAI `POST /v1/audio/transcriptions` (`gpt-4o-mini-transcribe` default; `gpt-transcribe` and `gpt-4o-transcribe` optional).
   - Gemini `generateContent` with audio.
4. Show the transcript for review, or send it.
5. The normal turn runs.

Failure keeps the audio and offers retry or another route. Arabic vocabulary hints come from the user's profile names (people, projects) and are passed as a prompt where the API supports it.

### 9.3 Live voice session

```kotlin
interface VoiceTransport {          // OpenAI Realtime WS, Gemini Live WS, (later) WebRTC, GPT-Live
  suspend fun connect(cfg: VoiceSessionConfig): VoiceSession
}
interface VoiceSession {
  val events: Flow<VoiceEvent>      // SpeechStarted, SpeechStopped, UserTranscript(delta/final),
                                    // AssistantAudio(pcm), AssistantTranscript, ToolCall, Usage, Error, Closed
  suspend fun sendAudio(frame: PcmFrame)
  suspend fun truncate(itemId: String, playedMs: Int)
  suspend fun sendToolResult(callId: String, result: JsonObject)
  suspend fun updateInstructions(text: String)
  suspend fun close()
}
```

- **Credentials.** OpenAI: Kira mints a short-lived client secret with `POST /v1/realtime/client_secrets` using the user's key, then opens `wss://api.openai.com/v1/realtime?model=…` with the ephemeral secret, so the long-lived key never travels in the socket. Gemini: a WebSocket to `BidiGenerateContent` with the user key, or an ephemeral token where the Live API offers one.
- **Audio format.** PCM16 mono at 24 kHz for OpenAI. Gemini takes 16 kHz input and returns 24 kHz output. Kira resamples in Kotlin.
- **Barge-in.** On `SpeechStarted`: call `audio.stopPlaybackNow()`, then `truncate(itemId, playedMs)` for OpenAI. Gemini sends `serverContent.interrupted`, and the client stops playback. The target is ≤ 150 ms from event to silence (AT-LIVE-02).
- **Tools.** The session is configured with a compact tool subset:
  - `memory_search`, `note_create`, `reminder_create`, `calendar_read`.
  - `t3_status`, `t3_read_changes`.
  - `ask_kira(question)`, which runs a normal orchestrator turn on the Main route and returns a short answer.
  - `propose_t3_send` and similar, which create an approval card and return "awaiting on-screen approval".
- **Context.** Session instructions include the profile block and the current chat summary (≤ 1,500 tokens). They are refreshed with `session.update` when the chat changes.
- **Reconnect and rollover.** Gemini uses its session-resumption handle and context-window compression. OpenAI opens a new session, seeded with the rolling summary plus the last 6 turns, before the 60-minute cap or on drop.
- **Cost.** `Usage` events plus metered seconds feed the `CostMeter` and caps.
- **WebRTC** is a later `VoiceTransport`, adopted only if spike T-R1-VOICE-01 shows that WebSocket misses the p95 ≤ 1.2 s target. It would be OpenAI's recommended mobile transport.

## 10. MCP and T3 Code integrations (areas 14–18)

- **MCP** ([ADR-018](../decisions/production-phasing.md#adr-018-mcp-client-in-r1-official-kotlin-sdk-kira-owned-oauth-and-policy)). `integrations/mcp-client` wraps `io.modelcontextprotocol:kotlin-sdk-client` 0.16.0 (`StreamableHttpClientTransport` over the `core/net` Ktor client). Kira adds:
  - An OAuth 2.1 client: RFC 9728 protected-resource metadata, RFC 8414 authorization-server metadata, RFC 7591 dynamic registration, PKCE S256, token refresh where issued.
  - Per-tool policy and digest pinning.
  - Result taint and size caps.
  - A raw JSON-RPC helper for extension methods the SDK does not model (`events/poll`).
  - `StdioClientTransport` on desktop only.
- **T3 Code** is a specialization of the MCP client with typed tools, projections, effects and monitoring. The full design is in the [T3 report](t3code-integration.md).

## 11. Notifications and reminders (area 20)

```kotlin
interface LocalNotifier {
  suspend fun schedule(n: ScheduledNotification): Outcome<PlatformHandle>   // exact local time + zone
  suspend fun cancel(id: String)
  suspend fun post(n: ImmediateNotification)
  fun permissionState(): Flow<NotificationPermission>
}
```

| Platform | Scheduling | Notes |
| --- | --- | --- |
| iOS | `UNCalendarNotificationTrigger`, with categories and actions (done, snooze) | The OS keeps 64 pending notifications per app. Kira schedules the nearest 50 and refills on app start and background refresh. |
| Android | `AlarmManager.setExactAndAllowWhileIdle` when `canScheduleExactAlarms()`, else `setWindow` (disclosed), then post via `NotificationManager` with channels per category. Reschedule on `BOOT_COMPLETED`, `TIME_SET` and `TIMEZONE_CHANGED`. | The exact-alarm permission is denied by default for new installs on Android 14+, so Kira requests `SCHEDULE_EXACT_ALARM` with an explanation. Reminder apps qualify for the user-granted permission. |
| macOS | `UNUserNotificationCenter` via the Swift bridge | |

Reminder rows are authoritative. The OS schedule is a projection, rebuilt idempotently from the rows: outbox job `notifications.reconcile` runs on start, on a timezone change and after a restore.

Contextual nudges (product spec N-08, N-09) are computed at app open or on a background refresh. They are never pushed from a server.

## 12. Background execution and offline behavior

Covers area 22. The decision is [ADR-011](../decisions/production-phasing.md#adr-011-r1-topology-standalone-devices-with-direct-t3-connections).

| Need | Android | iOS | macOS desktop |
| --- | --- | --- | --- |
| Reminder at an exact time | Alarm plus notification (exact if permitted) | Local notification trigger | Local notification |
| T3 monitoring | Foreground: live polling. Background: WorkManager periodic (≥ 15 min, OS-deferred). | Foreground: live. Background: `BGAppRefreshTask` (opportunistic, no guarantee). | Continuous while the app runs (menu bar), with App Nap disabled for the monitor via `NSProcessInfo.beginActivity` |
| Live voice | Foreground service (type `microphone`) while a session is active | Background audio mode during an active session only | Normal |
| Streaming reply when the app is backgrounded | The stream continues while the process lives. On kill: `interrupted`. | About 30 s of grace via `beginBackgroundTask`. Then `interrupted`. | Normal |
| Long T3 work | Runs on the T3 machine, not on the phone. Kira only observes it. | Same | Same |

Offline:

- Connectivity is observed through the platform network monitor.
- Sends queue as `queued`. They dispatch automatically on reconnect unless the user disabled auto-send. A queued message older than 24 h asks before sending.
- Tools that need network fail fast with an "offline" result.
- T3 and MCP views show "last updated at…" from the cache.
- Live voice is disabled offline, with the voice-message option offered (transcribed later if on-device STT is unavailable).

Recovery on start:

1. Open the store (snapshot check).
2. Mark stale `sending` and `streaming` messages `interrupted`.
3. Move effects in `dispatching` to `outcome_unknown` and queue a reconcile.
4. Rebuild the notification projection.
5. Resume outbox jobs.
6. Resume the T3 watchers.

## 13. Security, privacy and credential management (area 21)

- **Threat model** (T-R1-SEC-05): lost or stolen device, malicious web, MCP or T3 content (injection), a compromised MCP server, network attackers, a malicious backup file, other apps on the device, CI supply chain.
- **Credentials**: platform keystore only. They are never in the store, logs, backups (unless the user opts in) or crash output. Kira reads them into memory only for a request and zeroes buffers where the platform allows.
- **Egress broker** (`core/net`), the single Ktor client factory:
  - Destination allowlist = configured provider endpoints + MCP servers + T3 machines + the static Kira domain + OAuth issuers discovered for those.
  - SSRF rules for `url_read`: block private, loopback and link-local ranges unless the user explicitly allows a local host; resolve-then-connect pinning to defeat DNS rebinding; at most 5 redirects, each re-checked.
  - TLS: platform trust store. Certificate pinning only for the static Kira domain.
  - A request log (destination, size, status) without bodies, which feeds the privacy view.
- **App lock**: biometric or passcode gates the key unwrap when enabled. The app snapshot is blurred in the task switcher.
- **Injection defenses**: taint (§6.6), approval binding (§6.4), tool subsetting, and structured tool results with untrusted content quoted as data. The red-team suite (AT-SEC-20) covers web, MCP, T3 and attachment vectors.
- **Privacy**: no analytics or crash SDKs. Diagnostics are local only. Provider retention is disclosed per route, and OpenAI `store: false` is set where available.
- **Supply chain**:
  - Gradle dependency verification and the wrapper checksum.
  - SBOM (CycloneDX) per artifact.
  - GitHub artifact attestations.
  - Pinned action SHAs.
  - Renovate PRs need review.

## 14. Observability and diagnostics

- A local structured log ring buffer (10 MB) with redaction.
- A per-run trace (steps, durations, tokens) viewable in debug builds and summarized in Diagnostics.
- Health checks: providers (`listModels` on demand), T3 machines (`t3_environment_read`), MCP servers (`ping` and list).
- An export bundle is a ZIP the user shares by hand. Content is excluded by default (AT-DIAG-02).

## 15. Stable contracts for later releases

| SPI | R1 implementations | Later |
| --- | --- | --- |
| `InferencePort` | 4 dialect adapters | `LocalEngine` (R4 `llama.cpp`) |
| `TranscriptionPort`, `SpeechPort` | On-device, OpenAI, Gemini, OS TTS | whisper.cpp, local TTS (R2) |
| `VoiceTransport` | OpenAI Realtime WS, Gemini Live WS | WebRTC, GPT-Live, cascaded (R2) |
| `ExternalAgentAdapter` | T3 Code | ACP agents (R3), A2A (R4) |
| `ToolProvider` | Native, MCP | Connectors (R2/R3) |
| `NotificationSink` | Local OS | APNs and FCM via Kira Home (R2), UnifiedPush (R3) |
| `AuthorityPort` | `LocalAuthority` (device) | `HomeAuthority` (R2, original transfer protocol) |
| `EventLogReader` | Backup export | Replication to Kira Home (R2) |

## 16. Integration prioritization for R1

| Candidate | Value | Complexity and risk | Decision |
| --- | --- | --- | --- |
| T3 Code | Highest (primary persona) | Medium. Official `/mcp` API. | **R1** |
| Memory and notes tools | Highest | Low (native) | **R1** |
| Reminders | High | Low (local notifications) | **R1** |
| Web search and URL reader | High | Low to medium (provider-native search, SSRF) | **R1** |
| Device calendar (read) | High | Low (OS APIs, no OAuth) | **R1** |
| Generic MCP | High (extensibility) | Medium | **R1** |
| Local files | Medium (attachments cover most needs) | Folder indexing is medium | R1: attachments and share-in. Folder knowledge in R2. |
| Email reading | Medium to high | Gmail restricted scopes (CASA) and high injection risk. Generic IMAP needs app passwords. | **R2** (Gmail connector, original plan). R1 users can attach an email MCP server they trust, governed by MCP policy. |
| Google Calendar API | Medium (device calendar covers reading) | OAuth verification | R2 |
| Binance market data | Low for the primary persona | Low | R2, with the rest of R-CONNECT-01, at the lowest priority |

## 17. Coverage of the 26 required technical areas

| # | Area | Sections | Tasks |
| --- | --- | --- | --- |
| 1 | Repository structure and initialization | §2 | T-R1-PLAT-01, T-R1-PLAT-02 |
| 2 | Shared KMP architecture | §3 | T-R1-PLAT-01, T-R1-CORE-01 |
| 3 | NativeCmpKit UI and design system | §4, [UI plan](ui-ux-plan.md) | T-R1-UI-01, T-R1-UI-02 |
| 4 | Navigation and conversation management | §4 | T-R1-UI-03, T-R1-CORE-04, T-R1-UI-05 |
| 5 | Persistent encrypted data | §5 | T-R1-DATA-01, T-R1-DATA-02, T-R1-SEC-01 |
| 6 | Memory and retrieval engine | [Memory plan](memory-and-token-efficiency.md) | T-R1-MEM-01..04 |
| 7 | Provider auth and configuration | §7.2 | T-R1-PROV-01, T-R1-PROV-06 |
| 8 | Capabilities and routing | §6.2, §7.3–7.4 | T-R1-ORCH-02, T-R1-PROV-01 |
| 9 | Streaming and conversation execution | §8 | T-R1-CORE-03, T-R1-PROV-02..05 |
| 10 | Voice messages | §9.2 | T-R1-VOICE-03 |
| 11 | Real-time voice | §9.3 | T-R1-VOICE-01, T-R1-VOICE-02, T-R1-VOICE-04 |
| 12 | Main orchestration | §6 | T-R1-ORCH-01, T-R1-ORCH-02 |
| 13 | Lightweight tools | §6.3 | T-R1-TOOL-01..03 |
| 14 | MCP and permissions | §10 | T-R1-MCP-01, T-R1-MCP-02 |
| 15 | T3 connection architecture | [T3 §4–5](t3code-integration.md#4-integration-architecture) | T-R1-T3-01, T-R1-T3-02 |
| 16 | Machine discovery and management | [T3 §6](t3code-integration.md#6-machine-identity-discovery-and-management) | T-R1-T3-02 |
| 17 | T3 conversation and agent operations | [T3 §8](t3code-integration.md#8-operations-read-create-send-interrupt) | T-R1-T3-03, T-R1-T3-05 |
| 18 | Monitoring, events and summaries | [T3 §9–10](t3code-integration.md#9-monitoring-and-events) | T-R1-T3-04, T-R1-T3-06 |
| 19 | Token and context optimization | [Memory plan §6–8](memory-and-token-efficiency.md#6-context-assembly-and-token-budget) | T-R1-MEM-03, T-R1-QA-01 |
| 20 | Notifications and reminders | §11 | T-R1-NOTIF-01..03 |
| 21 | Security, privacy, credentials | §13 | T-R1-SEC-01..05 |
| 22 | Offline, recovery, persistence | §5.4, §12 | T-R1-CORE-03, T-R1-DATA-02, T-R1-QA-04 |
| 23 | GitHub Actions CI/CD | [CI plan §2–3](ci-and-testing.md#2-pipeline-architecture) | T-R1-CI-01, T-R1-CI-03, T-R1-CI-04 |
| 24 | ui-test-actions qualification | [CI plan §4](ci-and-testing.md#4-ui-qualification-with-ui-test-actions) | T-R1-CI-02 |
| 25 | Cross-platform acceptance testing | [CI plan §5–7](ci-and-testing.md#5-what-runs-where-hosted-runners-vs-hardware) | T-R1-QA-01..04, T-R1-REL-02 |
| 26 | Packaging, signing, distribution | [CI plan §8](ci-and-testing.md#8-packaging-signing-and-distribution) | T-R1-CI-04, T-R1-REL-01, T-R1-REL-03 |

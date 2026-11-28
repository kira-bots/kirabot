# F-DEVICE — Permissioned Device Actions, Coding-Agent Handoff & Proactive Workflows

- **Owner:** Gemini 4 Neon (High)
- **Feature IDs:** `F-DEVICE` (cross-links `F-JOBS`, `F-NOTIFY`, `F-TOOLS`, `F-PLATFORM`)
- **Catalog Requirements:** `R-DEVICE-01`, `R-DEVICE-02`, `R-JOBS-03`, `R-NOTIFY-01`, `R-NOTIFY-02`, `R-TOOLS-01`
- **Status:** Stage E Specification (Planning Baseline — no code, installs, companion binaries, or OS automation executed)
- **Planning Date:** 2026-11-23 (Africa/Cairo)
- **Upstream Evidence & Peer Contracts:** [platforms.md](../research/platforms.md), [connectors.md](../research/connectors.md), [support-matrix.md](../platforms/support-matrix.md), [service-profiles.md](../integrations/service-profiles.md), [trust-and-permissions.md](../security/trust-and-permissions.md), [control-plane.md](../api-specifications/control-plane.md), [tasks-and-notifications.md](tasks-and-notifications.md), [voice-and-connectors.md](../decisions/voice-and-connectors.md#adr-008-connector-deployment-public-ingress-and-mcpacp-boundaries)

---

## 1. Goal, User Stories & Scope

### 1.1 Goal
Enable Kira to interact safely with user-selected local files, desktop developer workflows (IDEs, ACP coding agents, opt-in bounded browser tabs), and proactive automation triggers **without** violating OS security models, **without** shipping an arbitrary shell/screen-control backdoor, and **without** promising impossible mobile background guarantees.

### 1.2 Primary User Stories
1. **Scoped File Pick (P1, All Platforms):** As a user on Android, iOS, macOS, Windows, or Linux, I pick specific files or a folder through the native OS file picker so Kira can read or export only what I chose, without requesting broad disk access.
2. **Permissioned Coding-Agent Handoff (P3, Desktop Companion):** As a desktop developer, I explicitly enable the Kira Desktop Companion, pin a single repository folder (`workspace_root`), and ask Kira to delegate a code change to my locally installed OpenCode, Codex, or Claude Code agent over ACP, approving every file write or workspace command through Kira's canonical approval UI.
3. **IDE & Bounded Browser Assistance (P3, Desktop Companion):** As a desktop user, I connect Kira to VS Code via official MCP / Agent Plugins or attach Kira to an explicitly chosen browser workspace/tab, with a visible active indicator and an instant kill switch that revokes the bridge immediately.
4. **Honest Proactive Workflows (P2–P3, Standalone vs. `kirad`):** As a user, I configure immediate, scheduled, or event-driven triggers (e.g., daily calendar brief, GitHub PR alert, workspace build-failure check) and see clearly whether the trigger runs locally on best-effort wake (phone) or continuously on my opt-in `kirad` host—plus what expires if my device is asleep or locked.

### 1.3 Scope Boundaries
- **In Scope:**
  - Native OS pickers/portals for scoped user-selected file I/O (P1–P2 across Tier A/B).
  - Opt-in **Desktop Companion** helper (`P3`, **disabled by default**) providing workspace-pinned file grants, local `stdio` MCP hosting, VS Code integration, explicit ACP coding-agent handoff, and opt-in bounded browser bridge.
  - Companion-bound grants and monotonic local execution leases enforced across device lock, disconnect, revocation, and authority transfer (`D-09`).
  - Proactive workflow trigger classes (immediate, scheduled, event-driven), mobile OS degradation contract, expiry/manual-return semantics, and separation of external work notifications from OS-level priority interrupts.
- **Explicitly Out of Scope (Hard Exclusions — `R-DEVICE-02`):**
  - **No speculative arbitrary shell / unrestricted terminal device-control contract.** Kira does not ship an unbounded `run_any_shell_command` or `control_my_computer` tool. Local execution occurs only inside an explicitly enabled, workspace-pinned ACP coding agent or declared `stdio` MCP tool whose individual privileged operations pass through Kira's Effect Broker CEO.
  - **No cross-app mobile UI automation** (zero Android `AccessibilityService` cross-app clicking/scraping, zero iOS cross-app control or private APIs).
  - **No root `/dev/uinput` keystroke injection** on Linux and no Windows Store `uiAccess` elevation.
  - **No silent default-profile browser hijacking** (no reading default Chrome/Firefox/Safari cookies, localStorage, or bypassing Chrome 136/155 security boundaries).
  - **No Apple Critical Alerts entitlement assumption** (restricted to health/public safety) and no background wake-word or hidden mic capture (`R-VOICE-02`).

---

## 2. Functional Requirements & UX Contract

| ID | Requirement | UX & Behavioral Contract | Phase |
| :--- | :--- | :--- | :--- |
| `FR-DEV-01` | **Native Picker-First File Access** | All P1/P2 file access uses native OS pickers/portals (SAF, `UIDocumentPickerViewController`, `NSOpenPanel`, Win32/MSIX file picker, XDG `FileChooser`). Kira never requests Android `MANAGE_EXTERNAL_STORAGE` or macOS Full Disk Access. | P1–P2 |
| `FR-DEV-02` | **Disabled-by-Default Desktop Companion** | Desktop Companion capabilities (workspace files, ACP agents, `stdio` MCP, browser bridge) are **off by default** on fresh install and remain off after backup restore. Enabling each capability requires explicit user opt-in with scope preview and OS permission status. | P3 |
| `FR-DEV-03` | **Explicit Read/Write & Workspace-Root Pinning** | Every local workspace grant pins a canonical, symlink-resolved `workspace_root`, explicit mode (`read_only` vs. `read_write`), optional glob allowlist/denylist (e.g., `.env`, `.ssh`, `~/.aws` hard-denied by default), and TTL or manual-revoke expiry. Path traversal (`..`) or symlink escape outside `workspace_root` fails closed. | P3 |
| `FR-DEV-04` | **Consent, Activity & Instant Revoke UX** | While a Companion lease or coding-agent/browser bridge is active, the desktop shell displays a persistent status pill (`Active: <capability> · <workspace>`), an activity feed of every granted read/write/command, and a single-click **Stop & Revoke** kill switch that cancels the lease and terminates child processes within `≤ 1 s` (hypothesis). | P3 |
| `FR-DEV-05` | **Explicit ACP Coding-Agent Handoff** | Users explicitly select a locally installed ACP agent (`opencode acp`, `codex-acp`, or `claude-agent-acp`), a pinned workspace, and a budget/timeout cap. Every ACP `session/request_permission` callback maps to a Kira Effect Broker CEO built from the **tool call's actual parameters** (diff, command, resolved paths — never the agent's prose description) and rendered in Kira's approval card (never auto-approved by prompt text). Because Kira's Workspace FS Guard governs writes routed through Kira as the ACP file provider and cannot restrict an unsandboxed agent's own OS subprocess syscalls, any `READ_WRITE` `ACP_AGENT` grant is classified as **`privileged`** and discloses this OS-sandbox boundary explicitly. | P3 |
| `FR-DEV-06` | **Bounded IDE & Browser Bridges** | VS Code connects via official MCP / Agent Plugins without undocumented Copilot internals. Browser assistance requires opt-in dedicated profile, MV3 Native Messaging with per-origin allowlist, or explicit Chrome 144+ user-confirmed `--autoConnect` attachment. | P3 |
| `FR-DEV-07` | **Proactive Trigger Honesty & Expiry** | Creating a proactive trigger displays its **Trigger Class** (`immediate`, `scheduled`, `event_driven`), **Execution Host** (this device vs. `kirad`), **OS Reality Banner** (mobile = opportunistic wake / no SLA), **Expiry Window**, and canonical **Missed-Run Policy** (`skip`, `coalesce`, `catch_up(max N, window W)` per [authority-and-data.md §10](../architecture/authority-and-data.md), with UI "Run now" manual-return action when an occurrence transitions to `expired`). | P2–P3 |
| `FR-DEV-08` | **Notification Priority and OS Interrupts** | Kira sorts external work notifications using Critical, High, Medium, and Low. OS alerts carry redacted navigation references. Users can revoke Time Sensitive delivery on iOS or change Android channel importance. [Notification policy](tasks-and-notifications.md) | P2–P3 |

---

## 3. Platform Portals, Pickers & Safe IPC Matrix

Detailed OS lifecycle, store review, and packaging constraints live in [platforms.md](../research/platforms.md) and [support-matrix.md](../platforms/support-matrix.md). This table binds `F-DEVICE` to each platform's permitted OS boundary:

| Platform | File & Folder Boundary | Local IPC / Companion Transport | Desktop/Device Action Boundary | Hard Prohibitions (`R-DEVICE-02`) |
| :--- | :--- | :--- | :--- | :--- |
| **Android (Tier A, P1)** | Storage Access Framework (`ACTION_OPEN_DOCUMENT`, `ACTION_OPEN_DOCUMENT_TREE`), `PhotoPicker`, `ShareSheet`. Copy-on-attach into encrypted project store for `F-MEDIA`. | In-process Kira Core only (no localhost HTTP server). Optional mTLS client to paired `kirad`. | Foreground user-picked file read/export, OS Share target, local notifications, optional P3 UnifiedPush receiver. | Zero `AccessibilityService` cross-app control, zero `MANAGE_EXTERNAL_STORAGE`, zero arbitrary shell/Termux execution. |
| **iOS (Tier A, P1)** | `UIDocumentPickerViewController` (security-scoped URLs copied on attach or explicitly re-opened), `PHPickerViewController`, Share Extension. | In-process Kira Core only (no localhost server). Optional mTLS client to paired `kirad`. | Foreground user-picked file read/export, user-invoked App Intents/Shortcuts (never silent background control), local notifications. | Zero cross-app UI control, zero private frameworks, zero unrestricted VoIP/PushKit abuse, zero Critical Alerts assumption. |
| **macOS (Tier A, P1; Companion P3)** | `NSOpenPanel` / `NSSavePanel` + explicit user-pinned `workspace_root` (Developer ID + Hardened Runtime + Notarization; MAS sandbox cannot host Companion). | Local Unix domain socket (`0600` in user app-support dir) or XPC between UI, Core, and Companion; mTLS when paired with remote `kirad`. | `SMAppService` LaunchAgent for opt-in `kirad`/Companion; TCC `Files & Folders` per pinned root; declared ACP child processes & `stdio` MCP; declared AppleEvents only for opted-in IDE targets. | Zero Full Disk Access requirement, zero background Accessibility UI scripting by default, zero arbitrary root shell. |
| **Windows (Tier B, P2; Companion P3)** | Native Win32/WinUI File/Folder Picker + explicit user-pinned `workspace_root` (MSIX Full Trust `runFullTrust`/`mediumIL` or signed Win32 installer). | Named pipe with DACL restricted to current user SID (`S-1-5-...`); mTLS to remote `kirad`. | Worker Service / Task Scheduler for opt-in `kirad`/Companion; Job Objects (`JOB_OBJECT_LIMIT_KILL_ON_JOB_CLOSE`) to guarantee child ACP/`stdio` process cleanup on lease end. | Zero Store `uiAccess`, zero UAC elevation/admin shell, zero silent Win32 hook injection. |
| **Linux (Tier B, P2; Companion P3)** | XDG Desktop Portal `FileChooser` (and native picker on non-Flatpak `.deb`/`.rpm`/AppImage) + canonical `workspace_root`. | Unix domain socket (`0600`) in `$XDG_RUNTIME_DIR/kira/`; `systemd --user` for `kirad`/Companion; mTLS to remote `kirad`. | Wayland-safe XDG Portals (`GlobalShortcuts` for opt-in PTT hotkey; opt-in `RemoteDesktop`/`libei` only if explicitly enabled and portal-confirmed); cgroup/process-group kill on lease end. | Zero root `/dev/uinput`, zero X11 silent keylogging, zero Flatpak sandbox-escape hacks. |

---

## 4. Architecture, Data Contracts & Interfaces

### 4.1 Companion Authority, Lease & Coding-Agent Architecture

Per Opus's [authority-and-data.md](../architecture/authority-and-data.md) and Neon's review (`D-09` in [planning-status.md](../planning-status.md)), the **Project Authority** (which may be a remote `kirad` or the local desktop Core) owns the canonical journal and Effect Broker, while the **Desktop Companion** is a separately authorized **execution holder** on a specific desktop node. Companion resource grants are **bound to the holding node** and guarded by a **monotonic local execution lease**.

```mermaid
flowchart TB
  subgraph AUTH["Project Authority (Local Core or Remote kirad)"]
    RUN["Agent Run Loop"]
    EB["Effect Broker (CEO + JCS + Presence Approval)"]
    JL["SQLite WAL Journal + Audit Log"]
  end

  subgraph COMP["Desktop Companion (Opt-In, Disabled by Default, P3)"]
    GR["Companion Grant Store<br/>(holder_node_id, workspace_root, mode, TCC state)"]
    LS["Monotonic Lease Supervisor<br/>(TTL, heartbeat, OS lock listener, kill switch)"]
    FS["Scoped Workspace FS Guard<br/>(canonical path + denylist)"]
    ACP["ACP Adapter<br/>(agentclientprotocol/kotlin-sdk)"]
    IDE["VS Code MCP / Agent Plugin Bridge"]
    BRW["Bounded Browser Bridge<br/>(MV3 Native Messaging / DevTools MCP)"]
  end

  subgraph PROCS["User-Installed Local Processes (Process Group / Job Object)"]
    OC["OpenCode (opencode acp, MIT)"]
    CX["Codex (codex-acp, Apache-2.0)"]
    CC["Claude Code (claude-agent-acp over user CLI)"]
    VSC["VS Code Workspace"]
    CHR["Chrome (Dedicated Profile or --autoConnect)"]
  end

  RUN -->|"Propose local action / ACP handoff"| EB
  EB -->|"Live DispatchPermit (§7.4) + lease_epoch (mTLS or local IPC)"| LS
  LS -->|"Verify holder_node_id + SPKI pin, unlocked OS, grant_epoch"| GR
  LS --> FS & ACP & IDE & BRW
  ACP --> OC & CX & CC
  ACP -.->|"session/request_permission -> Kira CEO"| EB
  IDE --> VSC
  BRW --> CHR
  EB --> JL
```

### 4.2 Typed Interfaces (Companion Grants, Leases & Proactive Triggers)

#### 4.2.1 `CompanionGrant` (Node-Bound Resource Grant — `D-09`)
Stored locally on the Companion node and referenced by digest in the Project Authority; **never copied on project transfer or backup restore**. All IDs use canonical UUIDv7 (`<prefix>_<32 hex>` per [control-plane.md §2](../api-specifications/control-plane.md#2-conventions)):

```text
CompanionGrant {
  grant_id: UUIDv7 ("grt_<32 hex>"),
  project_lineage: UUIDv7 ("lin_<32 hex>"),
  holder_node_id: UUIDv7 ("nod_<32 hex>"),  // The Companion's node ID
  holder_spki_pin: Sha256,               // Pin of the Companion's TLS/IPC key, checked separately
  capability: enum { WORKSPACE_FS, STDIO_MCP, ACP_AGENT, VSCODE_BRIDGE, BROWSER_BRIDGE },
  workspace_root: CanonicalPath | null,   // Symlink-resolved absolute path; null only for BROWSER_BRIDGE
  allowed_origins: list<Origin> | null,   // Required for BROWSER_BRIDGE
  access_mode: enum { READ_ONLY, READ_WRITE },
  hard_denylist: list<Glob>,              // Immutable floor: **/.ssh/**, **/.gnupg/**, **/.aws/**, **/.env*, **/keychain*
  os_permission_state: enum { VERIFIED, REVOKED_BY_OS, UNSUPPORTED },
  grant_epoch: uint64,                    // Monotonic; incremented on any edit or revoke
  expires_at: ISO8601 | null,
  created_by_presence_sig: Signature
}
```

#### 4.2.2 `CompanionExecutionLease` (Monotonic Local Execution Lease)
Every active Companion session (ACP agent run, `stdio` MCP tool call, or browser bridge) runs under a short-lived renewable lease:

```text
CompanionExecutionLease {
  lease_id: UUIDv7 ("les_<32 hex>"),
  grant_id: UUIDv7 ("grt_<32 hex>"),
  grant_epoch: uint64,
  authority_lineage: UUIDv7 ("lin_<32 hex>"),
  authority_epoch: uint64,
  run_id: UUIDv7 ("run_<32 hex>"),
  lease_seq: uint64,                      // Strictly monotonic per holder_node_id
  ttl_seconds: uint32,                    // Default 60s; renewed by Authority heartbeat while run active
  require_screen_unlocked: bool,          // Default true for WRITE / ACP_AGENT / BROWSER_BRIDGE
  child_process_group_id: OSProcessGroup  // POSIX PGID/cgroup (macOS/Linux) or Win32 Job Object
}
```

**Mandatory Lease Termination Invariants & Distinction From `DispatchPermit` (tested by `AT-DEVICE-02`, `AT-API-08`):**
1. **Device Lock / Sleep:** OS screen-lock or sleep event immediately transitions any `require_screen_unlocked = true` lease to `suspended_locked` (for read-only waits) or `terminated_locked` (sending `SIGTERM` → `5 s` grace → `SIGKILL` / `TerminateJobObject` to all child ACP/`stdio` processes).
2. **Revocation / Unpair / Transfer:** Incrementing `grant_epoch`, unpairing `holder_node_id`, or observing `authority_epoch` advancement terminates the lease immediately and drops any buffered ACP `session/request_permission` proposals.
3. **Authority Disconnect / Lease Expiry:** If the Project Authority heartbeat misses `ttl_seconds` (network partition or `kirad` shutdown), the Companion fails closed, kills child processes, and records an auditable `lease_expired_killed` event synced upon reconnect.
4. **Local containment is not dispatch authorization.** `CompanionExecutionLease` bounds local subprocesses; it cannot retract an external write after the first byte. A consequential external effect sent by a remote holder needs the one canonical `DispatchPermit` flow ([control plane §7.4](../api-specifications/control-plane.md#74-remote-holder-dispatch-permit): challenge endpoint, binding, monotonic deadline, durable consume, result report). This document defines no separate binding. A delayed or partitioned holder fails closed into `waiting(credential)` / `waiting(executor)` (`holder_permit_unproven` / `lease_expired`); a crash or missing acknowledgement stays `outcome_unknown` (`AT-API-08`).
5. **Process-tree containment.** Every child (ACP agent, `stdio` MCP server, browser bridge helper) starts inside the lease's process group: a cgroup v2 leaf on Linux, a Job Object with `KILL_ON_JOB_CLOSE` on Windows, and a process group plus `posix_spawn` session on macOS (where a double-forked daemon can escape, so the companion also polls descendants by PPID chain and kills stragglers). A child that escapes containment ends the lease and is audited (`AT-DEVICE-05`).
6. **Authenticated local IPC.** Companion ↔ Core IPC uses a per-boot random token passed only to the spawned child, plus a peer-credential check (`SO_PEERCRED` on Linux, `LOCAL_PEERPID` and code-signature check on macOS, named-pipe client PID and ACL on Windows). A loopback socket without both checks is refused. A co-located desktop app and `kirad` are distinct nodes with distinct keys, never one trust domain ([system §3](../architecture/system.md#3-components-and-module-lifetimes)).
7. **Egress disclosure.** User-installed coding agents (OpenCode, Codex, Claude Code) and `stdio` MCP servers make their own network calls with their own credentials. Kira cannot enforce its egress allowlist inside them ([native transport egress](../security/native-transport-egress.md)). The grant screen states this before `ACP_AGENT` or `STDIO_MCP` is enabled, and the audit records the disclosure version the user accepted.

### 4.3 IDE, Coding-Agent & Bounded Browser Contracts

| Integration Surface | Protocol & License Basis (Verified `2026-11-23`) | Security & Approval Boundary | Phase & Fallback |
| :--- | :--- | :--- | :--- |
| **OpenCode** | User-installed `anomalyco/opencode` (`MIT`) driven via `opencode acp` over stdio/local IPC using `agentclientprotocol/kotlin-sdk` (`Apache-2.0`). | Pinned `workspace_root`; ACP `session/request_permission` builds Kira CEO from **actual tool parameters** (diff, command, paths — never agent prose); `READ_WRITE` `ACP_AGENT` grant is **`privileged`** (discloses OS-sandbox boundary beyond Kira's file provider); child process bound to `CompanionExecutionLease`. | **P3** (primary OSS coding agent). Fallback: `opencode serve` loopback with per-session random bearer token if ACP flag changes. |
| **OpenAI Codex** | User-installed `openai/codex` (`Apache-2.0`) via `codex-acp` (ACP) or `codex app-server` JSON-RPC fallback. | Same workspace pinning, `privileged` `READ_WRITE` boundary disclosure, & actual-parameter CEO permission bridge. Uses user's own Codex CLI auth (Kira never reads or copies Codex tokens). | **P3**. Fallback: `codex app-server` behind the same Kira adapter interface. |
| **Claude Code** | User-installed Claude Code CLI driven via `claude-agent-acp` (ACP). **Never bundle** `@anthropic-ai/claude-agent-sdk` (TypeScript/npm package is proprietary under Anthropic Commercial Terms). | Same workspace pinning, `privileged` `READ_WRITE` boundary disclosure, & actual-parameter CEO permission bridge. User installs and authenticates Claude Code independently; Kira observes only ACP messages and workspace diffs. | **P3** (user-installed optional adapter). Fallback: explicit user-exported diff/patch workflow if CLI or ACP bridge is absent. |
| **VS Code** | Official VS Code MCP (`McpServerDefinitionProvider`) and **Agent Plugins** (replacing deprecated Chat Participant API and Feb 2027 retiring Local harness). | Explicit workspace allowlist; Kira exposes only scoped read/approval-gated tools; does not depend on VS Code Copilot internal tool forwarding. | **P3**. Fallback: standard workspace `.vscode/mcp.json` export referencing Kira's local authenticated MCP endpoint. |
| **Browser Bridge (Chrome/Chromium)** | Opt-in **MV3 Native Messaging** (`1 MB` host→ext, `64 MiB` ext→host chunked framing) with explicit origin allowlist, OR **Chrome 144+ `--autoConnect` / `chrome-devtools-mcp`** user-approved session, OR isolated dedicated automation profile. **P4:** Evaluate **WebMCP** (Chrome 149 Origin Trial). | Respects **Chrome 136 default-profile debug block** and **Chrome 155 enterprise `chrome.debugger` block**. Never attaches silently to the user's default profile, never reads browser password managers or non-allowlisted tabs, and requires CEO approval before form submission, clicks on authenticated origins, or file uploads. | **P3** (opt-in, disabled by default). Fallback: user pastes URL / shares page via OS ShareSheet or exports PDF/HTML attachment (`F-MEDIA`). |

---

## 5. Proactive Workflows, Trigger Classes & OS Delivery Boundaries

Proactive workflows bridge **Connector/Device Events** (Neon), **Durable Schedules & Job UX** (Astra's [tasks-and-notifications.md](tasks-and-notifications.md)), and **Journal/Policy Execution** (Opus's [authority-and-data.md](../architecture/authority-and-data.md)).

### 5.1 Three Proactive Trigger Classes

| Trigger Class | Mechanism | Standalone Mobile (No `kirad`) | Desktop Standalone | Optional User Host (`kirad`) |
| :--- | :--- | :--- | :--- | :--- |
| **1. Immediate (Interactive)** | User initiates voice/text prompt, ShareSheet, or foreground manual refresh. | **Full support** while app is foregrounded (or within OS-permitted foreground-initiated continuation window, e.g., iOS 26 `BGContinuedProcessingTaskRequest` with visible Live Activity — never unattended schedules). | **Full support**. | **Full support** (remote execution + SSE stream). |
| **2. Scheduled (Time/Recurrence)** | IANA-timezone recurrence expanded by `T-P2-DATA-06` (`core.tick`). | **Best-effort / No SLA.** Android `WorkManager` / iOS `BGAppRefreshTask` wake opportunistically; Doze, Low Power Mode, or force-stop delays or skips execution. UI enforces explicit expiry & manual return. | **Active while desktop awake & unlocked** (or locked if `background` key class). Pauses on laptop sleep; coalesces on wake. | **Continuous 24/7 execution** (subject to host uptime, network, and `kirad` unlock state after reboot). |
| **3. Event-Driven (Connector / Local)** | Each occurrence has a stable `trigger_occurrence_id` (`tro_`) derived from the trigger and the source event identity, so a replayed webhook, poll overlap or resync creates no second run ([authority and data §10.1](../architecture/authority-and-data.md#101-event-triggers-and-trigger-occurrence-identity)). Polling delta cursors (default), optional `kirad` isolated webhook wake (`ADR-008`), or local Companion file/IDE events. | **Foreground-only polling** + opportunistic OS background fetch (Apple recommends low background-push frequency, e.g. ≤ 2–3/hr as guidance — not a hard global rate — and does not guarantee delivery; Android batches under Doze). Zero public webhook ingress. | **Polling while awake** + local Companion file/IDE triggers while Companion lease active. | **Continuous polling** (respecting `T-P0-SCOPE-04` quota budgets) + optional isolated public webhook listener for eligible connectors that need no publisher secret (`Calendar`, `GitHub` user-created hook, `Linear`, `Telegram`; Slack uses Socket Mode; Jira polls) per [service profiles §5](../integrations/service-profiles.md#5-publisher-secret-check). |

### 5.2 High-Value Proactive Use Cases & Safe Execution Modes

| Use Case | Trigger Class | Required Placement & Holder | Default Policy & Failure Mode |
| :--- | :--- | :--- | :--- |
| **Morning Calendar & Task Brief** | Scheduled (daily local time) | Local phone (best-effort on wake/open) OR `kirad` (exact time). Read-only Calendar grant. | Read-only synthesis → Kira Inbox + optional local/push digest. If missed past expiry window (e.g., `+3 h`), skip and show "Missed while offline — Run now" button. |
| **Market Price / Threshold Alert (Binance Public Data)** | Scheduled / Polling (`data-api.binance.vision`) | Eligible foreground poll or continuous polling on `kirad`. Public market data uses no API key. | Evaluate the threshold without an LLM. Use Medium by default or the user's configured priority. On regional HTTP `451` or `418`, pause and surface region or backoff status. [Service profiles](../integrations/service-profiles.md) |
| **GitHub PR / Linear Triage Draft** | Event-driven (polling or `kirad` webhook) | `kirad` (continuous) or desktop (when awake). Read-only connector grant. | Produces a **tainted draft summary** + proposed reply/comment CEO. Never posts automatically without explicit presence-signed approval or tightly scoped standing approval (`ADR-005`). |
| **Local Workspace Test / Refactor Handoff** | Immediate (user-triggered) | Desktop Companion (`holder_node_id`) + pinned `workspace_root` + ACP agent. | Runs under `CompanionExecutionLease`. If user locks laptop or closes lid, lease terminates child ACP process cleanly; run transitions to canonical `waiting(executor)` (`wait_detail=companion_locked`) with resumable git/diff state on manual return. |
| **Unattended Scheduled Email / Message Send** | Scheduled | `kirad` holding scoped connector credential + **standing approval** (fixed recipient, template digest, cap, expiry). | Re-validates grant epoch, expiry, and budget at TX5. If holder locked/offline or standing approval expired, transitions to canonical `waiting(credential)` (`wait_detail=holder_offline` / `holder_locked` / `holder_permit_unproven`) or `expired` — **never** dispatches late under an expired approval. |

### 5.3 External Work Notifications vs. OS System-Level Interrupts

To resolve Gate C/D review findings cleanly (aligned with [tasks-and-notifications.md](tasks-and-notifications.md) and [support-matrix.md](../platforms/support-matrix.md)):
1. **Canonical Work Event First:** Every proactive outcome writes a durable event to the Project Authority's inbox ledger before any OS notification attempt. Denying OS notification permission never breaks or loses inbox state.
2. **Strict Decoupling of Priority Names from OS Privileges:**
   - Critical, High, Medium, and Low control in-app sorting, coalescing, and quiet-hours eligibility.
   - **Android** offers user-configurable channels. Opted-in Critical and High may use `IMPORTANCE_HIGH`, Medium uses `IMPORTANCE_DEFAULT`, and Low uses `IMPORTANCE_LOW`. The user's Do Not Disturb settings still apply.
   - **iOS** uses standard delivery by default. Critical and High can use Time Sensitive where the user enables it for the project and iOS permits it. Time Sensitive respects Ring/Silent. Apple's Critical Alerts entitlement is separate from the Kira priority.
3. **Transport Independence & Redacted Payloads:**
   - **P1–P2:** Local OS notifications (when app is active or woken locally) + SSE stream when connected to `kirad`.
   - **P3 (Android / Linux opt-in):** **UnifiedPush** via user-chosen distributor (`Sunup`, self-hosted `ntfy`, `NextPush`, `KUnifiedPush`) delivering an **encrypted/opaque wake reference** (`{project_hint, event_ref, expires_at}`) — **not supported on iOS** (`unifiedpush.org` FAQ).
   - **P4 (Optional, Separately Consented):** Publisher-operated **opaque APNs/FCM wake relay** (`T-P4-DELIV-02` / `T-P4-NEON-01`) for users who explicitly opt into iOS/Android locked-screen remote wake without self-hosting an external channel. The relay sees zero plaintext, zero message bodies, zero approval content, and zero credentials.
   - **Telegram wake hints** can use a user-configured bot to send generic text such as “Open Kira to review an action.” The hint omits project, account, recipient, and action details. Approval requires the current in-app request and user presence. [Service profiles](../integrations/service-profiles.md)

### 5.4 Policy Gates, Expiry & Cancellation Reconciliation
- **No Unapproved Catch-Up:** When a phone wakes after Doze/force-stop or a laptop wakes from sleep, any proactive trigger whose `valid_until` has passed transitions to canonical **`expired`** (never silently executing stale side effects) and offers a **Manual Return** ("Run now" / "Skip") UI action.
- **Cancellation Propagation:** Canceling a proactive run or revoking a Companion grant from a mobile client while `kirad` or the Desktop Companion is offline queues a `run.cancel` intent (shown in the UI as a pending-cancellation indicator, not a canonical Run state) until the authority/holder acknowledges; if the Companion lease TTL expires before reconnect, the Companion self-terminates local processes independently (`AT-DEVICE-02`).

---

## 6. Auth, Policy, Privacy & Runtime Behavior

- **Zero Credential Sharing Across Companion & Authority:** The Desktop Companion holds **resource grants** (`workspace_root`, OS TCC permissions, local process leases), **not** the user's cloud connector OAuth tokens (which stay on the Project Authority or declared credential holder per `ADR-006`/`ADR-008`). Conversely, Kira never reads or exfiltrates credentials belonging to user-installed CLIs (`~/.codex`, `~/.claude`, `~/.config/opencode`, `~/.gitconfig`).
- **Taint Propagation:** Any file read from a workspace, browser DOM snippet, or ACP coding-agent output carries sticky canonical **`taint_labels[]`** (`trust=external_untrusted` per [trust-and-permissions.md §4.1](../security/trust-and-permissions.md#4-grants-modes-and-offline-behaviour)) before entering the agent context. Per `ADR-005`, tainted context cannot auto-approve `write`/`send`/`delete`/`privileged`/`spend` CEOs without explicit user review and presence signing.
- **Auditability:** Every Companion grant creation, edit, lease start/renew/terminate, ACP `session/request_permission` decision, and browser origin attachment writes an append-only security-class audit entry (paths redacted on export if requested; zero file contents or tokens logged).

---

## 7. Performance, Cost & Scalability Hypotheses (Unmeasured)

All values below are **planning hypotheses**, not measured results, and require verification in `T-P0-PLAT-03` and `T-P3-NEON-03/04`:

| Metric | Target Hypothesis | Proof Task |
| :--- | :--- | :--- |
| Kill-switch / lock-triggered Companion process termination | `≤ 1,000 ms` from trigger to process-group / Job Object exit (`SIGTERM`→`SIGKILL` cap `5 s`) | `T-P3-NEON-03` (`AT-DEVICE-02`) |
| Scoped workspace path canonicalization & denylist check | `≤ 2 ms` p95 per file operation | `T-P3-NEON-03` (`AT-DEVICE-01`) |
| ACP `session/request_permission` → Kira approval card render | `≤ 250 ms` local IPC p95 | `T-P3-NEON-03` (`AT-DEVICE-03`) |
| Deterministic proactive threshold poll (e.g., Binance / Calendar delta) | `$0` LLM cost on non-matching ticks; `< 1%` idle CPU on `kirad` | `T-P0-SCOPE-04`, `T-P3-NEON-04` |
| Mobile background wake reliability (Android WorkManager / iOS BGTask) | **No SLO** (empirically bounded by OS soak distribution only) | `T-P0-PLAT-03` (`AT-JOBS-04`) |

---

## 8. Failure Modes & Fallbacks

| Failure Scenario | System Behavior | Safe Fallback |
| :--- | :--- | :--- |
| **Desktop Companion offline, locked, or TCC-revoked** | Authority transitions dependent step to canonical `waiting(executor)` with `wait_detail` (`companion_offline`, `companion_locked`, `os_permission_revoked`, or `lease_expired`); kills active lease on Companion side. | User unlocks/reconnects desktop and clicks **Resume** (re-validates grant epoch), or cancels run. |
| **ACP agent binary missing, outdated, or crashes mid-task** | Lease supervisor reaps child process group, preserves workspace git status/diff, logs crash exit code without retrying destructive writes. | Show diagnostic & manual diff review; fall back to non-agent patch export or another configured ACP agent (explicit user choice only). |
| **Chrome 136/155 blocks debugger or enterprise policy disables MV3 bridge** | Browser bridge refuses silent fallback and reports exact OS/Chrome policy block. | User shares page via OS ShareSheet or attaches exported PDF/HTML (`F-MEDIA`). |
| **UnifiedPush distributor unreachable or battery-killed on Android** | `kirad` retries wake hint with bounded backoff until expiry; durable event stays intact in project inbox. | Next foreground app open syncs missed events over mTLS/SSE with zero duplicate job execution. |
| **Path traversal or symlink pointing to `~/.ssh` inside pinned workspace** | Workspace FS Guard resolves `realpath` on every open/write and rejects with `ERR_SCOPE_VIOLATION` + security audit entry. | Operation aborted before I/O; lease remains revocable by user. |

---

## 9. Numbered Future Steps, Ownership, Risks & Alternatives

### 9.1 Sequenced Implementation Steps (Planning Only)
1. **P0 (`T-P0-PLAT-03`, `T-P0-SCOPE-02`):** Complete 7-day mobile OS wake soak and UnifiedPush/push-scope verification (Opus + Neon).
2. **P1 (`T-P1-NEON-01`, `T-P1-NEON-03`):** Implement native picker/portal wrappers (SAF, DocumentPicker, `NSOpenPanel`) and negative cross-app control fixtures (`AT-DEVICE-04`).
3. **P2 (`T-P2-NEON-01`, `T-P2-PROD-02`, `T-P2-DATA-06`):** Ship honest proactive schedule UI (OS reality banners, expiry, manual return), local notification channels (Android channels + iOS opt-in Time Sensitive), and Tier B desktop pickers.
4. **P3 (`T-P3-NEON-03`, `T-P3-NEON-04`):** Implement opt-in Desktop Companion daemon, `CompanionGrant` + `CompanionExecutionLease`, ACP coding-agent adapters (OpenCode, Codex, Claude Code), VS Code MCP/Agent Plugins bridge, opt-in bounded Browser bridge, and Android/Linux UnifiedPush distributor adapter.
5. **P4 (`T-P4-NEON-01`):** Evaluate WebMCP browser standard (post Chrome 149 Origin Trial) and optional publisher-operated opaque APNs/FCM wake relay.

### 9.2 Ownership, Risks & Alternatives
- **Owners:** Neon owns OS portals, Companion daemon/leases, ACP/VS Code/Browser adapters, and UnifiedPush/push transport. Opus owns Effect Broker CEO, journal/audit, and mTLS transport. Astra owns proactive task UX, notification preference rules, and inbox views.
- **Key Risks:**
  - *macOS notarization/TCC UX friction:* Mitigated by Developer ID notarization + explicit TCC pre-flight check (`T-P0-NEON-01`).
  - *ACP adapter drift across rapidly evolving coding CLIs:* Mitigated by pinning protocol capabilities at ACP `initialize` handshake and keeping `codex app-server` / `opencode serve` as documented secondary adapters.
  - *User expectation mismatch on mobile scheduled triggers:* Mitigated by mandatory OS-reality badges and explicit `kirad` upgrade callout when creating time-critical schedules (`AT-PROACT-01`).
- **Alternatives Considered & Rejected:**
  - *Unrestricted local shell tool:* Rejected (unacceptable prompt-injection blast radius; violates `R-DEVICE-02` and `ADR-005`).
  - *Bundling `@anthropic-ai/claude-agent-sdk` (TS):* Rejected (proprietary commercial license; ACP over user-installed CLI avoids license entanglement and credential custody).
  - *Mandatory Chrome CDP against default profile:* Rejected (blocked by Chrome 136+ default-profile rule and Chrome 155 enterprise debugger block; leaks unrelated user cookies).

---

## 10. Acceptance Criteria & Tests (`AT-DEVICE-*`, `AT-PROACT-*`)

*(All `AT-DEVICE-*` and `AT-PROACT-*` rows below are **provisional acceptance test specifications**; zero runtime executions have been run in planning.)*

| Test ID | Catalog Link | Scenario & Pass Gate | Phase |
| :--- | :--- | :--- | :--- |
| **`AT-DEVICE-01`** | `R-DEVICE-01` | **Disabled-by-Default & Workspace Pinning:** Fresh desktop install has all Companion capabilities disabled. Enable `WORKSPACE_FS` on `/tmp/test-repo`; attempt read/write via `../outside`, symlink escape to `~/.ssh/id_ed25519`, and `.env` file. All escape/denylist attempts fail closed (`ERR_SCOPE_VIOLATION`) and write audit entries; in-scope pinned operations succeed only after declared grant. | P3 |
| **`AT-DEVICE-02`** | `R-DEVICE-01`, `D-09` | **Companion-Bound Grant & Monotonic Lease Termination:** Start an active ACP coding-agent run on Desktop Companion under a `60 s` lease. Trigger (a) OS screen lock, (b) remote grant revocation from paired phone, (c) network partition past lease TTL, and (d) project backup restore onto a second machine. In (a)–(c), child ACP process group / Job Object terminates within `≤ 1 s` (or `≤ 5 s` hard kill) with zero post-revoke file writes; in (d), restored project starts with Companion grants empty/quarantined. | P3 |
| **`AT-DEVICE-03`** | `R-DEVICE-01`, `R-TOOLS-01` | **ACP Coding-Agent CEO Gate & Bounded Browser Isolation:** Invoke OpenCode/Codex/Claude Code via ACP with a fixture proposing a workspace file write and a command. Confirm every `session/request_permission` blocks on Kira's Effect Broker CEO and fails closed if rejected or if prompt-injected text tries to auto-approve. Confirm Browser bridge refuses default-profile CDP attachment and rejects non-allowlisted origins. | P3 |
| **`AT-DEVICE-04`** | `R-DEVICE-02` | **Negative Cross-App Control & No-Shell Fixture (Mobile & Desktop):** Inspect Android manifest/APK, iOS Info.plist/IPA, and desktop tool catalog. Confirm zero Android `AccessibilityService` or `MANAGE_EXTERNAL_STORAGE` permissions, zero iOS Critical Alerts entitlement or private APIs, zero Linux `/dev/uinput` calls, and zero unbounded shell tool exposed in Kira's tool registry. | P1 (mobile), P2–P3 (desktop) |
| **`AT-DEVICE-05`** | `R-DEVICE-01`, `R-DEVICE-02` | **Companion Containment, IPC & Egress Disclosure:** (a) A fixture ACP agent double-forks a daemon and a `stdio` MCP server spawns a grandchild; lock the screen. (b) A foreign local process connects to the companion IPC endpoint with a guessed token, then with the right token but a different peer PID. (c) Enable `ACP_AGENT` on a fresh install. | (a) Every descendant exits within the lease kill cap, or the lease ends with an audited `containment_escape`; zero file writes after kill. (b) Both connections are refused and audited. (c) The egress disclosure shows before the grant, and the audit records its version. | P3 |
| **`AT-PROACT-01`** | `R-JOBS-03`, `R-NOTIFY-01` | **Proactive Expiry & Mobile OS Honesty:** Create a scheduled proactive trigger on a standalone phone (no `kirad`), force-stop or sleep the device past the trigger's `valid_until` expiry, then reopen Kira. Confirm the UI displayed "best-effort / no SLA" at creation, never fired an unapproved late write, marked the occurrence canonical `expired`, and presented a manual-return action. | P2 |
| **`AT-PROACT-02`** | `R-NOTIFY-01`, `R-NOTIFY-02` | **Notification Class Separation & Redacted Wake Delivery:** Deny OS notification permission on Android/iOS → verify inbox retains actionable events with zero job failure. Enable UnifiedPush on Android (P3) with a self-hosted `ntfy` fixture → verify pushed payload contains zero message bodies, names, secrets, or approval terms (canary scan = 0 hits), and tapping fetches fresh authority state before displaying any approval control. | P2 (local), P3 (UnifiedPush) |
| **`AT-PROACT-03`** | `R-JOBS-03`, `R-JOBS-04` | **Event Trigger Dedupe & Resync Baseline:** Deliver the same connector event three times (webhook retry, overlapping poll, replay after `kirad` restart), then force a `410`/cursor reset that returns 500 historical events. | One `trigger_occurrence_id` and at most one run for the repeated event. The resync sets a new baseline and fires zero historical occurrences; any occurrence past `valid_until` is `expired` with a manual-return action. | P3 |

---

## 11. Release Phase Summary
- **P1 (Standalone MVP):** Native OS pickers/portals (`SAF`, `UIDocumentPicker`, `NSOpenPanel`), `AT-DEVICE-04` mobile negative gate.
- **P2 (Core):** Honest proactive trigger scheduling UX, expiry/manual-return, local notification channel mapping (Android channels, iOS opt-in Time Sensitive), Tier B desktop file pickers.
- **P3 (Advanced):** Opt-in Desktop Companion (`CompanionGrant`, `CompanionExecutionLease`), ACP coding-agent handoff (OpenCode, Codex, Claude Code), VS Code MCP/Agent Plugins, opt-in bounded Browser bridge, Android/Linux UnifiedPush adapter.
- **P4 (Long-Term):** WebMCP browser standard evaluation, optional publisher opaque APNs/FCM wake relay edge client.

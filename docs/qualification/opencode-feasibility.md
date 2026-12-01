# OpenCode feasibility for Kira R1

Owner: Gemini 4 Neon (connectors). Date: 2026-12-01 (Africa/Cairo). Status: recommendation; no decision record yet.

**Verdict.**
- OpenCode is a **coding agent**, not an AI model provider. It calls third-party model providers with keys configured on the OpenCode host, runs its own tools (file read and edit, shell, web fetch) under its own permission rules, and offers a headless HTTP server and an Agent Client Protocol (ACP) mode.
- It does not fit Kira's provider abstraction (`InferenceAdapter`: request in, streamed tokens and tool calls out, Kira runs the tools). It has no OpenAI-compatible endpoint, and its sessions own their history and tool loop.
- **For R1, add no new OpenCode integration.** Reach OpenCode through the existing T3 Code integration (ADR-017): T3 Code lists OpenCode as one of its agent providers, and Kira already sends T3 a `modelSelection` when it launches a thread. That puts OpenCode behind the same pairing, approval, Inbox and audit paths that R1 already qualifies. Nothing on Kira's side changes.
- A direct OpenCode connector (Kira pairing with `opencode serve`) is a new integration type. If wanted, it is R2 scope and needs its own ADR.

Sources were read on 2026-12-01 and are dated there. Nothing here was run inside Kira; the T3 + OpenCode path is part of the live T3 agent test (T-R1-T3 lane), and its result is recorded in the [R1 end-to-end qualification report](r1-e2e-qualification-report.md), not here.

## 1. What OpenCode exposes (checked 2026-12-01)

| Surface | What it is | Source |
| --- | --- | --- |
| `opencode serve` | Headless HTTP server with an OpenAPI 3.1 spec at `/doc`. Flags `--hostname` (default loopback), `--port`, `--mdns`, `--cors`. HTTP basic auth only when `OPENCODE_SERVER_PASSWORD` is set (user defaults to `opencode`); otherwise the server is unauthenticated. | [opencode.ai/docs/server](https://opencode.ai/docs/server/) |
| Sessions and prompts | Create a session, post a prompt (asynchronous: returns once queued), list the session's messages, interrupt, list models and providers, answer permission requests. Events stream over SSE. | Server docs and the published OpenAPI spec |
| JS/TS SDK | `@opencode-ai/sdk`, a typed client generated from the same spec. No Kotlin SDK. | [opencode.ai/docs/sdk](https://opencode.ai/docs/sdk/) |
| ACP | `opencode acp`: Agent Client Protocol v1, newline-delimited JSON-RPC over stdio, for editors that host agents. | [opencode.ai/docs/acp](https://opencode.ai/docs/acp/) |
| Providers and keys | Providers come from the models.dev catalog. Keys are set on the OpenCode host (`/connect`, `opencode auth login`, or `opencode.json` provider entries that read environment variables). | [opencode.ai/docs/providers](https://opencode.ai/docs/providers/) |
| Permissions | Per-tool rules `allow`, `ask` or `deny` (edit, bash, webfetch and others); `ask` raises a permission request that a client answers. | [opencode.ai/docs/permissions](https://opencode.ai/docs/permissions/) |
| Package | npm `opencode-ai`, 1.19.6 latest on 2026-12-01. | npm registry |

Not verified: the docs' session-sharing page returned 404 on 2026-12-01, so how sharing behaves (and whether it uploads sessions to an OpenCode service) is not established here. A Kira integration would have to keep it off.

## 2. Fit with Kira's architecture

| Question | Answer |
| --- | --- |
| Is it a model provider? | No. It wraps providers. Registering it as a Kira provider would hide the real provider and model from Kira's usage ledger, budgets and "Answered by" label, and would run tools outside Kira's effect broker. |
| Streaming | Yes, as session events over SSE, not as a token stream for a request Kira owns. |
| Tool calling | OpenCode runs its own tools. Kira would see the results, not decide the calls; its effect, approval and egress brokers would not cover them. |
| Model discovery | Yes (model and provider listings on the server), for models configured on the OpenCode host. |
| Conversation management | OpenCode owns session history. Kira's journal would hold a mirror at best, which conflicts with "Kira owns durability" for anything Kira must recover. |
| Auth and BYOK without a Kira server | Possible: the user runs `opencode serve` on their own machine with their own provider keys; Kira would pair with it directly. No Kira server is needed. But the server's only protection is optional basic auth on plain HTTP, so anything beyond loopback needs a tunnel or TLS proxy, and the password becomes a credential Kira stores. |
| Integration type | An external **agent integration**, the same kind as T3 Code, not a provider and not an MCP server. |

## 3. Options

1. **Through T3 Code (recommended for R1).**
   - T3 Code lists OpenCode as a supported agent provider ([pingdotgg/t3code README](https://github.com/pingdotgg/t3code); support added in [pingdotgg/t3code#1758](https://github.com/pingdotgg/t3code/pull/1758)).
   - Kira already launches T3 threads with `modelSelection {instanceId, model}` (`T3McpTransport.launchThread`), so picking an OpenCode instance is a value, not new code.
   - Pairing, the T3 approval rules, Inbox notifications, cancellation and the audit trail stay as R1 already tests them.
   - Limit: T3 does not let outside agents answer T3's own approval prompts ([T3 integration §verdict](../production-plan/t3code-integration.md)), so OpenCode's `ask` prompts are answered in T3 Code, not in Kira.
2. **Direct connector to `opencode serve`.** A new integration: pairing, credential storage, an SSE client, permission round trips, and mapping sessions to Kira chats or runs. It duplicates what T3 already provides and adds an unauthenticated-by-default server to the trust model. R2 at the earliest, with its own ADR.
3. **ACP.** Needs Kira to spawn and host the agent process locally. That fits desktop only, never mobile, and the in-process agent hosting it implies is outside R1's scope.
4. **As a model provider.** Rejected: it is not one (section 2).

## 4. Security notes for any later direct connector

- Require `OPENCODE_SERVER_PASSWORD` and refuse an unauthenticated server unless it is on loopback; store the password with the other connector secrets.
- Send traffic through `EgressBroker` only, with the SSRF guard's private-address rules applied as for T3.
- Default OpenCode's permission rules to `ask` for edit and bash, and map those requests to Kira approvals before Kira answers them.
- Keep session sharing off, and treat OpenCode's tool output as untrusted content (prompt-injection boundary), as for T3 transcripts.

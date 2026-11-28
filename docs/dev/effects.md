# Effects, approvals and the CEO schema

Owner: Opus 5.5 (High). Date: 2026-11-28. Status: implemented in `domain/tools` (T-R1-SEC-04). CI evidence is tracked in the [implementation status](../production-plan/implementation-status.md).

Every external write in Kira is an *effect*. The effect broker (`dev.kira.domain.tools.effects.EffectBroker`) owns its life cycle, following [architecture §6.4–6.6](../production-plan/phase-1-architecture.md#64-effect-broker-and-approvals) and ADR-013.

## Canonical effect object (CEO)

The CEO is a JSON object canonicalized with RFC 8785 (`dev.kira.core.crypto.CanonicalJson`). It is stored in `effect.ceo_json`, and its lowercase hex SHA-256 is stored in `effect.ceo_hash`. An approval records the hash it approved. Consuming the approval checks that hash in the same statement.

| Member | Type | Meaning |
| --- | --- | --- |
| `kind` | string | Effect class, for example `t3.send_message` or `mcp.call` |
| `tool` | string | The proposing tool. Standing rules match on it. |
| `target` | string | What the effect acts on, for example `machine/thread` or `server/tool` |
| `args` | object | The exact payload sent to the target |
| `space_id` | string | Owning space |
| `run_id` | string or null | The orchestrator run, when there is one |
| `taint` | boolean | True when untrusted content had entered the run when it proposed this effect |
| `created_at` | integer | Proposal time, Unix milliseconds |
| `expires_at` | integer | `created_at` + 10 minutes |

**Numbers.** Every number in a CEO must be an integer within ±(2^53 − 1). RFC 8785 serializes such integers as plain decimals, so the canonical form is the same on every platform. Fractional or larger values travel as strings. The broker rejects any other number, and no effect row is written.

## States

`proposed` → `awaiting_approval` or `approved` (standing rule) → `dispatching` → `succeeded`, `failed` or `outcome_unknown` → `reconciling` → `reconciled_succeeded`, `reconciled_failed`, or back to `outcome_unknown`. The user can then mark an unknown outcome `user_resolved`. `denied` and `expired` are terminal.

- **Single use.** `beginDispatch` consumes the approval and moves the effect from `approved` to `dispatching` in one transaction. A second dispatch, or a replayed approval, fails.
- **Expiry.** A proposal or an unused approval older than `expires_at` becomes `expired`. The caller proposes again, and the new effect names the old one in `supersedes`.
- **Honest outcomes.** Only a trustworthy receipt gives `succeeded` or `failed`. A timeout, an exception, cancellation or process death during dispatch gives `outcome_unknown`. Startup recovery turns `dispatching` rows into `outcome_unknown`. Nothing is retried automatically.
- **Reconciliation.** Each adapter may register a `Reconciler`, for example T3 looking for the `clientRequestId`. Effects that no reconciler can settle stay unknown, and the user decides.

## Approvals, standing rules and taint

- Only the `ApprovalSheet` capability can approve, deny or resolve. The orchestrator and the voice session receive the `EffectProposer` capability, which cannot approve (AT-LIVE-04).
- A standing rule matches the tool and a target selector: an exact target, or a prefix ending in `*`. It can carry an expiry.
- **Taint always forces a fresh approval.** A run is tainted when one of its tool calls is stored as tainted (`url_read`, `web_search`, MCP, T3 transcripts) or when the orchestrator marked it, for example for an attachment. Standing rules are ignored for tainted runs, and a tainted effect cannot create a standing rule.

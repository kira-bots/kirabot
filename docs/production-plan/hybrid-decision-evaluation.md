# Hybrid decisions: provider models on a deterministic baseline

Owner: Sol 6.2 (lead), written by Opus 5.5, updated by Gemini 4 Neon. Date: 2026-12-06 (Africa/Cairo). Status: steps 1–3 implemented in [#214](https://github.com/kira-bots/kirabot/pull/214), [#219](https://github.com/kira-bots/kirabot/pull/219), [#222](https://github.com/kira-bots/kirabot/pull/222), and [#223](https://github.com/kira-bots/kirabot/pull/223), and confirmed on fresh unseen `final6` ([47627191139](https://github.com/kira-bots/kirabot/actions/runs/47627191139): Arabic Recall@5 90.7%, 95% CI 86.8–93.5%, every dialect & Franco-Arabic ≥ 85.0%, `SLOW_ROUTE` misses 8/36). The 600 ms AT-ORCH-06 planner budget stays unchanged pending an explicit owner product decision.

**Question.** Kira could keep its deterministic decisions as the baseline and fallback, and let the provider the user configured make its own decisions on top: memory retrieval, memory extraction, tool selection, planning, routing and orchestration. Provider decisions would be validated before they run and would fall back on failure, timeout or invalid output. New providers would plug in without core changes, and providers need not agree with each other. Would that solve the open R1 problems, and what does it cost in accuracy, latency, tokens and reliability?

**Short answer.**
- Most of this architecture already exists. Model decisions with a deterministic floor, validation and typed fallback are how retrieval planning, extraction, the hard-case query rewrite and tool calls work today (§1).
- The extra intelligence it would add is not what limits Kira now. The open retrieval problem is latency: the provider's plan arrives after the 600 ms budget. Plan quality is not the limit (§2).
- Three changes are worth making (§4):
  1. A provider decision profile, so a new provider plugs in as data, not code. This is the real gap.
  2. Planner latency work, so provider decisions land more often.
  3. A measured, per-provider extraction model.
- A general "every decision asks the provider first" layer would add a model call to the critical path of decisions T0 already makes well. On the evidence below that costs latency and tokens for no accuracy gain.

## 1. What Kira already does

| Decision | Provider part | Baseline and fallback | Validation before it acts | Where |
| --- | --- | --- | --- | --- |
| Whether to retrieve, what to search for, which tool groups | T1 `ContextPlanner` on the Fast route (or the account's planner model), strict JSON schema, hedged calls | T0 `DeterministicRouter` plan. On any failure the turn uses it, and a question in a Space with memories still searches with its own words (#184). | Strict schema parse. Merged with T0, so T1 can add searches and tools but never drop T0's deterministic signals. Typed `PlannerFallbackReason` for every miss. | `RouterAndPlanner.kt`, `TurnRouter.kt` |
| Query rewrite for hard cases (Arabic dialects, Franco) | One planner-model call, only when a memory turn found nothing | No rewrite; the turn keeps what it found | Strict schema; sees only the user's text, never a memory | `ContextPlanner.rewrite` |
| Memory extraction | Fast-route call after the turn, strict schema | No memory written | `CandidateGate`, `MemoryExtractionProcessor`: hedged statements wait for confirmation, contradictions are held, sensitive facts are held, so nothing uncertain becomes a confirmed fact | `ExtractionPipeline.kt` |
| Tool selection and multi-step work | The user's chat model, by native function calling | The model is offered only the tool groups the plan allowed (`ToolSubsetter`) | Effect broker and approvals run every write; uncertain results end `outcome_unknown` and are never retried | `Orchestrator.kt`, `core/effects` |
| Whether T1 runs at all; small talk | None, on purpose | T0 rules | — | `DeterministicRouter` |

Providers already decide differently. OpenAI plans with `gpt-5.4-mini` and three hedged calls; Gemini plans with `gemini-3.5-flash-lite` and two (planner-bench [46801388844](https://github.com/kira-bots/kirabot/actions/runs/46801388844)). The proposal's principles are already the design: the baseline is kept, decisions are validated, failures fall back, and providers need not agree.

What is missing is the plug-in seam. The planner model per dialect (`PLANNER_MODELS`), the hedge count per model (`PLANNER_HEDGE`), the reasoning-effort rule (model-name prefixes) and the 600 ms budget are constants in `ContextPlanner`'s companion. A provider that is not OpenAI or Gemini (Anthropic, OpenRouter, a local OpenAI-compatible server) has no planner model, gets the default hedge and is never measured. Adding one means editing the orchestrator.

## 2. What limits Kira now

**Retrieval misses are mostly planner latency, not decision quality.**
- On the `final4` tuning rerun (run [47608220249](https://github.com/kira-bots/kirabot/actions/runs/47608220249)), 60 questions were searched but missed on the chat path. In 58 of them the provider's plan was not used: 41 were `SLOW_ROUTE` (T1 paused after 4 of 5 calls missed the budget) and 17 were `TIMEOUT`. The eval asks questions back to back, which makes pauses chain more than in normal use.
- The planner held-out set ([46802847658](https://github.com/kira-bots/kirabot/actions/runs/46802847658)) shows the same thing. When a plan does arrive in time it is good: memory decisions 77–78%, against 64% for T0 alone. But 16–23% of turns miss 600 ms, and the late answers mostly land at 600–720 ms ([acceptance report §3](../qualification/r1-acceptance-report.md#3-t1-planner-model-hedging-and-the-600-ms-budget)).
- Asking a *stronger* model to decide makes this worse. `gpt-4o-mini` planned within budget on 0–2% of turns, against 84–92% for `gpt-5.4-mini` with three calls. Larger models answer later still. In this design "use the provider's intelligence" has to mean "the provider's fastest model that decides well", which is what the planner-model table already encodes.

**Other open problems are outside this architecture.**
- AT-ORCH-01 (small talk in one call: 4/6, then 34/38) fails when T1 is *asked* about a greeting. Adding model decisions adds calls; the fix is in T0's rules.
- iOS touch targets (#137 and the other UI issues), durability (#209), effect cancellation (#210), the T3 callback (#106) and barge-in (#114) are not decision problems.

## 3. Trade-offs

Measured numbers carry a run. Everything else is a hypothesis with the proof gate named.

| | Provider decision on the critical path (retrieval plan) | Provider decision after the turn (extraction) | Provider decision on every routing step (not recommended) |
| --- | --- | --- | --- |
| **Accuracy** | Measured gain: recall@5 as deployed 32% (T0) → 56–63% on held-out; Arabic and Egyptian from 0/10 to 3–6/10. Bounded by how many plans arrive in time. | Depends on the model. The live extraction eval runs `gpt-4o-mini`; a better model per provider is untested. Gate: extraction eval per provider on a fresh split. | None shown. T0 meets tool selection and over-retrieval on held-out 2 (94.3% selection, 1.4% outside labels). A model would only add disagreement to check. |
| **Latency** | Up to 600 ms more first-token time on memory turns. First reply p50 557 ms end to end ([46800000449](https://github.com/kira-bots/kirabot/actions/runs/46800000449)). | None for the user; it runs after the reply. | One more call on every turn, so roughly +500–900 ms p50 to first token (hypothesis from the planner p50s above). This breaks AT-ORCH-06. |
| **Tokens and cost** | $0.32 (flash-lite, 2 calls) to $1.07 (gpt-5.4-mini, 3 calls) per 1,000 plans. Hedging pays for the calls it cancels. | One call per extraction window; a larger model multiplies the price per call. | One call per turn, plus hedges. |
| **Reliability** | The floor is kept: every miss falls back to T0 with a typed reason, and the merge never drops T0's signals. The risk is only lower recall on a miss. | Gates keep uncertain or contradicting facts out. A failed call writes nothing. | More moving parts. Each provider's decisions need their own eval runs to stay trusted. |
| **Safety** | Unchanged: the planner proposes searches inside the active Space and sees no memory. | Unchanged while the processor's gates stay the authority. | A model choosing tool scopes before the call widens what reaches the main model; approvals still hold, but over-exposure grows. |

**The cost of non-identical decisions is evaluation, not runtime.** Each provider-and-model pair that decides needs its own dev, held-out and fresh-final runs, or Kira ships unmeasured behaviour. With keys for OpenAI and Gemini only, Anthropic, OpenRouter and local models cannot be qualified yet. Until they are measured they should run on the baseline.

## 4. Recommendation

1. **Provider decision profile (do now, no behaviour change).** Move the planner model, hedge count, reasoning control, structured-output support and measured within-budget rate out of `ContextPlanner`'s constants into a `DecisionProfile` that each provider adapter or the model catalog declares. A provider with no profile uses the route's own model with the defaults, as today. Proof: offline tests that the OpenAI and Gemini profiles give exactly today's requests, and that a new dialect plans without any orchestrator change.
2. **Make provider plans land more often (measure on dev, confirm on a fresh `final6`).**
   - Start the fallback memory search concurrently with T1, so a planner miss costs no extra wait. This is latency only.
   - Keep a plan that arrives late in the topic cache, so the follow-up turn on the same topic uses it.
   - Tune the slow-route pause per profile. On `final4` it accounted for 41 of 58 misses; its 4-in-5 rule was set on OpenAI.
   - A per-profile budget above 600 ms (for example 720 ms, where most late plans land) would recover most timeouts. It changes AT-ORCH-06, the first-token latency contract, so it is a product decision, not an engineering one.
3. **Per-provider extraction model (after 1).** The profile may name an extraction model. It is adopted only where the extraction eval shows a gain on a fresh split, and the processor's confirmation gates stay the authority.
4. **Do not build:**
   - a model call that decides whether to call the planner;
   - model-chosen tool scopes before the main call (the main model already selects tools itself, inside the scopes);
   - any path that lets a provider decision skip the schema check, the T0 merge or the memory gates.

**Will it improve Kira's intelligence?** Yes, where Kira already uses provider intelligence and it is currently lost to timeouts: retrieval planning and the Arabic hard cases. It would also let providers that are not measured yet contribute once they are measured. It will not fix the UI, durability or small-talk issues. And on the evidence above, it does not justify a model call on decisions that T0 already gets right.

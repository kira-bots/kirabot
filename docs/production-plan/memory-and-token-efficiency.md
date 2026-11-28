# Memory, retrieval and token-efficiency design (deliverable G)

Author: Opus 5.5 (High). Date: 2026-11-28 (Africa/Cairo). Status: accepted planning input. The decision is [ADR-015](../decisions/production-phasing.md#adr-015-automatic-provenance-first-personal-memory-with-hybrid-retrieval). Every number below is a target or an estimate, to be measured by T-R1-QA-01. None has been measured yet.

## 1. Goals

1. Remember useful things **without being asked**, and only things the user actually said or confirmed.
2. Retrieve relevant context **automatically and only when it helps**.
3. Detect changed preferences and contradictions, keeping history and provenance.
4. Never invent memories. Every "you told me" has a source.
5. Spend tokens where they buy quality, and measure it against a naive baseline.

## 2. Design choices and alternatives

| Question | Options considered | Choice and reason |
| --- | --- | --- |
| Where memory lives | Separate vector database. Graph database. SQLite tables plus FTS5 plus vectors in the same encrypted store. | **The same encrypted SQLite store.** One key, one backup, one deletion transaction, no extra service. The scale (≤ 100k items per user) fits brute-force vector search on phones. |
| Memory interface for the model | MCP server exposing memory. Native typed tools. Raw SQL. | **Native typed tools** in R1. They are faster (in-process), easier to secure and need no transport. Raw SQL is **never** exposed. An MCP facade over the same service is an R3 option for external agents ([ADR-015](../decisions/production-phasing.md#adr-015-automatic-provenance-first-personal-memory-with-hybrid-retrieval)). |
| Extraction approach | (a) Explicit "remember" only (original plan). (b) Model self-edits memory through tools during the reply (the MemGPT and Letta pattern). (c) Post-turn background extraction with an add, update or noop decision (the Mem0 pattern). (d) A temporal knowledge graph (the Zep and Graphiti pattern). | **(c), with bitemporal validity borrowed from (d)**, stored relationally. Background extraction keeps the reply fast and the main prompt small. A separate small model with a strict schema is easier to evaluate than self-editing. Explicit `memory_save` stays available to the main model for "remember this". |
| Embeddings | On-device model. Provider embeddings. None. | **Provider embeddings** from the user's configured routes in R1: OpenAI `text-embedding-3-small` with `dimensions=512`, Gemini embedding with reduced output dimensionality, or a local OpenAI-compatible server (for example `bge-m3`, which handles Arabic well). **If no embedding route exists** (for example Anthropic only), Kira falls back to FTS plus query expansion by the Fast model. On-device embeddings are R2. |
| Vector index | `sqlite-vec` 0.1.9 (pre-1.0, needs a custom SQLite build on each platform). Brute force in Kotlin. | **Brute force** over int8-quantized 512-dim vectors. 50k vectors are about 25 MB, and a scan is estimated at ≤ 40 ms on a mid-range phone (measured in T-R1-MEM-04). `sqlite-vec` is the switch if vectors exceed 200k or the scan exceeds 100 ms at p95. |
| Hybrid ranking | Weighted score sum. Reciprocal rank fusion (RRF). Learned reranker. | **RRF** (k = 60) over FTS5 bm25 and vector cosine, then recency and type priors. An optional LLM rerank only for `memory_search` calls by the main model when more than 20 candidates exist. |

## 3. Data model

```
memory_item(
  id ULID PK, space_id, scope ('personal'|'space'), type, subject, predicate, value_text,
  value_json NULL, display_text, language, confidence REAL, sensitivity ('normal'|'sensitive'),
  status ('active'|'superseded'|'retracted'|'pending_confirmation'),
  valid_from NULL, valid_to NULL,            -- world time: when the fact holds
  recorded_at, updated_at,                   -- system time: when Kira learned/changed it
  superseded_by NULL, origin ('auto'|'explicit'|'edited'), pinned BOOL, last_used_at, use_count,
  lineage_id, epoch)
memory_source(memory_id, message_id, quote_span_start, quote_span_end, role ('user'|'tool'), extracted_by_route, created_at)
memory_history(memory_id, change ('created'|'updated'|'superseded'|'confirmed'|'retracted'|'edited'),
  before_json, after_json, reason, at, by ('auto'|'user'))
embedding(owner_kind ('memory'|'summary'|'note'), owner_id, model_id, dims, scale REAL, vec BLOB int8, created_at)
memory_fts(text_norm)                        -- external content over display_text + subject + value_text (normalized)
deletion_log(owner_kind, owner_id, at)       -- no content; proves deletion for exports/audit
```

**Types:** `preference`, `fact` (about the user), `person`, `project`, `decision`, `commitment` (task or promise with an optional due date), `date` (birthday or anniversary), `instruction` (how the user wants Kira to behave), `context` (derived from a connected tool, with its source).

**Subject and predicate keys** make contradiction detection structural. Examples: `user.preference.drink → tea`, `user.home_city → Cairo`, `project.kira.deadline → 2027-03-01`. They are normalized by the extractor against a controlled vocabulary plus free-form fallback keys.

## 4. Extraction pipeline

The trigger is an outbox job after each completed exchange, debounced for 20 s so that a fast back-and-forth is processed once. It is skipped for incognito chats, when memory is paused, and for messages marked "never remember".

1. **Candidate gate (no model).** Skip when the user message is under 4 words with no first-person or entity pattern, or is purely a question about external facts.
2. **Extract (Fast route, JSON schema).** Input:
   - The user message or messages since the last extraction.
   - The assistant reply, **as context only**.
   - The top 10 existing memories for related subjects, from a hybrid search on the message.

   Output, a list of:

   ```json
   {"op":"ADD|UPDATE|SUPERSEDE|CONFIRM|NOOP|ASK","type","subject","predicate","value","quote","valid_from?","valid_to?","sensitivity","confidence","target_memory_id?"}
   ```

   The extractor prompt has hard rules:
   - Only facts **stated or confirmed by the user**.
   - `quote` must be a verbatim span of a user message.
   - Never derive from the assistant's text.
   - Mark health, finance, religion, relationships, sexual orientation, political views, precise location, government IDs and credentials as `sensitive`.
3. **Verify (deterministic).**
   - The quote must occur in a user message of this window. Otherwise drop the candidate. This is the anti-invention check.
   - Confidence must be at least 0.7.
   - Credentials or secrets matched by pattern are dropped always.
   - Sensitive items become `pending_confirmation`.
4. **Decide.**
   - `ADD`: insert, with source and history.
   - `UPDATE`: same subject and predicate, compatible refinement. Edit with history.
   - `SUPERSEDE`: a clear change ("I moved", "not anymore", "now I prefer"). Set the old `valid_to = now`, `status = superseded` and `superseded_by`. Insert the new item.
   - `CONFIRM`: bump confidence and `last_used`.
   - `ASK`: an ambiguous conflict. Create `pending_confirmation` and an inline card.
   - `NOOP`: nothing.
5. **Index.** In the same transaction: FTS row and history. Embedding is a follow-up outbox job.
6. **Surface.** A "Remembered" chip on the source message, which can be undone for 24 h with one tap. `ASK` cards appear inline under the reply and in the inbox.

Duplicate detection: before an `ADD`, check for the same subject and predicate, or a vector cosine of at least 0.92 against an active item of the same type. A match becomes `CONFIRM` or `UPDATE`.

Policy settings: auto-save on or off, "ask before saving anything" mode, sensitive categories (always ask, the default; or never save), and per-space isolation.

## 5. Retrieval

A **per-turn retrieval plan** comes from the T1 planner ([architecture §6.2](phase-1-architecture.md#6-orchestrator-and-routing)) or, when T1 is off or skipped, from heuristics:

| Signal | Retrieval |
| --- | --- |
| The message references the past ("last time", "you said", "as before", a known entity name) | History and memory |
| A personal question ("what do I…", "my…") | Memory |
| A known project, person or machine name in the message (dictionary match from memory subjects and T3 machine and project names; no model) | Memory for that subject. T3 cache when it is a machine or project. |
| Small talk, or a generic knowledge question with no personal reference | None (profile block only) |
| The same topic hash was retrieved within the last 3 turns | Reuse the cached retrieval set |

**Hybrid search.**

1. Run FTS5 (normalized query, bm25, limit 30) and vector search (query embedding, cosine, limit 30) in parallel.
2. Fuse with RRF.
3. Apply priors:
   - Active only, with superseded items excluded unless the query is historical.
   - Type boost from the planner's intent.
   - Recency decay with a 90-day half-life for `context`. None for `preference` or `fact`.
   - Pinned items get a boost.
4. **Relevance threshold.** Include an item only if it is in the fused top 8 **and** its vector cosine is at least 0.35 or its FTS rank is in the top 3. This prevents padding the prompt with weak matches.

The query embedding is cached by normalized-text hash for 10 min.

**Profile block (always on).** Up to 12 pinned or high-use `preference`, `instruction` and stable `fact` items, at most 300 tokens. It is recomputed only when one of them changes, so it stays inside the cached prompt prefix.

**History search.** FTS over messages, plus vector search over **conversation summaries** (one per chat segment of about 12 turns), not every message. This bounds embedding cost and still finds older discussions. Snippets are limited to about 120 tokens each, with at most 5 per turn.

**Grounding rule.** Retrieved items are inserted with their IDs and dates (`[m:01H… · 2026-10-02] prefers tea`). The system prompt requires citing an ID when stating something the user said. A post-check scans the reply for patterns like "you told me" or "you said" and, if no ID is cited, appends a subtle "not found in memory" note or asks the model to rephrase (bounded to one retry). This enforces M-06.

## 6. Context assembly and token budget

Prompt layout, designed for provider prefix caching:

```
[1] System core (identity, rules, citation rule)                 ~600 tok   stable   ← cache breakpoint A
[2] Tool schemas (subset for this space; sorted, stable JSON)     ≤1,200     stable   ← (part of A)
[3] Profile block + space instructions                            ≤600       rarely changes ← breakpoint B
[4] Rolling conversation summary (if compacted)                   ≤600       changes per compaction ← breakpoint C
[5] Verbatim history since last compaction (append-only)          ≤3,000     grows; prefix-stable ← breakpoint D (end of last assistant msg)
[6] This turn: retrieved context block (memories, snippets, T3 digest, tool notes)  ≤1,000, only if retrieval ran
[7] User message (+ attachments)
```

Rules:

- **Append-only history.** Layers 1–5 change only by appending, except at compaction. So every provider's prefix cache hits:
  - Anthropic: explicit `cache_control` at breakpoints A, B, C and D (at most 4).
  - OpenAI: automatic prefix caching, with `prompt_cache_key` = chat ID.
  - Gemini: implicit caching. Explicit `cachedContents` only for prefixes over 32k tokens, such as a large attached PDF reused across turns.
- **Compaction in blocks.** When layer 5 exceeds 3,000 tokens, or every 12 turns, the oldest turns of layer 5 are folded into layer 4 by the Fast route (an incremental summary: previous summary plus folded turns). Fewer compactions mean fewer cache invalidations. Compaction rewrites layer 4 and shortens layer 5, so one turn pays cache-write cost.
- **Retrieved context goes last** (layer 6, inside the current user turn), so retrieval never invalidates the cached history.
- **Tool results** are stored in full in the store but enter the context **filtered**:
  - Structured fields first, with text excerpts capped at 1,500 tokens per result.
  - Larger results are summarized by the Fast route, with a pointer the model can expand with a follow-up `tool_result_page(id, page)`.
  - Results from earlier turns are replaced by one-line digests.
- **Tool subsetting.** Only tools enabled for the space, and plausible for the planner's intent, are sent. The base set is always sent (memory, history, datetime, calculator, notes, reminders). T3 tools are sent when T3 is mentioned or the chat is bound, MCP tools when the server is in scope, web tools when web is enabled. The schema order is stable, so the cache stays valid.
- **Model routing.** Titles, extraction, summaries, T3 delta summaries, planner and query expansion go to the Fast route. Chit-chat and simple recall may use the Fast route if the user enables "economy" mode. The default keeps Main for all user-facing answers, so quality is not sacrificed by default.
- **No redundant calls.**
  - One extraction per debounce window.
  - Titles only once, and after a topic shift.
  - Summaries only at compaction.
  - T3 summaries reuse checkpoints.
  - Retrieval sets are cached per topic hash.
  - Embeddings are cached by content hash.
  - Identical tool calls within a turn are deduplicated.
  - Independent read tool calls are batched in parallel.

## 7. Voice efficiency

- Live voice keeps its session instructions small: about 1,500 tokens of profile plus chat summary, with tools limited to the voice subset (about 8 tools).
- Heavy reasoning happens through `ask_kira` on the Main text route, which returns a short spoken-style answer. Audio tokens are not spent on long deliberation.
- Session rollover carries a text summary, not replayed audio.
- Voice messages transcribe once. The transcript is the canonical text, and audio is sent to the model only when "send audio" is on.

## 8. Deterministic shortcuts (zero model calls)

| Request | Path |
| --- | --- |
| "Which agents are still working?" or "status of my machines" | Aggregate the T3 cache and refresh stale machines in parallel. Render a table. The model phrases a one-liner only in a conversational context. |
| "What's my <known subject>?" when one active memory matches exactly with high confidence | Answer from the memory template with a citation. The model is skipped in economy mode, and otherwise gets a 1-item context. |
| Time, date, unit and math | Pure tools |
| Reminder creation from the reminder form, search, rename, archive | UI operations |

## 9. Benchmarks and targets

**Workloads.** Bilingual fixtures live in `testing/eval/`. They are synthetic data, licensed CC0, and authored for Kira.

| ID | Workload |
| --- | --- |
| W1 | Daily chat: 20 turns, 3 memory-dependent questions, 1 web question |
| W2 | Long project chat: 80 turns, 4 compactions, 10 back-references |
| W3 | Memory recall: 300 seeded memories, 60 questions (30 English, 30 Arabic) |
| W4 | Preference change: 40 contradiction scenarios (clear, ambiguous, temporal) |
| W5 | T3 catch-up: 3 machines, 12 threads, deltas of 50–400 items, "what changed since yesterday" |
| W6 | T3 status: 3 machines with mixed statuses, 10 status queries |
| W7 | Live voice: 10-minute session, 20 turns, 3 tool calls (English and Arabic variants) |
| W8 | Voice message: 60 s recording, transcription and reply |
| W9 | Research: web search, 2 URL reads, summary |
| W10 | MCP: 10 tasks against the fixture MCP server |

Baselines:

- **Naive**: full history, all memories, all tool schemas, raw tool results, Main route for everything.
- **Kira-T1-off**: the model decides retrieval through tools.
- **Kira default.**

| Metric | Target | Measured on | Acceptance |
| --- | --- | --- | --- |
| Uncached input tokens per ordinary turn at turn 20 | Median ≤ 2,500. Total input median ≤ 5,000, p95 ≤ 9,000. | W1, W2 | AT-TOK-01 |
| Prompt-cache hit ratio (input tokens) | ≥ 60% on cache-capable routes | W1, W2 (nightly live) | AT-TOK-02 |
| Summary fact retention after compaction | ≥ 95% | W2 | AT-TOK-03 |
| Token savings vs naive | ≥ 60% input tokens, answer-quality drop ≤ 2 points (1–10 LLM-judge plus human spot check) | W1, W2, W9 | AT-TOK-04 |
| Memory extraction precision and recall | ≥ 0.90 and ≥ 0.70; 0 invented; 0 unconfirmed sensitive | W3, W4 and the extraction set | AT-AMEM-01 |
| Contradiction handling accuracy | ≥ 90% correct op (supersede, ask or noop); 0 silent overwrites of high-confidence items | W4 | AT-AMEM-03 |
| Relevant-context recall@5 | ≥ 0.85 (English and Arabic separately) | W3 | AT-AMEM-04 |
| Unnecessary retrieval rate | ≤ 15% of turns retrieve with nothing used | W1 | AT-ORCH-02 |
| Kira overhead before the first provider byte (TTFT) | p50 ≤ 150 ms (no planner), ≤ 600 ms (planner) | W1 (CI benchmark) | AT-ORCH-06 |
| Local tool invocation overhead | p95 ≤ 50 ms | Microbenchmark | AT-ORCH-06 |
| T3 status-query latency | p95 ≤ 2.5 s warm, ≤ 6 s cold | W6 | AT-T3-09 |
| T3 delta summary correctness | ≥ 95% | W5 | AT-T3-03 |
| End-to-end live-voice latency | p95 ≤ 1.2 s end-of-speech to first audio | W7 (HW) | AT-LIVE-01 |
| Cost per workflow | Recorded per route. Hypotheses below. | All (nightly live) | AT-TOK-05 |

**Cost hypotheses** are written as formulas. The prices come from the signed catalog at measurement time, and no figure is promised.

- W1 (20 turns): about 20 × (2.5k uncached + 2.5k cached input + 400 output) tokens on Main, plus about 25 Fast calls × 1k tokens. With typical mid-tier prices, this is expected to be **an order of magnitude below the naive baseline at turn 20+**, because naive input grows linearly per turn and Kira's stays roughly flat.
- W5: a delta of 200 items × 4,000 characters maximum → about 15–40k input tokens on Fast for the first summary. Later checks cover only the new items. The naive approach is to re-read the full thread each time.
- W7 on `gpt-realtime-2.1-mini` (audio $10 per 1M input, $20 per 1M output, per OpenAI pricing on 2026-11-28): the hypothesis is **$0.15–0.40 per 10-minute session**. It depends on the speaking ratio, the growth of the audio context and the cached-audio discount. It is measured in W7. `gpt-realtime-2.1` costs about 3× more, and Gemini Live is measured separately.
- W8: `gpt-4o-mini-transcribe` is about $0.003 per minute (secondary sources), plus one W1-style turn.

## 10. Deletion, privacy and portability

- **Forget** (an item) deletes it in one transaction: the item, its FTS row, its embedding rows, and its source links. A `deletion_log` entry is written. Summaries that quoted the item are flagged for regeneration at the next compaction, and the profile block is recomputed.
- **Forget everything about X:** subject-based bulk delete with a preview.
- **Delete a chat:** memories whose only source is that chat are listed and the user chooses keep or delete (the default is keep, with "source deleted" shown).
- **Export:** memory JSON with sources (message IDs and quotes) and history.
- **Incognito** chats are never extracted and are never retrieved from.
- **Space isolation:** an isolated space's memories have `scope = space` and are only retrievable inside that space. A test enforces it (AT-AMEM-06).
- **Raw database access:** none, for any model. Tools take typed arguments (query string, type filter, limit ≤ 20) and return items within the caller's scope.

## 11. Evaluation method

- The eval harness (T-R1-QA-01) runs each workload against **recorded fixtures** in CI for determinism. Nightly runs use **live routes** with protected secrets.
- Scorers:
  - Exact-match where possible: memory op, cited IDs, retrieval recall.
  - LLM judge, with a fixed judge model and rubric, for answer quality. A 10% human spot check happens at each milestone gate.
- Arabic and English are scored separately. A regression of more than 3 points on any metric fails the nightly run and opens an issue.
- The eval datasets are versioned. Changing a dataset requires a note in the eval changelog, so metric changes stay attributable.

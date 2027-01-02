package dev.kira.domain.orchestrator

import dev.kira.core.common.ArabicNormalizer
import dev.kira.core.common.KiraClock
import dev.kira.core.database.KiraStore
import dev.kira.core.database.SearchQuery
import dev.kira.core.database.toModel
import dev.kira.core.model.ChatId
import dev.kira.core.model.MessageId
import dev.kira.core.model.MessageRole
import dev.kira.core.model.RouteId
import dev.kira.core.model.SpaceId
import dev.kira.core.model.ThreadStatus
import dev.kira.domain.tools.effects.EffectRequest
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put

const val SURFACED_THREAD_SETTING_PREFIX = "ui.surfaced_thread."
const val EXCLUDED_CONTEXT_SETTING_PREFIX = "ctx.excluded_msg."
const val THREAD_PARENT_CONTEXT_PREFIX = "thread.parent_context."
const val THREAD_EFFORT_SETTING_PREFIX = "thread.effort."
const val THREAD_SYSTEM_PROMPT_SETTING_PREFIX = "thread.system_prompt."
const val THREAD_TEMPERATURE_SETTING_PREFIX = "thread.temperature."
const val THREAD_ROUTE_SETTING_PREFIX = "thread.route."
const val MAX_AGENT_RELAY_DEPTH = 3
const val MAX_THREAD_NESTING_DEPTH = 5

/** Request passed to the engine seam when one local Kira chat asks or messages another local Kira chat. */
data class KiraThreadRelayRequest(
    val spaceId: SpaceId,
    val sourceChatId: ChatId,
    val sourceTitle: String,
    val targetChatId: ChatId,
    val message: String,
    val synchronous: Boolean,
    val timeoutMillis: Long = 45_000L,
    val effortOverride: String? = null,
    val modelQueryOverride: String? = null,
)

/** Outcome returned by the agent-to-agent relay seam without importing `ConversationEngine` inside `:domain:orchestrator`. */
data class KiraThreadRelayResult(
    val delivered: Boolean,
    val replyText: String? = null,
    val targetStatus: String = "completed",
    val error: String? = null,
)

/** Result callback fired when `kira_thread_spawn` creates a new Kira chat thread. */
data class SpawnedKiraThreadEvent(
    val spaceId: SpaceId,
    val chatId: ChatId,
    val title: String,
    val assignedRouteId: RouteId?,
    val initialPrompt: String?,
    val openImmediately: Boolean,
)

private fun threadStringProp(description: String): JsonObject = buildJsonObject {
    put("type", "string")
    put("description", description)
}

private fun threadObjectSchema(
    properties: Map<String, JsonObject>,
    required: List<String> = emptyList(),
): JsonObject = buildJsonObject {
    put("type", "object")
    put("properties", JsonObject(properties))
    if (required.isNotEmpty()) {
        put("required", JsonArray(required.map(::JsonPrimitive)))
    }
}

/**
 * Matches a user-requested model name in English or Arabic (e.g. "DeepSeek", "ديب سيك", "Gemini Pro",
 * "Claude Sonnet") against enabled provider routes in [store].
 */
fun resolveRequestedModelRoute(store: KiraStore, query: String): Pair<RouteId, String>? {
    val raw = query.trim()
    if (raw.isEmpty()) return null
    val normalized = normalizeModelQuery(raw)
    val tokens = normalized.split(Regex("""[\s/_.-]+""")).filter { it.length >= 2 }
    if (tokens.isEmpty()) return null

    val accountsById = store.providers.listAccounts().associateBy { it.id }
    val enabledRoutes = store.providers.listRoutes().filter { it.enabled != 0L }
    if (enabledRoutes.isEmpty()) return null

    var best: Pair<RouteId, String>? = null
    var bestScore = 0
    for (route in enabledRoutes) {
        val acc = accountsById[route.account_id]
        val haystack = buildString {
            append(route.model_id.lowercase())
            append(' ')
            append(route.display_name.lowercase())
            append(' ')
            append(route.role.orEmpty().lowercase())
            if (acc != null) {
                append(' ')
                append(acc.label.lowercase())
                append(' ')
                append(acc.dialect.lowercase())
            }
        }
        var score = 0
        if (route.model_id.equals(raw, ignoreCase = true) || route.display_name.equals(raw, ignoreCase = true)) score += 100
        if (normalized in haystack) score += 40
        for (tok in tokens) {
            if (tok in haystack) score += 15
        }
        if (score > bestScore) {
            bestScore = score
            val label = if (acc != null) "${acc.label} · ${route.display_name.ifBlank { route.model_id }}" else route.model_id
            best = RouteId(route.id) to label
        }
    }
    return if (bestScore >= 15) best else null
}

private fun normalizeModelQuery(raw: String): String {
    var s = ArabicNormalizer.normalizeText(raw.trim().lowercase())
    val aliases = listOf(
        "ديب سيك" to "deepseek",
        "ديبسيك" to "deepseek",
        "جيميني" to "gemini",
        "جيمني" to "gemini",
        "جيمناي" to "gemini",
        "كلود" to "claude",
        "اوبن كود" to "opencode",
        "فلاش" to "flash",
        "برو" to "pro",
        "سونيت" to "sonnet",
        "هايكو" to "haiku",
        "اوبس" to "opus",
        "هيدروجين" to "hydrogen",
        "لونا" to "luna",
    )
    for ((ar, en) in aliases) {
        s = s.replace(ar, en)
    }
    return s
}

/**
 * First-class native tool allowing Kira to create a new local Kira chat thread branched from
 * `Main Kira` (or the current chat), optionally bind a requested model (e.g. DeepSeek),
 * leave a clickable Thread Card in `Main Kira`, and open/seed the new thread.
 */
class KiraThreadSpawnTool(
    private val store: KiraStore,
    private val clock: KiraClock = KiraClock.System,
    private val onThreadSpawned: (suspend (SpawnedKiraThreadEvent) -> Unit)? = null,
) : KiraTool {
    override val name = "kira_thread_spawn"
    override val description =
        "Create a new local Kira chat thread inside THIS Kira app (NOT a remote T3 Code coding thread). " +
            "Use whenever the user asks to create/start a new chat or branch a new thread in Kira, optionally with a specific model like DeepSeek or Gemini. " +
            "Leaves a clickable 1-tap Thread Card in Main Kira."
    override val effectClass = EffectClass.LOCAL_WRITE
    override val scope = ToolScope.BASE
    override val inputSchema = threadObjectSchema(
        mapOf(
            "title" to threadStringProp("Concise title for the new Kira thread"),
            "initial_prompt" to threadStringProp("Optional first prompt or topic to kick off inside the new thread"),
            "model_query" to threadStringProp("Optional model name requested by the user (e.g. 'deepseek', 'ديب سيك', 'gemini-2.5-pro', 'claude')"),
            "provider" to threadStringProp("Optional provider hint (e.g. 'gemini', 'openai', 'anthropic', 'opencode')"),
            "effort" to threadStringProp("Optional thinking effort for this thread: minimal | low | medium | high"),
            "system_prompt" to threadStringProp("Optional custom system prompt/instructions dedicated to this thread"),
            "temperature" to buildJsonObject {
                put("type", "number")
                put("description", "Optional sampling temperature (0.0..2.0)")
            },
            "space_id" to threadStringProp("Optional target Space ID (defaults to current Space)"),
            "parent_chat_id" to threadStringProp("Optional parent chat ID override"),
            "fork_context_from_current" to buildJsonObject {
                put("type", "boolean")
                put("description", "Carry a concise summary of recent context from the current chat into the new thread (default true)")
            },
            "open_immediately" to buildJsonObject {
                put("type", "boolean")
                put("description", "Navigate into the newly created thread immediately (default false — leave a clickable 1-tap Thread Card in the current chat so the user can finish reading your reply)")
            },
        ),
        required = listOf("title"),
    )

    override suspend fun invoke(ctx: ToolContext, args: JsonObject): ToolOutcome {
        val title = args["title"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
        if (title.isEmpty()) return ToolOutcome.Error("invalid_args", "title is required")
        if (ctx.isTainted) {
            return ToolOutcome.ProposedEffect(
                request = EffectRequest(
                    spaceId = ctx.spaceId,
                    runId = ctx.runId,
                    kind = "local.thread_spawn",
                    tool = name,
                    target = "${ctx.spaceId.value}/$title",
                    args = args,
                    trustedTarget = false,
                    autoApproveTrusted = false,
                ),
                displaySummary = "Create local Kira thread \"$title\"",
            )
        }
        val initialPrompt = (args["initial_prompt"] ?: args["prompt"])?.jsonPrimitive?.contentOrNull?.trim()?.takeIf { it.isNotEmpty() }
        val modelQuery = (args["model_query"] ?: args["model"])?.jsonPrimitive?.contentOrNull?.trim()?.takeIf { it.isNotEmpty() }
        val providerHint = args["provider"]?.jsonPrimitive?.contentOrNull?.trim()?.takeIf { it.isNotEmpty() }
        val effort = (args["effort"] ?: args["thinking_effort"])?.jsonPrimitive?.contentOrNull?.trim()?.lowercase()
            ?.takeIf { it in setOf("none", "minimal", "low", "medium", "high", "xhigh", "max") }
        val systemPrompt = (args["system_prompt"] ?: args["systemPrompt"])?.jsonPrimitive?.contentOrNull?.trim()?.takeIf { it.isNotEmpty() }
        val temperature = args["temperature"]?.jsonPrimitive?.contentOrNull?.toDoubleOrNull()?.coerceIn(0.0, 2.0)
        val targetSpaceId = args["space_id"]?.jsonPrimitive?.contentOrNull?.trim()?.takeIf { it.isNotEmpty() } ?: ctx.spaceId.value
        val parentOverride = (args["parent_chat_id"] ?: args["parentChatId"])?.jsonPrimitive?.contentOrNull?.trim()?.takeIf { it.isNotEmpty() }
        val forkContext = args["fork_context_from_current"]?.jsonPrimitive?.booleanOrNull ?: true
        val openImmediately = args["open_immediately"]?.jsonPrimitive?.booleanOrNull ?: false

        // Per-turn mutual exclusion: at most ONE child chat may be created per triggering user message.
        val triggerMsgId = ctx.userMessageId?.trim()?.takeIf { it.isNotEmpty() }
        if (triggerMsgId != null) {
            val existingBySurface = store.settings.get("$SURFACED_THREAD_SETTING_PREFIX$triggerMsgId")
                ?.let { store.chats.get(it) }
                ?.takeIf { it.space_id == ctx.spaceId.value && it.state != "trashed" }
            val existingBySource = existingBySurface ?: store.chats.listThreadsInSpace(ctx.spaceId.value, limit = 100L)
                .firstOrNull { it.spawn_source_message_id == triggerMsgId && it.state != "trashed" }
            if (existingBySource != null) {
                return ToolOutcome.Result(
                    data = buildJsonObject {
                        put("chat_id", existingBySource.id)
                        put("title", existingBySource.title.orEmpty().ifBlank { title })
                        put("parent_chat_id", existingBySource.parent_chat_id.orEmpty())
                        put("reused_existing", true)
                        put("open_immediately", false)
                    },
                    displayText = "Reused existing thread \"${existingBySource.title.orEmpty().ifBlank { title }}\" (id=${existingBySource.id}) already created for this message.",
                )
            }
        }

        val combinedQuery = listOfNotNull(providerHint, modelQuery).joinToString(" ").trim().takeIf { it.isNotEmpty() }
        val matchedRoute = combinedQuery?.let { resolveRequestedModelRoute(store, it) }
        // Preserve true multi-level parent hierarchy (Chat 1 -> Chat 2 -> Chat 3) with cycle safety & nesting depth cap.
        val parentChatId = resolveBoundedParentChatId(store, parentOverride ?: ctx.chatId.value)
        val contextExcerpt = if (forkContext) buildForkContextSummary(store, ctx.chatId) else null
        val summaryReceipt = buildString {
            if (matchedRoute != null) append("Model: ${matchedRoute.second}")
            if (effort != null) {
                if (isNotEmpty()) append(" · ")
                append("Effort: $effort")
            }
            if (!contextExcerpt.isNullOrBlank()) {
                if (isNotEmpty()) append(" · ")
                append("Branched from previous chat")
            }
        }.takeIf { it.isNotBlank() }

        val created = store.chats.create(
            spaceId = targetSpaceId,
            title = title.take(120),
            titleSource = "auto",
            isHome = false,
            parentChatId = parentChatId,
            spawnSourceMessageId = triggerMsgId,
            threadStatus = ThreadStatus.IDLE.wire,
            summaryReceipt = summaryReceipt,
        )

        effort?.let { store.settings.put("$THREAD_EFFORT_SETTING_PREFIX${created.id}", it) }
        systemPrompt?.let { store.settings.put("$THREAD_SYSTEM_PROMPT_SETTING_PREFIX${created.id}", it) }
        temperature?.let { store.settings.put("$THREAD_TEMPERATURE_SETTING_PREFIX${created.id}", it.toString()) }
        matchedRoute?.let { store.settings.put("$THREAD_ROUTE_SETTING_PREFIX${created.id}", it.first.value) }

        if (forkContext && !contextExcerpt.isNullOrBlank()) {
            // Store parent context carryover invisibly for LLM system-prompt injection (never as a visible chat bubble).
            store.settings.put("$THREAD_PARENT_CONTEXT_PREFIX${created.id}", contextExcerpt)
        }

        // Persist surfaced card binding on the triggering turn so the assistant reply renders a 1-tap Thread Card.
        triggerMsgId?.let { trigId ->
            store.settings.put("$SURFACED_THREAD_SETTING_PREFIX$trigId", created.id)
        }

        onThreadSpawned?.invoke(
            SpawnedKiraThreadEvent(
                spaceId = ctx.spaceId,
                chatId = ChatId(created.id),
                title = title,
                assignedRouteId = matchedRoute?.first,
                initialPrompt = initialPrompt,
                openImmediately = openImmediately,
            ),
        )

        return ToolOutcome.Result(
            data = buildJsonObject {
                put("chat_id", created.id)
                put("space_id", targetSpaceId)
                put("title", title)
                put("parent_chat_id", parentChatId)
                put("is_main", false)
                put("kind", "thread")
                effort?.let { put("effort", it) }
                providerHint?.let { put("provider", it) }
                systemPrompt?.let { put("system_prompt", it) }
                temperature?.let { put("temperature", it) }
                put("forked_context", forkContext && !contextExcerpt.isNullOrBlank())
                put("open_immediately", openImmediately)
                if (matchedRoute != null) {
                    put("assigned_route_id", matchedRoute.first.value)
                    put("assigned_model_label", matchedRoute.second)
                } else if (modelQuery != null) {
                    put("model_warning", "No enabled route matched '$modelQuery'; thread created with Auto model.")
                }
            },
            displayText = buildString {
                append("Created Kira thread \"$title\" (id=${created.id})")
                if (matchedRoute != null) append(" using ${matchedRoute.second}")
                else if (modelQuery != null) append(" (no enabled route matched '$modelQuery', using Auto)")
                append(".")
            },
        )
    }

    private fun resolveBoundedParentChatId(store: KiraStore, candidateParentId: String): String {
        // Walk ancestors from candidate up to root (cycle-safe) so nesting depth never exceeds MAX_THREAD_NESTING_DEPTH.
        val chain = mutableListOf<String>()
        val visited = mutableSetOf<String>()
        var cursor: String? = candidateParentId
        while (cursor != null && visited.add(cursor)) {
            val row = store.chats.get(cursor) ?: break
            if (row.is_home != 0L) {
                chain += row.id
                break
            }
            chain += row.id
            cursor = row.parent_chat_id
        }
        // chain[0] is candidateParentId, chain.last() is highest ancestor (often Home).
        val nonHomeDepth = chain.count { id -> store.chats.get(id)?.is_home == 0L }
        if (nonHomeDepth < MAX_THREAD_NESTING_DEPTH) return candidateParentId
        // Cap depth by attaching to the ancestor right below the nesting limit.
        val excess = nonHomeDepth - (MAX_THREAD_NESTING_DEPTH - 1)
        return chain.getOrElse(excess) { candidateParentId }
    }

    private fun buildForkContextSummary(store: KiraStore, sourceChatId: ChatId): String? {
        val partsByMsg = store.messages.partsForChat(sourceChatId.value).groupBy { it.message_id }
        val msgs = store.messages.list(sourceChatId.value).map { it.toModel(partsByMsg[it.id].orEmpty()) }
            .filter { it.text.isNotBlank() && store.settings.get("$EXCLUDED_CONTEXT_SETTING_PREFIX${it.id.value}") != "true" }
            .takeLast(6)
        if (msgs.isEmpty()) return null
        return msgs.joinToString("\n") { m ->
            val who = if (m.role == MessageRole.USER) "User" else "Kira"
            "- $who: ${m.text.replace('\n', ' ').trim().take(220)}"
        }.take(1_200)
    }
}

/** Searches and lists local Kira chat threads in the current Space (title, summary, and message FTS5). */
class KiraThreadListOrSearchTool(
    private val store: KiraStore,
) : KiraTool {
    override val name = "kira_thread_list_or_search"
    override val description =
        "Search or list local Kira chat threads inside THIS Kira app (NOT remote T3 Code threads). " +
            "Use when the user asks about an earlier topic, past chat, or where a discussion left off."
    override val effectClass = EffectClass.READ
    override val scope = ToolScope.BASE
    override val inputSchema = threadObjectSchema(
        mapOf(
            "query" to threadStringProp("Optional search query in English or Arabic matching thread title, summary, or message content"),
            "status" to threadStringProp("Optional status filter: idle | running | waiting_approval | completed | failed"),
            "limit" to buildJsonObject {
                put("type", "integer")
                put("description", "Maximum threads to return (1..25, default 10)")
            },
        ),
    )

    override suspend fun invoke(ctx: ToolContext, args: JsonObject): ToolOutcome {
        val query = args["query"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
        val statusFilter = args["status"]?.jsonPrimitive?.contentOrNull?.trim()?.lowercase()?.takeIf { it.isNotEmpty() }
        val limit = (args["limit"]?.jsonPrimitive?.intOrNull ?: 10).coerceIn(1, 25)

        val includeMain = args["include_main"]?.jsonPrimitive?.booleanOrNull ?: query.isEmpty()
        val homeChat = if (includeMain) store.chats.list(ctx.spaceId.value, state = "active", limit = 50L).firstOrNull { it.is_home != 0L } else null
        val allThreads = (listOfNotNull(homeChat) + store.chats.listThreadsInSpace(ctx.spaceId.value, limit = 100L)).distinctBy { it.id }
        val snippetByChatId = mutableMapOf<String, String>()
        if (query.isNotEmpty()) {
            val ftsHits = store.search.search(SearchQuery(spaceId = ctx.spaceId.value, text = query, limit = 30))
            for (hit in ftsHits) {
                if (hit.chatId !in snippetByChatId) {
                    snippetByChatId[hit.chatId] = hit.snippet
                }
            }
        }

        val normQuery = ArabicNormalizer.normalizeText(query.lowercase())
        val queryTokens = normQuery.split(Regex("""\s+""")).filter { it.length >= 2 }

        val filtered = allThreads.filter { ch ->
            if (statusFilter != null && !ch.thread_status.equals(statusFilter, ignoreCase = true)) return@filter false
            if (query.isEmpty()) return@filter true
            if (ch.id in snippetByChatId) return@filter true
            val hay = ArabicNormalizer.normalizeText("${ch.title.orEmpty()} ${ch.summary_receipt.orEmpty()}".lowercase())
            normQuery in hay || queryTokens.any { it in hay }
        }.take(limit)

        return ToolOutcome.Result(
            data = buildJsonObject {
                put("count", filtered.size)
                put("threads", buildJsonArray {
                    filtered.forEach { ch ->
                        add(buildJsonObject {
                            put("chat_id", ch.id)
                            put("title", ch.title.orEmpty().ifBlank { if (ch.is_home != 0L) "Main Kira" else "Untitled thread" })
                            put("is_main", ch.is_home != 0L)
                            put("kind", if (ch.is_home != 0L) "main" else "thread")
                            put("status", ch.thread_status)
                            put("updated_at", ch.updated_at)
                            store.settings.get("$THREAD_EFFORT_SETTING_PREFIX${ch.id}")?.let { put("effort", it) }
                            ch.summary_receipt?.takeIf { it.isNotBlank() }?.let { put("summary_receipt", it) }
                            snippetByChatId[ch.id]?.let { put("matching_snippet", it) }
                        })
                    }
                })
            },
            displayText = if (filtered.isEmpty()) {
                "No matching Kira threads found in this Space."
            } else {
                filtered.joinToString("\n") { ch ->
                    val snip = snippetByChatId[ch.id]?.let { " — $it" } ?: ch.summary_receipt?.let { " — $it" } ?: ""
                    "- [${ch.id}] \"${ch.title.orEmpty().ifBlank { "Untitled" }}\" (${ch.thread_status})$snip"
                }
            },
        )
    }
}

/** Reads metadata and recent messages from a specific local Kira chat thread. */
class KiraThreadInspectTool(
    private val store: KiraStore,
) : KiraTool {
    override val name = "kira_thread_inspect"
    override val description =
        "Read the summary and recent messages of a local Kira chat thread by chat_id so you can tell the user " +
            "what was discussed and where the conversation stopped. Pair with kira_thread_surface_card to show a 1-tap card."
    override val effectClass = EffectClass.READ
    override val scope = ToolScope.BASE
    override val inputSchema = threadObjectSchema(
        mapOf(
            "chat_id" to threadStringProp("The chat_id returned by kira_thread_list_or_search"),
            "include_recent_messages" to buildJsonObject {
                put("type", "boolean")
                put("description", "Include recent messages from the thread (default true)")
            },
            "limit" to buildJsonObject {
                put("type", "integer")
                put("description", "Maximum recent messages to read (1..20, default 10)")
            },
        ),
        required = listOf("chat_id"),
    )

    override suspend fun invoke(ctx: ToolContext, args: JsonObject): ToolOutcome {
        val chatId = args["chat_id"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
        if (chatId.isEmpty()) return ToolOutcome.Error("invalid_args", "chat_id is required")
        val chat = store.chats.get(chatId)
            ?: return ToolOutcome.Error("thread_not_found", "No Kira thread found with chat_id '$chatId'")
        if (chat.space_id != ctx.spaceId.value) {
            return ToolOutcome.Error("space_mismatch", "Thread '$chatId' belongs to a different Space.")
        }
        val includeRecent = args["include_recent_messages"]?.jsonPrimitive?.booleanOrNull ?: true
        val offset = (args["offset"]?.jsonPrimitive?.intOrNull ?: 0).coerceAtLeast(0)
        val limit = (args["limit"]?.jsonPrimitive?.intOrNull ?: 15).coerceIn(1, 50)
        val maxChars = (args["max_chars"]?.jsonPrimitive?.intOrNull ?: 1_200).coerceIn(100, 12_000)

        val allEligible = if (includeRecent) {
            val partsByMsg = store.messages.partsForChat(chatId).groupBy { it.message_id }
            store.messages.list(chatId).map { it.toModel(partsByMsg[it.id].orEmpty()) }
                .filter { it.text.isNotBlank() && store.settings.get("$EXCLUDED_CONTEXT_SETTING_PREFIX${it.id.value}") != "true" }
        } else {
            emptyList()
        }
        val recent = if (offset > 0) {
            allEligible.drop(offset).take(limit)
        } else {
            allEligible.takeLast(limit)
        }
        val hasMore = if (offset > 0) offset + recent.size < allEligible.size else allEligible.size > recent.size

        return ToolOutcome.Result(
            data = buildJsonObject {
                put("chat_id", chat.id)
                put("title", chat.title.orEmpty().ifBlank { "Untitled thread" })
                put("status", chat.thread_status)
                put("updated_at", chat.updated_at)
                chat.summary_receipt?.takeIf { it.isNotBlank() }?.let { put("summary_receipt", it) }
                put("message_count", recent.size)
                put("total_messages", allEligible.size)
                put("offset", offset)
                put("has_more", hasMore)
                if (hasMore && offset > 0) put("next_offset", offset + recent.size)
                put("recent_messages", buildJsonArray {
                    recent.forEach { m ->
                        add(buildJsonObject {
                            put("id", m.id.value)
                            put("role", m.role.wire)
                            put("text", m.text.take(maxChars))
                            put("truncated", m.text.length > maxChars)
                            put("created_at", m.createdAt)
                        })
                    }
                })
            },
            displayText = buildString {
                appendLine("Thread \"${chat.title.orEmpty().ifBlank { "Untitled" }}\" (${chat.id}, status=${chat.thread_status}):")
                chat.summary_receipt?.takeIf { it.isNotBlank() }?.let { appendLine("Summary: $it") }
                recent.forEach { m ->
                    appendLine("- [${m.role.wire}] ${m.text.replace('\n', ' ').take(280)}")
                }
            }.trimEnd(),
        )
    }
}

/** Attaches an interactive 1-tap clickable Thread Card directly under Main Kira's reply for the current turn. */
class KiraThreadSurfaceCardTool(
    private val store: KiraStore,
) : KiraTool {
    override val name = "kira_thread_surface_card"
    override val description =
        "Render a clickable 1-tap Thread Card directly beneath your reply in Main Kira so the user can jump straight into an existing Kira thread."
    override val effectClass = EffectClass.LOCAL_WRITE
    override val scope = ToolScope.BASE
    override val inputSchema = threadObjectSchema(
        mapOf("chat_id" to threadStringProp("The chat_id of the Kira thread to surface as a clickable card")),
        required = listOf("chat_id"),
    )

    override suspend fun invoke(ctx: ToolContext, args: JsonObject): ToolOutcome {
        val chatId = args["chat_id"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
        if (chatId.isEmpty()) return ToolOutcome.Error("invalid_args", "chat_id is required")
        val chat = store.chats.get(chatId)
            ?: return ToolOutcome.Error("thread_not_found", "No Kira thread found with chat_id '$chatId'")
        if (chat.space_id != ctx.spaceId.value) {
            return ToolOutcome.Error("space_mismatch", "Thread '$chatId' belongs to a different Space.")
        }
        ctx.userMessageId?.takeIf { it.isNotBlank() }?.let { trigId ->
            store.settings.put("$SURFACED_THREAD_SETTING_PREFIX$trigId", chat.id)
        }
        return ToolOutcome.Result(
            data = buildJsonObject {
                put("surfaced", true)
                put("chat_id", chat.id)
                put("title", chat.title.orEmpty().ifBlank { "Untitled thread" })
                put("status", chat.thread_status)
                chat.summary_receipt?.takeIf { it.isNotBlank() }?.let { put("summary_receipt", it) }
            },
            displayText = "Surfaced clickable Thread Card for \"${chat.title.orEmpty().ifBlank { "Untitled" }}\" (${chat.id}).",
        )
    }
}

/**
 * Synchronous bounded agent-to-agent delegation: sends a message into another existing local Kira chat
 * and waits for its reply, enforcing loop-depth guardrails (max depth 3, no self-calls).
 */
class KiraThreadAskTool(
    private val store: KiraStore,
    private val agentRelay: (suspend (KiraThreadRelayRequest) -> KiraThreadRelayResult)? = null,
) : KiraTool {
    override val name = "kira_thread_ask"
    override val description =
        "Ask another existing local Kira chat thread (for example a specialist sub-thread or sibling chat) a question " +
            "and wait for its reply. Bounded to prevent infinite loops (max depth $MAX_AGENT_RELAY_DEPTH)."
    override val effectClass = EffectClass.LOCAL_WRITE
    override val scope = ToolScope.BASE
    override val inputSchema = threadObjectSchema(
        mapOf(
            "chat_id" to threadStringProp("Target local Kira chat_id (or pass target='main')"),
            "target" to threadStringProp("Alternative to chat_id: pass 'main' to target the Main Kira thread or an explicit chat_id"),
            "message" to threadStringProp("Clear, self-contained question or delegation instruction for the target chat"),
            "effort" to threadStringProp("Optional per-message thinking effort override: minimal | low | medium | high"),
            "model_query" to threadStringProp("Optional per-message model override query"),
            "timeout_seconds" to buildJsonObject {
                put("type", "integer")
                put("description", "Max seconds to wait for a reply (5..90, default 45)")
            },
        ),
        required = listOf("message"),
    )

    override suspend fun invoke(ctx: ToolContext, args: JsonObject): ToolOutcome {
        val relay = agentRelay ?: return ToolOutcome.Error("relay_unavailable", "Agent-to-agent thread messaging is not enabled.")
        val rawTarget = (args["target"] ?: args["chat_id"])?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
        val message = args["message"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
        if (rawTarget.isEmpty() || message.isEmpty()) {
            return ToolOutcome.Error("invalid_args", "target (or chat_id) and message are required")
        }
        val targetId = if (rawTarget.equals("main", ignoreCase = true)) {
            store.chats.list(ctx.spaceId.value, state = "active", limit = 50L).firstOrNull { it.is_home != 0L }?.id
                ?: return ToolOutcome.Error("thread_not_found", "Main Kira chat not found in this Space.")
        } else {
            rawTarget
        }
        if (targetId == ctx.chatId.value) {
            return ToolOutcome.Error("self_relay_blocked", "A chat cannot call kira_thread_ask on itself.")
        }
        val target = store.chats.get(targetId)
            ?: return ToolOutcome.Error("thread_not_found", "No Kira chat found with chat_id '$targetId'")
        if (target.space_id != ctx.spaceId.value || target.state == "trashed") {
            return ToolOutcome.Error("thread_unavailable", "Target chat '$targetId' is not active in this Space.")
        }
        if (ctx.isTainted) {
            return ToolOutcome.ProposedEffect(
                request = EffectRequest(
                    spaceId = ctx.spaceId,
                    runId = ctx.runId,
                    kind = "local.thread_ask",
                    tool = name,
                    target = "${ctx.spaceId.value}/${target.id}",
                    args = args,
                    trustedTarget = false,
                    autoApproveTrusted = false,
                ),
                displaySummary = "Ask Kira thread \"${target.title.orEmpty().ifBlank { target.id }}\"",
            )
        }
        val sourceTitle = store.chats.get(ctx.chatId.value)?.title?.takeIf { it.isNotBlank() } ?: "Kira"
        val timeoutMs = ((args["timeout_seconds"]?.jsonPrimitive?.intOrNull ?: 45).coerceIn(5, 90)) * 1_000L
        val effortOverride = args["effort"]?.jsonPrimitive?.contentOrNull?.trim()?.lowercase()?.takeIf { it.isNotEmpty() }
        val modelOverride = (args["model_query"] ?: args["model"])?.jsonPrimitive?.contentOrNull?.trim()?.takeIf { it.isNotEmpty() }
        val res = relay(
            KiraThreadRelayRequest(
                spaceId = ctx.spaceId,
                sourceChatId = ctx.chatId,
                sourceTitle = sourceTitle,
                targetChatId = ChatId(targetId),
                message = message,
                synchronous = true,
                timeoutMillis = timeoutMs,
                effortOverride = effortOverride,
                modelQueryOverride = modelOverride,
            ),
        )
        if (!res.delivered) {
            return ToolOutcome.Error("relay_failed", res.error ?: "Failed to ask thread '$targetId'", retryable = true)
        }
        ctx.userMessageId?.takeIf { it.isNotBlank() }?.let { trigId ->
            store.settings.put("$SURFACED_THREAD_SETTING_PREFIX$trigId", target.id)
        }
        val reply = res.replyText?.trim().orEmpty()
        return ToolOutcome.Result(
            data = buildJsonObject {
                put("chat_id", target.id)
                put("title", target.title.orEmpty().ifBlank { "Thread" })
                put("status", res.targetStatus)
                put("reply", reply)
            },
            displayText = buildString {
                append("Reply from \"${target.title.orEmpty().ifBlank { target.id }}\": ")
                append(reply.ifBlank { "(no text returned; status=${res.targetStatus})" })
            },
        )
    }
}

/** Asynchronous fire-and-forget handoff to another existing local Kira chat thread. */
class KiraThreadSendTool(
    private val store: KiraStore,
    private val agentRelay: (suspend (KiraThreadRelayRequest) -> KiraThreadRelayResult)? = null,
) : KiraTool {
    override val name = "kira_thread_send"
    override val description =
        "Send a message asynchronously into another existing local Kira chat thread without blocking on its reply."
    override val effectClass = EffectClass.LOCAL_WRITE
    override val scope = ToolScope.BASE
    override val inputSchema = threadObjectSchema(
        mapOf(
            "chat_id" to threadStringProp("Target local Kira chat_id (or pass target='main')"),
            "target" to threadStringProp("Alternative to chat_id: pass 'main' to target the Main Kira thread or an explicit chat_id"),
            "message" to threadStringProp("Message or follow-up instruction to deliver into the target chat"),
            "effort" to threadStringProp("Optional per-message thinking effort override: minimal | low | medium | high"),
            "model_query" to threadStringProp("Optional per-message model override query"),
        ),
        required = listOf("message"),
    )

    override suspend fun invoke(ctx: ToolContext, args: JsonObject): ToolOutcome {
        val relay = agentRelay ?: return ToolOutcome.Error("relay_unavailable", "Agent-to-agent thread messaging is not enabled.")
        val rawTarget = (args["target"] ?: args["chat_id"])?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
        val message = args["message"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
        if (rawTarget.isEmpty() || message.isEmpty()) {
            return ToolOutcome.Error("invalid_args", "target (or chat_id) and message are required")
        }
        val targetId = if (rawTarget.equals("main", ignoreCase = true)) {
            store.chats.list(ctx.spaceId.value, state = "active", limit = 50L).firstOrNull { it.is_home != 0L }?.id
                ?: return ToolOutcome.Error("thread_not_found", "Main Kira chat not found in this Space.")
        } else {
            rawTarget
        }
        if (targetId == ctx.chatId.value) {
            return ToolOutcome.Error("self_relay_blocked", "A chat cannot call kira_thread_send on itself.")
        }
        val target = store.chats.get(targetId)
            ?: return ToolOutcome.Error("thread_not_found", "No Kira chat found with chat_id '$targetId'")
        if (target.space_id != ctx.spaceId.value || target.state == "trashed") {
            return ToolOutcome.Error("thread_unavailable", "Target chat '$targetId' is not active in this Space.")
        }
        if (ctx.isTainted) {
            return ToolOutcome.ProposedEffect(
                request = EffectRequest(
                    spaceId = ctx.spaceId,
                    runId = ctx.runId,
                    kind = "local.thread_send",
                    tool = name,
                    target = "${ctx.spaceId.value}/${target.id}",
                    args = args,
                    trustedTarget = false,
                    autoApproveTrusted = false,
                ),
                displaySummary = "Send message to Kira thread \"${target.title.orEmpty().ifBlank { target.id }}\"",
            )
        }
        val sourceTitle = store.chats.get(ctx.chatId.value)?.title?.takeIf { it.isNotBlank() } ?: "Kira"
        val effortOverride = args["effort"]?.jsonPrimitive?.contentOrNull?.trim()?.lowercase()?.takeIf { it.isNotEmpty() }
        val modelOverride = (args["model_query"] ?: args["model"])?.jsonPrimitive?.contentOrNull?.trim()?.takeIf { it.isNotEmpty() }
        val res = relay(
            KiraThreadRelayRequest(
                spaceId = ctx.spaceId,
                sourceChatId = ctx.chatId,
                sourceTitle = sourceTitle,
                targetChatId = ChatId(targetId),
                message = message,
                synchronous = false,
                effortOverride = effortOverride,
                modelQueryOverride = modelOverride,
            ),
        )
        if (!res.delivered) {
            return ToolOutcome.Error("relay_failed", res.error ?: "Failed to deliver message to thread '$targetId'", retryable = true)
        }
        ctx.userMessageId?.takeIf { it.isNotBlank() }?.let { trigId ->
            store.settings.put("$SURFACED_THREAD_SETTING_PREFIX$trigId", target.id)
        }
        return ToolOutcome.Result(
            data = buildJsonObject {
                put("delivered", true)
                put("chat_id", target.id)
                put("title", target.title.orEmpty().ifBlank { "Thread" })
                put("status", res.targetStatus)
            },
            displayText = "Delivered message to thread \"${target.title.orEmpty().ifBlank { target.id }}\" (running asynchronously).",
        )
    }
}

/** Returns the Space's Main Kira chat thread metadata (`kira_thread_get_main`, Part B #3). */
class KiraThreadGetMainTool(
    private val store: KiraStore,
) : KiraTool {
    override val name = "kira_thread_get_main"
    override val description = "Return the Main Kira chat thread ID and metadata for the current Space."
    override val effectClass = EffectClass.READ
    override val scope = ToolScope.BASE
    override val inputSchema = threadObjectSchema(
        mapOf("space_id" to threadStringProp("Optional Space ID override (defaults to current Space)")),
    )

    override suspend fun invoke(ctx: ToolContext, args: JsonObject): ToolOutcome {
        val sid = args["space_id"]?.jsonPrimitive?.contentOrNull?.trim()?.takeIf { it.isNotEmpty() } ?: ctx.spaceId.value
        val home = store.chats.list(sid, state = "active", limit = 50L).firstOrNull { it.is_home != 0L }
            ?: return ToolOutcome.Error("thread_not_found", "No Main Kira chat exists in Space '$sid'")
        return ToolOutcome.Result(
            data = buildJsonObject {
                put("chat_id", home.id)
                put("space_id", home.space_id)
                put("title", home.title.orEmpty().ifBlank { "Main Kira" })
                put("is_main", true)
                put("kind", "main")
                put("status", home.thread_status)
                put("updated_at", home.updated_at)
            },
            displayText = "Main Kira thread: \"${home.title.orEmpty().ifBlank { "Main Kira" }}\" (id=${home.id}).",
        )
    }
}

/** Updates an existing Kira thread's title, model, effort, system prompt, or archive/pin state (`kira_thread_update`, Part B #3). */
class KiraThreadUpdateTool(
    private val store: KiraStore,
) : KiraTool {
    override val name = "kira_thread_update"
    override val description = "Update an existing local Kira thread: rename, change model/effort/system_prompt, archive, or pin."
    override val effectClass = EffectClass.LOCAL_WRITE
    override val scope = ToolScope.BASE
    override val inputSchema = threadObjectSchema(
        mapOf(
            "chat_id" to threadStringProp("Target local Kira chat_id (or 'main')"),
            "title" to threadStringProp("New title for the thread"),
            "model_query" to threadStringProp("Optional model name query to bind to this thread"),
            "effort" to threadStringProp("Optional thinking effort: minimal | low | medium | high"),
            "system_prompt" to threadStringProp("Optional thread system prompt (pass empty string to clear)"),
            "archived" to buildJsonObject { put("type", "boolean"); put("description", "Archive or unarchive this thread") },
            "pinned" to buildJsonObject { put("type", "boolean"); put("description", "Pin or unpin this thread") },
        ),
        required = listOf("chat_id"),
    )

    override suspend fun invoke(ctx: ToolContext, args: JsonObject): ToolOutcome {
        val rawId = (args["chat_id"] ?: args["target"])?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
        if (rawId.isEmpty()) return ToolOutcome.Error("invalid_args", "chat_id is required")
        val chat = if (rawId.equals("main", ignoreCase = true)) {
            store.chats.list(ctx.spaceId.value, state = "active", limit = 50L).firstOrNull { it.is_home != 0L }
        } else {
            store.chats.get(rawId)
        } ?: return ToolOutcome.Error("thread_not_found", "No Kira thread found with chat_id '$rawId'")
        if (chat.space_id != ctx.spaceId.value) {
            return ToolOutcome.Error("space_mismatch", "Thread '${chat.id}' belongs to a different Space.")
        }
        if (chat.is_home != 0L && ("system_prompt" in args || "systemPrompt" in args)) {
            return ToolOutcome.Error(
                "cannot_modify_main_system_prompt",
                "The Main Kira thread's system_prompt cannot be modified via tool call.",
            )
        }
        if (ctx.isTainted) {
            return ToolOutcome.ProposedEffect(
                request = EffectRequest(
                    spaceId = ctx.spaceId,
                    runId = ctx.runId,
                    kind = "local.thread_update",
                    tool = name,
                    target = "${ctx.spaceId.value}/${chat.id}",
                    args = args,
                    trustedTarget = false,
                    autoApproveTrusted = false,
                ),
                displaySummary = "Update Kira thread \"${chat.title.orEmpty().ifBlank { chat.id }}\"",
            )
        }
        val newTitle = args["title"]?.jsonPrimitive?.contentOrNull?.trim()?.takeIf { it.isNotEmpty() }
        if (newTitle != null) {
            store.chats.rename(chat.id, newTitle.take(120), source = "user")
        }
        val modelQuery = (args["model_query"] ?: args["model"])?.jsonPrimitive?.contentOrNull?.trim()?.takeIf { it.isNotEmpty() }
        val matchedRoute = modelQuery?.let { resolveRequestedModelRoute(store, it) }
        matchedRoute?.let { store.settings.put("$THREAD_ROUTE_SETTING_PREFIX${chat.id}", it.first.value) }
        val effort = (args["effort"] ?: args["thinking_effort"])?.jsonPrimitive?.contentOrNull?.trim()?.lowercase()
            ?.takeIf { it in setOf("none", "minimal", "low", "medium", "high", "xhigh", "max") }
        effort?.let { store.settings.put("$THREAD_EFFORT_SETTING_PREFIX${chat.id}", it) }
        if ("system_prompt" in args || "systemPrompt" in args) {
            val sp = (args["system_prompt"] ?: args["systemPrompt"])?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
            if (sp.isEmpty()) store.settings.delete("$THREAD_SYSTEM_PROMPT_SETTING_PREFIX${chat.id}")
            else store.settings.put("$THREAD_SYSTEM_PROMPT_SETTING_PREFIX${chat.id}", sp)
        }
        args["archived"]?.jsonPrimitive?.booleanOrNull?.let { arch ->
            if (arch) store.chats.archive(chat.id) else store.chats.restore(chat.id)
        }
        args["pinned"]?.jsonPrimitive?.booleanOrNull?.let { pin ->
            store.chats.setPinned(chat.id, pin)
        }
        return ToolOutcome.Result(
            data = buildJsonObject {
                put("updated", true)
                put("chat_id", chat.id)
                put("title", newTitle ?: chat.title.orEmpty())
                effort?.let { put("effort", it) }
                matchedRoute?.let { put("assigned_route_id", it.first.value); put("assigned_model_label", it.second) }
            },
            displayText = "Updated Kira thread \"${newTitle ?: chat.title.orEmpty().ifBlank { chat.id }}\" (${chat.id}).",
        )
    }
}

/** Deletes (moves to trash) a non-main Kira thread (`kira_thread_delete`, Part B #3). */
class KiraThreadDeleteTool(
    private val store: KiraStore,
) : KiraTool {
    override val name = "kira_thread_delete"
    override val description = "Delete a non-main local Kira chat thread by chat_id."
    override val effectClass = EffectClass.LOCAL_WRITE
    override val scope = ToolScope.BASE
    override val inputSchema = threadObjectSchema(
        mapOf("chat_id" to threadStringProp("Target local Kira chat_id to delete")),
        required = listOf("chat_id"),
    )

    override suspend fun invoke(ctx: ToolContext, args: JsonObject): ToolOutcome {
        val chatId = (args["chat_id"] ?: args["id"])?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
        if (chatId.isEmpty()) return ToolOutcome.Error("invalid_args", "chat_id is required")
        val chat = store.chats.get(chatId)
            ?: return ToolOutcome.Error("thread_not_found", "No Kira thread found with chat_id '$chatId'")
        if (chat.space_id != ctx.spaceId.value) {
            return ToolOutcome.Error("space_mismatch", "Thread '$chatId' belongs to a different Space.")
        }
        if (chat.is_home != 0L) {
            return ToolOutcome.Error("cannot_delete_main", "The Main Kira thread cannot be deleted.")
        }
        if (ctx.isTainted) {
            return ToolOutcome.ProposedEffect(
                request = EffectRequest(
                    spaceId = ctx.spaceId,
                    runId = ctx.runId,
                    kind = "local.thread_delete",
                    tool = name,
                    target = "${ctx.spaceId.value}/${chat.id}",
                    args = args,
                    trustedTarget = false,
                    autoApproveTrusted = false,
                ),
                displaySummary = "Delete Kira thread \"${chat.title.orEmpty().ifBlank { chat.id }}\"",
            )
        }
        store.chats.trash(chat.id)
        return ToolOutcome.Result(
            data = buildJsonObject { put("deleted", true); put("chat_id", chat.id) },
            displayText = "Deleted Kira thread \"${chat.title.orEmpty().ifBlank { chat.id }}\" (${chat.id}).",
        )
    }
}

/** Registers Kira's native local thread management tools (`kira_thread_*`) into [registry]. */
fun registerKiraThreadTools(
    registry: ToolRegistrar,
    store: KiraStore,
    clock: KiraClock = KiraClock.System,
    agentRelay: (suspend (KiraThreadRelayRequest) -> KiraThreadRelayResult)? = null,
    onThreadSpawned: (suspend (SpawnedKiraThreadEvent) -> Unit)? = null,
) {
    listOf(
        KiraThreadSpawnTool(store, clock, onThreadSpawned),
        KiraThreadListOrSearchTool(store),
        KiraThreadInspectTool(store),
        KiraThreadSurfaceCardTool(store),
        KiraThreadAskTool(store, agentRelay),
        KiraThreadSendTool(store, agentRelay),
        KiraThreadGetMainTool(store),
        KiraThreadUpdateTool(store),
        KiraThreadDeleteTool(store),
    ).forEach(registry::register)
}

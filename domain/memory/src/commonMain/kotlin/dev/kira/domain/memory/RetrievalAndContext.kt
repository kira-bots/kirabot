package dev.kira.domain.memory

import dev.kira.agent.memory.Int8Quantizer
import dev.kira.agent.memory.QuantizedVector
import dev.kira.agent.memory.VectorHit
import dev.kira.agent.memory.VectorSearchBackend

import dev.kira.core.common.ArabicNormalizer
import dev.kira.core.common.KiraClock
import dev.kira.core.database.KiraStore
import dev.kira.core.model.Message
import dev.kira.core.model.MessageRole
import dev.kira.core.model.SpaceId
import kotlin.math.pow

data class RetrievedMemory(
    val item: MemoryItem,
    val rrfScore: Double,
    val vectorScore: Float?,
    val ftsRank: Int?,
)

/** Space-scoped hybrid memory search SPI for cross-domain consumers. */
interface MemoryRetriever {
    fun retrieve(
        spaceId: SpaceId,
        query: String,
        queryEmbedding: Pair<String, FloatArray>? = null,
        includeSuperseded: Boolean = false,
        boostTypes: Set<MemoryType> = emptySet(),
        maxResults: Int = DEFAULT_MAX_RESULTS,
        matchAnyTerm: Boolean = false,
    ): List<RetrievedMemory>

    companion object {
        const val DEFAULT_MAX_RESULTS: Int = 8
    }
}

/**
 * Hybrid RRF (k=60) retriever combining `memory_fts` and int8 cosine [VectorIndex], with priors,
 * 90-day recency decay for `context`, pinned boost, and relevance thresholding
 * (T-R1-MEM-03, memory plan §5, AT-AMEM-04).
 */
class HybridRetriever(
    private val store: KiraStore,
    private val memoryService: MemoryService,
    private val vectorIndex: VectorSearchBackend,
    private val clock: KiraClock = KiraClock.System,
) : MemoryRetriever {
    override fun retrieve(
        spaceId: SpaceId,
        query: String,
        queryEmbedding: Pair<String, FloatArray>?,
        includeSuperseded: Boolean,
        boostTypes: Set<MemoryType>,
        maxResults: Int,
        matchAnyTerm: Boolean,
    ): List<RetrievedMemory> {
        val isolated = memoryService.isIsolated(spaceId)
        val ftsHits = store.memories.searchFts(spaceId.value, isolated, query, includeSuperseded, limit = 30, matchAnyTerm = matchAnyTerm)
        // The visible rows are read once and reused below, instead of one store read per candidate (AT-ORCH-06).
        val visible = store.memories.listVisible(spaceId.value, isolated, MemoryStatus.ACTIVE.wire)
            .associateByTo(mutableMapOf()) { it.id }
            .apply {
                if (includeSuperseded) {
                    store.memories.listVisible(spaceId.value, isolated, MemoryStatus.SUPERSEDED.wire).forEach { put(it.id, it) }
                }
            }
        val visibleIds = visible.keys

        val vecHits = if (queryEmbedding != null) {
            vectorIndex.search("memory", queryEmbedding.first, queryEmbedding.second, allowedIds = visibleIds, limit = 30)
        } else {
            emptyList()
        }

        val ftsRankById = ftsHits.mapIndexed { idx, h -> h.memoryId to (idx + 1) }.toMap()
        val ftsCoverageById = ftsHits.associate { it.memoryId to it.coverage }
        val vecRankById = vecHits.mapIndexed { idx, h -> h.ownerId to (idx + 1) }.toMap()
        val vecScoreById = vecHits.associate { it.ownerId to it.score }

        val candidateIds = (ftsRankById.keys + vecRankById.keys).filter { it in visibleIds }
        val now = clock.nowMillis()

        val scored = candidateIds.mapNotNull { id ->
            val ftsRank = ftsRankById[id]
            val vecRank = vecRankById[id]
            val vecScore = vecScoreById[id]

            // Relevance threshold (memory plan §5): vector cosine >= 0.35 OR FTS top 3. Checked before the row is
            // decoded, so a broad query does not decode thirty memories to keep three. A full-text hit must also
            // answer at least half of the question's content words: the top 3 of a question nothing answers are
            // still three memories, and one shared word ("make", "sun") is not an answer.
            val ftsPasses = ftsRank != null && ftsRank <= MAX_FTS_FALLBACK_RANK &&
                (ftsCoverageById[id] ?: 0.0) >= MIN_FTS_COVERAGE
            val passesThreshold = (vecScore != null && vecScore >= MIN_VECTOR_COSINE) || ftsPasses
            if (!passesThreshold) return@mapNotNull null
            val item = visible[id]?.toDomain() ?: return@mapNotNull null

            var rrf = 0.0
            if (ftsRank != null) rrf += 1.0 / (RRF_K + ftsRank)
            if (vecRank != null) rrf += 1.0 / (RRF_K + vecRank)
            if (item.type in boostTypes) rrf *= 1.15
            if (item.pinned) rrf *= 1.25
            if (item.type == MemoryType.CONTEXT) {
                val ageDays = maxOf(0.0, (now - item.updatedAt) / 86_400_000.0)
                rrf *= 0.5.pow(ageDays / CONTEXT_HALF_LIFE_DAYS)
            }
            RetrievedMemory(item = item, rrfScore = rrf, vectorScore = vecScore, ftsRank = ftsRank)
        }.sortedByDescending { it.rrfScore }

        return scored.take(maxResults)
    }

    companion object {
        /**
         * Merges the results of several queries for one turn (the planner's and the user's own words) by adding each
         * memory's RRF score across the queries, so a memory that several queries find ranks above one only a single
         * query finds (multi-query reciprocal rank fusion).
         */
        fun fuse(perQuery: List<List<RetrievedMemory>>, maxResults: Int = DEFAULT_MAX_RESULTS): List<RetrievedMemory> =
            perQuery.flatten()
                .groupBy { it.item.id }
                .map { (_, hits) ->
                    hits.maxBy { it.rrfScore }.copy(
                        rrfScore = hits.sumOf { it.rrfScore },
                        vectorScore = hits.mapNotNull { it.vectorScore }.maxOrNull(),
                        ftsRank = hits.mapNotNull { it.ftsRank }.minOrNull(),
                    )
                }
                .sortedByDescending { it.rrfScore }
                .take(maxResults)

        const val RRF_K: Double = 60.0
        const val DEFAULT_MAX_RESULTS: Int = 8
        const val MIN_VECTOR_COSINE: Float = 0.35f
        const val MAX_FTS_FALLBACK_RANK: Int = 3
        const val MIN_FTS_COVERAGE: Double = 0.5
        const val CONTEXT_HALF_LIFE_DAYS: Double = 90.0
    }
}

/** Builds the stable ≤ 300-token always-on profile block (memory plan §5 & §6). */
object ProfileBlockBuilder {
    private val PROFILE_TYPES = setOf(MemoryType.PREFERENCE, MemoryType.INSTRUCTION, MemoryType.FACT)
    private const val MAX_ITEMS = 12
    private const val MAX_CHARS = 1_200 // ~300 tokens

    fun build(activeMemories: List<MemoryItem>): String {
        val selected = activeMemories
            .filter {
                it.status == MemoryStatus.ACTIVE &&
                    it.type in PROFILE_TYPES &&
                    (it.pinned || it.origin == MemoryOrigin.EXPLICIT)
            }
            .sortedWith(compareByDescending<MemoryItem> { it.pinned }.thenByDescending { it.useCount }.thenBy { it.id })
            .take(MAX_ITEMS)
        if (selected.isEmpty()) return ""
        return buildString {
            appendLine("## User Profile")
            for (item in selected) {
                val line = "- [m:${item.id}] ${item.displayText}"
                if (length + line.length + 1 > MAX_CHARS) break
                appendLine(line)
            }
        }.trimEnd()
    }
}

/** Settings key storing the user's selected [ChatContextPreset.storageKey]. */
const val CHAT_CONTEXT_SIZE_SETTING: String = "chat.context_size"

/**
 * User-configurable multi-turn conversation window preset balancing retention, token cost, and
 * quantized anchor prompt-cache stability.
 *
 * Each "turn" is one user + assistant exchange (2 messages). Kept history stays strictly append-only
 * from the chat's anchor message until it exceeds `(targetTurns + slackTurns) * 2` messages OR
 * `effectiveTokenCap * 1.25` tokens, at which point the anchor rolls forward once to `targetTurns * 2`
 * messages within `effectiveTokenCap`.
 */
enum class ChatContextPreset(
    val storageKey: String,
    val targetTurns: Int,
    val tokenCap: Int,
    val slackTurns: Int,
) {
    COMPACT("compact", targetTurns = 8, tokenCap = 12_000, slackTurns = 4),
    BALANCED("balanced", targetTurns = 20, tokenCap = 32_000, slackTurns = 8),
    EXTENDED("extended", targetTurns = 50, tokenCap = 96_000, slackTurns = 12),
    FULL("full", targetTurns = Int.MAX_VALUE, tokenCap = Int.MAX_VALUE, slackTurns = 16);

    val targetMessages: Int
        get() = if (targetTurns >= Int.MAX_VALUE / 2) Int.MAX_VALUE else targetTurns * 2

    val maxMessagesBeforeRollover: Int
        get() = if (targetTurns >= Int.MAX_VALUE / 2) Int.MAX_VALUE else (targetTurns + slackTurns) * 2

    companion object {
        val DEFAULT: ChatContextPreset = BALANCED

        fun fromStorage(value: String?): ChatContextPreset {
            val norm = value?.trim()?.lowercase() ?: return DEFAULT
            return entries.firstOrNull { it.storageKey == norm } ?: DEFAULT
        }
    }
}

data class AssembledContext(
    val systemPrompt: String,
    val historyMessages: List<Message>,
    val retrievedContextBlock: String?,
    val estimatedTokens: Int,
    val newAnchorMessageId: String? = null,
    val evictedMessages: List<Message> = emptyList(),
)

/**
 * Cache-friendly 7-layer context assembler (T-R1-MEM-03, memory plan §6, AT-TOK-01/04):
 * keeps Layers 1–5 prefix-stable (system + profile + rolling summary + append-only history),
 * placing per-turn retrieved context last (Layer 6) so retrieval never invalidates provider prefix caches.
 */
object ContextAssembler {
    private const val CORE_SYSTEM_PROMPT =
        "You are Kira, a private personal assistant. Answer accurately in the user's language (English or Arabic). " +
            "When referring to a remembered user fact, cite its memory ID in brackets like [m:<id>]. " +
            "Never invent memories you do not have: a fact about the user or the people in their life may come only " +
            "from the User Profile, the Retrieved Memories or this conversation. If it is in none of them, say you do " +
            "not have it saved and offer to remember it; never guess it or present a guess as something you remember. " +
            // Live OpenAI qualification 47529920884: calculator, datetime and note_create in one step, so the note got
            // a guessed product (700665 for 7006652) before the calculator answered.
            "When a tool needs another tool's result (a computed value or a date to save in a note, list or reminder), " +
            "call the first tool, wait for its result, and only then call the next; never write a value you have not " +
            "received. " +
            "When `browser_open` is in your tools, you have a real interactive live browser — use it instead of " +
            "claiming browsing is unavailable (if the user asks to open the browser without specifying a URL, open " +
            "https://www.google.com or ask/navigate as requested). " +
            "For Kira's own local chats/threads in THIS app, always use `kira_thread_spawn`, " +
            "`kira_thread_list_or_search`, `kira_thread_inspect`, and `kira_thread_surface_card` (never confuse them with " +
            "remote coding-workspace tools). When answering about a past Kira thread, call `kira_thread_inspect` AND " +
            "`kira_thread_surface_card` so the user gets a 1-tap card to reopen it."

    fun buildSystemPrompt(
        spaceInstructions: String?,
        profileBlock: String,
        rollingSummary: String?,
    ): String {
        val trimmedInstructions = spaceInstructions?.trim()
        val alreadyAssembled = trimmedInstructions != null && trimmedInstructions.startsWith(CORE_SYSTEM_PROMPT)
        return buildString {
            if (alreadyAssembled) {
                appendLine(trimmedInstructions)
            } else {
                appendLine(CORE_SYSTEM_PROMPT)
            }
            if (profileBlock.isNotBlank()) {
                appendLine()
                appendLine(profileBlock)
            }
            if (!alreadyAssembled && !trimmedInstructions.isNullOrBlank()) {
                appendLine()
                appendLine("## Space Instructions")
                appendLine(trimmedInstructions)
            }
            if (!rollingSummary.isNullOrBlank()) {
                appendLine()
                appendLine("## Earlier Conversation Summary")
                appendLine(rollingSummary.trim())
            }
        }.trimEnd()
    }

    fun assemble(
        spaceInstructions: String?,
        profileBlock: String,
        rollingSummary: String?,
        recentHistory: List<Message>,
        retrievedMemories: List<RetrievedMemory>,
        historySnippets: List<String> = emptyList(),
        maxContextTokens: Int? = null,
        contextPreset: ChatContextPreset = ChatContextPreset.BALANCED,
        anchorMessageId: String? = null,
    ): AssembledContext {
        val system = buildSystemPrompt(spaceInstructions, profileBlock, rollingSummary)

        val retrieved = buildString {
            if (retrievedMemories.isNotEmpty()) {
                appendLine("## Retrieved Memories")
                retrievedMemories.forEach { hit ->
                    appendLine("- [m:${hit.item.id}] ${hit.item.displayText}")
                }
            }
            if (historySnippets.isNotEmpty()) {
                if (isNotEmpty()) appendLine()
                appendLine("## Relevant Past Excerpts")
                historySnippets.take(5).forEach { snippet ->
                    appendLine("- ${snippet.take(480)}")
                }
            }
        }.trimEnd().takeIf { it.isNotEmpty() }

        if (recentHistory.isEmpty()) {
            val totalChars = system.length + (retrieved?.length ?: 0)
            return AssembledContext(
                systemPrompt = system,
                historyMessages = emptyList(),
                retrievedContextBlock = retrieved,
                estimatedTokens = (totalChars / 4).coerceAtLeast(1),
                newAnchorMessageId = null,
                evictedMessages = emptyList(),
            )
        }

        // Reserve 25% of model context window for model output + tool schemas (Issue #18).
        val fixedTokens = ((system.length + (retrieved?.length ?: 0)) / 4) + 64
        val modelHistoryBudget = if (maxContextTokens != null && maxContextTokens > 0) {
            (((maxContextTokens * 3) / 4) - fixedTokens).coerceAtLeast(128)
        } else {
            null
        }
        val effectiveTokenCap = when {
            modelHistoryBudget != null && contextPreset.tokenCap < Int.MAX_VALUE ->
                minOf(modelHistoryBudget, contextPreset.tokenCap).coerceAtLeast(128)
            modelHistoryBudget != null -> modelHistoryBudget
            else -> contextPreset.tokenCap
        }
        val rolloverTokenThreshold = when {
            effectiveTokenCap == Int.MAX_VALUE -> Int.MAX_VALUE
            modelHistoryBudget != null && effectiveTokenCap >= modelHistoryBudget -> modelHistoryBudget
            else -> {
                val withSlack = (effectiveTokenCap.toLong() * 5L / 4L).coerceAtMost(Int.MAX_VALUE.toLong()).toInt()
                if (modelHistoryBudget != null) minOf(withSlack, modelHistoryBudget) else withSlack
            }
        }
        val rolloverTargetTokens = when {
            effectiveTokenCap == Int.MAX_VALUE -> Int.MAX_VALUE
            modelHistoryBudget != null && effectiveTokenCap >= modelHistoryBudget ->
                (effectiveTokenCap * 4 / 5).coerceAtLeast(128)
            else -> effectiveTokenCap
        }

        val anchorIdx = if (!anchorMessageId.isNullOrBlank()) {
            recentHistory.indexOfFirst { it.id.value == anchorMessageId }.takeIf { it >= 0 } ?: 0
        } else {
            0
        }

        val candidate = recentHistory.subList(anchorIdx, recentHistory.size)
        val candidateTokens = candidate.sumOf(::estimateMessageTokens)
        val needsRollover = candidate.size > 1 && (
            candidate.size > contextPreset.maxMessagesBeforeRollover ||
                candidateTokens > rolloverTokenThreshold
            )

        val resolvedStartIdx = if (!needsRollover) {
            anchorIdx
        } else {
            var keptCount = 0
            var usedTokens = 0
            var startIdx = recentHistory.lastIndex
            for (i in recentHistory.lastIndex downTo 0) {
                val msgTokens = estimateMessageTokens(recentHistory[i])
                if (keptCount > 0 && (keptCount >= contextPreset.targetMessages || usedTokens + msgTokens > rolloverTargetTokens)) {
                    break
                }
                startIdx = i
                keptCount++
                usedTokens += msgTokens
            }
            // Prefer starting kept history on a USER message boundary so providers never see an orphan leading assistant turn.
            if (startIdx < recentHistory.lastIndex &&
                recentHistory[startIdx].role == MessageRole.ASSISTANT &&
                recentHistory[startIdx + 1].role == MessageRole.USER
            ) {
                startIdx++
            }
            startIdx
        }

        val trimmedHistory = recentHistory.subList(resolvedStartIdx, recentHistory.size).toList()
        val evicted = if (resolvedStartIdx > 0) recentHistory.subList(0, resolvedStartIdx).toList() else emptyList()
        val resolvedAnchorId = if (resolvedStartIdx > 0) recentHistory[resolvedStartIdx].id.value else null

        val totalChars = system.length + trimmedHistory.sumOf { it.text.length } + (retrieved?.length ?: 0)
        return AssembledContext(
            systemPrompt = system,
            historyMessages = trimmedHistory,
            retrievedContextBlock = retrieved,
            estimatedTokens = (totalChars / 4).coerceAtLeast(1),
            newAnchorMessageId = resolvedAnchorId,
            evictedMessages = evicted,
        )
    }

    private fun estimateMessageTokens(msg: Message): Int = (msg.text.length / 4).coerceAtLeast(1) + 8
}

/**
 * Grounding post-check (memory plan §5, M-06): flags replies that claim "you told me / you said / قلت لي"
 * without citing any `[m:<id>]` provenance reference.
 */
object GroundingChecker {
    // Phrases that present a statement as remembered. "you prefer" is not one: "if you prefer, I can..." is an offer.
    private val RECALL_CLAIM_PATTERNS = listOf(
        "you told me", "you said", "you mentioned", "earlier you", "as i remember", "from what i remember",
        "if i remember", "as far as i remember", "i remember that",
        "قلت لي", "قلتلي", "ذكرت لي", "اخبرتني", "حسب ما اتذكر", "على ما اتذكر", "حسب ما افتكر", "على ما افتكر",
        "زي ما فاكر", "اللي فاكره", "حسب ذاكرتي", "كما اتذكر",
    ).map { ArabicNormalizer.normalizeText(it) }
    private val CITATION_REGEX = Regex("""\[m:[A-Za-z0-9_-]+\]""")

    private val CITED_ID = Regex(""" ?\[m:([A-Za-z0-9_-]+)]""")
    private val CITATION_AT_END = Regex("""\[m:[A-Za-z0-9_-]+]$""")
    private val TERMINATORS = charArrayOf('.', '!', '?', '\u061F', ';', '\n')
    private val STOPWORDS = setOf(
        "the", "and", "you", "your", "yours", "are", "was", "were", "for", "with", "that", "this", "these", "those",
        "have", "has", "had", "about", "what", "which", "from", "not", "any", "did", "does", "yes", "can", "will",
        "would", "there", "their", "they", "them", "our", "but", "all", "also", "its", "into", "than", "then",
        "في", "من", "على", "إلى", "عن", "مع", "هذا", "هذه", "أنت", "أنك", "لديك", "نعم",
    ).mapTo(mutableSetOf()) { ArabicNormalizer.normalizeText(it) }
    private val ARABIC_PREFIXES = listOf("وال", "بال", "فال", "كال", "لل", "ال").map { ArabicNormalizer.normalizeText(it) }

    /**
     * [replyText] keeping only the `[m:<id>]` citations that point at a memory [memoryText] knows and that share at
     * least one word with the claim they follow. A model can put a real or invented id on a fact it found elsewhere
     * (the live bench saw an id one past a real one, and a diet claim citing a trip memory). A citation that does not
     * support its claim is removed rather than shown as evidence; the claim's own wording is left to the model.
     */
    fun withoutUnsupportedCitations(replyText: String, memoryText: (String) -> String?): String =
        CITED_ID.replace(replyText) { match ->
            val text = memoryText(match.groupValues[1]) ?: return@replace ""
            val memoryWords = words(text)
            val supported = words(claimBefore(replyText, match.range.first)).any { claim -> memoryWords.any { sameWord(claim, it) } }
            if (supported) match.value else ""
        }

    /** The words a citation at [citationStart] vouches for: back to the previous citation or sentence end. */
    private fun claimBefore(text: String, citationStart: Int): String {
        var prefix = text.substring(0, citationStart)
        // Citations in a row share the claim before the first of them.
        while (true) {
            val trimmed = prefix.trimEnd()
            val last = CITATION_AT_END.find(trimmed) ?: break
            prefix = trimmed.substring(0, last.range.first)
        }
        val afterPreviousCitation = CITATION_REGEX.findAll(prefix).lastOrNull()?.let { it.range.last + 1 } ?: 0
        val segment = prefix.substring(afterPreviousCitation).trimEnd().trimEnd(*TERMINATORS)
        return segment.substring(segment.indexOfLast { it in TERMINATORS } + 1)
    }

    private fun words(text: String): Set<String> {
        val out = mutableSetOf<String>()
        val token = StringBuilder()
        fun flush() {
            word(token.toString())?.let(out::add)
            token.setLength(0)
        }
        for (c in ArabicNormalizer.normalizeText(text).lowercase()) if (c.isLetterOrDigit()) token.append(c) else flush()
        flush()
        return out
    }

    private fun word(token: String): String? {
        if (token.isEmpty()) return null
        if (token.any { it.isDigit() }) return token
        if (token.length < 3 || token in STOPWORDS) return null
        return ARABIC_PREFIXES.firstOrNull { token.startsWith(it) && token.length - it.length >= 3 }
            ?.let { token.removePrefix(it) } ?: token
    }

    /** The same word or one of its forms: equal, one a 4+ letter start of the other (diet, dietary), or a shared 5-letter stem (planning, planned). */
    private fun sameWord(a: String, b: String): Boolean {
        if (a == b) return true
        val shorter = minOf(a.length, b.length)
        if (shorter >= 4 && (a.startsWith(b) || b.startsWith(a))) return true
        return shorter >= 5 && a.take(5) == b.take(5)
    }

    /**
     * The line added under a reply that presents something as remembered without citing a memory (the live
     * qualification run 47505050978 saw "as I remember, your sister Laila teaches English" when the saved memory said
     * pharmacist). The reply is kept; the user is told no saved memory backs it.
     */
    fun ungroundedRecallNotice(replyText: String): String =
        if (replyText.any { it in '\u0600'..'\u06FF' }) {
            "\n\n(ملاحظة من Kira: لا توجد ذكرى محفوظة تؤكد هذا الكلام، فتحقق منه.)"
        } else {
            "\n\n(Note from Kira: no saved memory supports this, so please check it.)"
        }

    fun hasUngroundedRecallClaim(replyText: String): Boolean {
        if (CITATION_REGEX.containsMatchIn(replyText)) return false
        val norm = ArabicNormalizer.normalizeText(replyText)
        return RECALL_CLAIM_PATTERNS.any { it in norm }
    }
}

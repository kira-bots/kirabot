package dev.kira.domain.memory

import dev.kira.core.common.ArabicNormalizer
import dev.kira.core.database.KiraStore
import dev.kira.core.model.SpaceId
import kotlinx.serialization.Serializable

/** Deterministic blocker preventing credentials/secrets from ever entering personal memory (memory plan §4). */
object CredentialFilter {
    private val PATTERNS = listOf(
        Regex("""\bsk-[A-Za-z0-9_-]{16,}\b"""),
        Regex("""\bAIza[0-9A-Za-z_-]{20,}\b"""),
        Regex("""\bgh[pousr]_[A-Za-z0-9]{20,}\b"""),
        Regex("""(?i)\bbearer\s+[A-Za-z0-9._-]{16,}\b"""),
        Regex("""-----BEGIN [A-Z ]*PRIVATE KEY-----"""),
        Regex("""(?i)(?:password|passphrase|secret|api[_\s-]?key)\s*[:=]\s*\S{6,}"""),
        Regex("""\b(?:\d[ -]*?){13,19}\b"""),
    )

    fun containsCredential(text: String): Boolean = PATTERNS.any { it.containsMatchIn(text) }
}

/** Deterministic pre-filter skipping trivial chit-chat or pure external trivia before calling the Fast extractor. */
object CandidateGate {
    private val FIRST_PERSON_OR_PREF = listOf(
        "i ", "i'm", "i've", "my ", "we ", "prefer", "always", "never", "remember", "call me", "live in", "work at",
        "انا", "عندي", "افضل", "احب", "اسمي", "تذكر", "اعمل", "اسكن",
    )

    fun shouldExtract(userMessages: List<String>, chatIncognito: Boolean, memoryPaused: Boolean): Boolean {
        if (chatIncognito || memoryPaused) return false
        val combined = userMessages.joinToString(" ").trim()
        if (combined.isEmpty()) return false
        val norm = ArabicNormalizer.normalizeText(combined)
        val words = norm.split(' ').filter { it.isNotBlank() }
        if (words.size >= 4) return true
        return FIRST_PERSON_OR_PREF.any { it in norm }
    }
}

enum class ExtractionOp { ADD, UPDATE, SUPERSEDE, CONFIRM, ASK, NOOP }

@Serializable
data class ExtractionCandidate(
    val op: String,
    val type: String,
    val subject: String,
    val predicate: String,
    val value: String,
    val displayText: String? = null,
    val quote: String,
    val language: String = "en",
    val sensitivity: String = "normal",
    val confidence: Double = 0.0,
    val targetMemoryId: String? = null,
    val reason: String? = null,
)

data class ExtractionPolicy(
    val autoSaveEnabled: Boolean = true,
    val askBeforeSavingAnything: Boolean = false,
    val neverSaveSensitive: Boolean = false,
    val minConfidence: Double = 0.70,
)

data class UserTurnSample(
    val messageId: String,
    val text: String,
    val tainted: Boolean = false,
)

sealed interface ExtractionOutcome {
    data class Applied(val op: ExtractionOp, val memory: MemoryItem) : ExtractionOutcome
    data class Rejected(val reason: String, val candidate: ExtractionCandidate) : ExtractionOutcome
}

/**
 * Deterministic quote verifier + contradiction decider (T-R1-MEM-02, AT-AMEM-01/02/03).
 * Enforces:
 *   - Anti-invention: `quote` must appear in a non-tainted USER message (never assistant text).
 *   - Confidence ≥ 0.70.
 *   - Credentials pattern-blocked always.
 *   - Sensitive items NEVER auto-saved active (either dropped or `pending_confirmation`).
 *   - Contradictions on `(subject, predicate)` either `SUPERSEDE` (preserving history) or `ASK` (`pending_confirmation`).
 */
class MemoryExtractionProcessor(
    private val store: KiraStore,
    private val memoryService: MemoryService,
) {
    /** Verifies [quote] occurs inside one of the untainted [userTurns]. Returns the matching turn or null. */
    fun verifyQuote(quote: String, userTurns: List<UserTurnSample>): UserTurnSample? {
        val cleanQuote = ArabicNormalizer.normalizeText(quote).trim()
        if (cleanQuote.length < 3) return null
        return userTurns.firstOrNull { turn ->
            !turn.tainted && cleanQuote in ArabicNormalizer.normalizeText(turn.text)
        }
    }

    fun processCandidates(
        spaceId: SpaceId,
        userTurns: List<UserTurnSample>,
        candidates: List<ExtractionCandidate>,
        policy: ExtractionPolicy = ExtractionPolicy(),
        extractedByRoute: String? = null,
    ): List<ExtractionOutcome> {
        if (!policy.autoSaveEnabled) return emptyList()
        val isolated = memoryService.isIsolated(spaceId)
        val scope = if (isolated) MemoryScopeKind.SPACE else MemoryScopeKind.PERSONAL
        val results = mutableListOf<ExtractionOutcome>()

        for (c in candidates) {
            val op = runCatching { ExtractionOp.valueOf(c.op.uppercase()) }.getOrNull()
            if (op == null || op == ExtractionOp.NOOP) continue

            if (c.confidence < policy.minConfidence) {
                results += ExtractionOutcome.Rejected("low_confidence", c)
                continue
            }
            if (CredentialFilter.containsCredential(c.value) || CredentialFilter.containsCredential(c.quote)) {
                results += ExtractionOutcome.Rejected("credential_blocked", c)
                continue
            }
            val matchedTurn = verifyQuote(c.quote, userTurns)
            if (matchedTurn == null) {
                results += ExtractionOutcome.Rejected("unverified_quote", c)
                continue
            }
            val type = MemoryType.entries.firstOrNull { it.wire == c.type.lowercase() } ?: MemoryType.FACT
            val sensitivity = if (c.sensitivity.equals("sensitive", ignoreCase = true)) {
                MemorySensitivity.SENSITIVE
            } else {
                MemorySensitivity.NORMAL
            }
            if (sensitivity == MemorySensitivity.SENSITIVE && policy.neverSaveSensitive) {
                results += ExtractionOutcome.Rejected("sensitive_disabled", c)
                continue
            }
            val needsConfirmation = sensitivity == MemorySensitivity.SENSITIVE || policy.askBeforeSavingAnything || op == ExtractionOp.ASK
            val display = c.displayText?.takeIf { it.isNotBlank() } ?: "${c.subject} ${c.predicate}: ${c.value}"

            val existing = c.targetMemoryId?.let { store.memories.get(it) }
                ?: store.memories.findActive(spaceId.value, c.subject.trim(), c.predicate.trim()).firstOrNull()

            when {
                needsConfirmation -> {
                    val pending = store.memories.create(
                        spaceId = spaceId.value,
                        scope = scope.wire,
                        type = type.wire,
                        subject = c.subject.trim(),
                        predicate = c.predicate.trim(),
                        valueText = c.value.trim(),
                        displayText = display.trim(),
                        language = c.language,
                        confidence = c.confidence,
                        sensitivity = sensitivity.wire,
                        status = MemoryStatus.PENDING_CONFIRMATION.wire,
                        origin = MemoryOrigin.AUTO.wire,
                        sourceMessageId = matchedTurn.messageId,
                        quoteText = c.quote,
                        extractedByRoute = extractedByRoute,
                        reason = c.reason,
                    ).toDomain()
                    results += ExtractionOutcome.Applied(ExtractionOp.ASK, pending)
                }
                op == ExtractionOp.SUPERSEDE && existing != null -> {
                    val replaced = store.memories.supersede(
                        oldId = existing.id,
                        newValueText = c.value.trim(),
                        newDisplayText = display.trim(),
                        confidence = c.confidence,
                        sourceMessageId = matchedTurn.messageId,
                        quoteText = c.quote,
                        extractedByRoute = extractedByRoute,
                        reason = c.reason ?: "user_preference_changed",
                        byActor = "auto",
                    ).toDomain()
                    results += ExtractionOutcome.Applied(ExtractionOp.SUPERSEDE, replaced)
                }
                op == ExtractionOp.CONFIRM && existing != null -> {
                    store.memories.touchUsed(existing.id)
                    results += ExtractionOutcome.Applied(ExtractionOp.CONFIRM, store.memories.get(existing.id)!!.toDomain())
                }
                existing != null && ArabicNormalizer.normalizeText(existing.value_text) == ArabicNormalizer.normalizeText(c.value) -> {
                    store.memories.touchUsed(existing.id)
                    results += ExtractionOutcome.Applied(ExtractionOp.CONFIRM, store.memories.get(existing.id)!!.toDomain())
                }
                op == ExtractionOp.UPDATE && existing != null -> {
                    // Never silently overwrite a high-confidence different value: require confirmation
                    if (existing.confidence >= 0.85) {
                        val pending = store.memories.create(
                            spaceId = spaceId.value,
                            scope = scope.wire,
                            type = type.wire,
                            subject = c.subject.trim(),
                            predicate = c.predicate.trim(),
                            valueText = c.value.trim(),
                            displayText = display.trim(),
                            language = c.language,
                            confidence = c.confidence,
                            sensitivity = sensitivity.wire,
                            status = MemoryStatus.PENDING_CONFIRMATION.wire,
                            origin = MemoryOrigin.AUTO.wire,
                            sourceMessageId = matchedTurn.messageId,
                            quoteText = c.quote,
                            extractedByRoute = extractedByRoute,
                            reason = "conflict_with_high_confidence_memory",
                        ).toDomain()
                        results += ExtractionOutcome.Applied(ExtractionOp.ASK, pending)
                    } else {
                        val updated = store.memories.updateValue(existing.id, c.value.trim(), display.trim(), c.confidence, byActor = "auto", reason = c.reason).toDomain()
                        results += ExtractionOutcome.Applied(ExtractionOp.UPDATE, updated)
                    }
                }
                else -> {
                    val created = store.memories.create(
                        spaceId = spaceId.value,
                        scope = scope.wire,
                        type = type.wire,
                        subject = c.subject.trim(),
                        predicate = c.predicate.trim(),
                        valueText = c.value.trim(),
                        displayText = display.trim(),
                        language = c.language,
                        confidence = c.confidence,
                        sensitivity = sensitivity.wire,
                        status = MemoryStatus.ACTIVE.wire,
                        origin = MemoryOrigin.AUTO.wire,
                        sourceMessageId = matchedTurn.messageId,
                        quoteText = c.quote,
                        extractedByRoute = extractedByRoute,
                        reason = c.reason,
                    ).toDomain()
                    results += ExtractionOutcome.Applied(ExtractionOp.ADD, created)
                }
            }
        }
        return results
    }
}

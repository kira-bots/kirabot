package dev.kira.domain.memory

import dev.kira.core.common.ArabicNormalizer
import dev.kira.core.database.KiraStore
import dev.kira.core.database.db.Memory_item
import dev.kira.core.database.storeDispatcher
import dev.kira.core.model.KiraError
import dev.kira.core.model.MemoryScope
import dev.kira.core.model.Outcome
import dev.kira.core.model.SpaceId
import dev.kira.core.model.WireValue
import dev.kira.core.model.wireValueOf
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

enum class MemoryScopeKind(override val wire: String) : WireValue {
    PERSONAL("personal"),
    SPACE("space"),
}

enum class MemoryType(override val wire: String) : WireValue {
    PREFERENCE("preference"),
    FACT("fact"),
    PERSON("person"),
    PROJECT("project"),
    DECISION("decision"),
    COMMITMENT("commitment"),
    DATE("date"),
    INSTRUCTION("instruction"),
    CONTEXT("context"),
}

enum class MemorySensitivity(override val wire: String) : WireValue {
    NORMAL("normal"),
    SENSITIVE("sensitive"),
}

enum class MemoryStatus(override val wire: String) : WireValue {
    ACTIVE("active"),
    SUPERSEDED("superseded"),
    RETRACTED("retracted"),
    PENDING_CONFIRMATION("pending_confirmation"),
}

enum class MemoryOrigin(override val wire: String) : WireValue {
    AUTO("auto"),
    EXPLICIT("explicit"),
    EDITED("edited"),
}

data class MemoryItem(
    val id: String,
    val spaceId: SpaceId,
    val scope: MemoryScopeKind,
    val type: MemoryType,
    val subject: String,
    val predicate: String,
    val valueText: String,
    val displayText: String,
    val language: String,
    val confidence: Double,
    val sensitivity: MemorySensitivity,
    val status: MemoryStatus,
    val validFrom: Long?,
    val validTo: Long?,
    val recordedAt: Long,
    val updatedAt: Long,
    val supersededBy: String?,
    val origin: MemoryOrigin,
    val pinned: Boolean,
    val lastUsedAt: Long?,
    val useCount: Long,
)

fun Memory_item.toDomain() = MemoryItem(
    id = id,
    spaceId = SpaceId(space_id),
    scope = wireValueOf(scope),
    type = wireValueOf(type),
    subject = subject,
    predicate = predicate,
    valueText = value_text,
    displayText = display_text,
    language = language,
    confidence = confidence,
    sensitivity = wireValueOf(sensitivity),
    status = wireValueOf(status),
    validFrom = valid_from,
    validTo = valid_to,
    recordedAt = recorded_at,
    updatedAt = updated_at,
    supersededBy = superseded_by,
    origin = wireValueOf(origin),
    pinned = pinned != 0L,
    lastUsedAt = last_used_at,
    useCount = use_count,
)

@Serializable
data class ExportedMemoryBundle(
    val schema: String = "kira-memory-export-v1",
    val items: List<ExportedMemoryRecord>,
)

@Serializable
data class ExportedMemoryRecord(
    val id: String,
    val scope: String,
    val type: String,
    val subject: String,
    val predicate: String,
    val valueText: String,
    val displayText: String,
    val status: String,
    val confidence: Double,
    val recordedAt: Long,
    val sources: List<String>,
    val historyCount: Int,
)

/**
 * Space memory isolation, shared by [MemoryService], [HybridRetriever] and the conversation engine (Issue #35).
 *
 * Fails closed: a space reads the shared (personal) memory only when its row exists and says `shared`. A missing
 * space, or any other value, is treated as isolated, so a lookup problem can never leak personal memories into
 * an isolated space.
 */
object MemoryIsolation {
    fun isIsolated(store: KiraStore, spaceId: SpaceId): Boolean =
        store.spaces.get(spaceId.value)?.memory_scope != MemoryScope.SHARED.wire
}

/**
 * Provenance-first memory service with bitemporal supersession, space isolation, and transactional forget
 * (T-R1-MEM-01, AT-AMEM-05/06, AT-MEMORY-02/03).
 */
/** Narrow SPI for model/tool-initiated memory saves (always stored as AUTO + PENDING_CONFIRMATION). */
interface MemoryToolWriter {
    suspend fun saveFromTool(
        spaceId: SpaceId,
        type: MemoryType,
        subject: String,
        predicate: String,
        valueText: String,
        displayText: String = "$subject $predicate: $valueText",
        language: String = "en",
        sensitivity: MemorySensitivity = MemorySensitivity.NORMAL,
        sourceMessageId: String? = null,
        quoteText: String = "",
        searchTerms: List<String> = emptyList(),
    ): Outcome<MemoryItem>

    suspend fun forgetFromTool(spaceId: SpaceId, id: String): Outcome<Boolean> =
        Outcome.Failure(KiraError.InvalidRequest("memory_delete not implemented"))

    suspend fun updateFromTool(
        spaceId: SpaceId,
        id: String,
        valueText: String,
        displayText: String? = null,
    ): Outcome<MemoryItem> = Outcome.Failure(KiraError.InvalidRequest("memory_update not implemented"))
}

/** Narrow read-only SPI for listing active memories visible in a space. */
interface MemoryReader {
    suspend fun listActive(spaceId: SpaceId): List<MemoryItem>
}

class MemoryService(
    private val store: KiraStore,
    private val io: CoroutineDispatcher = storeDispatcher,
) : MemoryToolWriter, MemoryReader {
    private val json = Json { prettyPrint = true; encodeDefaults = true }

    fun isIsolated(spaceId: SpaceId): Boolean = MemoryIsolation.isIsolated(store, spaceId)

    fun isLearningPaused(): Boolean = store.settings.get(LEARNING_PAUSED_KEY) == "1"

    fun setLearningPaused(paused: Boolean) {
        if (paused) store.settings.put(LEARNING_PAUSED_KEY, "1") else store.settings.delete(LEARNING_PAUSED_KEY)
    }

    suspend fun setPinned(spaceId: SpaceId, id: String, pinned: Boolean): Outcome<Boolean> = withContext(io) {
        val existing = store.memories.get(id) ?: return@withContext Outcome.Success(false)
        if (!visibleIn(spaceId, existing.space_id, existing.scope)) {
            return@withContext Outcome.Failure(KiraError.Policy("memory $id does not belong to space ${spaceId.value}"))
        }
        runCatching { store.memories.setPinned(id, pinned) }.fold(
            onSuccess = { Outcome.Success(true) },
            onFailure = { Outcome.Failure(KiraError.Storage(it::class.simpleName)) },
        )
    }

    /**
     * One-time non-destructive cleanup that merges existing active near-duplicate memories in [spaceId]
     * (e.g., an explicit 100% instruction alongside an older 80% auto-extracted near-copy). Keeps the
     * highest-priority canonical row active and supersedes duplicates while preserving full history.
     */
    suspend fun deduplicateExistingActiveNearDuplicates(spaceId: SpaceId): Int = withContext(io) {
        val active = store.memories.listVisible(spaceId.value, isIsolated(spaceId), MemoryStatus.ACTIVE.wire)
        if (active.size < 2) return@withContext 0
        val ordered = active.sortedWith(
            compareByDescending<Memory_item> { it.pinned != 0L }
                .thenByDescending { it.origin == MemoryOrigin.EXPLICIT.wire }
                .thenByDescending { it.confidence }
                .thenByDescending { it.display_text.length }
                .thenByDescending { it.updated_at },
        )
        val kept = mutableListOf<Memory_item>()
        var retired = 0
        for (row in ordered) {
            val canonical = kept.firstOrNull { winner ->
                val sameScopeAndKind = winner.scope == row.scope && (
                    PredicateCanonicalizer.canonicalSubject(winner.subject) == PredicateCanonicalizer.canonicalSubject(row.subject) ||
                        winner.type.equals(row.type, ignoreCase = true)
                    )
                sameScopeAndKind && isNearDuplicateMemoryText(winner.display_text, winner.value_text, row.display_text, row.value_text)
            }
            if (canonical != null) {
                if (row.pinned != 0L && canonical.pinned == 0L) {
                    runCatching { store.memories.setPinned(canonical.id, true) }
                }
                if (store.memories.retireActiveDuplicate(row.id, canonical.id)) {
                    retired++
                }
            } else {
                kept += row
            }
        }
        retired
    }

    suspend fun saveExplicit(
        spaceId: SpaceId,
        type: MemoryType,
        subject: String,
        predicate: String,
        valueText: String,
        displayText: String = "$subject $predicate: $valueText",
        language: String = "en",
        sensitivity: MemorySensitivity = MemorySensitivity.NORMAL,
        sourceMessageId: String? = null,
        quoteText: String = "",
        pinned: Boolean = false,
        searchTerms: List<String> = emptyList(),
    ): Outcome<MemoryItem> = withContext(io) {
        if (CredentialFilter.containsCredential(valueText) || CredentialFilter.containsCredential(displayText)) {
            return@withContext Outcome.Failure(KiraError.Policy("credentials cannot be saved to memory"))
        }
        val isolated = isIsolated(spaceId)
        val scope = if (isolated) MemoryScopeKind.SPACE else MemoryScopeKind.PERSONAL
        val status = if (sensitivity == MemorySensitivity.SENSITIVE) MemoryStatus.PENDING_CONFIRMATION else MemoryStatus.ACTIVE
        try {
            val row = store.memories.create(
                spaceId = spaceId.value,
                scope = scope.wire,
                type = type.wire,
                subject = subject.trim(),
                predicate = predicate.trim(),
                valueText = valueText.trim(),
                displayText = displayText.trim(),
                language = language,
                confidence = 1.0,
                sensitivity = sensitivity.wire,
                status = status.wire,
                origin = MemoryOrigin.EXPLICIT.wire,
                pinned = pinned,
                sourceMessageId = sourceMessageId,
                quoteText = quoteText,
                searchTerms = searchTerms,
            )
            Outcome.Success(row.toDomain())
        } catch (e: Exception) {
            Outcome.Failure(KiraError.Storage(e::class.simpleName))
        }
    }

    /**
     * Model/tool-initiated memory save (Issue #17): ALWAYS stored with `origin = AUTO` and
     * `status = PENDING_CONFIRMATION` (never `EXPLICIT`/`ACTIVE`), so injected content cannot poison
     * the system profile block without explicit user confirmation.
     */
    override suspend fun saveFromTool(
        spaceId: SpaceId,
        type: MemoryType,
        subject: String,
        predicate: String,
        valueText: String,
        displayText: String,
        language: String,
        sensitivity: MemorySensitivity,
        sourceMessageId: String?,
        quoteText: String,
        searchTerms: List<String>,
    ): Outcome<MemoryItem> = withContext(io) {
        if (CredentialFilter.containsCredential(valueText) || CredentialFilter.containsCredential(displayText)) {
            return@withContext Outcome.Failure(KiraError.Policy("credentials cannot be saved to memory"))
        }
        val isolated = isIsolated(spaceId)
        val scope = if (isolated) MemoryScopeKind.SPACE else MemoryScopeKind.PERSONAL
        // The model often saves what the user already said in an earlier turn, or the same thing twice in one turn.
        // A memory with the same subject and value, or the same sentence, already exists, so it is not stored again.
        sameAsExisting(spaceId, isolated, subject, valueText, displayText)?.let { return@withContext Outcome.Success(it) }
        try {
            val row = store.memories.create(
                spaceId = spaceId.value,
                scope = scope.wire,
                type = type.wire,
                subject = subject.trim(),
                predicate = predicate.trim(),
                valueText = valueText.trim(),
                displayText = displayText.trim(),
                language = language,
                confidence = 0.8,
                sensitivity = sensitivity.wire,
                status = MemoryStatus.PENDING_CONFIRMATION.wire,
                origin = MemoryOrigin.AUTO.wire,
                pinned = false,
                sourceMessageId = sourceMessageId,
                quoteText = quoteText,
                quoteEnd = quoteText.length.toLong(),
                searchTerms = searchTerms,
            )
            Outcome.Success(row.toDomain())
        } catch (e: Exception) {
            Outcome.Failure(KiraError.Storage(e::class.simpleName))
        }
    }

    /** An active or pending memory of this space that says the same thing: same subject and value, or same sentence. */
    private fun sameAsExisting(spaceId: SpaceId, isolated: Boolean, subject: String, valueText: String, displayText: String): MemoryItem? {
        val canonSubject = PredicateCanonicalizer.canonicalSubject(subject.lowercase())
        val value = comparable(valueText)
        val display = comparable(displayText)
        return listOf(MemoryStatus.ACTIVE, MemoryStatus.PENDING_CONFIRMATION)
            .flatMap { store.memories.listVisible(spaceId.value, isolated, it.wire) }
            .firstOrNull { row ->
                (value.isNotEmpty() && PredicateCanonicalizer.canonicalSubject(row.subject.lowercase()) == canonSubject && comparable(row.value_text) == value) ||
                    (display.isNotEmpty() && comparable(row.display_text) == display)
            }
            ?.toDomain()
    }

    private fun comparable(text: String): String = comparableMemoryText(text)

    override suspend fun listActive(spaceId: SpaceId): List<MemoryItem> = withContext(io) {
        store.memories.listVisible(spaceId.value, isIsolated(spaceId), MemoryStatus.ACTIVE.wire).map { it.toDomain() }
    }

    suspend fun listPendingConfirmation(spaceId: SpaceId): List<MemoryItem> = withContext(io) {
        store.memories.listVisible(spaceId.value, isIsolated(spaceId), MemoryStatus.PENDING_CONFIRMATION.wire).map { it.toDomain() }
    }

    suspend fun confirm(id: String): Outcome<MemoryItem> = withContext(io) {
        runCatching { store.memories.confirm(id) }.fold(
            onSuccess = { row ->
                // A stale confirmation (the memory it would replace changed meanwhile) comes back unconfirmed (#96).
                if (row.status == MemoryStatus.ACTIVE.wire) Outcome.Success(row.toDomain())
                else Outcome.Failure(KiraError.InvalidRequest("memory_changed"))
            },
            onFailure = { Outcome.Failure(KiraError.InvalidRequest(it.message)) },
        )
    }

    suspend fun forget(id: String): Outcome<Boolean> = withContext(io) {
        runCatching { store.memories.forget(id) }.fold(
            onSuccess = { Outcome.Success(it) },
            onFailure = { Outcome.Failure(KiraError.Storage(it::class.simpleName)) },
        )
    }

    /**
     * Space-scoped forget enforcing strict space ownership (Issue #14): refuses to delete a memory
     * belonging to another isolated space or inaccessible from [spaceId].
     */
    suspend fun forget(spaceId: SpaceId, id: String): Outcome<Boolean> = withContext(io) {
        val existing = store.memories.get(id) ?: return@withContext Outcome.Success(false)
        if (!visibleIn(spaceId, existing.space_id, existing.scope)) {
            return@withContext Outcome.Failure(KiraError.Policy("memory $id does not belong to space ${spaceId.value}"))
        }
        runCatching { store.memories.forget(id) }.fold(
            onSuccess = { Outcome.Success(it) },
            onFailure = { Outcome.Failure(KiraError.Storage(it::class.simpleName)) },
        )
    }

    /** Soft-deletes a memory into 7-day Recently Deleted trash (immediately invisible to search, prompts, and active lists). */
    suspend fun trash(spaceId: SpaceId, id: String): Outcome<Boolean> = withContext(io) {
        val existing = store.memories.get(id) ?: return@withContext Outcome.Success(false)
        if (!visibleIn(spaceId, existing.space_id, existing.scope)) {
            return@withContext Outcome.Failure(KiraError.Policy("memory $id does not belong to space ${spaceId.value}"))
        }
        runCatching { store.memories.trash(id) }.fold(
            onSuccess = { Outcome.Success(it) },
            onFailure = { Outcome.Failure(KiraError.Storage(it::class.simpleName)) },
        )
    }

    /** Restores a memory from 7-day Recently Deleted trash and re-indexes it in FTS5. */
    suspend fun restore(spaceId: SpaceId, id: String): Outcome<MemoryItem?> = withContext(io) {
        val existing = store.memories.get(id) ?: return@withContext Outcome.Success(null)
        if (!visibleIn(spaceId, existing.space_id, existing.scope)) {
            return@withContext Outcome.Failure(KiraError.Policy("memory $id does not belong to space ${spaceId.value}"))
        }
        runCatching { store.memories.restore(id)?.toDomain() }.fold(
            onSuccess = { Outcome.Success(it) },
            onFailure = { Outcome.Failure(KiraError.Storage(it::class.simpleName)) },
        )
    }

    suspend fun listTrashed(spaceId: SpaceId): List<Pair<MemoryItem, Long>> = withContext(io) {
        store.memories.listTrashed(spaceId.value, isIsolated(spaceId)).mapNotNull { row ->
            val deletedAt = row.deleted_at ?: return@mapNotNull null
            row.toDomain() to deletedAt
        }
    }

    suspend fun purgeExpiredTrash(cutoffMillis: Long): Int = withContext(io) {
        store.memories.purgeExpiredTrash(cutoffMillis)
    }

    override suspend fun forgetFromTool(spaceId: SpaceId, id: String): Outcome<Boolean> =
        trash(spaceId, id)

    /** Whether a memory of [memorySpaceId] with [scope] is visible from [spaceId] (isolation, Issue #14). */
    fun visibleIn(spaceId: SpaceId, memorySpaceId: String, scope: String): Boolean =
        if (isIsolated(spaceId)) {
            scope == MemoryScopeKind.SPACE.wire && memorySpaceId == spaceId.value
        } else {
            memorySpaceId == spaceId.value || scope == MemoryScopeKind.PERSONAL.wire
        }

    /**
     * The user's own edit of a memory's value from the memory detail screen (M-07, #151). The new value replaces the
     * value and the display sentence, an `edited` history entry by the user records before and after, the search
     * index is rewritten in the same transaction, and sources stay as they were. The status never changes: a memory
     * waiting for confirmation still waits. Only active and waiting memories of a Space that can see them are edited.
     */
    suspend fun edit(spaceId: SpaceId, id: String, newValue: String): MemoryEdit = withContext(io) {
        val value = newValue.trim()
        if (value.isEmpty()) return@withContext MemoryEdit.Blank
        if (CredentialFilter.containsCredential(value)) {
            return@withContext MemoryEdit.Failed("credentials_not_allowed")
        }
        val existing = store.memories.getActive(id) ?: return@withContext MemoryEdit.NotFound
        if (existing.status != MemoryStatus.ACTIVE.wire && existing.status != MemoryStatus.PENDING_CONFIRMATION.wire) {
            return@withContext MemoryEdit.NotFound
        }
        if (!visibleIn(spaceId, existing.space_id, existing.scope)) return@withContext MemoryEdit.OutsideSpace
        if (value == existing.value_text.trim() && value == existing.display_text.trim()) return@withContext MemoryEdit.Unchanged
        runCatching { store.memories.updateValue(id, value, value, confidence = 1.0, byActor = "user", reason = "edited by the user") }.fold(
            onSuccess = { MemoryEdit.Saved(it.toDomain()) },
            onFailure = { MemoryEdit.Failed(it::class.simpleName ?: "error") },
        )
    }

    override suspend fun updateFromTool(
        spaceId: SpaceId,
        id: String,
        valueText: String,
        displayText: String?,
    ): Outcome<MemoryItem> = withContext(io) {
        val cleanVal = valueText.trim()
        val cleanDisplay = displayText?.trim()?.takeIf { it.isNotEmpty() } ?: cleanVal
        if (cleanVal.isEmpty()) return@withContext Outcome.Failure(KiraError.InvalidRequest("value cannot be blank"))
        if (CredentialFilter.containsCredential(cleanVal) || CredentialFilter.containsCredential(cleanDisplay)) {
            return@withContext Outcome.Failure(KiraError.Policy("credentials cannot be stored in memory"))
        }
        val existing = store.memories.getActive(id)
            ?: return@withContext Outcome.Failure(KiraError.InvalidRequest("memory $id not found"))
        if (!visibleIn(spaceId, existing.space_id, existing.scope)) {
            return@withContext Outcome.Failure(KiraError.Policy("memory $id does not belong to space ${spaceId.value}"))
        }
        val localSensitive = SensitivityClassifier.isSensitive(existing.subject, existing.predicate, cleanVal, cleanDisplay)
        val effectiveSensitivity = if (localSensitive || existing.sensitivity == MemorySensitivity.SENSITIVE.wire) {
            MemorySensitivity.SENSITIVE.wire
        } else {
            existing.sensitivity
        }
        try {
            val requiresConfirmation = existing.status == MemoryStatus.ACTIVE.wire ||
                existing.origin == MemoryOrigin.EXPLICIT.wire ||
                existing.pinned != 0L ||
                localSensitive
            val updated = if (requiresConfirmation) {
                store.memories.create(
                    spaceId = existing.space_id,
                    scope = existing.scope,
                    type = existing.type,
                    subject = existing.subject,
                    predicate = existing.predicate,
                    valueText = cleanVal,
                    displayText = cleanDisplay,
                    language = existing.language,
                    confidence = 0.8,
                    sensitivity = effectiveSensitivity,
                    status = MemoryStatus.PENDING_CONFIRMATION.wire,
                    origin = MemoryOrigin.AUTO.wire,
                    pinned = false,
                    reason = "proposed update via tool",
                    replacesId = if (existing.status == MemoryStatus.ACTIVE.wire) existing.id else null,
                ).toDomain()
            } else {
                store.memories.updateValue(
                    id = id,
                    valueText = cleanVal,
                    displayText = cleanDisplay,
                    confidence = existing.confidence,
                    byActor = "auto",
                    reason = "updated via tool",
                ).toDomain()
            }
            Outcome.Success(updated)
        } catch (e: kotlin.coroutines.cancellation.CancellationException) {
            throw e
        } catch (e: Exception) {
            Outcome.Failure(KiraError.Storage(e::class.simpleName))
        }
    }

    suspend fun forgetBySubject(spaceId: SpaceId, subject: String): Outcome<Int> = withContext(io) {
        runCatching { store.memories.forgetBySubject(spaceId.value, subject) }.fold(
            onSuccess = { Outcome.Success(it) },
            onFailure = { Outcome.Failure(KiraError.Storage(it::class.simpleName)) },
        )
    }

    suspend fun exportJson(spaceId: SpaceId): String = withContext(io) {
        val isolated = isIsolated(spaceId)
        val all = listOf(MemoryStatus.ACTIVE, MemoryStatus.SUPERSEDED, MemoryStatus.PENDING_CONFIRMATION)
            .flatMap { store.memories.listVisible(spaceId.value, isolated, it.wire) }
        val records = all.map { row ->
            ExportedMemoryRecord(
                id = row.id,
                scope = row.scope,
                type = row.type,
                subject = row.subject,
                predicate = row.predicate,
                valueText = row.value_text,
                displayText = row.display_text,
                status = row.status,
                confidence = row.confidence,
                recordedAt = row.recorded_at,
                sources = store.memories.sources(row.id).map { "${it.message_id}:${it.quote_text}" },
                historyCount = store.memories.history(row.id).size,
            )
        }
        json.encodeToString(ExportedMemoryBundle(items = records))
    }

    companion object {
        const val LEARNING_PAUSED_KEY = "memory.learning_paused"
    }
}

/** Normalized letters and digits only, so case, punctuation and Arabic spelling variants do not matter. */
internal fun comparableMemoryText(text: String): String =
    ArabicNormalizer.normalizeText(text).lowercase().map { if (it.isLetterOrDigit()) it else ' ' }.joinToString("")
        .split(' ').filter { it.isNotEmpty() }.joinToString(" ")

/** The result of [MemoryService.edit]. */
sealed interface MemoryEdit {
    data class Saved(val item: MemoryItem) : MemoryEdit
    data object Blank : MemoryEdit
    data object Unchanged : MemoryEdit
    data object NotFound : MemoryEdit
    data object OutsideSpace : MemoryEdit
    data class Failed(val reason: String) : MemoryEdit
}

package dev.kira.domain.memory

import dev.kira.agent.memory.Int8Quantizer
import dev.kira.agent.memory.QuantizedVector
import dev.kira.agent.memory.VectorHit
import dev.kira.agent.memory.VectorSearchBackend

import dev.kira.core.common.SimpleLock
import dev.kira.core.database.KiraStore
import dev.kira.core.database.SqliteVecOperations
import dev.kira.core.database.SqliteVecProbe

/**
 * Native `sqlite-vec` (`vec0`) [VectorSearchBackend] with automatic transparent fallback to in-memory
 * [VectorIndex] whenever `vec_version()` is unavailable on the current SQLite build.
 *
 * Syncs `vec0` shadow virtual tables lazily from `embedding` ONLY when [KiraStore.embeddingGeneration]
 * advances, keeping per-token streaming overhead at zero.
 */
class SqliteVecBackend(
    private val store: KiraStore,
    private val fallback: VectorIndex = VectorIndex(store),
    private val probe: SqliteVecOperations = SqliteVecProbe,
) : VectorSearchBackend {
    private data class SyncedPartition(
        val tableName: String,
        val dims: Int,
        var generation: Long,
        var reconciledPersisted: Boolean = false,
        val indexedSignatures: MutableMap<String, String> = mutableMapOf(),
    )

    private val lock = SimpleLock()
    private val partitions = mutableMapOf<String, SyncedPartition>()
    private var syncCount: Long = 0L

    val detectedVecVersion: String? by lazy { probe.vecVersion(store) }

    val isNativeAvailable: Boolean
        get() = detectedVecVersion != null

    val nativeSyncCount: Long
        get() = lock.withLock { syncCount }

    override val backendName: String
        get() = if (isNativeAvailable) "sqlite-vec" else fallback.backendName

    override fun search(
        ownerKind: String,
        modelId: String,
        query: FloatArray,
        allowedIds: Set<String>?,
        limit: Int,
    ): List<VectorHit> {
        if (query.isEmpty() || limit <= 0) return emptyList()
        if (allowedIds != null && allowedIds.isEmpty()) return emptyList()
        if (!isNativeAvailable) {
            return fallback.search(ownerKind, modelId, query, allowedIds, limit)
        }
        val tableName = ensurePartitionSynced(ownerKind, modelId, query.size)
            ?: return fallback.search(ownerKind, modelId, query, allowedIds, limit)
        val hits = probe.queryVecKnn(store, tableName, query, limit, allowedIds)
        return hits
            .map { VectorHit(ownerId = it.ownerId, score = it.cosineSimilarity) }
            .sortedByDescending { it.score }
            .let { if (it.size <= limit) it else it.subList(0, limit) }
    }

    private class VecSyncAbortException : RuntimeException()

    private fun ensurePartitionSynced(ownerKind: String, modelId: String, dims: Int): String? {
        val partitionKey = "$ownerKind:$modelId:$dims"
        val currentGeneration = store.embeddingGeneration.value
        val upToDateTable = lock.withLock {
            val part = partitions[partitionKey]
            if (part != null && part.generation == currentGeneration) part.tableName else null
        }
        if (upToDateTable != null) return upToDateTable

        val tableName = SqliteVecProbe.tableNameFor(ownerKind, modelId, dims)

        return lock.withLock {
            val part = partitions.getOrPut(partitionKey) {
                SyncedPartition(tableName = tableName, dims = dims, generation = -1L)
            }
            if (part.generation == store.embeddingGeneration.value) return@withLock part.tableName

            val stagedSignatures = part.indexedSignatures.toMutableMap()
            val shouldReconcilePersisted = !part.reconciledPersisted
            val syncedGeneration = try {
                store.writeQuiet {
                    val txGeneration = store.embeddingGeneration.value
                    val rows = store.memories.listEmbeddings(ownerKind, modelId).filter { it.dims.toInt() == dims }
                    val currentById = rows.associateBy { it.owner_id }

                    if (!probe.ensureVecTable(store, tableName, dims)) throw VecSyncAbortException()
                    // On first sync after app restart, reconcile any persisted vec0 IDs against live embeddings
                    // so forgotten/trashed memories never leak stale vectors across restarts.
                    val staleIds = LinkedHashSet<String>()
                    if (shouldReconcilePersisted) {
                        probe.listVecIds(store, tableName).forEach { id ->
                            if (id !in currentById) staleIds.add(id)
                        }
                    }
                    stagedSignatures.keys.forEach { id ->
                        if (id !in currentById) staleIds.add(id)
                    }
                    for (removed in staleIds) {
                        if (!probe.deleteVec(store, tableName, removed)) throw VecSyncAbortException()
                        stagedSignatures.remove(removed)
                    }
                    // Upsert only new or changed vectors (dequantized from compact int8 storage).
                    for ((ownerId, row) in currentById) {
                        val sig = "${row.content_hash}:${row.created_at}:${row.scale}:${row.vec.size}"
                        if (stagedSignatures[ownerId] == sig) continue
                        val floatVec = Int8Quantizer.dequantize(QuantizedVector(scale = row.scale, bytes = row.vec))
                        if (!probe.upsertVec(store, tableName, ownerId, floatVec)) throw VecSyncAbortException()
                        stagedSignatures[ownerId] = sig
                    }
                    txGeneration
                }
            } catch (_: VecSyncAbortException) {
                null
            }
            if (syncedGeneration == null) return@withLock null
            part.reconciledPersisted = true
            part.indexedSignatures.clear()
            part.indexedSignatures.putAll(stagedSignatures)
            part.generation = syncedGeneration
            syncCount++
            tableName
        }
    }
}

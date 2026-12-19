package dev.kira.domain.memory

/**
 * Semantic vector search SPI (T-R1-MEM-04). Implemented by in-memory [VectorIndex] and optional
 * native `sqlite-vec` (`vec0`) backends with automatic fallback.
 */
interface VectorSearchBackend {
    val backendName: String

    fun search(
        ownerKind: String,
        modelId: String,
        query: FloatArray,
        allowedIds: Set<String>? = null,
        limit: Int = 30,
    ): List<VectorHit>
}

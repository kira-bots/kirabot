package dev.kira.core.testing

import dev.kira.core.database.BlobStorage

/** In-memory [BlobStorage] for tests. Release builds use the platform's file storage (Issue #121). */
class InMemoryBlobStorage : BlobStorage {
    private val map = mutableMapOf<String, ByteArray>()
    override fun writeAtomic(relativePath: String, bytes: ByteArray) {
        map[relativePath] = bytes.copyOf()
    }
    override fun read(relativePath: String): ByteArray? = map[relativePath]?.copyOf()
    override fun exists(relativePath: String): Boolean = relativePath in map
    override fun delete(relativePath: String): Boolean = map.remove(relativePath) != null
    fun size(): Int = map.size
}

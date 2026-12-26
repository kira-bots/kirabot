package dev.kira.core.database

import app.cash.sqldelight.db.QueryResult
import app.cash.sqldelight.db.SqlDriver

data class SqliteVecHit(
    val ownerId: String,
    val distance: Double,
) {
    /** Converts `vec0` cosine distance (`1 - cos`) to cosine similarity in `[-1, 1]`. */
    val cosineSimilarity: Float
        get() = (1.0 - distance).toFloat().coerceIn(-1f, 1f)
}

/**
 * Low-level `sqlite-vec` (`vec0`) operations SPI over a [KiraStore] so [dev.kira.domain.memory] can delegate
 * to native `vec0` KNN search when available and fall back cleanly to in-memory int8 search otherwise.
 */
interface SqliteVecOperations {
    fun vecVersion(store: KiraStore): String?
    fun ensureVecTable(store: KiraStore, tableName: String, dims: Int): Boolean
    fun upsertVec(store: KiraStore, tableName: String, ownerId: String, vector: FloatArray): Boolean
    fun deleteVec(store: KiraStore, tableName: String, ownerId: String): Boolean
    fun listVecIds(store: KiraStore, tableName: String): Set<String> = emptySet()
    fun queryVecKnn(
        store: KiraStore,
        tableName: String,
        query: FloatArray,
        limit: Int,
        allowedIds: Set<String>? = null,
    ): List<SqliteVecHit>
}

/**
 * Raw [SqlDriver] probe and KNN runner for statically linked `sqlite-vec` (`USING vec0`).
 *
 * SQLDelight's SQLite 3.38 dialect does not parse `USING vec0(...)` virtual table DDL or `MATCH`/`k = ?`
 * KNN predicates, so all `vec0` statements execute via parameterized raw [SqlDriver.execute] /
 * [SqlDriver.executeQuery] with strict table-identifier validation.
 */
object SqliteVecProbe : SqliteVecOperations {
    private val VALID_TABLE_NAME = Regex("""^[A-Za-z_][A-Za-z0-9_]{0,63}$""")

    /** Returns the loaded `sqlite-vec` version (e.g. `"v0.1.9"`), or `null` if unavailable on this driver. */
    fun vecVersion(driver: SqlDriver): String? = runCatching {
        driver.executeQuery(
            identifier = null,
            sql = "SELECT vec_version()",
            mapper = { cursor ->
                val ver = if (cursor.next().value) cursor.getString(0)?.trim()?.takeIf { it.isNotEmpty() } else null
                QueryResult.Value(ver)
            },
            parameters = 0,
        ).value
    }.getOrNull()

    override fun vecVersion(store: KiraStore): String? = vecVersion(store.rawDriver())

    /** Creates a cosine-distance `vec0` virtual table if absent. Returns `false` when `vec0` is unavailable. */
    fun ensureVecTable(driver: SqlDriver, tableName: String, dims: Int): Boolean {
        val safeTable = requireValidTableName(tableName)
        require(dims in 1..4096) { "invalid vector dimensions: $dims" }
        return runCatching {
            driver.execute(
                identifier = null,
                sql = "CREATE VIRTUAL TABLE IF NOT EXISTS $safeTable USING vec0(owner_id TEXT PRIMARY KEY, embedding float[$dims] distance_metric=cosine)",
                parameters = 0,
            ).value
            true
        }.getOrDefault(false)
    }

    override fun ensureVecTable(store: KiraStore, tableName: String, dims: Int): Boolean =
        ensureVecTable(store.rawDriver(), tableName, dims)

    /** Replaces [ownerId]'s float32 vector in [tableName] using little-endian IEEE 754 BLOB encoding. */
    fun upsertVec(driver: SqlDriver, tableName: String, ownerId: String, vector: FloatArray): Boolean {
        val safeTable = requireValidTableName(tableName)
        if (vector.isEmpty()) return false
        val blob = floatArrayToLittleEndianBytes(vector)
        return runCatching {
            driver.execute(
                identifier = null,
                sql = "DELETE FROM $safeTable WHERE owner_id = ?",
                parameters = 1,
            ) {
                bindString(0, ownerId)
            }.value
            driver.execute(
                identifier = null,
                sql = "INSERT INTO $safeTable(owner_id, embedding) VALUES (?, ?)",
                parameters = 2,
            ) {
                bindString(0, ownerId)
                bindBytes(1, blob)
            }.value
            true
        }.getOrDefault(false)
    }

    override fun upsertVec(store: KiraStore, tableName: String, ownerId: String, vector: FloatArray): Boolean =
        upsertVec(store.rawDriver(), tableName, ownerId, vector)

    /** Removes [ownerId] from [tableName]. */
    fun deleteVec(driver: SqlDriver, tableName: String, ownerId: String): Boolean {
        val safeTable = requireValidTableName(tableName)
        return runCatching {
            driver.execute(
                identifier = null,
                sql = "DELETE FROM $safeTable WHERE owner_id = ?",
                parameters = 1,
            ) {
                bindString(0, ownerId)
            }.value
            true
        }.getOrDefault(false)
    }

    override fun deleteVec(store: KiraStore, tableName: String, ownerId: String): Boolean =
        deleteVec(store.rawDriver(), tableName, ownerId)

    /** Lists all persisted `owner_id` keys currently stored in [tableName] for startup reconciliation. */
    fun listVecIds(driver: SqlDriver, tableName: String): Set<String> {
        val safeTable = requireValidTableName(tableName)
        return runCatching {
            driver.executeQuery(
                identifier = null,
                sql = "SELECT owner_id FROM $safeTable",
                mapper = { cursor ->
                    val out = LinkedHashSet<String>()
                    while (cursor.next().value) {
                        cursor.getString(0)?.let(out::add)
                    }
                    QueryResult.Value(out as Set<String>)
                },
                parameters = 0,
            ).value
        }.getOrDefault(emptySet())
    }

    override fun listVecIds(store: KiraStore, tableName: String): Set<String> =
        listVecIds(store.rawDriver(), tableName)

    /**
     * Executes a native `vec0` KNN search ordered by ascending cosine distance.
     * When [allowedIds] is provided, over-fetches candidates before filtering down to [limit].
     */
    fun queryVecKnn(
        driver: SqlDriver,
        tableName: String,
        query: FloatArray,
        limit: Int,
        allowedIds: Set<String>? = null,
    ): List<SqliteVecHit> {
        val safeTable = requireValidTableName(tableName)
        if (query.isEmpty() || limit <= 0) return emptyList()
        if (allowedIds != null && allowedIds.isEmpty()) return emptyList()
        val maxFetchK = 4096
        val targetHits = if (allowedIds == null) limit else minOf(limit, allowedIds.size)
        var fetchK = if (allowedIds == null) limit else minOf(maxOf(limit * 4, 64), maxFetchK)
        val blob = floatArrayToLittleEndianBytes(query)
        return runCatching {
            var hits: List<SqliteVecHit> = emptyList()
            while (true) {
                var rawCount = 0
                hits = driver.executeQuery(
                    identifier = null,
                    sql = "SELECT owner_id, distance FROM $safeTable WHERE embedding MATCH ? AND k = ? ORDER BY distance ASC",
                    mapper = { cursor ->
                        val out = ArrayList<SqliteVecHit>(minOf(targetHits, 64))
                        while (cursor.next().value) {
                            rawCount++
                            val id = cursor.getString(0) ?: continue
                            val dist = cursor.getDouble(1) ?: continue
                            if (allowedIds != null && id !in allowedIds) continue
                            out += SqliteVecHit(id, dist)
                            if (out.size >= targetHits) break
                        }
                        QueryResult.Value(out)
                    },
                    parameters = 2,
                ) {
                    bindBytes(0, blob)
                    bindLong(1, fetchK.toLong())
                }.value
                if (allowedIds == null || hits.size >= targetHits || rawCount < fetchK || fetchK >= maxFetchK) {
                    break
                }
                fetchK = minOf(fetchK * 4, maxFetchK)
            }
            hits
        }.getOrDefault(emptyList())
    }

    override fun queryVecKnn(
        store: KiraStore,
        tableName: String,
        query: FloatArray,
        limit: Int,
        allowedIds: Set<String>?,
    ): List<SqliteVecHit> = queryVecKnn(store.rawDriver(), tableName, query, limit, allowedIds)

    /** Builds a deterministic, SQL-safe `vec0` virtual table name for `(ownerKind, modelId, dims)`. */
    fun tableNameFor(ownerKind: String, modelId: String, dims: Int): String {
        val kindClean = ownerKind.lowercase().replace(Regex("[^a-z0-9]"), "_").take(12).ifEmpty { "v" }
        val hash = dev.kira.security.crypto.Sha256.hex("$ownerKind:$modelId").take(12)
        return requireValidTableName("kira_vec_${kindClean}_${hash}_$dims")
    }

    internal fun requireValidTableName(tableName: String): String {
        require(VALID_TABLE_NAME.matches(tableName)) { "invalid vec0 table name: $tableName" }
        return tableName
    }

    /** Encodes [values] as packed little-endian IEEE 754 float32 bytes expected by `sqlite-vec`. */
    fun floatArrayToLittleEndianBytes(values: FloatArray): ByteArray {
        val out = ByteArray(values.size * 4)
        for (i in values.indices) {
            val bits = values[i].toRawBits()
            val o = i * 4
            out[o] = (bits and 0xFF).toByte()
            out[o + 1] = ((bits ushr 8) and 0xFF).toByte()
            out[o + 2] = ((bits ushr 16) and 0xFF).toByte()
            out[o + 3] = ((bits ushr 24) and 0xFF).toByte()
        }
        return out
    }
}

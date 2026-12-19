package dev.kira.core.database

import app.cash.sqldelight.db.AfterVersion
import app.cash.sqldelight.db.QueryResult
import app.cash.sqldelight.db.SqlDriver
import app.cash.sqldelight.db.SqlSchema
import dev.kira.core.common.ArabicNormalizer
import dev.kira.core.database.db.KiraDatabase
import dev.kira.core.database.db.Message
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonPrimitive

/**
 * The store schema: SQLDelight's generated tables plus the full-text index, which SQLDelight's dialect does not
 * parse (FTS5 external content, its `'delete'` command and the sync triggers). Use this, not
 * `KiraDatabase.Schema`, everywhere a store is created.
 */
object KiraSchema : SqlSchema<QueryResult.Value<Unit>> {
    override val version: Long get() = KiraDatabase.Schema.version

    override fun create(driver: SqlDriver): QueryResult.Value<Unit> {
        KiraDatabase.Schema.create(driver)
        SearchSchema.create(driver)
        return QueryResult.Unit
    }

    override fun migrate(driver: SqlDriver, oldVersion: Long, newVersion: Long, vararg callbacks: AfterVersion): QueryResult.Value<Unit> {
        val allCallbacks = callbacks.toMutableList()
        if (oldVersion < 3L && newVersion >= 3L) {
            allCallbacks += AfterVersion(2L) { d -> SearchSchema.createLifeHubFts(d) }
        }
        if (oldVersion < 5L && newVersion >= 5L) {
            allCallbacks += AfterVersion(4L) { d -> backfillHomeChats(d) }
        }
        return KiraDatabase.Schema.migrate(driver, oldVersion, newVersion, *allCallbacks.toTypedArray())
    }

    private fun backfillHomeChats(driver: SqlDriver) {
        // Promote each space's existing active "General" (or oldest active non-incognito) chat to `is_home = 1`
        // when no home chat exists yet.
        driver.execute(
            null,
            """
            UPDATE chat SET is_home = 1, pinned = 1
            WHERE id IN (
                SELECT c.id FROM chat c
                WHERE c.state = 'active' AND c.incognito = 0
                  AND NOT EXISTS (SELECT 1 FROM chat h WHERE h.space_id = c.space_id AND h.is_home = 1)
                  AND c.id = (
                      SELECT c2.id FROM chat c2
                      WHERE c2.space_id = c.space_id AND c2.state = 'active' AND c2.incognito = 0
                      ORDER BY CASE WHEN LOWER(COALESCE(c2.title, '')) IN ('main kira', 'general') THEN 0 ELSE 1 END,
                               c2.created_at ASC, c2.id ASC
                      LIMIT 1
                  )
            )
            """.trimIndent(),
            0,
        )
    }
}

/** The FTS5 indexes over `message_search`, `memory_search`, and `life_items_search` plus sync triggers (architecture §5.6). */
internal object SearchSchema {
    val lifeHubStatements = listOf(
        "CREATE VIRTUAL TABLE IF NOT EXISTS life_items_fts USING fts5(body_norm, content='life_items_search', content_rowid='doc_id', " +
            "tokenize='unicode61 remove_diacritics 2')",
        "CREATE TRIGGER IF NOT EXISTS life_items_search_ai AFTER INSERT ON life_items_search BEGIN " +
            "INSERT INTO life_items_fts(rowid, body_norm) VALUES (new.doc_id, new.body_norm); END",
        "CREATE TRIGGER IF NOT EXISTS life_items_search_ad AFTER DELETE ON life_items_search BEGIN " +
            "INSERT INTO life_items_fts(life_items_fts, rowid, body_norm) VALUES ('delete', old.doc_id, old.body_norm); END",
        "CREATE TRIGGER IF NOT EXISTS life_items_search_au AFTER UPDATE ON life_items_search BEGIN " +
            "INSERT INTO life_items_fts(life_items_fts, rowid, body_norm) VALUES ('delete', old.doc_id, old.body_norm); " +
            "INSERT INTO life_items_fts(rowid, body_norm) VALUES (new.doc_id, new.body_norm); END",
    )

    val statements = listOf(
        "CREATE VIRTUAL TABLE message_fts USING fts5(body_norm, content='message_search', content_rowid='doc_id', " +
            "tokenize='unicode61 remove_diacritics 2')",
        "CREATE TRIGGER message_search_ai AFTER INSERT ON message_search BEGIN " +
            "INSERT INTO message_fts(rowid, body_norm) VALUES (new.doc_id, new.body_norm); END",
        "CREATE TRIGGER message_search_ad AFTER DELETE ON message_search BEGIN " +
            "INSERT INTO message_fts(message_fts, rowid, body_norm) VALUES ('delete', old.doc_id, old.body_norm); END",
        "CREATE TRIGGER message_search_au AFTER UPDATE ON message_search BEGIN " +
            "INSERT INTO message_fts(message_fts, rowid, body_norm) VALUES ('delete', old.doc_id, old.body_norm); " +
            "INSERT INTO message_fts(rowid, body_norm) VALUES (new.doc_id, new.body_norm); END",
        "CREATE VIRTUAL TABLE memory_fts USING fts5(body_norm, content='memory_search', content_rowid='doc_id', " +
            "tokenize='unicode61 remove_diacritics 2')",
        "CREATE TRIGGER memory_search_ai AFTER INSERT ON memory_search BEGIN " +
            "INSERT INTO memory_fts(rowid, body_norm) VALUES (new.doc_id, new.body_norm); END",
        "CREATE TRIGGER memory_search_ad AFTER DELETE ON memory_search BEGIN " +
            "INSERT INTO memory_fts(memory_fts, rowid, body_norm) VALUES ('delete', old.doc_id, old.body_norm); END",
        "CREATE TRIGGER memory_search_au AFTER UPDATE ON memory_search BEGIN " +
            "INSERT INTO memory_fts(memory_fts, rowid, body_norm) VALUES ('delete', old.doc_id, old.body_norm); " +
            "INSERT INTO memory_fts(rowid, body_norm) VALUES (new.doc_id, new.body_norm); END",
    ) + lifeHubStatements

    fun create(driver: SqlDriver) {
        statements.forEach { driver.execute(null, it, 0) }
    }

    fun createLifeHubFts(driver: SqlDriver) {
        lifeHubStatements.forEach { driver.execute(null, it, 0) }
    }
}

/** Search filters (the query DSL of T-R1-DATA-03). Dates are Unix milliseconds, [to] exclusive. */
data class SearchQuery(
    val spaceId: String,
    val text: String,
    val from: Long? = null,
    val to: Long? = null,
    /** `user` or `assistant`; null for both. */
    val role: String? = null,
    val hasAttachment: Boolean = false,
    val limit: Int = 50,
)

/** One hit. [highlights] are ranges in [snippet] that matched the query. */
data class SearchHit(
    val messageId: String,
    val chatId: String,
    val role: String,
    val createdAt: Long,
    val snippet: String,
    val highlights: List<IntRange>,
    val rank: Double,
)

/**
 * Keeps `message_search` in step with messages, inside the caller's write transaction (T-R1-DATA-03).
 * Incognito chats are never indexed.
 */
internal object SearchIndexer {
    const val REBUILD_KIND = "search.rebuild"
    const val REBUILD_BATCH = 500L

    /** Indexes [message] with its current text parts. A message with no text is removed from the index. */
    fun index(scope: WriteScope, message: Message) {
        val db = scope.db
        val chat = db.chatQueries.getChat(message.chat_id).executeAsOneOrNull()
        if (chat == null || chat.incognito != 0L || message.role !in INDEXED_ROLES) {
            db.searchQueries.deleteDoc(message.id)
            return
        }
        val parts = db.messageQueries.partsFor(message.id).executeAsList()
        val text = parts.filter { it.kind == "text" }.joinToString("\n") { it.body }
        if (text.isBlank()) {
            db.searchQueries.deleteDoc(message.id)
            return
        }
        db.searchQueries.upsertDoc(
            message_id = message.id,
            space_id = message.space_id,
            chat_id = message.chat_id,
            role = message.role,
            has_attachment = if (parts.any { it.kind == "attachment" }) 1L else 0L,
            created_at = message.created_at,
            body_norm = ArabicNormalizer.normalizeText(text),
        )
    }

    /**
     * Rebuilds the index from `message`, [REBUILD_BATCH] messages per job, each job enqueuing the next with its
     * cursor, so a crash resumes where it stopped. The last job rebuilds the FTS structure and checks it.
     */
    fun startRebuild(store: KiraStore): Boolean = store.write {
        val run = now.toString()
        enqueue(REBUILD_KIND, "$REBUILD_KIND:$run:", payload(run, ""))
    }

    /**
     * One rebuild step. The first step checks the index and clears the documents; each step indexes the next
     * batch and enqueues the following step in the same transaction, with a key derived from the run and the
     * cursor, so a repeated step (at-least-once delivery) neither skips nor duplicates work.
     */
    fun rebuildHandler(store: KiraStore): OutboxHandler = outboxHandler { job ->
        val payload = Json.parseToJsonElement(job.payload) as JsonObject
        val run = payload["run"]?.jsonPrimitive?.contentOrNull.orEmpty()
        val after = payload["after"]?.jsonPrimitive?.contentOrNull.orEmpty()
        store.write {
            if (after.isEmpty()) {
                lastStartCheck = integrityOk(store.rawDriver())
                db.searchQueries.deleteAllDocs()
            }
            val batch = db.messageQueries.messagesAfter(after = after, limit = REBUILD_BATCH).executeAsList()
            batch.forEach { index(this, it) }
            if (batch.size.toLong() == REBUILD_BATCH) {
                enqueue(REBUILD_KIND, "$REBUILD_KIND:$run:${batch.last().id}", payload(run, batch.last().id))
            } else {
                store.rawDriver().execute(null, "INSERT INTO message_fts(message_fts) VALUES ('rebuild')", 0)
                check(integrityOk(store.rawDriver())) { "search index failed its integrity check after rebuild" }
            }
        }
    }

    /** The integrity result found when the last rebuild started, for diagnostics. */
    var lastStartCheck: Boolean? = null
        private set

    /** FTS5's own consistency check of the index. */
    fun integrityOk(driver: SqlDriver): Boolean = try {
        driver.execute(null, "INSERT INTO message_fts(message_fts) VALUES ('integrity-check')", 0)
        true
    } catch (e: Exception) {
        false
    }

    private fun payload(run: String, after: String) =
        JsonObject(mapOf("run" to JsonPrimitive(run), "after" to JsonPrimitive(after))).toString()

    private val INDEXED_ROLES = setOf("user", "assistant")
}

/** Full-text search over one space's messages (T-R1-DATA-03). */
class SearchService internal constructor(private val store: KiraStore) {
    /**
     * Matches every query token (the last one as a prefix), ranks by BM25 plus a recency term, and builds
     * snippets on the original text. Trashed and incognito chats are excluded.
     */
    fun search(query: SearchQuery, now: Long = store.clock()): List<SearchHit> {
        val tokens = tokens(query.text)
        if (tokens.isEmpty()) return emptyList()
        val match = tokens.mapIndexed { i, t -> "\"$t\"" + if (i == tokens.lastIndex) "*" else "" }.joinToString(" ")
        val rows = store.read {
            store.rawDriver().executeQuery(
                identifier = null,
                sql = SEARCH_SQL,
                mapper = { cursor ->
                    val out = mutableListOf<Row>()
                    while (cursor.next().value) {
                        out += Row(cursor.getString(0)!!, cursor.getString(1)!!, cursor.getString(2)!!, cursor.getLong(3)!!, cursor.getDouble(4)!!)
                    }
                    QueryResult.Value(out)
                },
                parameters = 11,
            ) {
                bindString(0, match)
                bindString(1, query.spaceId)
                bindLong(2, query.from)
                bindLong(3, query.from)
                bindLong(4, query.to)
                bindLong(5, query.to)
                bindString(6, query.role)
                bindString(7, query.role)
                bindLong(8, if (query.hasAttachment) 1L else 0L)
                bindDouble(9, now.toDouble())
                bindLong(10, query.limit.toLong())
            }.value
        }
        return rows.map { row ->
            val original = store.messages.parts(row.messageId).filter { it.kind == "text" }.joinToString("\n") { it.body }
            val (snippet, highlights) = snippet(original, tokens)
            SearchHit(row.messageId, row.chatId, row.role, row.createdAt, snippet, highlights, row.rank)
        }
    }

    /** Documents in the index, for diagnostics and tests. */
    fun indexedCount(): Long = store.db.searchQueries.countDocs().executeAsOne()

    /** Whether the FTS index agrees with its content table. */
    fun integrityOk(): Boolean = SearchIndexer.integrityOk(store.rawDriver())

    /** Queues a full, resumable rebuild of the index (outbox job `search.rebuild`). */
    fun startRebuild(): Boolean = SearchIndexer.startRebuild(store)

    /** The handler to register with the [OutboxWorker] for rebuild jobs. */
    fun rebuildHandler(): Pair<String, OutboxHandler> = SearchIndexer.REBUILD_KIND to SearchIndexer.rebuildHandler(store)

    private data class Row(val messageId: String, val chatId: String, val role: String, val createdAt: Long, val rank: Double)

    companion object {
        /** Weight of one day of age against BM25 (whose better scores are more negative). */
        const val RECENCY_PER_DAY = 0.02
        const val SNIPPET_CONTEXT = 40

        /** Normalized query tokens: runs of letters and digits, as the `unicode61` tokenizer splits them. */
        fun tokens(text: String): List<String> {
            val normalized = ArabicNormalizer.normalizeText(text)
            val out = mutableListOf<String>()
            val current = StringBuilder()
            for (ch in normalized) {
                if (ch.isLetterOrDigit()) {
                    current.append(ch)
                } else if (current.isNotEmpty()) {
                    out += current.toString()
                    current.clear()
                }
            }
            if (current.isNotEmpty()) out += current.toString()
            return out.take(MAX_TOKENS)
        }

        /** A window of [original] around the first match, with the matched ranges inside it. */
        fun snippet(original: String, tokens: List<String>): Pair<String, List<IntRange>> {
            val n = ArabicNormalizer.normalize(original)
            val matches = tokens.flatMap { token ->
                generateSequence(n.text.indexOf(token)) { prev -> n.text.indexOf(token, prev + 1).takeIf { it >= 0 } }
                    .takeWhile { it >= 0 }
                    .map { it until it + token.length }
                    .toList()
            }.sortedBy { it.first }
            val first = matches.firstOrNull()?.first ?: 0
            val windowStart = n.originalStart(maxOf(0, first - SNIPPET_CONTEXT))
            val windowEnd = n.originalEnd(minOf(n.text.length, first + SNIPPET_CONTEXT * 2))
            val snippet = original.substring(windowStart, maxOf(windowStart, windowEnd))
            val highlights = matches
                .map { (n.originalStart(it.first) - windowStart) until (n.originalEnd(it.last + 1) - windowStart) }
                .filter { it.first >= 0 && it.last < snippet.length }
            return snippet to highlights
        }

        private const val MAX_TOKENS = 16

        private val SEARCH_SQL = """
            SELECT s.message_id, s.chat_id, s.role, s.created_at, bm25(message_fts) AS score
            FROM message_fts
            JOIN message_search s ON s.doc_id = message_fts.rowid
            JOIN chat c ON c.id = s.chat_id
            WHERE message_fts MATCH ?
              AND s.space_id = ?
              AND c.state = 'active' AND c.incognito = 0
              AND (? IS NULL OR s.created_at >= ?)
              AND (? IS NULL OR s.created_at < ?)
              AND (? IS NULL OR s.role = ?)
              AND (? = 0 OR s.has_attachment = 1)
            ORDER BY score + $RECENCY_PER_DAY * ((? - s.created_at) / 86400000.0) ASC, s.created_at DESC
            LIMIT ?
        """.trimIndent()
    }
}

package dev.kira.core.database

import kotlinx.coroutines.test.runTest
import java.nio.file.Files
import kotlin.random.Random
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue

/** Full-text search with Arabic normalization on the JVM encrypted store (T-R1-DATA-03; AT-CHAT-05, AT-CHAT-06 FTS part). */
class SearchTest {
    private val factory = JvmEncryptedDriverFactory(Files.createTempDirectory("kira-search").toFile().apply { deleteOnExit() })
    private val keyBytes = Random.nextBytes(StoreKey.SIZE)
    private var now = 1_800_000_000_000L
    private lateinit var store: KiraStore
    private lateinit var space: String
    private var counter = 0

    @BeforeTest fun open() = runTest {
        val opener = KiraStoreOpener(
            factory,
            storeKeySource { StoreKeyResult.Ready(StoreKey(keyBytes), created = false) },
            appVersion = "test",
            name = NAME,
            clock = { now },
        )
        store = assertIs<StoreOpenResult.Opened>(opener.open()).store
        space = store.spaces.list().single().id
    }

    @AfterTest fun close() {
        store.close()
        SnapshotManager(factory.path(NAME)).deleteAllExcept(keep = null)
        factory.delete(NAME)
    }

    private fun chat(spaceId: String = space, incognito: Boolean = false) = store.chats.create(spaceId, incognito = incognito).id

    private fun user(chatId: String, text: String, at: Long = now): String {
        now = at
        return store.messages.insertUserMessage(chatId, "c-${counter++}", text).message.id
    }

    private fun assistant(chatId: String, parent: String, text: String, attachment: Boolean = false): String {
        val reply = store.messages.startAssistant(chatId, parent, routeId = null, clientMsgId = "a-${counter++}")
        store.messages.checkpoint(reply.id, 0, "text", text)
        if (attachment) store.messages.checkpoint(reply.id, 1, "attachment", "", ref = "sha")
        check(store.messages.transition(reply.id, "streaming", "complete"))
        return reply.id
    }

    private fun search(text: String, role: String? = null, from: Long? = null, to: Long? = null, attachment: Boolean = false, spaceId: String = space) =
        store.search.search(SearchQuery(spaceId, text, from, to, role, attachment))

    @Test fun arabicQueriesMatchAcrossDiacriticsAndLetterForms() {
        val c = chat()
        val diacritized = user(c, "قال مُحَمَّدٌ إنّ المدرسةَ مغلقة اليوم")
        val plain = user(c, "سأذهب إلى المستشفى غدا")
        assertEquals(listOf(diacritized), search("محمد").map { it.messageId })
        assertEquals(listOf(diacritized), search("المدرسه").map { it.messageId })
        assertEquals(listOf(plain), search("المستشفي").map { it.messageId })
        assertEquals(listOf(plain), search("الى المستشفى").map { it.messageId })
    }

    @Test fun englishIsCaseAndAccentInsensitiveWithPrefixOnTheLastToken() {
        val c = chat()
        val id = user(c, "Meet at the Café Riche on Thursday")
        assertEquals(listOf(id), search("cafe").map { it.messageId })
        assertEquals(listOf(id), search("THURS").map { it.messageId })
        assertTrue(search("thurs riche").isEmpty(), "only the last token is a prefix")
        assertTrue(search("   ").isEmpty())
        assertTrue(search("\"*:)").isEmpty(), "query syntax characters are not passed to FTS")
    }

    @Test fun snippetsAreCutFromTheOriginalTextWithHighlights() {
        val c = chat()
        user(c, "مقدمة طويلة ".repeat(10) + "ثم قال مُحَمَّدٌ كلاما مهما " + "وخاتمة ".repeat(10))
        val hit = search("محمد").single()
        val highlighted = hit.highlights.map { hit.snippet.substring(it.first, it.last + 1) }
        assertEquals(listOf("مُحَمَّدٌ"), highlighted)
        assertTrue(hit.snippet.length < 200)
    }

    @Test fun filtersByRoleDateAndAttachment() {
        val c = chat()
        val q = user(c, "budget report for march", at = 1_800_000_000_000L)
        val a = assistant(c, q, "here is the budget report", attachment = true)
        val later = user(c, "budget again", at = 1_800_100_000_000L)
        assertEquals(setOf(q, a, later), search("budget").map { it.messageId }.toSet())
        assertEquals(listOf(a), search("budget", role = "assistant").map { it.messageId })
        assertEquals(setOf(q, a), search("budget", to = 1_800_050_000_000L).map { it.messageId }.toSet())
        assertEquals(listOf(later), search("budget", from = 1_800_050_000_000L).map { it.messageId })
        assertEquals(listOf(a), search("budget", attachment = true).map { it.messageId })
    }

    @Test fun searchIsScopedAndSkipsIncognitoTrashedAndUnfinishedReplies() {
        val other = store.spaces.create("Work").id
        val mine = user(chat(), "quarterly planning notes")
        user(chat(other), "quarterly planning in the other space")
        user(chat(incognito = true), "quarterly planning in secret")
        val trashedChat = chat()
        user(trashedChat, "quarterly planning that was trashed")
        store.chats.trash(trashedChat)
        val c = chat()
        val streaming = store.messages.startAssistant(c, user(c, "unrelated"), null, "s-1")
        store.messages.checkpoint(streaming.id, 0, "text", "quarterly planning still streaming")

        assertEquals(listOf(mine), search("quarterly planning").map { it.messageId })
        assertEquals(1, search("quarterly", spaceId = other).size)
    }

    @Test fun purgingAChatRemovesItsRowsAndIndexEntries() {
        val c = chat()
        val q = user(c, "temporary secret plan")
        assistant(c, q, "noted the secret plan")
        store.runs.start(c, q)
        val keep = user(chat(), "another secret")
        assertEquals(3, search("secret").size)

        store.chats.trash(c)
        now += 1
        assertEquals(1, store.chats.purgeTrashed(cutoff = now + 1))
        assertEquals(listOf(keep), search("secret").map { it.messageId })
        assertEquals(1L, store.search.indexedCount())
        assertTrue(store.messages.list(c).isEmpty())
        assertTrue(store.search.integrityOk())
    }

    @Test fun rebuildRestoresTheIndexInResumableBatches() = runTest {
        val c = chat()
        val ids = (0 until 1_203).map { user(c, "note number $it about gardening") }
        store.write { db.searchQueries.deleteAllDocs() }
        assertTrue(search("gardening").isEmpty())

        assertTrue(store.search.startRebuild())
        val worker = OutboxWorker(store, mapOf(store.search.rebuildHandler()))
        var rounds = 0
        while (worker.drain() > 0) rounds++
        assertEquals(3, rounds, "1,203 messages in batches of 500")
        assertEquals(ids.size.toLong(), store.search.indexedCount())
        assertEquals(ids.size, store.search.search(SearchQuery(space, "gardening", limit = 5_000)).size)
        assertTrue(store.search.integrityOk())
        assertEquals(0L, store.outbox.count("dead"))
    }

    /**
     * A small English and Arabic relevance set (DoD: search eval recorded). Each query has one intended
     * message; recall@1 and recall@3 are printed for the evidence log.
     */
    @Test fun relevanceSet() {
        val c = chat()
        val corpus = mapOf(
            "flight" to "My flight to Cairo leaves Friday at 6 in the morning",
            "dentist" to "Reminder: dentist appointment next Tuesday afternoon",
            "invoice" to "Send the invoice for the website redesign to the client",
            "recipe" to "The lentil soup recipe needs cumin and lemon",
            "deploy" to "The deploy failed because the migration timed out",
            "birthday" to "Buy a birthday gift for Sara before the weekend",
            "ar_meeting" to "اجتماع الفريق يوم الأحد الساعة العاشرة صباحا",
            "ar_doctor" to "موعد الطبيب في المستشفى يوم الخميس",
            "ar_rent" to "دفع إيجار الشقة قبل نهاية الشهر",
            "ar_exam" to "امتحان الرياضيات الأسبوع القادم في المدرسة",
            "ar_travel" to "السفر إلى الإسكندرية بالقطار صباح الجمعة",
            "ar_quran" to "قراءة سُورَةِ الكَهْفِ يومَ الجُمُعَةِ",
        )
        val ids = corpus.mapValues { (_, text) -> user(c, text).also { now += 60_000 } }
        val queries = listOf(
            "cairo flight" to "flight", "dentist tuesday" to "dentist", "invoice client" to "invoice",
            "lentil" to "recipe", "migration" to "deploy", "gift sara" to "birthday",
            "اجتماع الفريق" to "ar_meeting", "الطبيب" to "ar_doctor", "ايجار الشقه" to "ar_rent",
            "امتحان" to "ar_exam", "الاسكندريه" to "ar_travel", "سوره الكهف" to "ar_quran", "الجمعه" to "ar_travel",
        )
        var at1 = 0
        var at3 = 0
        queries.forEach { (q, expected) ->
            val hits = search(q).map { it.messageId }
            if (hits.firstOrNull() == ids.getValue(expected)) at1++
            if (ids.getValue(expected) in hits.take(3)) at3++
        }
        println("search relevance set: ${queries.size} queries, recall@1=$at1/${queries.size}, recall@3=$at3/${queries.size}")
        assertEquals(queries.size, at3, "every intended message is in the top 3")
    }

    /** Query time on a larger store; the ≤ 300 ms target on 100k messages is for the reference phone (T-R1-QA-04). */
    @Test fun queryTimeIsMeasured() {
        val size = System.getProperty("kira.search.bench.size")?.toIntOrNull() ?: 5_000
        val words = listOf("alpha", "beta", "gamma", "delta", "سفر", "عمل", "بيت", "مدرسة", "report", "meeting")
        val random = Random(42)
        val c = chat()
        store.write {
            repeat(size) { i ->
                this@SearchTest.now += 1_000
                store.messages.insertUserMessage(c, "b-$i", List(12) { words[random.nextInt(words.size)] }.joinToString(" ") + " #$i")
            }
        }
        val samples = List(20) { i ->
            val start = System.nanoTime()
            store.search.search(SearchQuery(space, words[i % words.size] + " " + words[(i + 3) % words.size], limit = 50))
            (System.nanoTime() - start) / 1_000
        }.sorted()
        println("search over $size messages on this runner: p50=${samples[10]}us p95=${samples[18]}us")
    }

    private companion object {
        const val NAME = "search.db"
    }
}

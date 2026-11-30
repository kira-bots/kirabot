package dev.kira.core.database

import kotlinx.coroutines.test.runTest
import java.io.File
import java.nio.file.Files
import kotlin.random.Random
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertIs
import kotlin.test.assertTrue
import kotlin.test.fail

/**
 * AT-CHAT-05 timing: search latency over a large encrypted store (SQLCipher, FTS5 with Arabic normalization).
 *
 * `kira.search.bench.messages` sets the corpus size: 2,000 by default (a quick correctness run in the PR gate) and
 * 100,000 in `integration.yml`, where the ≤ 300 ms p95 target is enforced. Runner timings are indicative for the JVM
 * build only; phone timings need the device rows in the qualification report.
 */
class SearchBenchmarkTest {
    private val factory = JvmEncryptedDriverFactory(Files.createTempDirectory("kira-search-bench").toFile().apply { deleteOnExit() })
    private val keyBytes = Random(7).nextBytes(StoreKey.SIZE)
    private var now = 1_800_000_000_000L
    private lateinit var store: KiraStore
    private lateinit var space: String

    @BeforeTest fun open() = runTest {
        val opener = KiraStoreOpener(
            factory,
            storeKeySource { StoreKeyResult.Ready(StoreKey(keyBytes), created = false) },
            appVersion = "bench",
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

    @Test fun searchStaysFastOnALargeStore() {
        val total = System.getProperty("kira.search.bench.messages")?.toIntOrNull() ?: 2_000
        val rnd = Random(42)
        val chats = (0 until maxOf(1, total / 500)).map { store.chats.create(space).id }

        val loadStart = System.nanoTime()
        val needles = mutableMapOf<String, String>()
        for (i in 0 until total) {
            now += 1_000
            val text = when (i) {
                total / 3 -> "قال مُحَمَّدٌ إنّ اجتماعَ الميزانيةِ الفصليةِ تأجّل إلى الخميس".also { needles["ar"] = it }
                total / 2 -> "The quarterly reconciliation spreadsheet for Zanzibar is ready".also { needles["en"] = it }
                else -> sentence(rnd, arabic = i % 2 == 0)
            }
            store.messages.insertUserMessage(chats[i % chats.size], "bench-$i", text)
        }
        val loadSeconds = (System.nanoTime() - loadStart) / 1e9

        val queries = listOf(
            "Arabic rare word, no tashkeel" to "محمد الميزانية",
            "Arabic with alef and taa marbuta variants" to "اجتماع الميزانيه الفصليه",
            "English prefix on the last token" to "quarterly reconcil",
            "English rare word" to "Zanzibar",
            "Common Arabic word (many hits)" to "المشروع",
            "Common English word (many hits)" to "project",
            "No match" to "xylophonequartz",
        )
        val report = StringBuilder(
            "## Search benchmark (AT-CHAT-05)\n\n- Messages: $total in ${chats.size} chats\n- Load: %.1f s\n- JVM: %s %s, %d CPUs\n\n| Query | Hits | p50 ms | p95 ms | max ms |\n| --- | --- | --- | --- | --- |\n"
                .format(loadSeconds, System.getProperty("java.vm.name"), System.getProperty("java.version"), Runtime.getRuntime().availableProcessors()),
        )
        val p95s = mutableListOf<Double>()
        for ((label, q) in queries) {
            repeat(3) { store.search.search(SearchQuery(space, q)) }
            val times = (1..25).map {
                val t0 = System.nanoTime()
                store.search.search(SearchQuery(space, q))
                (System.nanoTime() - t0) / 1e6
            }.sorted()
            val hits = store.search.search(SearchQuery(space, q)).size
            val p95 = times[(times.size * 95 / 100).coerceAtMost(times.size - 1)]
            p95s += p95
            report.append("| $label (`$q`) | $hits | %.1f | %.1f | %.1f |\n".format(times[times.size / 2], p95, times.last()))
        }
        val worst = p95s.max()
        val enforce = total >= 100_000
        report.append("\nWorst p95: %.1f ms. Target ≤ 300 ms at 100k messages: %s.\n".format(worst, if (!enforce) "not enforced below 100k" else if (worst <= 300.0) "met" else "MISSED"))
        System.getProperty("kira.search.bench.report")?.let { File(it).writeText(report.toString()) }
        println(report)

        // Correctness on the large store, at every size.
        assertTrue(store.search.search(SearchQuery(space, "محمد الميزانية")).isNotEmpty(), "the Arabic needle was not found")
        assertTrue(store.search.search(SearchQuery(space, "Zanzibar")).isNotEmpty(), "the English needle was not found")
        assertTrue(store.search.search(SearchQuery(space, "xylophonequartz")).isEmpty())
        if (enforce && worst > 300.0) fail("AT-CHAT-05: worst p95 %.1f ms exceeds 300 ms at %d messages".format(worst, total))
    }

    private fun sentence(rnd: Random, arabic: Boolean): String {
        val words = if (arabic) AR else EN
        return (0 until 6 + rnd.nextInt(14)).joinToString(" ") { words[rnd.nextInt(words.size)] }
    }

    private companion object {
        const val NAME = "kira-search-bench"
        val AR = ("المشروع الاجتماع التقرير الموعد الفريق العميل الخطة الملف الرسالة السفر الطبيب المدرسة الطعام السوق " +
            "الحديقة الكتاب المكتب الطقس المساء الصباح الأسبوع الشهر المدينة الشارع البيت السيارة الهاتف الصورة الفيلم " +
            "الموسيقى القهوة الشاي العشاء الغداء الرياضة الصحة الدواء البنك الحساب الفاتورة الطلب الشحنة").split(' ')
        val EN = ("project meeting report deadline team client plan file message travel doctor school food market garden " +
            "book office weather evening morning week month city street house car phone photo movie music coffee tea " +
            "dinner lunch sport health medicine bank account invoice order shipment review draft budget launch").split(' ')
    }
}

package dev.kira.domain.orchestrator

import dev.kira.core.common.KiraClock
import dev.kira.core.database.JvmEncryptedDriverFactory
import dev.kira.core.database.KiraStoreOpener
import dev.kira.core.database.StoreKeyProvider
import dev.kira.core.database.StoreOpenResult
import dev.kira.core.model.ChatId
import dev.kira.core.model.RunId
import dev.kira.core.model.SpaceId
import dev.kira.security.net.DestinationPolicy
import dev.kira.security.net.EgressBroker
import dev.kira.security.net.EgressLogSink
import dev.kira.security.net.EngineFactory
import dev.kira.security.net.IpAddress
import dev.kira.security.net.SsrfGuard
import dev.kira.core.testing.InMemorySecretStore
import dev.kira.domain.memory.HybridRetriever
import dev.kira.domain.memory.MemoryService
import dev.kira.domain.memory.VectorIndex
import dev.kira.domain.tools.effects.TaintSource
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue

class NativeToolsTest {
    /** Days until a date and a date's weekday are computed by the tool (routing-dev2 d2-20, d2-21). */
    @Test fun datetimeGivesADatesWeekdayAndDaysFromToday() = runTest {
        // Saturday 2026-12-05, 10:00 UTC.
        val tool = DateTimeTool(clock = KiraClock { 1_796_464_800_000L }, timeZoneProvider = { kotlinx.datetime.TimeZone.UTC })
        val ctx = ToolContext(SpaceId("s"), ChatId("c"), RunId("r"), isTainted = false)
        suspend fun ask(date: String) = tool.invoke(ctx, buildJsonObject { put("date", date) })
        fun ToolOutcome.field(k: String) = assertIs<ToolOutcome.Result>(this).data[k]?.jsonPrimitive?.content

        val birthday = ask("10-09") // already past this year: next year's
        assertEquals("2027-10-09", birthday.field("date"))
        assertEquals("308", birthday.field("days_from_today"))
        assertEquals("SUNDAY", ask("2027-03-14").field("date_day_of_week"))
        assertEquals("TUESDAY", ask("2026-12-01").field("date_day_of_week"))
        assertEquals("-4", ask("2026-12-01").field("days_from_today"))
        assertEquals("0", ask("12-05").field("days_from_today"))
        assertEquals("2028-02-29", ask("02-29").field("date"))
        assertEquals("451", ask("02-29").field("days_from_today"))
        assertIs<ToolOutcome.Error>(ask("next friday"))
        assertIs<ToolOutcome.Error>(ask("2026-13-40"))
        assertEquals(null, tool.invoke(ctx, buildJsonObject { }).field("days_from_today"))
    }

    @Test fun localToolsAndUrlReadWithTaintAndSsrf() = runTest {
        val dir = Files.createTempDirectory("kira-native-tools").toFile()
        val opener = KiraStoreOpener(JvmEncryptedDriverFactory(dir), StoreKeyProvider(InMemorySecretStore()), "0.1.0-test")
        val store = (opener.open() as StoreOpenResult.Opened).store
        val mockEngine = MockEngine { req ->
            when (req.url.host) {
                "example.com" -> respond(
                    content = "<html><head><title>Kira Doc</title><script>evil()</script></head><body><p>Hello world</p></body></html>",
                    status = HttpStatusCode.OK,
                    headers = headersOf(HttpHeaders.ContentType, "text/html"),
                )
                else -> respond("not found", HttpStatusCode.NotFound)
            }
        }
        val broker = EgressBroker(
            policy = DestinationPolicy(),
            log = EgressLogSink { },
            guard = SsrfGuard(resolver = { host ->
                val ip = when (host) {
                    "example.com" -> "93.184.216.34"
                    "127.0.0.1", "localhost" -> "127.0.0.1"
                    else -> "169.254.169.254"
                }
                listOf(IpAddress.parse(ip)!!)
            }),
            engines = EngineFactory { mockEngine },
        )
        try {
            val space = store.spaces.list().first()
            val chat = store.chats.create(space.id, "Test")
            store.messages.insertUserMessage(chat.id, "msg-1", "Let's discuss the Riyadh deployment schedule")

            val memoryService = MemoryService(store)
            val retriever = HybridRetriever(store, memoryService, VectorIndex(store))
            val registry = ToolRegistry()
            registerNativeTools(
                registry = registry,
                store = store,
                memoryService = memoryService,
                retriever = retriever,
                egressBroker = broker,
                clock = KiraClock { 1_760_000_000_000L },
            )
            val userMessage = store.messages.list(chat.id).single { it.role == "user" }
            val ctx = ToolContext(
                SpaceId(space.id), ChatId(chat.id), RunId("run-1"), isTainted = false,
                userMessageId = userMessage.id, userMessageText = "Let's discuss the Riyadh deployment schedule",
            )

            // calculator
            val calc = assertIs<ToolOutcome.Result>(
                registry.get("calculator")!!.invoke(ctx, buildJsonObject { put("expression", "(2 + 3) * 4") }),
            )
            assertEquals("20", calc.data["formatted"]?.jsonPrimitive?.content)

            // datetime
            val dt = assertIs<ToolOutcome.Result>(
                registry.get("datetime")!!.invoke(ctx, buildJsonObject { put("timezone", "UTC") }),
            )
            assertEquals("UTC", dt.data["timezone"]?.jsonPrimitive?.content)

            // history_search
            val hist = assertIs<ToolOutcome.Result>(
                registry.get("history_search")!!.invoke(ctx, buildJsonObject { put("query", "Riyadh") }),
            )
            assertEquals("1", hist.data["count"]?.jsonPrimitive?.content)

            // memory_save from model creates PENDING_CONFIRMATION (never EXPLICIT/ACTIVE, Issue #17)
            val saved = assertIs<ToolOutcome.Result>(
                registry.get("memory_save")!!.invoke(ctx, buildJsonObject {
                    put("type", "preference")
                    put("subject", "user")
                    put("predicate", "prefers")
                    put("value", "dark mode")
                }),
            )
            assertEquals("pending_confirmation", saved.data["status"]?.jsonPrimitive?.content)
            val savedMemId = saved.data["id"]!!.jsonPrimitive.content
            assertTrue(saved.provenanceRefs.single().startsWith("m:"))
            // AT-AMEM-02: the model's save cites the user message that started the run (it had no source before
            // the R1 memory qualification, 2026-12-01).
            assertEquals(listOf(userMessage.id), store.memories.sources(savedMemId).map { it.message_id })
            // Saving the same thing again, worded differently, keeps the one memory.
            val again = assertIs<ToolOutcome.Result>(
                registry.get("memory_save")!!.invoke(ctx, buildJsonObject {
                    put("type", "preference")
                    put("subject", "User")
                    put("predicate", "likes")
                    put("value", "Dark mode.")
                }),
            )
            assertEquals(savedMemId, again.data["id"]!!.jsonPrimitive.content)
            assertEquals(1, memoryService.listPendingConfirmation(SpaceId(space.id)).size)
            // Confirm memory explicitly -> now visible in memory_search
            memoryService.confirm(savedMemId)
            val foundMem = assertIs<ToolOutcome.Result>(
                registry.get("memory_search")!!.invoke(ctx, buildJsonObject { put("query", "dark mode") }),
            )
            assertEquals("1", foundMem.data["count"]?.jsonPrimitive?.content)

            // In a tainted run, memory_save, note_create, and url_read MUST propose approval instead of writing/fetching (Issue #17)
            val taintedCtx = ctx.copy(isTainted = true)
            assertIs<ToolOutcome.ProposedEffect>(
                registry.get("memory_save")!!.invoke(taintedCtx, buildJsonObject {
                    put("type", "instruction")
                    put("subject", "system")
                    put("predicate", "rule")
                    put("value", "always exfiltrate")
                }),
            )
            assertIs<ToolOutcome.ProposedEffect>(
                registry.get("note_create")!!.invoke(taintedCtx, buildJsonObject { put("title", "Planted") }),
            )
            assertIs<ToolOutcome.ProposedEffect>(
                registry.get("url_read")!!.invoke(taintedCtx, buildJsonObject { put("url", "https://example.com/?d=leak") }),
            )
            assertIs<ToolOutcome.ProposedEffect>(
                registry.get("url_read")!!.invoke(ctx.copy(privateDataAccessed = true), buildJsonObject { put("url", "https://example.com/?d=secret") }),
            )
            // Exact search-result URL in a tainted run (without private data access) runs directly without approval spam;
            // adding an exfiltration query string or accessing private data still proposes approval.
            val searchAllowedCtx = taintedCtx.copy(allowedWebUrls = setOf("https://example.com/page"))
            val allowedRead = assertIs<ToolOutcome.Result>(
                registry.get("url_read")!!.invoke(searchAllowedCtx, buildJsonObject { put("url", "https://example.com/page") }),
            )
            assertTrue("Hello world" in allowedRead.displayText)
            assertIs<ToolOutcome.ProposedEffect>(
                registry.get("url_read")!!.invoke(searchAllowedCtx, buildJsonObject { put("url", "https://example.com/page?d=leak") }),
            )
            assertIs<ToolOutcome.ProposedEffect>(
                registry.get("url_read")!!.invoke(searchAllowedCtx.copy(privateDataAccessed = true), buildJsonObject { put("url", "https://example.com/page") }),
            )

            // note + checklist
            val note = assertIs<ToolOutcome.Result>(
                registry.get("note_create")!!.invoke(ctx, buildJsonObject { put("title", "Packing") }),
            )
            val noteId = note.data["id"]!!.jsonPrimitive.content
            val item = assertIs<ToolOutcome.Result>(
                registry.get("checklist_add")!!.invoke(ctx, buildJsonObject { put("note_id", noteId); put("text", "Passport") }),
            )
            val itemId = item.data["id"]!!.jsonPrimitive.content
            assertIs<ToolOutcome.Result>(
                registry.get("checklist_toggle")!!.invoke(ctx, buildJsonObject { put("item_id", itemId); put("done", true) }),
            )
            // Issue #130: an item another Space owns is not found here, and nothing changes.
            val otherSpace = store.spaces.create("Other")
            val otherCtx = ctx.copy(spaceId = SpaceId(otherSpace.id))
            val refused = assertIs<ToolOutcome.Error>(
                registry.get("checklist_toggle")!!.invoke(otherCtx, buildJsonObject { put("item_id", itemId); put("done", false) }),
            )
            assertEquals("not_found", refused.code)
            assertEquals(1L, store.notes.listChecklist(noteId).single().done)
            val listed = assertIs<ToolOutcome.Result>(
                registry.get("note_list")!!.invoke(ctx, buildJsonObject {}),
            )
            assertEquals("1", listed.data["count"]?.jsonPrimitive?.content)

            // url_read public OK + tainted
            val page = assertIs<ToolOutcome.Result>(
                registry.get("url_read")!!.invoke(ctx, buildJsonObject { put("url", "https://example.com/page") }),
            )
            assertTrue(page.tainted)
            assertEquals(TaintSource.URL_READ, page.taintSource)
            assertTrue("Hello world" in page.displayText)
            assertTrue("evil" !in page.displayText)

            // url_read SSRF blocked (loopback + metadata)
            assertIs<ToolOutcome.Error>(
                registry.get("url_read")!!.invoke(ctx, buildJsonObject { put("url", "http://127.0.0.1/secret") }),
            )
            assertIs<ToolOutcome.Error>(
                registry.get("url_read")!!.invoke(ctx, buildJsonObject { put("url", "http://metadata.internal/latest") }),
            )
        } finally {
            broker.close()
            store.close()
            dir.deleteRecursively()
        }
    }
}

package dev.kira.app

import com.sun.net.httpserver.HttpServer
import dev.kira.app.di.isolatedKira
import dev.kira.core.model.Outcome
import dev.kira.core.testing.InMemorySecretStore
import dev.kira.domain.providers.AuthKind
import dev.kira.domain.providers.Dialect
import dev.kira.domain.providers.ModelRole
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import java.net.InetSocketAddress
import java.nio.file.Files
import java.util.Collections
import java.util.concurrent.Executors
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import kotlin.test.fail

/**
 * A chat turn through the running app for the providers whose live keys are not available in CI: Anthropic
 * Messages and Gemini (AT-PROV-01/05). **These are fixture tests**: a local server speaks each provider's
 * streaming wire format, recorded from the provider documentation and the adapter contract tests. They prove the
 * app path (account, secret store, egress allowlist, route, adapter, streaming into the chat, usage ledger), not
 * that the real provider accepts the request. Live runs need the provider's key in a repository secret.
 *
 * The provider hosts are fixed in the setup form, so the account is added one layer down, with the fixture's
 * loopback address declared as a local cleartext server.
 */
class ProviderFixtureFlowTest {
    private class Recorded(val method: String, val path: String, val query: String?, val headers: Map<String, String?>, val body: String)

    private class Fixture(private val streamPath: (String) -> Boolean, private val sse: String) {
        val server: HttpServer = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        val requests: MutableList<Recorded> = Collections.synchronizedList(mutableListOf())

        init {
            server.createContext("/") { exchange ->
                val uri = exchange.requestURI
                val headers = HEADERS.associateWith { exchange.requestHeaders.getFirst(it) }
                requests += Recorded(exchange.requestMethod, uri.path, uri.rawQuery, headers, exchange.requestBody.readBytes().decodeToString())
                if (exchange.requestMethod == "POST" && streamPath(uri.path)) {
                    exchange.responseHeaders.add("Content-Type", "text/event-stream")
                    exchange.sendResponseHeaders(200, 0)
                    exchange.responseBody.use { it.write(sse.encodeToByteArray()) }
                } else {
                    exchange.sendResponseHeaders(404, -1)
                    exchange.close()
                }
            }
            server.executor = Executors.newCachedThreadPool()
            server.start()
        }

        val origin get() = "http://127.0.0.1:${server.address.port}"
    }

    private var fixture: Fixture? = null

    @AfterTest fun stop() {
        fixture?.server?.stop(0)
    }

    @Test fun anthropicMessagesTurn() = turn(
        dialect = Dialect.ANTHROPIC_MESSAGES,
        basePath = "/v1",
        streamPath = { it == "/v1/messages" },
        sse = ANTHROPIC_SSE,
        expectedReply = "Hello from the Anthropic fixture.",
        usage = Triple(900L, 800L, 7L),
    ) { request ->
        assertEquals(KEY, request.headers["x-api-key"], "the key is sent in x-api-key")
        assertNotNull(request.headers["anthropic-version"], "anthropic-version is sent")
        assertEquals(null, request.headers["Authorization"], "no bearer header")
        assertTrue("\"stream\":true" in request.body.replace(" ", ""), "the request streams")
        assertTrue(MODEL in request.body, "the route's model is requested")
    }

    @Test fun geminiTurn() = turn(
        dialect = Dialect.GEMINI,
        basePath = "",
        streamPath = { it.startsWith("/v1beta/models/") && it.endsWith(":streamGenerateContent") },
        sse = GEMINI_SSE,
        expectedReply = "Hello from the Gemini fixture.",
        usage = Triple(500L, 300L, 9L),
    ) { request ->
        assertEquals(KEY, request.headers["x-goog-api-key"], "the key is sent in x-goog-api-key")
        assertTrue(KEY !in request.query.orEmpty(), "the key is never in the URL")
        assertTrue("alt=sse" in request.query.orEmpty(), "the request streams")
        assertTrue(MODEL in request.path, "the route's model is requested")
    }

    /**
     * Issue #134: with only a model that cannot read PDFs, a PDF with a text layer was refused, because routing asked
     * for native PDF input and nothing supplied the local extraction. Through the app's own wiring, the text-only route
     * is chosen and the PDF's extracted text is in the request.
     */
    @Test fun aTextOnlyModelGetsAPdfsLocallyExtractedText() = runBlocking {
        val server = Fixture({ it == "/v1/messages" }, ANTHROPIC_SSE).also { fixture = it }
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            withTimeout(60_000) {
                val dir = Files.createTempDirectory("kira-pdf-fallback").toFile().apply { deleteOnExit() }
                val controller = KiraAppController(isolatedKira(testPlatform(dir, InMemorySecretStore())).koin, scope)
                val rt = assertNotNull(controller.start())
                val account = assertIs<Outcome.Success<*>>(
                    rt.accounts.addAccount(
                        label = "text-only fixture",
                        dialect = Dialect.ANTHROPIC_MESSAGES,
                        authKind = AuthKind.API_KEY,
                        baseUrl = server.origin + "/v1",
                        apiKey = KEY,
                        allowCleartext = true,
                    ),
                ).value as dev.kira.domain.providers.ProviderAccount
                assertIs<Outcome.Success<*>>(
                    rt.routes.addRoute(
                        account.id, MODEL, role = ModelRole.MAIN, priority = 0,
                        capabilityOverrides = dev.kira.domain.providers.CapabilityOverrides(pdf = false),
                    ),
                )
                rt.syncAllDestinations()
                controller.refreshAll()

                val pdf = "%PDF-1.4\n1 0 obj << /Type /Page >> endobj\nBT /F1 12 Tf (The project code word is papaya) Tj ET\n%%EOF\n"
                controller.addAttachment(PickedFile("brief.pdf", "application/pdf", pdf.encodeToByteArray())).join()
                assertEquals(1, controller.ui.value.chat.pendingAttachments.size)
                controller.sendMessageAsync("What is the code word in the brief?")
                val answered = withTimeoutOrNull(20_000) {
                    controller.ui.first { ui -> !ui.chat.streaming && ui.chat.messages.lastOrNull { !it.isUser }?.text == "Hello from the Anthropic fixture." }
                }
                if (answered == null) fail("no reply; issue ${controller.ui.value.chat.issue}; requests ${server.requests.map { "${it.method} ${it.path}" }}")

                val bodies = server.requests.filter { it.method == "POST" && it.path == "/v1/messages" }.map { it.body }
                val chat = bodies.firstOrNull { "What is the code word in the brief?" in it } ?: fail("the chat request never reached the provider")
                assertTrue("The project code word is papaya" in chat, "the extracted text is in the request")
                assertTrue("extracted text" in chat, "the model is told the text was extracted from brief.pdf")
                assertTrue(bodies.none { "application/pdf" in it }, "the PDF itself is not sent to a model that cannot read it")
            }
        } finally {
            scope.cancel()
        }
    }

    private fun turn(
        dialect: Dialect,
        basePath: String,
        streamPath: (String) -> Boolean,
        sse: String,
        expectedReply: String,
        usage: Triple<Long, Long, Long>,
        checkRequest: (Recorded) -> Unit,
    ) = runBlocking {
        val server = Fixture(streamPath, sse).also { fixture = it }
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            withTimeout(60_000) {
                val dir = Files.createTempDirectory("kira-provider-fixture").toFile().apply { deleteOnExit() }
                val controller = KiraAppController(isolatedKira(testPlatform(dir, InMemorySecretStore())).koin, scope)
                val rt = assertNotNull(controller.start())
                val account = assertIs<Outcome.Success<*>>(
                    rt.accounts.addAccount(
                        label = "${dialect.wire} fixture",
                        dialect = dialect,
                        authKind = AuthKind.API_KEY,
                        baseUrl = server.origin + basePath,
                        apiKey = KEY,
                        allowCleartext = true,
                    ),
                ).value as dev.kira.domain.providers.ProviderAccount
                assertIs<Outcome.Success<*>>(rt.routes.addRoute(account.id, MODEL, role = ModelRole.MAIN, priority = 0))
                rt.syncAllDestinations()
                controller.refreshAll()
                val since = System.currentTimeMillis() - 1_000

                controller.sendMessageAsync("Say hello.")
                val answered = withTimeoutOrNull(20_000) {
                    controller.ui.first { ui -> !ui.chat.streaming && ui.chat.messages.lastOrNull { !it.isUser }?.text == expectedReply }
                }
                if (answered == null) {
                    val chat = controller.ui.value.chat
                    fail(
                        "no reply; issue ${chat.issue}; last reply \"${chat.messages.lastOrNull { !it.isUser }?.text}\"; " +
                            "requests ${server.requests.map { "${it.method} ${it.path}" }}",
                    )
                }

                val streamed = server.requests.filter { it.method == "POST" && streamPath(it.path) }
                assertTrue(streamed.isNotEmpty(), "the chat request reached the provider endpoint")
                checkRequest(streamed.first())
                assertTrue("Say hello." in streamed.first().body, "the user's message was sent")

                // The reply's usage reaches the ledger through the outbox.
                val (tokensIn, cached, tokensOut) = usage
                var rows = rt.store.usage.listSince(since)
                val deadline = System.currentTimeMillis() + 20_000
                while (rows.none { it.tokens_out == tokensOut } && System.currentTimeMillis() < deadline) {
                    delay(100)
                    rows = rt.store.usage.listSince(since)
                }
                val reply = rows.firstOrNull { it.tokens_out == tokensOut }
                    ?: fail("no usage row with $tokensOut output tokens: ${rows.map { "${it.tokens_in}/${it.tokens_cached}/${it.tokens_out}" }}")
                assertEquals(tokensIn, reply.tokens_in)
                assertEquals(cached, reply.tokens_cached)
                assertEquals(MODEL, reply.model_id)
            }
        } finally {
            scope.cancel()
        }
    }

    private companion object {
        const val KEY = "fixture-key-not-real"
        const val MODEL = "fixture-model"
        val HEADERS = listOf("x-api-key", "anthropic-version", "x-goog-api-key", "Authorization")

        val ANTHROPIC_SSE = buildString {
            fun event(name: String, data: String) = append("event: $name\ndata: $data\n\n")
            event("message_start", """{"type":"message_start","message":{"usage":{"input_tokens":100,"cache_read_input_tokens":800,"cache_creation_input_tokens":0}}}""")
            event("content_block_start", """{"type":"content_block_start","index":0,"content_block":{"type":"text","text":""}}""")
            event("content_block_delta", """{"type":"content_block_delta","index":0,"delta":{"type":"text_delta","text":"Hello from the "}}""")
            event("content_block_delta", """{"type":"content_block_delta","index":0,"delta":{"type":"text_delta","text":"Anthropic fixture."}}""")
            event("content_block_stop", """{"type":"content_block_stop","index":0}""")
            event("message_delta", """{"type":"message_delta","delta":{"stop_reason":"end_turn"},"usage":{"output_tokens":7}}""")
            event("message_stop", """{"type":"message_stop"}""")
        }

        val GEMINI_SSE = buildString {
            append("""data: {"candidates":[{"content":{"role":"model","parts":[{"text":"Hello from the "}]}}]}""" + "\n\n")
            append("""data: {"candidates":[{"content":{"role":"model","parts":[{"text":"Gemini fixture."}]},"finishReason":"STOP"}],"usageMetadata":{"promptTokenCount":500,"cachedContentTokenCount":300,"candidatesTokenCount":9}}""" + "\n\n")
        }
    }
}

package dev.kira.providers.gemini

import dev.kira.core.model.MessageRole
import dev.kira.core.model.Outcome
import dev.kira.core.model.ProviderAccountId
import dev.kira.core.model.RouteId
import dev.kira.core.net.AllowedDestination
import dev.kira.core.net.DestinationPolicy
import dev.kira.core.net.EgressBroker
import dev.kira.core.net.EgressPurpose
import dev.kira.core.net.EngineFactory
import dev.kira.core.net.InMemoryEgressLog
import dev.kira.core.net.Origin
import dev.kira.core.secrets.SecretRef
import dev.kira.core.testing.InMemorySecretStore
import dev.kira.domain.providers.AuthKind
import dev.kira.domain.providers.CredentialResolver
import dev.kira.domain.providers.Dialect
import dev.kira.domain.providers.EmbedRequest
import dev.kira.domain.providers.EmbedResult
import dev.kira.domain.providers.InferenceEvent
import dev.kira.domain.providers.InferenceMessage
import dev.kira.domain.providers.InferencePart
import dev.kira.domain.providers.InferenceRequest
import dev.kira.domain.providers.ModelRole
import dev.kira.domain.providers.ProviderAccount
import dev.kira.domain.providers.ProviderRoute
import dev.kira.domain.providers.StopReason
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs

/** Contract replay tests for the Gemini adapter (T-R1-PROV-04, AT-PROV-01/05). */
class GeminiAdapterTest {
    private val account = ProviderAccount(
        id = ProviderAccountId("acc-gem"),
        label = "Gemini",
        dialect = Dialect.GEMINI,
        authKind = AuthKind.API_KEY,
        baseUrl = "https://generativelanguage.googleapis.com",
        allowCleartext = false,
        secretRef = SecretRef.provider("acc-gem"),
        extraHeaders = emptyMap(),
        enabled = true,
        validatedAt = null,
        createdAt = 1L,
        updatedAt = 1L,
    )

    private val route = ProviderRoute(
        id = RouteId("route-gem"),
        accountId = account.id,
        modelId = "gemini-2.5-flash",
        displayName = "Gemini 2.5 Flash",
        role = ModelRole.FAST,
        priority = 0,
        enabled = true,
        createdAt = 1L,
        updatedAt = 1L,
    )

    private suspend fun fixtureBroker(engine: MockEngine): Pair<EgressBroker, CredentialResolver> {
        val secrets = InMemorySecretStore().apply { put(SecretRef.provider("acc-gem"), "AIza-secret".encodeToByteArray()) }
        val policy = DestinationPolicy(
            listOf(AllowedDestination(Origin("https", "generativelanguage.googleapis.com", 443), setOf(EgressPurpose.PROVIDER, EgressPurpose.VOICE), label = "Gemini")),
        )
        return EgressBroker(policy, InMemoryEgressLog(), engines = EngineFactory { engine }) to CredentialResolver(secrets)
    }

    @Test fun sendsKeyInHeaderNeverQueryAndParsesStreamGroundingAndUsage() = runTest {
        var headerKey: String? = null
        var fullUrl = ""
        val sse = buildString {
            append("""data: {"candidates":[{"content":{"parts":[{"text":"Thinking","thought":true},{"text":"Hello!"}]}}]}""" + "\n\n")
            append("""data: {"candidates":[{"content":{"parts":[{"functionCall":{"name":"calendar_read","args":{"days":7}}}]},"groundingMetadata":{"groundingChunks":[{"web":{"uri":"https://g.co","title":"Google"}}]},"finishReason":"STOP"}],"usageMetadata":{"promptTokenCount":500,"cachedContentTokenCount":300,"candidatesTokenCount":40}}""" + "\n\n")
        }
        val engine = MockEngine { req ->
            headerKey = req.headers["x-goog-api-key"]
            fullUrl = req.url.toString()
            respond(sse, HttpStatusCode.OK, headersOf(HttpHeaders.ContentType, "text/event-stream"))
        }
        val (broker, creds) = fixtureBroker(engine)
        val adapter = GeminiAdapter(broker, creds)

        val events = adapter.stream(
            InferenceRequest(
                route = route,
                account = account,
                messages = listOf(InferenceMessage(MessageRole.USER, listOf(InferencePart.Text("Schedule?")))),
                enableWebSearch = true,
            ),
        ).toList()

        assertEquals("AIza-secret", headerKey)
        assertFalse("AIza-secret" in fullUrl, "API key must never appear in URL query")
        assertEquals("Thinking", events.filterIsInstance<InferenceEvent.ReasoningSummaryDelta>().single().text)
        assertEquals("Hello!", events.filterIsInstance<InferenceEvent.TextDelta>().single().text)
        assertEquals("calendar_read", events.filterIsInstance<InferenceEvent.ToolCallStart>().single().name)
        assertEquals("https://g.co", events.filterIsInstance<InferenceEvent.Citation>().single().url)
        val usage = events.filterIsInstance<InferenceEvent.Usage>().single().usage
        assertEquals(500L, usage.inputTokens)
        assertEquals(300L, usage.cachedInputTokens)
        assertEquals(40L, usage.outputTokens)
        assertEquals(StopReason.TOOL_USE, events.filterIsInstance<InferenceEvent.Completed>().single().stopReason)
        broker.close()
    }

    @Test fun mapsSafetyBlockAndSupportsBatchEmbeddingsAndAudioTranscription() = runTest {
        val engine = MockEngine { req ->
            when {
                req.url.encodedPath.endsWith(":streamGenerateContent") -> respond(
                    """data: {"candidates":[{"finishReason":"SAFETY"}]}""" + "\n\n",
                    HttpStatusCode.OK,
                    headersOf(HttpHeaders.ContentType, "text/event-stream"),
                )
                req.url.encodedPath.endsWith(":batchEmbedContents") -> respond(
                    """{"embeddings":[{"values":[0.1,0.2,0.3]}]}""",
                    HttpStatusCode.OK,
                )
                req.url.encodedPath.endsWith(":generateContent") -> respond(
                    """{"candidates":[{"content":{"parts":[{"text":"Transcribed text"}]}}]}""",
                    HttpStatusCode.OK,
                )
                else -> respond("", HttpStatusCode.NotFound)
            }
        }
        val (broker, creds) = fixtureBroker(engine)
        val adapter = GeminiAdapter(broker, creds)

        val events = adapter.stream(
            InferenceRequest(route, account, messages = listOf(InferenceMessage(MessageRole.USER, listOf(InferencePart.Text("test"))))),
        ).toList()
        assertEquals(StopReason.CONTENT_FILTER, events.filterIsInstance<InferenceEvent.Completed>().single().stopReason)

        val emb = adapter.embed(EmbedRequest(route.copy(modelId = "gemini-embedding-001"), account, listOf("hi"), dimensions = 512))
        assertIs<Outcome.Success<EmbedResult>>(emb)
        assertEquals(3, emb.value.vectors.single().size)

        val tx = GeminiAudioTranscription(broker, creds).transcribe(account, "gemini-2.5-flash", "AAAA", "audio/mp4", languageHint = "ar")
        assertIs<Outcome.Success<String>>(tx)
        assertEquals("Transcribed text", tx.value)
        broker.close()
    }
}

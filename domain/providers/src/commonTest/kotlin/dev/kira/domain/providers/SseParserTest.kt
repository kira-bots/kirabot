package dev.kira.domain.providers

import dev.kira.core.model.KiraError
import io.ktor.http.Headers
import io.ktor.http.HttpHeaders
import io.ktor.utils.io.ByteReadChannel
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs

class SseParserTest {
    @Test fun parsesMultiEventAndMultiLineSseFrames() = runTest {
        val raw = buildString {
            append(": keep-alive comment\n\n")
            append("event: response.output_text.delta\n")
            append("id: 1\n")
            append("data: {\"delta\":\"Hello\"}\n\n")
            append("data: line1\n")
            append("data: line2\n\n")
            append("data: [DONE]\n")
        }
        val events = ByteReadChannel(raw.encodeToByteArray()).parseSseEvents().toList()
        assertEquals(3, events.size)
        assertEquals("response.output_text.delta", events[0].event)
        assertEquals("1", events[0].id)
        assertEquals("{\"delta\":\"Hello\"}", events[0].data)
        assertEquals(null, events[1].event)
        assertEquals("line1\nline2", events[1].data)
        assertEquals("[DONE]", events[2].data)
    }

    @Test fun mapsProviderHttpErrorsAccurately() {
        assertIs<KiraError.Auth>(ProviderHttp.mapHttpError(401, "Unauthorized"))
        assertIs<KiraError.Quota>(ProviderHttp.mapHttpError(429, """{"error":{"code":"insufficient_quota"}}"""))
        val rl = ProviderHttp.mapHttpError(
            429,
            """{"error":{"code":"rate_limit_exceeded"}}""",
            Headers.build { append(HttpHeaders.RetryAfter, "12") },
        )
        assertIs<KiraError.RateLimit>(rl)
        assertEquals(12_000L, rl.retryAfterMillis)
        assertIs<KiraError.ProviderUnavailable>(ProviderHttp.mapHttpError(529, "overloaded_error"))
        assertIs<KiraError.InvalidRequest>(ProviderHttp.mapHttpError(400, "bad request"))
    }
}

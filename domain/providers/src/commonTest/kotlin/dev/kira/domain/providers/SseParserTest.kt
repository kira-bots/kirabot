package dev.kira.domain.providers

import dev.kira.core.model.KiraError
import io.ktor.http.Headers
import io.ktor.http.HttpHeaders
import io.ktor.utils.io.ByteReadChannel
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertTrue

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
        // Gemini's answer to an invalid API key is a 400, and it is still an authentication failure.
        val geminiBadKey = """{"error":{"code":400,"message":"API key not valid. Please pass a valid API key.",""" +
            """"status":"INVALID_ARGUMENT","details":[{"@type":"type.googleapis.com/google.rpc.ErrorInfo","reason":"API_KEY_INVALID"}]}}"""
        assertIs<KiraError.Auth>(ProviderHttp.mapHttpError(400, geminiBadKey))

        // Issue #34: preserve structured provider error codes/types and redact embedded credentials.
        val missingModel = ProviderHttp.mapHttpError(
            404,
            """{"error":{"message":"The model `gpt-4.1-nano` does not exist or you do not have access to it.","type":"invalid_request_error","code":"model_not_found"}}""",
        )
        assertIs<KiraError.InvalidRequest>(missingModel)
        val missingDetail = missingModel.detail.orEmpty()
        assertTrue("model_not_found" in missingDetail)
        assertTrue("model not available for this account" in missingDetail)

        val anthropicErr = ProviderHttp.mapHttpError(
            400,
            """{"type":"error","error":{"type":"invalid_request_error","message":"messages: invalid schema for Bearer sk-proj-secret1234567890abcd"}}""",
        )
        assertIs<KiraError.InvalidRequest>(anthropicErr)
        val anthropicDetail = anthropicErr.detail.orEmpty()
        assertTrue("invalid_request_error" in anthropicDetail)
        assertFalse("sk-proj-secret1234567890abcd" in anthropicDetail)
        assertTrue("[REDACTED]" in anthropicDetail)

        val geminiErr = ProviderHttp.mapHttpError(
            404,
            """{"error":{"code":404,"message":"models/gemini-bad is not found","status":"NOT_FOUND"}}""",
        )
        assertIs<KiraError.InvalidRequest>(geminiErr)
        assertTrue("NOT_FOUND" in geminiErr.detail.orEmpty())
    }
}

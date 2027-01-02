package dev.kira.core.logging

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** Adversarial redaction corpus (T-R1-SEC-02, AT-DIAG-02 log part). */
class LogRedactorTest {
    private fun tok(vararg parts: String): String = parts.joinToString("")

    private val corpus = listOf(
        "Authorization: Bearer " + tok("eyJ", "hbGciOiJIUzI1NiJ9.", "eyJ", "zdWIiOiIxMjM0NTY3ODkwIn0.", "sigvalue123456"),
        "Sent key " + tok("sk-", "proj-", "1234567890", "abcdef1234567890") + " to OpenAI",
        "Anthropic key " + tok("sk-", "ant-", "api03-", "abcdef1234567890xyz"),
        "Gemini key " + tok("AI", "zaSyD", "1234567890", "abcdefghijk"),
        "GitHub token " + tok("gh", "p_", "1234567890", "abcdefghij"),
        "URL https://example.com/cb?code=secretcode99&api_key=mysecret123",
        "User email alice.smith@example.org signed in",
        "Google OAuth " + tok("ya", "29.", "a0AfH6SMB1234567890abcdef"),
        "Google refresh " + tok("1/", "/0g", "1234567890abcdefGHIJKL"),
        "Groq key " + tok("gs", "k_", "1234567890abcdefghij"),
        "xAI key " + tok("xa", "i-", "1234567890abcdefghij"),
        "HF token " + tok("hf", "_", "1234567890abcdefghij"),
        "Slack token " + tok("xo", "xb-", "1234567890-abcdefghij"),
        "AWS key " + tok("AK", "IA", "IOSFODNN7EXAMPLE"),
        "Call me at +20 100-555-0199 or (415) 555-0123",
        "pairing_code=ABCD-9876",
        "x-api-key: supersecretvalue123",
        "x-kira-signature: deadbeef0123456789abcdef01234567",
        "x-kira-debug-token: dbg_tok_9876543210abcdef",
        "deep link kira://pair?host=10.0.0.5&port=8443&nonce=pairnonce987654321&fp=abc",
        "deep link kira://pair?nonce=leadingnonce12345",
        """{"secretKeyHex":"00112233445566778899aabbccddeeff","ok":true}""",
        """{"secret_value":"super_secret_val_99","kind":"sync"}""",
        "ssh_password=hunter2password! host=10.0.0.2",
        "bearer_token: btok_abcdef1234567890 status=200",
        """{"pairingNonce":"pn_998877665544","device":"iphone"}""",
        "Cookie: sid=abc123def456; csrf=xyz987654",
        "Set-Cookie: session_id=secret999; Path=/; HttpOnly; Secure",
        """{"set-cookie":"sid=quoted_cookie_secret; HttpOnly","status":200}""",
        tok("-----BEGIN ", "PRIVATE KEY-----\n", "MIIEvQIBADANBgkqhkiG9w0BAQE\n", "-----END ", "PRIVATE KEY-----"),
    )

    @Test fun redactsEveryAdversarialCorpusEntry() {
        val ring = LogRingBuffer(maxBytes = 64 * 1024, releaseMode = true)
        corpus.forEach { sample ->
            assertTrue(LogRedactor.containsSensitivePattern(sample), "Expected sensitive match in: $sample")
            val redacted = LogRedactor.redact(sample)
            assertFalse(LogRedactor.containsSensitivePattern(redacted), "Leak remained in: $redacted")
            // Redaction must be strictly idempotent so double-redacting on export never corrupts text.
            assertEquals(redacted, LogRedactor.redact(redacted), "Redaction was not idempotent for: $sample")
            ring.log(LogLevel.INFO, "test", sample)
        }
        ring.log(LogLevel.DEBUG, "test", "debug should be suppressed in releaseMode")
        val exported = ring.exportText()
        assertFalse("debug should be suppressed" in exported)
        assertFalse(LogRedactor.containsSensitivePattern(exported))
        assertFalse("alice.smith@example.org" in exported)
        assertFalse(tok("sk-", "proj-", "1234567890") in exported)
        assertFalse("ABCD-9876" in exported)
        assertFalse("deadbeef0123456789abcdef01234567" in exported)
        assertFalse("dbg_tok_9876543210abcdef" in exported)
        assertFalse("pairnonce987654321" in exported)
        assertFalse("leadingnonce12345" in exported)
        assertFalse("00112233445566778899aabbccddeeff" in exported)
        assertFalse("super_secret_val_99" in exported)
        assertFalse("hunter2password!" in exported)
        assertFalse("btok_abcdef1234567890" in exported)
        assertFalse("pn_998877665544" in exported)
        assertFalse("abc123def456" in exported)
        assertFalse("secret999" in exported)
        assertFalse("quoted_cookie_secret" in exported)
        assertTrue("[REDACTED" in exported)
    }

    @Test fun noFalsePositivesOnSafeDiagnosticLinesAndAdjacentTokens() {
        val safeSamples = listOf(
            """{"ts":1760000000000,"seq":42,"lvl":"I","cat":"orch","tag":"Turn","msg":"stream complete","tid":"t-1","durMs":128,"kv":{"tokensIn":"512","tokensOut":"120"},"err":null}""",
            "Cleared cookie jar after sign-out",
            "Debug sink uploaded 100 lines in 42ms",
            "x-kira-debug-token=[REDACTED] status=200 ok=true",
            """{"ts":1,"seq":2,"lvl":"D","cat":"net","tag":"HTTP","msg":"ok","tid":null,"durMs":5,"kv":{"x-kira-signature":"[REDACTED]","cookie":"[REDACTED:COOKIE]"},"err":null}""",
        )
        for (sample in safeSamples) {
            assertFalse(LogRedactor.containsSensitivePattern(sample), "False positive on safe line: $sample")
        }
        assertTrue(LogRedactor.isSensitiveKey("x-kira-debug-token"))
        assertTrue(LogRedactor.isSensitiveKey("secretKeyHex"))
        assertTrue(LogRedactor.isSensitiveKey("Set-Cookie"))
        assertFalse(LogRedactor.isSensitiveKey("tokensIn"))
        assertFalse(LogRedactor.isSensitiveKey("durationMs"))
    }

    @Test fun normalizesCamelCaseAndPrefixedSensitiveKeys() {
        val sensitiveKeys = listOf(
            "accessToken",
            "refreshToken",
            "apiKey",
            "sshPassword",
            "clientSecret",
            "openai_api_key",
            "auth_token",
            "id_token",
            "session_token",
            "sessionId",
            "db_password",
            "webhook_secret",
            "encryption_key",
            "master_key",
            "signing_key",
            "proxy-authorization",
            "x-auth-token",
            "pairingCode",
            "privateKey",
            "credential",
        )
        for (key in sensitiveKeys) {
            assertTrue(LogRedactor.isSensitiveKey(key), "Expected sensitive key: $key")
        }

        val safeKeys = listOf(
            "tokensIn",
            "tokensOut",
            "tokensCached",
            "maxTokens",
            "promptTokens",
            "completionTokens",
            "tokenCount",
            "durationMs",
            "dedupeKey",
            "cacheKey",
            "status",
        )
        for (key in safeKeys) {
            assertFalse(LogRedactor.isSensitiveKey(key), "False positive on safe key: $key")
        }
    }

    @Test fun redactsExpandedUrlsHeadersFragmentsJsonAndProviderSecrets() {
        val samples = listOf(
            "proxy http://admin:hunter2secret@10.0.0.1:8080/api" to "hunter2secret",
            "redirect https://app.example/cb#access_token=oauth_frag_tok_123&id_token=id_frag_456" to "oauth_frag_tok_123",
            """{"access_token":"${tok("opaque_", "tok_987")}","apiKey":"${tok("custom_", "key_654")}"}""" to tok("opaque_", "tok_987"),
            """password="correct horse battery staple" user=alice""" to "battery staple",
            "Authorization: Token custom_scheme_tok_555" to "custom_scheme_tok_555",
            "Proxy-Authorization: Basic dXNlcjpwYXNzMTIz" to "dXNlcjpwYXNzMTIz",
            """{"pairing_code":"ABCD-9876"}""" to "ABCD-9876",
            "Cookie: name=O'Brien; sid=cookie_after_apostrophe_99" to "cookie_after_apostrophe_99",
            "AWS STS " + tok("AS", "IA", "IOSFODNN7EXAMPLE") to tok("AS", "IA", "IOSFODNN7EXAMPLE"),
            "Stripe " + tok("sk_", "live_", "1234567890abcdef1234") to tok("sk_", "live_", "1234567890abcdef1234"),
            "GH PAT " + tok("github_", "pat_", "11ABCDEF1234567890_abcdef123456") to tok("github_", "pat_", "11ABCDEF1234567890_abcdef123456"),
            "Truncated " + tok("-----BEGIN ", "PRIVATE KEY----- MIIEvQIBADANBgkqhkiG9w0") to "MIIEvQIBADANBgkqhkiG9w0",
        )
        for ((sample, secret) in samples) {
            assertTrue(LogRedactor.containsSensitivePattern(sample), "Expected match in: $sample")
            val redacted = LogRedactor.redact(sample)
            assertFalse(secret in redacted, "Secret '$secret' leaked in: $redacted")
            assertFalse(LogRedactor.containsSensitivePattern(redacted), "Sensitive pattern remained in: $redacted")
            assertEquals(redacted, LogRedactor.redact(redacted), "Redaction not idempotent for: $sample")
        }
    }
}

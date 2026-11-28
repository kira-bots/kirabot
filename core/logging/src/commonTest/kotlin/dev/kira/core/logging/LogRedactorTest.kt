package dev.kira.core.logging

import kotlin.test.Test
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
        tok("-----BEGIN ", "PRIVATE KEY-----\n", "MIIEvQIBADANBgkqhkiG9w0BAQE\n", "-----END ", "PRIVATE KEY-----"),
    )

    @Test fun redactsEveryAdversarialCorpusEntry() {
        val ring = LogRingBuffer(maxBytes = 64 * 1024, releaseMode = true)
        corpus.forEach { sample ->
            val redacted = LogRedactor.redact(sample)
            assertFalse(LogRedactor.containsSensitivePattern(redacted), "Leak remained in: $redacted")
            ring.log(LogLevel.INFO, "test", sample)
        }
        ring.log(LogLevel.DEBUG, "test", "debug should be suppressed in releaseMode")
        val exported = ring.exportText()
        assertFalse("debug should be suppressed" in exported)
        assertFalse(LogRedactor.containsSensitivePattern(exported))
        assertFalse("alice.smith@example.org" in exported)
        assertFalse(tok("sk-", "proj-", "1234567890") in exported)
        assertFalse("ABCD-9876" in exported)
        assertTrue("[REDACTED" in exported)
    }
}

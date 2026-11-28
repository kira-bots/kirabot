package dev.kira.core.logging

import dev.kira.core.common.KiraClock
import dev.kira.core.common.SimpleLock

enum class LogLevel { DEBUG, INFO, WARN, ERROR }

data class LogEntry(
    val timestampMillis: Long,
    val level: LogLevel,
    val tag: String,
    val message: String,
)

/**
 * Redacts secrets, credentials, tokens, emails, pairing codes and private keys before any log line
 * leaves a caller or enters the diagnostics ring buffer (T-R1-SEC-02, AT-DIAG-02).
 */
object LogRedactor {
    private val RULES: List<Pair<Regex, String>> = listOf(
        // PEM private key blocks
        Regex("""-----BEGIN [A-Z ]*PRIVATE KEY-----[\s\S]*?-----END [A-Z ]*PRIVATE KEY-----""") to "[REDACTED:PRIVATE_KEY]",
        // JWTs
        Regex("""\beyJ[A-Za-z0-9_-]{10,}\.[A-Za-z0-9_-]{10,}\.[A-Za-z0-9_-]{10,}\b""") to "[REDACTED:JWT]",
        // Authorization Bearer / Basic headers
        Regex("""(?i)\b(bearer|basic)[ \t]+[A-Za-z0-9._~+/=-]{8,}""") to "$1 [REDACTED:TOKEN]",
        // Provider & platform API keys / OAuth tokens (Issue #31)
        Regex("""\bsk-(?:ant-|proj-|or-v1-)?[A-Za-z0-9_-]{12,}\b""") to "[REDACTED:API_KEY]",
        Regex("""\bAIza[0-9A-Za-z_-]{20,}\b""") to "[REDACTED:API_KEY]",
        Regex("""\bya29\.[A-Za-z0-9._-]{16,}""") to "[REDACTED:OAUTH_TOKEN]",
        Regex("""(?:^|(?<=[\s:=,"']))1//[A-Za-z0-9._-]{16,}""") to "[REDACTED:REFRESH_TOKEN]",
        Regex("""\bgsk_[A-Za-z0-9]{16,}\b""") to "[REDACTED:API_KEY]",
        Regex("""\bxai-[A-Za-z0-9_-]{16,}\b""") to "[REDACTED:API_KEY]",
        Regex("""\bhf_[A-Za-z0-9]{16,}\b""") to "[REDACTED:API_KEY]",
        Regex("""\bxox[abprs]-[A-Za-z0-9-]{10,}\b""") to "[REDACTED:TOKEN]",
        Regex("""\bAKIA[0-9A-Z]{16}\b""") to "[REDACTED:AWS_KEY]",
        Regex("""\bgh[pousr]_[A-Za-z0-9]{16,}\b""") to "[REDACTED:TOKEN]",
        Regex("""\bek_[A-Za-z0-9_-]{12,}\b""") to "[REDACTED:EPHEMERAL_KEY]",
        // Query-string / key-value secrets
        Regex("""(?i)([?&](?:api_?key|token|access_token|refresh_token|secret|password|code)=)[^&\s]+""") to "$1[REDACTED]",
        Regex("""(?i)\b(x-api-key|x-goog-api-key|authorization|password|passphrase|secret_key|client_secret)[ \t]*[:=][ \t]*["']?[^\s,"';]+["']?""") to "$1=[REDACTED]",
        // Pairing codes (6-12 alphanumeric grouped with hyphen, e.g. ABCD-1234 or 123-456)
        Regex("""(?i)\b(pairing[_\s-]?code[ \t]*[:=][ \t]*)[A-Z0-9-]{6,16}\b""") to "$1[REDACTED:PAIRING_CODE]",
        // Email addresses
        Regex("""\b[A-Za-z0-9._%+-]+@[A-Za-z0-9.-]+\.[A-Za-z]{2,}\b""") to "[REDACTED:EMAIL]",
        // Phone numbers (international E.164 and formatted national numbers)
        Regex("""(?<!\w)\+\d{1,3}[\s.-]?\(?\d{2,4}\)?[\s.-]?\d{3,4}[\s.-]?\d{3,4}(?!\w)""") to "[REDACTED:PHONE]",
        Regex("""(?<!\w)\(?\d{3}\)?[\s.-]\d{3}[\s.-]\d{4}(?!\w)""") to "[REDACTED:PHONE]",
    )

    fun redact(input: String): String {
        var out = input
        for ((pattern, replacement) in RULES) {
            out = pattern.replace(out, replacement)
        }
        return out
    }

    /** Returns true when [text] still matches any secret/PII pattern (used as a pre-export gate in diagnostics). */
    fun containsSensitivePattern(text: String): Boolean {
        val withoutMarkers = REDACTED_MARKER.replace(text, "")
        return RULES.any { (pattern, _) -> pattern.containsMatchIn(withoutMarkers) }
    }

    private val REDACTED_MARKER = Regex("""\[REDACTED(?::[A-Z_]+)?]""")
}

/**
 * Bounded in-memory structured log ring buffer (10 MB cap by default, architecture §14).
 * Every appended entry passes through [LogRedactor] unconditionally.
 */
class LogRingBuffer(
    private val maxBytes: Int = DEFAULT_MAX_BYTES,
    private val clock: KiraClock = KiraClock.System,
    private val releaseMode: Boolean = false,
) {
    private val lock = SimpleLock()
    private val entries = ArrayDeque<LogEntry>()
    private var currentBytes = 0

    fun log(level: LogLevel, tag: String, message: String) {
        if (releaseMode && level == LogLevel.DEBUG) return
        val safeTag = LogRedactor.redact(tag).take(64)
        val safeMsg = LogRedactor.redact(message).take(MAX_ENTRY_CHARS)
        val entry = LogEntry(clock.nowMillis(), level, safeTag, safeMsg)
        val entryBytes = safeTag.length + safeMsg.length + 32
        lock.withLock {
            entries.addLast(entry)
            currentBytes += entryBytes
            while (currentBytes > maxBytes && entries.isNotEmpty()) {
                val dropped = entries.removeFirst()
                currentBytes -= (dropped.tag.length + dropped.message.length + 32)
            }
        }
    }

    fun snapshot(): List<LogEntry> = lock.withLock { entries.toList() }

    fun exportText(): String = snapshot().joinToString("\n") { e ->
        "${e.timestampMillis} [${e.level.name}] ${e.tag}: ${e.message}"
    }

    fun clear() = lock.withLock {
        entries.clear()
        currentBytes = 0
    }

    companion object {
        const val DEFAULT_MAX_BYTES: Int = 10 * 1024 * 1024
        private const val MAX_ENTRY_CHARS: Int = 4_096
    }
}

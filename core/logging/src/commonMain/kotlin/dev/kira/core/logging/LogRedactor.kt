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
    private const val KV_SECRET_KEY_PATTERN =
        "(?:x-api-key|x-goog-api-key|x-auth-token|x-kira-signature|x-kira-debug-token|" +
            "password|passwd|passphrase|ssh_password|sshPassword|db_password|dbPassword|" +
            "secret|secret_key|secretKey|secret_key_hex|secretKeyHex|secret_value|secretValue|" +
            "client_secret|clientSecret|webhook_secret|webhookSecret|" +
            "api_key|apiKey|apikey|openai_api_key|anthropic_api_key|gemini_api_key|" +
            "access_token|accessToken|refresh_token|refreshToken|id_token|idToken|" +
            "session_token|sessionToken|auth_token|authToken|bearer_token|bearerToken|token|" +
            "private_key|privateKey|encryption_key|encryptionKey|master_key|masterKey|signing_key|signingKey|" +
            "pairingNonce|pairing_nonce|credential)"

    private val RULES: List<Pair<Regex, String>> = listOf(
        // PEM private key blocks (complete and truncated/escaped, including PGP)
        Regex("""-----BEGIN [A-Z0-9 ]*PRIVATE KEY(?: BLOCK)?-----[\s\S]*?-----END [A-Z0-9 ]*PRIVATE KEY(?: BLOCK)?-----""") to "[REDACTED:PRIVATE_KEY]",
        Regex("""-----BEGIN [A-Z0-9 ]*PRIVATE KEY(?: BLOCK)?-----[^\r\n"']*""") to "[REDACTED:PRIVATE_KEY]",
        // JWTs and 5-part JWEs
        Regex("""\beyJ[A-Za-z0-9_-]{10,}\.[A-Za-z0-9_-]{10,}\.[A-Za-z0-9_-]{10,}(?:\.[A-Za-z0-9_-]{10,}\.[A-Za-z0-9_-]{10,})?=*\b""") to "[REDACTED:JWT]",
        // Embedded URL basic-auth credentials (https://user:pass@host)
        Regex("""(?i)\b(https?|wss?|ftp|ssh)://([^:@/\s"'<>]+):(?!\[REDACTED\b)([^@/\s"'<>]+)@""") to "$1://$2:[REDACTED:CREDENTIAL]@",
        // Authorization / Proxy-Authorization headers (quoted and unquoted, any scheme)
        Regex("""(?i)\b(proxy-authorization|authorization)["']?[ \t]*[:=][ \t]*"(?!\[REDACTED\b)(?:[^"\\\r\n]|\\.)+"""") to "$1=[REDACTED]",
        Regex("""(?i)\b(proxy-authorization|authorization)["']?[ \t]*[:=][ \t]*'(?!\[REDACTED\b)(?:[^'\\\r\n]|\\.)+'""") to "$1=[REDACTED]",
        Regex("""(?i)\b(proxy-authorization|authorization)[ \t]*[:=][ \t]*(?!\[REDACTED\b)(?:(?:bearer|basic|token|apikey|digest|aws4-hmac-sha256)[ \t]+)?[^\s,"';}\])]+""") to "$1=[REDACTED]",
        // Standalone Authorization Bearer / Basic headers
        Regex("""(?i)\b(bearer|basic)[ \t]+(?!\[REDACTED\b)[A-Za-z0-9._~+/=-]{8,}""") to "$1 [REDACTED:TOKEN]",
        // Provider & platform API keys / OAuth tokens (Issue #31)
        Regex("""\b(?:sk-(?:ant-|proj-|or-v1-)?|sk_(?:live|test)_|rk_(?:live|test)_)[A-Za-z0-9_-]{12,}\b""") to "[REDACTED:API_KEY]",
        Regex("""\bAIza[0-9A-Za-z_-]{20,}\b""") to "[REDACTED:API_KEY]",
        Regex("""\bya29\.[A-Za-z0-9._-]{16,}""") to "[REDACTED:OAUTH_TOKEN]",
        Regex("""(?:^|(?<=[\s:=,"']))1//[A-Za-z0-9._-]{16,}""") to "[REDACTED:REFRESH_TOKEN]",
        Regex("""\bgsk_[A-Za-z0-9]{16,}\b""") to "[REDACTED:API_KEY]",
        Regex("""\bxai-[A-Za-z0-9_-]{16,}\b""") to "[REDACTED:API_KEY]",
        Regex("""\bhf_[A-Za-z0-9]{16,}\b""") to "[REDACTED:API_KEY]",
        Regex("""\bxox[abprs]-[A-Za-z0-9-]{10,}\b""") to "[REDACTED:TOKEN]",
        Regex("""\b(?:AKIA|ASIA)[0-9A-Z]{16}\b""") to "[REDACTED:AWS_KEY]",
        Regex("""\b(?:gh[pousr]_[A-Za-z0-9]{16,}|github_pat_[A-Za-z0-9_]{22,})\b""") to "[REDACTED:TOKEN]",
        Regex("""\bek_[A-Za-z0-9_-]{12,}\b""") to "[REDACTED:EPHEMERAL_KEY]",
        Regex("""\b\d{8,10}:[A-Za-z0-9_-]{35}\b""") to "[REDACTED:TOKEN]",
        // Cookie / Set-Cookie headers (quoted JSON/kv values and raw HTTP header values)
        Regex("""(?i)\b(set-cookie|cookie)["']?[ \t]*[:=][ \t]*"(?!\[REDACTED\b)(?:[^"\\\r\n]|\\.)+"""") to "$1=[REDACTED:COOKIE]",
        Regex("""(?i)\b(set-cookie|cookie)["']?[ \t]*[:=][ \t]*'(?!\[REDACTED\b)(?:[^'\\\r\n]|\\.)+'""") to "$1=[REDACTED:COOKIE]",
        Regex("""(?i)\b(set-cookie|cookie)[ \t]*[:=][ \t]*(?!\[REDACTED\b)[^\r\n"]+""") to "$1=[REDACTED:COOKIE]",
        // Query-string & OAuth fragment secrets (including kira://pair?nonce=... and #access_token=...)
        Regex("""(?i)([?&#](?:api_?key|token|access_token|refresh_token|id_token|session_token|session_id|secret|client_secret|password|code|nonce|sig|signature|auth|x-amz-signature|x-amz-security-token|x-amz-credential)=)(?!\[REDACTED\b)[^&#\s"'`}\])]+""") to "$1[REDACTED]",
        // Key-value / header secrets (multi-word quoted and unquoted)
        Regex("""(?i)\b($KV_SECRET_KEY_PATTERN)["']?[ \t]*[:=][ \t]*"(?!\[REDACTED\b)(?:[^"\\\r\n]|\\.)+"""") to "$1=[REDACTED]",
        Regex("""(?i)\b($KV_SECRET_KEY_PATTERN)["']?[ \t]*[:=][ \t]*'(?!\[REDACTED\b)(?:[^'\\\r\n]|\\.)+'""") to "$1=[REDACTED]",
        Regex("""(?i)\b($KV_SECRET_KEY_PATTERN)["']?[ \t]*[:=][ \t]*(?!\[REDACTED\b)(?!["'])[^\s,"';}\])]+""") to "$1=[REDACTED]",
        // Pairing codes (6-16 alphanumeric grouped with hyphen, plain or JSON-quoted)
        Regex("""(?i)\b(pairing[_\s-]?code)["']?[ \t]*[:=][ \t]*["']?(?!\[REDACTED\b)[A-Z0-9-]{6,16}\b["']?""") to "$1=[REDACTED:PAIRING_CODE]",
        // Email addresses
        Regex("""\b[A-Za-z0-9._%+-]+@[A-Za-z0-9.-]+\.[A-Za-z]{2,}\b""") to "[REDACTED:EMAIL]",
        // Phone numbers (international E.164 and formatted national numbers)
        Regex("""(?<!\w)\+\d{1,3}[\s.-]?\(?\d{2,4}\)?[\s.-]?\d{3,4}[\s.-]?\d{3,4}(?!\w)""") to "[REDACTED:PHONE]",
        Regex("""(?<!\w)\(?\d{3}\)?[\s.-]\d{3}[\s.-]\d{4}(?!\w)""") to "[REDACTED:PHONE]",
    )

    private val SAFE_NON_SECRET_KEYS: Set<String> = setOf(
        "tokensin",
        "tokensout",
        "tokenscached",
        "tokenscachewrite",
        "tokensreasoning",
        "maxtokens",
        "prompttokens",
        "completiontokens",
        "totaltokens",
        "tokencount",
        "tokenlimit",
        "tokenbudget",
        "durationms",
        "durms",
    )

    private val SENSITIVE_KEY_STEMS: List<String> = listOf(
        "password",
        "passwd",
        "passphrase",
        "secret",
        "token",
        "apikey",
        "privatekey",
        "encryptionkey",
        "masterkey",
        "signingkey",
        "storekey",
        "cookie",
        "authorization",
        "signature",
        "nonce",
        "pairingcode",
        "credential",
        "jwt",
        "sessionid",
    )

    fun redact(input: String): String {
        if (input.isEmpty()) return input
        var out = input
        for ((pattern, replacement) in RULES) {
            out = pattern.replace(out, replacement)
        }
        return out
    }

    /**
     * Returns true when a structured log [key] names a secret/credential whose value must always be redacted.
     * Normalizes camelCase, snake_case, kebab-case, and prefixed/suffixed variants while exempting token counters.
     */
    fun isSensitiveKey(key: String): Boolean {
        val norm = normalizeKey(key)
        if (norm.isEmpty() || norm in SAFE_NON_SECRET_KEYS) return false
        return SENSITIVE_KEY_STEMS.any { stem -> stem in norm }
    }

    private fun normalizeKey(key: String): String = buildString(key.length) {
        for (i in 0 until key.length) {
            val ch = key[i]
            if (ch != '-' && ch != '_' && ch != '.' && !ch.isWhitespace()) {
                append(ch.lowercaseChar())
            }
        }
    }

    /**
     * Returns true when [text] still matches any secret/PII pattern (used as a fail-closed gate
     * before diagnostics export or debug sink transmission).
     */
    fun containsSensitivePattern(text: String): Boolean {
        if (text.isEmpty()) return false
        // Replace redaction markers with '\n' rather than "" so adjacent tokens cannot slide into a key's value.
        val withoutMarkers = REDACTED_MARKER.replace(text, "\n")
        return RULES.any { (pattern, _) -> pattern.containsMatchIn(withoutMarkers) }
    }

    private val REDACTED_MARKER = Regex("""\[REDACTED(?::[A-Z_]+)?]""")
}

/**
 * Bounded in-memory structured log ring buffer (1 MB cap by default; 10 MB full ring lives on disk).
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
        appendPreRedacted(clock.nowMillis(), level, safeTag, safeMsg)
    }

    internal fun appendPreRedacted(
        timestampMillis: Long,
        level: LogLevel,
        safeTag: String,
        safeMessage: String,
    ) {
        if (releaseMode && level == LogLevel.DEBUG) return
        val tag = safeTag.take(64)
        val msg = safeMessage.take(MAX_ENTRY_CHARS)
        val entry = LogEntry(timestampMillis, level, tag, msg)
        val entryBytes = tag.length + msg.length + 32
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
        const val DEFAULT_MAX_BYTES: Int = 1 * 1024 * 1024
        private const val MAX_ENTRY_CHARS: Int = 4_096
    }
}

package dev.kira.core.logging

enum class LogCategory(val wire: String) {
    UI("ui"),
    CHAT("chat"),
    ORCH("orch"),
    NET("net"),
    MCP("mcp"),
    T3("t3"),
    DAEMON("daemon"),
    BROWSER("browser"),
    VOICE("voice"),
    DB("db"),
    SYS("sys"),
}

/**
 * Compact, zero-dependency JSONL formatter and RFC 8259 JSON string escaper for `:core:logging`.
 * Enforces max 16 kv pairs, 256-char kv values, and a strict 4 KiB UTF-8 line cap while always
 * emitting valid single-line JSON.
 */
object JsonlLogFormatter {
    const val MAX_KV_PAIRS: Int = 16
    const val MAX_KV_KEY_CHARS: Int = 64
    const val MAX_KV_VALUE_CHARS: Int = 256
    const val MAX_TAG_CHARS: Int = 64
    const val MAX_TID_CHARS: Int = 64
    const val MAX_MSG_CHARS: Int = 2_048
    const val MAX_ERR_CHARS: Int = 512
    const val MAX_LINE_BYTES: Int = 4 * 1024

    private const val HEX_DIGITS = "0123456789abcdef"

    fun levelWire(level: LogLevel): String = when (level) {
        LogLevel.DEBUG -> "D"
        LogLevel.INFO -> "I"
        LogLevel.WARN -> "W"
        LogLevel.ERROR -> "E"
    }

    fun formatLine(
        ts: Long,
        seq: Long,
        level: LogLevel,
        category: LogCategory,
        tag: String,
        message: String,
        traceId: String? = null,
        durationMs: Long? = null,
        kv: Map<String, String> = emptyMap(),
        error: String? = null,
    ): String {
        val safeTag = safeTake(tag, MAX_TAG_CHARS)
        val safeTid = traceId?.let { safeTake(it, MAX_TID_CHARS) }
        var safeMsg = safeTake(message, MAX_MSG_CHARS)
        var safeErr = error?.let { safeTake(it, MAX_ERR_CHARS) }
        var safeKv = capKv(kv, MAX_KV_PAIRS, MAX_KV_VALUE_CHARS)

        var line = render(ts, seq, level, category, safeTag, safeMsg, safeTid, durationMs, safeKv, safeErr)
        // Fast path: 1 UTF-16 code unit encodes to at most 3 UTF-8 bytes (or 4 per surrogate pair = 2/unit).
        if (line.length <= MAX_LINE_BYTES / 3 || line.encodeToByteArray().size <= MAX_LINE_BYTES) {
            return line
        }

        // Slow path: shrink kv values, then drop kv, then halve msg/err until strictly <= 4 KiB UTF-8.
        if (safeKv.isNotEmpty()) {
            safeKv = capKv(safeKv, 8, 96)
            line = render(ts, seq, level, category, safeTag, safeMsg, safeTid, durationMs, safeKv, safeErr)
            if (line.encodeToByteArray().size <= MAX_LINE_BYTES) return line

            safeKv = emptyList()
            line = render(ts, seq, level, category, safeTag, safeMsg, safeTid, durationMs, safeKv, safeErr)
            if (line.encodeToByteArray().size <= MAX_LINE_BYTES) return line
        }

        while (line.encodeToByteArray().size > MAX_LINE_BYTES) {
            if (safeMsg.length > 64) {
                safeMsg = safeTake(safeMsg, safeMsg.length / 2)
            } else if (safeErr != null && safeErr.length > 64) {
                safeErr = safeTake(safeErr, safeErr.length / 2)
            } else if (safeMsg.isNotEmpty()) {
                safeMsg = safeTake(safeMsg, safeMsg.length / 2)
            } else if (safeErr != null && safeErr.isNotEmpty()) {
                safeErr = safeTake(safeErr, safeErr.length / 2)
            } else {
                break
            }
            line = render(ts, seq, level, category, safeTag, safeMsg, safeTid, durationMs, safeKv, safeErr)
        }
        return line
    }

    internal fun appendJsonString(sb: StringBuilder, value: String) {
        sb.append('"')
        for (i in value.indices) {
            val ch = value[i]
            when (ch) {
                '"' -> sb.append("\\\"")
                '\\' -> sb.append("\\\\")
                '\b' -> sb.append("\\b")
                '\u000C' -> sb.append("\\f")
                '\n' -> sb.append("\\n")
                '\r' -> sb.append("\\r")
                '\t' -> sb.append("\\t")
                else -> if (ch.code < 0x20) {
                    sb.append("\\u00")
                    sb.append(HEX_DIGITS[(ch.code ushr 4) and 0xF])
                    sb.append(HEX_DIGITS[ch.code and 0xF])
                } else {
                    sb.append(ch)
                }
            }
        }
        sb.append('"')
    }

    private fun render(
        ts: Long,
        seq: Long,
        level: LogLevel,
        category: LogCategory,
        tag: String,
        msg: String,
        tid: String?,
        durMs: Long?,
        kv: List<Pair<String, String>>,
        err: String?,
    ): String {
        val estimated = 112 + tag.length + msg.length + (tid?.length ?: 0) + (err?.length ?: 0) + kv.size * 32
        val sb = StringBuilder(estimated.coerceAtMost(MAX_LINE_BYTES))
        sb.append("{\"ts\":")
        sb.append(ts)
        sb.append(",\"seq\":")
        sb.append(seq)
        sb.append(",\"lvl\":\"")
        sb.append(levelWire(level))
        sb.append("\",\"cat\":\"")
        sb.append(category.wire)
        sb.append("\",\"tag\":")
        appendJsonString(sb, tag)
        sb.append(",\"msg\":")
        appendJsonString(sb, msg)
        sb.append(",\"tid\":")
        if (tid != null) appendJsonString(sb, tid) else sb.append("null")
        sb.append(",\"durMs\":")
        if (durMs != null) sb.append(durMs) else sb.append("null")
        sb.append(",\"kv\":{")
        for (i in kv.indices) {
            if (i > 0) sb.append(',')
            val (k, v) = kv[i]
            appendJsonString(sb, k)
            sb.append(':')
            appendJsonString(sb, v)
        }
        sb.append("},\"err\":")
        if (err != null) appendJsonString(sb, err) else sb.append("null")
        sb.append('}')
        return sb.toString()
    }

    private fun capKv(kv: Map<String, String>, maxPairs: Int, maxValueChars: Int): List<Pair<String, String>> {
        if (kv.isEmpty()) return emptyList()
        val out = ArrayList<Pair<String, String>>(minOf(kv.size, maxPairs))
        for ((k, v) in kv) {
            if (out.size >= maxPairs) break
            val cleanKey = safeTake(k, MAX_KV_KEY_CHARS)
            if (cleanKey.isEmpty()) continue
            out += cleanKey to safeTake(v, maxValueChars)
        }
        return out
    }

    private fun capKv(kv: List<Pair<String, String>>, maxPairs: Int, maxValueChars: Int): List<Pair<String, String>> {
        if (kv.isEmpty()) return emptyList()
        val limit = minOf(kv.size, maxPairs)
        val out = ArrayList<Pair<String, String>>(limit)
        for (i in 0 until limit) {
            val (k, v) = kv[i]
            out += k to safeTake(v, maxValueChars)
        }
        return out
    }

    internal fun safeTake(s: String, maxChars: Int): String {
        if (s.length <= maxChars) return s
        if (maxChars <= 0) return ""
        val end = if (s[maxChars - 1].isHighSurrogate()) maxChars - 1 else maxChars
        return s.substring(0, end)
    }
}

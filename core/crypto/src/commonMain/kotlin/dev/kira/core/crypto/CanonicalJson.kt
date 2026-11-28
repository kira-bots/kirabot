package dev.kira.core.crypto

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/** The value cannot be canonicalized: a non-integer or out-of-range number, or an unpaired surrogate. */
class CanonicalJsonException(message: String) : IllegalArgumentException(message)

/**
 * JSON Canonicalization Scheme, [RFC 8785](https://www.rfc-editor.org/rfc/rfc8785) (T-R1-SEC-04).
 *
 * - Object members are sorted by the UTF-16 code units of their names.
 * - Strings use the ECMAScript `JSON.stringify` escapes: `\"`, `\\`, `\b`, `\f`, `\n`, `\r`, `\t`, other
 *   controls as lowercase `\u00xx`, everything else literal.
 * - No whitespace.
 *
 * Numbers are restricted to integers within ±(2^53 − 1), the I-JSON safe range. Their RFC 8785 form is the
 * plain decimal, so canonical output is identical on every platform without an ECMAScript double formatter.
 * Effect payloads carry fractional values as strings. Anything else is rejected rather than guessed.
 */
object CanonicalJson {
    const val MAX_SAFE_INTEGER = 9_007_199_254_740_991L

    fun canonicalize(element: JsonElement): String = buildString { write(element) }

    private fun StringBuilder.write(element: JsonElement) {
        when (element) {
            is JsonNull -> append("null")
            is JsonObject -> {
                append('{')
                element.keys.sortedWith(::compareUtf16).forEachIndexed { i, key ->
                    if (i > 0) append(',')
                    writeString(key)
                    append(':')
                    write(element.getValue(key))
                }
                append('}')
            }
            is JsonArray -> {
                append('[')
                element.forEachIndexed { i, item ->
                    if (i > 0) append(',')
                    write(item)
                }
                append(']')
            }
            is JsonPrimitive -> when {
                element.isString -> writeString(element.content)
                element.content == "true" || element.content == "false" -> append(element.content)
                else -> append(integer(element.content))
            }
        }
    }

    private fun integer(token: String): String {
        val value = token.toLongOrNull()
            ?: throw CanonicalJsonException("only integers are allowed in canonical payloads")
        if (value < -MAX_SAFE_INTEGER || value > MAX_SAFE_INTEGER) {
            throw CanonicalJsonException("integer outside the I-JSON safe range")
        }
        return value.toString()
    }

    private fun StringBuilder.writeString(value: String) {
        append('"')
        var i = 0
        while (i < value.length) {
            val c = value[i]
            when {
                c == '"' -> append("\\\"")
                c == '\\' -> append("\\\\")
                c == '\b' -> append("\\b")
                c == '\u000C' -> append("\\f")
                c == '\n' -> append("\\n")
                c == '\r' -> append("\\r")
                c == '\t' -> append("\\t")
                c < ' ' -> append("\\u00").append(c.code.toString(16).padStart(2, '0'))
                c.isHighSurrogate() -> {
                    val next = value.getOrNull(i + 1)
                    if (next == null || !next.isLowSurrogate()) throw CanonicalJsonException("unpaired surrogate")
                    append(c).append(next)
                    i++
                }
                c.isLowSurrogate() -> throw CanonicalJsonException("unpaired surrogate")
                else -> append(c)
            }
            i++
        }
        append('"')
    }

    /** Orders by UTF-16 code units, as RFC 8785 §3.2.3 requires (not by code points). */
    private fun compareUtf16(a: String, b: String): Int {
        val n = minOf(a.length, b.length)
        for (i in 0 until n) {
            val d = a[i].code - b[i].code
            if (d != 0) return d
        }
        return a.length - b.length
    }
}

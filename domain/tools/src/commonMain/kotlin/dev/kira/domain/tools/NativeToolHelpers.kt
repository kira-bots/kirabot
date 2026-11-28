package dev.kira.domain.tools

import kotlin.math.pow

/**
 * Pure-Kotlin safe recursive-descent arithmetic evaluator — NEVER uses `eval` or scripting engines
 * (T-R1-TOOL-01). Supports `+`, `-`, `*`, `/`, `%`, `^`, unary `+/-`, parentheses, and decimal numbers.
 */
object SafeCalculator {
    fun evaluate(expression: String): Result<Double> = runCatching {
        val parser = Parser(expression)
        val value = parser.parseExpression()
        parser.skipSpaces()
        require(parser.isAtEnd()) { "unexpected trailing token at position ${parser.pos}" }
        require(value.isFinite()) { "result is not finite" }
        value
    }

    private class Parser(private val src: String) {
        var pos: Int = 0
            private set

        fun isAtEnd(): Boolean = pos >= src.length

        fun skipSpaces() {
            while (pos < src.length && src[pos].isWhitespace()) pos++
        }

        fun parseExpression(): Double {
            var left = parseTerm()
            while (true) {
                skipSpaces()
                when {
                    consume('+') -> left += parseTerm()
                    consume('-') -> left -= parseTerm()
                    else -> return left
                }
            }
        }

        private fun parseTerm(): Double {
            var left = parsePower()
            while (true) {
                skipSpaces()
                when {
                    consume('*') -> left *= parsePower()
                    consume('/') -> {
                        val right = parsePower()
                        require(right != 0.0) { "division by zero" }
                        left /= right
                    }
                    consume('%') -> {
                        val right = parsePower()
                        require(right != 0.0) { "modulo by zero" }
                        left %= right
                    }
                    else -> return left
                }
            }
        }

        private fun parsePower(): Double {
            val base = parseUnary()
            skipSpaces()
            return if (consume('^')) base.pow(parsePower()) else base
        }

        private fun parseUnary(): Double {
            skipSpaces()
            return when {
                consume('+') -> parseUnary()
                consume('-') -> -parseUnary()
                else -> parsePrimary()
            }
        }

        private fun parsePrimary(): Double {
            skipSpaces()
            if (consume('(')) {
                val value = parseExpression()
                skipSpaces()
                require(consume(')')) { "missing closing parenthesis" }
                return value
            }
            val start = pos
            var sawDot = false
            while (pos < src.length) {
                val ch = src[pos]
                if (ch in '0'..'9') {
                    pos++
                } else if (ch == '.' && !sawDot) {
                    sawDot = true
                    pos++
                } else {
                    break
                }
            }
            require(pos > start) { "expected number at position $pos" }
            return src.substring(start, pos).toDouble()
        }

        private fun consume(expected: Char): Boolean {
            if (pos < src.length && src[pos] == expected) {
                pos++
                return true
            }
            return false
        }
    }
}

/**
 * Minimal, pure-Kotlin readability extractor for `url_read` (T-R1-TOOL-02).
 * Strips `<script>`, `<style>`, `<noscript>`, `<svg>`, HTML comments and tags, decodes common entities,
 * normalizes whitespace, and caps output at [maxChars] (default 200 KB).
 */
object HtmlReadability {
    private val TITLE_REGEX = Regex("""<title[^>]*>(.*?)</title>""", setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL))
    private val STRIP_BLOCKS = listOf(
        Regex("""<!--[\s\S]*?-->"""),
        Regex("""<(script|style|noscript|svg|head)[^>]*>[\s\S]*?</\1>""", RegexOption.IGNORE_CASE),
    )
    private val BLOCK_TAG = Regex("""</?(?:p|div|br|li|h[1-6]|tr|section|article|blockquote|pre)[^>]*>""", RegexOption.IGNORE_CASE)
    private val ANY_TAG = Regex("""<[^>]+>""")
    private val MULTI_SPACE = Regex("""[ \t]+""")
    private val MULTI_NEWLINE = Regex("""\n{3,}""")

    data class ExtractedPage(val title: String?, val text: String, val truncated: Boolean)

    fun extract(html: String, maxChars: Int = 200_000): ExtractedPage {
        val rawTitle = TITLE_REGEX.find(html)?.groupValues?.get(1)?.let(::decodeEntities)?.trim()?.takeIf { it.isNotEmpty() }
        var cleaned = html
        for (block in STRIP_BLOCKS) {
            cleaned = block.replace(cleaned, " ")
        }
        cleaned = BLOCK_TAG.replace(cleaned, "\n")
        cleaned = ANY_TAG.replace(cleaned, " ")
        cleaned = decodeEntities(cleaned)
        cleaned = MULTI_SPACE.replace(cleaned, " ")
        cleaned = cleaned.lines().joinToString("\n") { it.trim() }
        cleaned = MULTI_NEWLINE.replace(cleaned, "\n\n").trim()
        val truncated = cleaned.length > maxChars
        return ExtractedPage(
            title = rawTitle,
            text = if (truncated) cleaned.take(maxChars) else cleaned,
            truncated = truncated,
        )
    }

    private fun decodeEntities(s: String): String = s
        .replace("&amp;", "&")
        .replace("&lt;", "<")
        .replace("&gt;", ">")
        .replace("&quot;", "\"")
        .replace("&#39;", "'")
        .replace("&apos;", "'")
        .replace("&nbsp;", " ")
}

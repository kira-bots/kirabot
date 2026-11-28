package dev.kira.platform.pdf

data class PdfPageText(val pageNumber: Int, val text: String)

data class PdfExtractionResult(
    val pageCount: Int,
    val pages: List<PdfPageText>,
    val extractionReliable: Boolean,
) {
    val fullText: String get() = pages.joinToString("\n\n") { "--- Page ${it.pageNumber} ---\n${it.text}" }
}

/**
 * Pure-Kotlin PDF metadata & text extractor (T-R1-CORE-02).
 * Inspects PDF header, page object count, and literal/hex text operators (`Tj`, `TJ`, UTF-16BE BOM).
 * When extraction yields sparse/unreadable glyphs (e.g., scanned or CID-subset Arabic PDFs),
 * [PdfExtractionResult.extractionReliable] is `false` so [AttachmentMapper] prefers native PDF delivery.
 */
object PdfExtractor {
    private val PDF_MAGIC = "%PDF-".encodeToByteArray()
    private val PAGE_TYPE_REGEX = Regex("""/Type\s*/Page\b""")
    private val TEXT_OP_LITERAL = Regex("""\(([^()\\]*(?:\\.[^()\\]*)*)\)\s*Tj""")
    private val TEXT_OP_ARRAY = Regex("""\[([^\]]+)\]\s*TJ""")
    private val LITERAL_IN_ARRAY = Regex("""\(([^()\\]*(?:\\.[^()\\]*)*)\)""")
    private val HEX_TEXT_OP = Regex("""<([0-9A-Fa-f\s]+)>\s*Tj""")

    fun isPdf(bytes: ByteArray): Boolean {
        if (bytes.size < PDF_MAGIC.size) return false
        for (i in PDF_MAGIC.indices) {
            if (bytes[i] != PDF_MAGIC[i]) return false
        }
        return true
    }

    fun extract(bytes: ByteArray): PdfExtractionResult {
        if (!isPdf(bytes)) {
            return PdfExtractionResult(pageCount = 0, pages = emptyList(), extractionReliable = false)
        }
        val latin1 = bytes.decodeToString()
        val pageCount = PAGE_TYPE_REGEX.findAll(latin1).count().coerceAtLeast(1)

        val chunks = mutableListOf<String>()
        TEXT_OP_LITERAL.findAll(latin1).forEach { m ->
            val decoded = decodePdfLiteral(m.groupValues[1]).trim()
            if (decoded.isNotEmpty()) chunks += decoded
        }
        TEXT_OP_ARRAY.findAll(latin1).forEach { m ->
            val line = LITERAL_IN_ARRAY.findAll(m.groupValues[1])
                .map { decodePdfLiteral(it.groupValues[1]) }
                .joinToString("")
                .trim()
            if (line.isNotEmpty()) chunks += line
        }
        HEX_TEXT_OP.findAll(latin1).forEach { m ->
            val decoded = decodePdfHex(m.groupValues[1]).trim()
            if (decoded.isNotEmpty()) chunks += decoded
        }

        val combined = chunks.joinToString("\n").trim()
        val pages = if (combined.isNotEmpty()) listOf(PdfPageText(1, combined)) else emptyList()
        val reliable = combined.length >= 4 && combined.count { it.isLetterOrDigit() } >= 3
        return PdfExtractionResult(pageCount = pageCount, pages = pages, extractionReliable = reliable)
    }

    private fun decodePdfLiteral(raw: String): String {
        val sb = StringBuilder(raw.length)
        var i = 0
        while (i < raw.length) {
            val ch = raw[i]
            if (ch == '\\' && i + 1 < raw.length) {
                when (val next = raw[i + 1]) {
                    'n' -> { sb.append('\n'); i += 2 }
                    'r' -> { sb.append('\r'); i += 2 }
                    't' -> { sb.append('\t'); i += 2 }
                    '(', ')', '\\' -> { sb.append(next); i += 2 }
                    else -> { sb.append(next); i += 2 }
                }
            } else {
                sb.append(ch)
                i++
            }
        }
        return sb.toString()
    }

    private fun decodePdfHex(hexRaw: String): String {
        val clean = hexRaw.filter { !it.isWhitespace() }
        if (clean.length < 2) return ""
        val padded = if (clean.length % 2 == 1) clean + "0" else clean
        val bytes = ByteArray(padded.length / 2) { i ->
            padded.substring(i * 2, i * 2 + 2).toInt(16).toByte()
        }
        // UTF-16BE with BOM (FE FF) — standard for Unicode/Arabic PDF strings
        if (bytes.size >= 2 && (bytes[0].toInt() and 0xFF) == 0xFE && (bytes[1].toInt() and 0xFF) == 0xFF) {
            val chars = CharArray((bytes.size - 2) / 2) { i ->
                val hi = bytes[2 + i * 2].toInt() and 0xFF
                val lo = bytes[2 + i * 2 + 1].toInt() and 0xFF
                ((hi shl 8) or lo).toChar()
            }
            return chars.concatToString()
        }
        return bytes.decodeToString()
    }
}

package dev.kira.platform.pdf

data class PdfPageText(val pageNumber: Int, val text: String)

data class PdfExtractionResult(
    val pageCount: Int,
    val pages: List<PdfPageText>,
    val extractionReliable: Boolean,
) {
    val fullText: String get() = pages.joinToString("\n\n") { "--- Page ${it.pageNumber} ---\n${it.text}" }
}

internal expect fun extractNativePdf(bytes: ByteArray): PdfExtractionResult?

internal expect fun inflatePdfStream(bytes: ByteArray): ByteArray?

/**
 * Multi-platform PDF metadata & text extractor (T-R1-CORE-02, Phase 3B).
 *
 * - On iOS: delegates to native `PDFKit` (`PDFDocument`) for full compressed/Unicode/Arabic fidelity.
 * - On Android & Desktop: parses PDF `/Page` count, decompresses `FlateDecode` streams (with a 8 MB safety cap),
 *   and extracts text operators (`Tj`, `TJ`, `'`, `"` with literal, octal, hex, and UTF-16BE BOM strings).
 * - Sets [PdfExtractionResult.extractionReliable] = `false` for scanned/unreadable PDFs so native PDF delivery is preferred.
 */
object PdfExtractor {
    private val PDF_MAGIC = "%PDF-".encodeToByteArray()
    private val PAGE_TYPE_REGEX = Regex("""/Type\s*/Page\b""")
    private val TEXT_OP_LITERAL = Regex("""\(([^()\\]*(?:\\.[^()\\]*)*)\)\s*(?:Tj|'|")""")
    private val TEXT_OP_ARRAY = Regex("""\[([^\]]+)\]\s*TJ""")
    private val LITERAL_IN_ARRAY = Regex("""\(([^()\\]*(?:\\.[^()\\]*)*)\)""")
    private val HEX_IN_ARRAY = Regex("""<([0-9A-Fa-f\s]+)>""")
    private val HEX_TEXT_OP = Regex("""<([0-9A-Fa-f\s]+)>\s*(?:Tj|'|")""")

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
        extractNativePdf(bytes)?.let { native ->
            if (native.pageCount > 0) return native
        }

        val latin1 = bytesToLatin1(bytes)
        val pageCount = PAGE_TYPE_REGEX.findAll(latin1).count().coerceAtLeast(1)

        val streamPages = mutableListOf<String>()
        var totalInflatedBytes = 0L
        for (streamBytes in extractStreams(bytes)) {
            if (totalInflatedBytes >= MAX_TOTAL_INFLATED_BYTES) break
            val inflated = inflatePdfStream(streamBytes) ?: streamBytes
            totalInflatedBytes += inflated.size.toLong()
            if (totalInflatedBytes > MAX_TOTAL_INFLATED_BYTES) break
            val text = extractTextOperators(bytesToLatin1(inflated))
            if (text.isNotEmpty()) streamPages += text
        }

        val pages = if (streamPages.isNotEmpty()) {
            streamPages.mapIndexed { idx, txt -> PdfPageText(idx + 1, txt) }
        } else {
            val direct = extractTextOperators(latin1)
            if (direct.isNotEmpty()) listOf(PdfPageText(1, direct)) else emptyList()
        }

        val combined = pages.joinToString("\n") { it.text }.trim()
        val reliable = combined.length >= 4 && combined.count { it.isLetterOrDigit() } >= 3
        return PdfExtractionResult(pageCount = maxOf(pageCount, pages.size), pages = pages, extractionReliable = reliable)
    }

    private fun extractStreams(bytes: ByteArray): List<ByteArray> {
        val markerStart = "stream".encodeToByteArray()
        val markerEnd = "endstream".encodeToByteArray()
        val out = mutableListOf<ByteArray>()
        var cursor = 0
        while (cursor < bytes.size) {
            val startIdx = indexOfBytes(bytes, markerStart, cursor)
            if (startIdx < 0) break
            // Ensure it is not "endstream"
            if (startIdx >= 3 &&
                bytes[startIdx - 3] == 'e'.code.toByte() &&
                bytes[startIdx - 2] == 'n'.code.toByte() &&
                bytes[startIdx - 1] == 'd'.code.toByte()
            ) {
                cursor = startIdx + markerStart.size
                continue
            }
            var dataStart = startIdx + markerStart.size
            if (dataStart < bytes.size && bytes[dataStart] == '\r'.code.toByte()) dataStart++
            if (dataStart < bytes.size && bytes[dataStart] == '\n'.code.toByte()) dataStart++
            val endIdx = indexOfBytes(bytes, markerEnd, dataStart)
            if (endIdx < 0) break
            var dataEnd = endIdx
            while (dataEnd > dataStart && (bytes[dataEnd - 1] == '\n'.code.toByte() || bytes[dataEnd - 1] == '\r'.code.toByte())) {
                dataEnd--
            }
            if (dataEnd > dataStart && (dataEnd - dataStart) <= MAX_RAW_STREAM_BYTES) {
                out += bytes.copyOfRange(dataStart, dataEnd)
                if (out.size >= MAX_STREAMS) break
            }
            cursor = endIdx + markerEnd.size
        }
        return out
    }

    private fun indexOfBytes(haystack: ByteArray, needle: ByteArray, fromIndex: Int): Int {
        val max = haystack.size - needle.size
        var i = fromIndex
        while (i <= max) {
            var matched = true
            for (j in needle.indices) {
                if (haystack[i + j] != needle[j]) {
                    matched = false
                    break
                }
            }
            if (matched) return i
            i++
        }
        return -1
    }

    private fun bytesToLatin1(bytes: ByteArray): String {
        val chars = CharArray(bytes.size) { i -> (bytes[i].toInt() and 0xFF).toChar() }
        return chars.concatToString()
    }

    internal fun extractTextOperators(content: String): String {
        val chunks = mutableListOf<String>()
        TEXT_OP_LITERAL.findAll(content).forEach { m ->
            val decoded = decodePdfLiteral(m.groupValues[1]).trim()
            if (decoded.isNotEmpty()) chunks += decoded
        }
        TEXT_OP_ARRAY.findAll(content).forEach { m ->
            val inner = m.groupValues[1]
            val literals = LITERAL_IN_ARRAY.findAll(inner).map { decodePdfLiteral(it.groupValues[1]) }.joinToString("")
            val hexes = if (literals.isEmpty()) {
                HEX_IN_ARRAY.findAll(inner).map { decodePdfHex(it.groupValues[1]) }.joinToString("")
            } else {
                ""
            }
            val line = (literals + hexes).trim()
            if (line.isNotEmpty()) chunks += line
        }
        HEX_TEXT_OP.findAll(content).forEach { m ->
            val decoded = decodePdfHex(m.groupValues[1]).trim()
            if (decoded.isNotEmpty()) chunks += decoded
        }
        return chunks.joinToString("\n").trim()
    }

    private fun decodePdfLiteral(raw: String): String {
        val sb = StringBuilder(raw.length)
        var i = 0
        while (i < raw.length) {
            val ch = raw[i]
            if (ch == '\\' && i + 1 < raw.length) {
                val next = raw[i + 1]
                when {
                    next == 'n' -> { sb.append('\n'); i += 2 }
                    next == 'r' -> { sb.append('\r'); i += 2 }
                    next == 't' -> { sb.append('\t'); i += 2 }
                    next == 'b' -> { sb.append('\b'); i += 2 }
                    next == 'f' -> { sb.append('\u000C'); i += 2 }
                    next == '(' || next == ')' || next == '\\' -> { sb.append(next); i += 2 }
                    next in '0'..'7' -> {
                        var octal = 0
                        var digits = 0
                        while (digits < 3 && i + 1 + digits < raw.length) {
                            val d = raw[i + 1 + digits]
                            if (d !in '0'..'7') break
                            octal = (octal shl 3) + (d - '0')
                            digits++
                        }
                        sb.append((octal and 0xFF).toChar())
                        i += 1 + digits
                    }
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

    private const val MAX_RAW_STREAM_BYTES = 4 * 1024 * 1024
    private const val MAX_TOTAL_INFLATED_BYTES = 16L * 1024 * 1024
    private const val MAX_STREAMS = 256
}

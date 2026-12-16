package dev.kira.platform.pdf

import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.addressOf
import kotlinx.cinterop.usePinned
import platform.Foundation.NSData
import platform.Foundation.create
import platform.PDFKit.PDFDocument

@OptIn(ExperimentalForeignApi::class)
internal actual fun extractNativePdf(bytes: ByteArray): PdfExtractionResult? {
    if (bytes.isEmpty()) return null
    val data = bytes.usePinned { pinned ->
        NSData.create(bytes = pinned.addressOf(0), length = bytes.size.toULong())
    }
    val doc = PDFDocument(data = data) ?: return null
    val count = doc.pageCount.toInt()
    if (count <= 0) return null
    val pages = buildList {
        for (i in 0 until count) {
            val text = doc.pageAtIndex(i.toULong())?.string?.trim().orEmpty()
            if (text.isNotEmpty()) add(PdfPageText(i + 1, text))
        }
    }
    val combined = pages.joinToString("\n") { it.text }
    val reliable = combined.length >= 4 && combined.count { it.isLetterOrDigit() } >= 3
    return PdfExtractionResult(pageCount = count, pages = pages, extractionReliable = reliable)
}

internal actual fun inflatePdfStream(bytes: ByteArray): ByteArray? = null

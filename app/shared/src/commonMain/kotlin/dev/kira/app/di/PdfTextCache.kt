package dev.kira.app.di

import dev.kira.platform.pdf.PdfExtractor
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * The text of a PDF attachment, extracted on the device (T-R1-CORE-02, Issue #134), for a model that cannot read the
 * PDF itself. Each turn rebuilds the chat's history, so recent results are kept by content hash instead of scanning
 * the same file on every turn.
 *
 * Bounded: a file over [MAX_PDF_BYTES] is not scanned, and the text kept is at most [MAX_TEXT_CHARS]. A PDF whose
 * extraction is unreliable (scanned pages, subset fonts) has no text, so a text-only model refuses it with the reason
 * instead of answering from noise.
 */
internal class PdfTextCache(private val capacity: Int = 8) {
    private val lock = Mutex()
    private val recent = LinkedHashMap<String, String?>()

    suspend fun textOf(sha256: String, bytes: ByteArray): String? = lock.withLock {
        if (recent.containsKey(sha256)) {
            return@withLock recent.remove(sha256).also { recent[sha256] = it }
        }
        val text = extract(bytes)
        recent[sha256] = text
        while (recent.size > capacity) recent.remove(recent.keys.first())
        text
    }

    companion object {
        const val MAX_PDF_BYTES: Int = 32 * 1024 * 1024
        const val MAX_TEXT_CHARS: Int = 1_000_000

        internal fun extract(bytes: ByteArray): String? {
            if (bytes.size > MAX_PDF_BYTES || !PdfExtractor.isPdf(bytes)) return null
            val result = PdfExtractor.extract(bytes)
            if (!result.extractionReliable) return null
            return result.fullText.takeIf { it.isNotBlank() }?.take(MAX_TEXT_CHARS)
        }
    }
}

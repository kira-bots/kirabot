package dev.kira.platform.pdf

import java.io.ByteArrayOutputStream
import java.util.zip.Inflater

internal actual fun extractNativePdf(bytes: ByteArray): PdfExtractionResult? = null

internal actual fun inflatePdfStream(bytes: ByteArray): ByteArray? {
    if (bytes.isEmpty()) return null
    return inflateWith(bytes, nowrap = false) ?: inflateWith(bytes, nowrap = true)
}

private fun inflateWith(bytes: ByteArray, nowrap: Boolean): ByteArray? {
    val inflater = Inflater(nowrap)
    return try {
        inflater.setInput(bytes)
        val out = ByteArrayOutputStream()
        val buf = ByteArray(8192)
        var total = 0
        while (!inflater.finished() && total < MAX_INFLATED_BYTES) {
            val count = inflater.inflate(buf)
            if (count == 0) {
                if (inflater.needsInput() || inflater.needsDictionary()) break
            } else {
                out.write(buf, 0, count)
                total += count
            }
        }
        if (total == 0) null else out.toByteArray()
    } catch (_: Exception) {
        null
    } finally {
        inflater.end()
    }
}

private const val MAX_INFLATED_BYTES = 8 * 1024 * 1024

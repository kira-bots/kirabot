package dev.kira.app

import dev.kira.core.database.ImageExifStripper
import java.awt.Color
import java.awt.RenderingHints
import java.awt.geom.AffineTransform
import java.awt.image.BufferedImage
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import javax.imageio.IIOImage
import javax.imageio.ImageIO
import javax.imageio.ImageWriteParam
import kotlin.math.max
import kotlin.math.roundToInt

actual fun normalizeImageForAttachment(
    bytes: ByteArray,
    mimeType: String,
    maxLongEdgePx: Int,
    jpegQuality: Int,
): Pair<ByteArray, String> {
    val lowerMime = mimeType.trim().lowercase()
    if (!lowerMime.startsWith("image/") || lowerMime == "image/gif" || bytes.isEmpty()) {
        return bytes to mimeType
    }
    return runCatching {
        val orientation = if (lowerMime == "image/jpeg" || lowerMime == "image/jpg") {
            ImageExifStripper.readJpegOrientation(bytes)
        } else {
            1
        }
        val decoded = ImageIO.read(ByteArrayInputStream(bytes)) ?: return@runCatching bytes to mimeType
        val needsRotate = orientation in 2..8
        val longEdge = max(decoded.width, decoded.height)
        val needsResize = longEdge > maxLongEdgePx
        // Keep PNG/WebP untouched when already within limits and upright (preserves transparency).
        if (!needsRotate && !needsResize && lowerMime != "image/heic" && lowerMime != "image/heif") {
            return@runCatching bytes to mimeType
        }

        val upright = applyExifOrientation(decoded, orientation)
        val uprightLong = max(upright.width, upright.height)
        val finalImg = if (uprightLong > maxLongEdgePx) {
            val scale = maxLongEdgePx.toDouble() / uprightLong.toDouble()
            val targetW = (upright.width * scale).roundToInt().coerceAtLeast(1)
            val targetH = (upright.height * scale).roundToInt().coerceAtLeast(1)
            BufferedImage(targetW, targetH, BufferedImage.TYPE_INT_RGB).also { scaled ->
                val g = scaled.createGraphics()
                try {
                    g.color = Color.WHITE
                    g.fillRect(0, 0, targetW, targetH)
                    g.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BILINEAR)
                    g.drawImage(upright, 0, 0, targetW, targetH, null)
                } finally {
                    g.dispose()
                }
            }
        } else {
            toRgb(upright)
        }

        val out = ByteArrayOutputStream()
        val writers = ImageIO.getImageWritersByFormatName("jpeg")
        if (!writers.hasNext()) return@runCatching bytes to mimeType
        val writer = writers.next()
        try {
            val param = writer.defaultWriteParam.apply {
                if (canWriteCompressed()) {
                    compressionMode = ImageWriteParam.MODE_EXPLICIT
                    compressionQuality = (jpegQuality.coerceIn(40, 100) / 100f)
                }
            }
            ImageIO.createImageOutputStream(out).use { ios ->
                writer.output = ios
                writer.write(null, IIOImage(finalImg, null, null), param)
            }
        } finally {
            writer.dispose()
        }
        out.toByteArray() to "image/jpeg"
    }.getOrElse { bytes to mimeType }
}

private fun toRgb(src: BufferedImage): BufferedImage {
    if (src.type == BufferedImage.TYPE_INT_RGB) return src
    return BufferedImage(src.width, src.height, BufferedImage.TYPE_INT_RGB).also { rgb ->
        val g = rgb.createGraphics()
        try {
            g.color = Color.WHITE
            g.fillRect(0, 0, src.width, src.height)
            g.drawImage(src, 0, 0, null)
        } finally {
            g.dispose()
        }
    }
}

private fun applyExifOrientation(src: BufferedImage, orientation: Int): BufferedImage {
    if (orientation !in 2..8) return src
    val w = src.width
    val h = src.height
    val swap = orientation in setOf(5, 6, 7, 8)
    val dstW = if (swap) h else w
    val dstH = if (swap) w else h
    val tx = AffineTransform()
    when (orientation) {
        2 -> { tx.scale(-1.0, 1.0); tx.translate(-w.toDouble(), 0.0) }
        3 -> { tx.translate(w.toDouble(), h.toDouble()); tx.rotate(Math.PI) }
        4 -> { tx.scale(1.0, -1.0); tx.translate(0.0, -h.toDouble()) }
        5 -> { tx.rotate(Math.PI / 2.0); tx.scale(1.0, -1.0) }
        6 -> { tx.translate(h.toDouble(), 0.0); tx.rotate(Math.PI / 2.0) }
        7 -> { tx.scale(-1.0, 1.0); tx.translate(-h.toDouble(), 0.0); tx.translate(0.0, w.toDouble()); tx.rotate(-Math.PI / 2.0) }
        8 -> { tx.translate(0.0, w.toDouble()); tx.rotate(-Math.PI / 2.0) }
    }
    return BufferedImage(dstW, dstH, BufferedImage.TYPE_INT_RGB).also { dst ->
        val g = dst.createGraphics()
        try {
            g.color = Color.WHITE
            g.fillRect(0, 0, dstW, dstH)
            g.drawImage(src, tx, null)
        } finally {
            g.dispose()
        }
    }
}

package dev.kira.app

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import android.media.ExifInterface
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import kotlin.math.max
import kotlin.math.min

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
        val orientation = runCatching {
            ExifInterface(ByteArrayInputStream(bytes))
                .getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL)
        }.getOrDefault(ExifInterface.ORIENTATION_NORMAL)

        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
        val rawW = bounds.outWidth
        val rawH = bounds.outHeight
        if (rawW <= 0 || rawH <= 0) return@runCatching bytes to mimeType

        var sampleSize = 1
        val rawLongEdge = max(rawW, rawH)
        while (rawLongEdge / (sampleSize * 2) >= maxLongEdgePx) {
            sampleSize *= 2
        }

        val decodeOpts = BitmapFactory.Options().apply {
            inSampleSize = sampleSize
            inPreferredConfig = Bitmap.Config.ARGB_8888
        }
        val decoded = BitmapFactory.decodeByteArray(bytes, 0, bytes.size, decodeOpts)
            ?: return@runCatching bytes to mimeType

        var transformed: Bitmap? = null
        try {
            val matrix = Matrix()
            when (orientation) {
                ExifInterface.ORIENTATION_FLIP_HORIZONTAL -> matrix.postScale(-1f, 1f)
                ExifInterface.ORIENTATION_ROTATE_180 -> matrix.postRotate(180f)
                ExifInterface.ORIENTATION_FLIP_VERTICAL -> {
                    matrix.postRotate(180f)
                    matrix.postScale(-1f, 1f)
                }
                ExifInterface.ORIENTATION_TRANSPOSE -> {
                    matrix.postRotate(90f)
                    matrix.postScale(-1f, 1f)
                }
                ExifInterface.ORIENTATION_ROTATE_90 -> matrix.postRotate(90f)
                ExifInterface.ORIENTATION_TRANSVERSE -> {
                    matrix.postRotate(-90f)
                    matrix.postScale(-1f, 1f)
                }
                ExifInterface.ORIENTATION_ROTATE_270 -> matrix.postRotate(270f)
                else -> Unit
            }

            val rotatedBounds = orientation == ExifInterface.ORIENTATION_ROTATE_90 ||
                orientation == ExifInterface.ORIENTATION_ROTATE_270 ||
                orientation == ExifInterface.ORIENTATION_TRANSPOSE ||
                orientation == ExifInterface.ORIENTATION_TRANSVERSE
            val uprightW = if (rotatedBounds) decoded.height else decoded.width
            val uprightH = if (rotatedBounds) decoded.width else decoded.height
            val longEdge = max(uprightW, uprightH)
            if (longEdge > maxLongEdgePx) {
                val scale = min(1f, maxLongEdgePx.toFloat() / longEdge.toFloat())
                matrix.postScale(scale, scale)
            }

            val outputBitmap = if (!matrix.isIdentity) {
                Bitmap.createBitmap(decoded, 0, 0, decoded.width, decoded.height, matrix, true).also {
                    transformed = it
                }
            } else {
                decoded
            }

            val out = ByteArrayOutputStream()
            val quality = jpegQuality.coerceIn(40, 100)
            if (!outputBitmap.compress(Bitmap.CompressFormat.JPEG, quality, out)) {
                return@runCatching bytes to mimeType
            }
            out.toByteArray() to "image/jpeg"
        } finally {
            if (transformed != null && transformed !== decoded) {
                transformed?.recycle()
            }
            decoded.recycle()
        }
    }.getOrElse { bytes to mimeType }
}

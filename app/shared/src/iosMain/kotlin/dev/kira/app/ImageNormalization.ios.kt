package dev.kira.app

import kotlinx.cinterop.ByteVar
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.addressOf
import kotlinx.cinterop.autoreleasepool
import kotlinx.cinterop.readBytes
import kotlinx.cinterop.reinterpret
import kotlinx.cinterop.useContents
import kotlinx.cinterop.usePinned
import platform.CoreGraphics.CGRectMake
import platform.CoreGraphics.CGSizeMake
import platform.Foundation.NSData
import platform.Foundation.dataWithBytes
import platform.UIKit.UIGraphicsImageRenderer
import platform.UIKit.UIGraphicsImageRendererFormat
import platform.UIKit.UIImage
import platform.UIKit.UIImageJPEGRepresentation
import kotlin.math.max
import kotlin.math.roundToInt

@OptIn(ExperimentalForeignApi::class)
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
    return autoreleasepool {
        val data = bytes.usePinned { NSData.dataWithBytes(it.addressOf(0), bytes.size.toULong()) }
        val image = UIImage.imageWithData(data) ?: return@autoreleasepool bytes to mimeType
        normalizeUiImageToJpeg(image, maxLongEdgePx, jpegQuality) ?: (bytes to mimeType)
    }
}

@OptIn(ExperimentalForeignApi::class)
internal fun normalizeUiImageToJpeg(
    image: UIImage,
    maxLongEdgePx: Int = 1280,
    jpegQuality: Int = 75,
): Pair<ByteArray, String>? = autoreleasepool {
    val (origW, origH) = image.size.useContents { width to height }
    if (origW <= 0.0 || origH <= 0.0) return@autoreleasepool null
    val scaleFactor = max(origW, origH).let { longEdge ->
        if (longEdge > maxLongEdgePx.toDouble()) maxLongEdgePx.toDouble() / longEdge else 1.0
    }
    val targetW = (origW * scaleFactor).roundToInt().coerceAtLeast(1).toDouble()
    val targetH = (origH * scaleFactor).roundToInt().coerceAtLeast(1).toDouble()

    val format = UIGraphicsImageRendererFormat().apply {
        scale = 1.0
        opaque = true
    }
    val renderer = UIGraphicsImageRenderer(size = CGSizeMake(targetW, targetH), format = format)
    val upright = renderer.imageWithActions { _ ->
        image.drawInRect(CGRectMake(0.0, 0.0, targetW, targetH))
    }
    val quality = (jpegQuality.coerceIn(40, 100) / 100.0)
    val jpegData = UIImageJPEGRepresentation(upright, quality) ?: return@autoreleasepool null
    val len = jpegData.length.toInt()
    if (len <= 0) return@autoreleasepool null
    val rawPtr = jpegData.bytes ?: return@autoreleasepool null
    val outBytes = rawPtr.reinterpret<ByteVar>().readBytes(len)
    outBytes to "image/jpeg"
}

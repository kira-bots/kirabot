package dev.kira.ui.chat

import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.toComposeImageBitmap
import org.jetbrains.skia.Image

actual fun decodeJpegToImageBitmap(bytes: ByteArray): ImageBitmap? {
    if (bytes.isEmpty()) return null
    return runCatching {
        val image = Image.makeFromEncoded(bytes)
        try {
            image.toComposeImageBitmap()
        } finally {
            image.close()
        }
    }.getOrNull()
}

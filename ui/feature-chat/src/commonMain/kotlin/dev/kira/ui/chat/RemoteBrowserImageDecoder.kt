package dev.kira.ui.chat

import androidx.compose.ui.graphics.ImageBitmap

/**
 * Decodes a single JPEG screencast frame into a platform [ImageBitmap] (Android `BitmapFactory`,
 * iOS & Desktop Skia `Image.makeFromEncoded`). Returns `null` on empty or malformed payloads.
 */
expect fun decodeJpegToImageBitmap(bytes: ByteArray): ImageBitmap?

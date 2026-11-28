package dev.kira.platform.sharein

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.OpenableColumns
import java.io.ByteArrayOutputStream

/** Parses inbound Android `ACTION_SEND` / `ACTION_SEND_MULTIPLE` intents safely with a 50 MB byte cap (Issue #10). */
object AndroidShareIntake {
    private const val MAX_SHARE_BYTES = 50 * 1024 * 1024

    fun parseIntent(context: Context, intent: Intent?): List<SharedPayload> {
        if (intent == null) return emptyList()
        val out = mutableListOf<SharedPayload>()
        when (intent.action) {
            Intent.ACTION_SEND -> {
                val text = intent.getStringExtra(Intent.EXTRA_TEXT)?.takeIf { it.isNotBlank() }
                val subject = intent.getStringExtra(Intent.EXTRA_SUBJECT)?.takeIf { it.isNotBlank() }
                if (text != null) out += SharedPayload.Text(text, subject)
                val streamUri = getStreamUri(intent)
                if (streamUri != null) readUri(context, streamUri, intent.type)?.let { out += it }
            }
            Intent.ACTION_SEND_MULTIPLE -> {
                val uris = getStreamUris(intent)
                for (uri in uris) {
                    readUri(context, uri, intent.type)?.let { out += it }
                }
            }
        }
        return out
    }

    @Suppress("DEPRECATION")
    private fun getStreamUri(intent: Intent): Uri? =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            intent.getParcelableExtra(Intent.EXTRA_STREAM, Uri::class.java)
        } else {
            intent.getParcelableExtra(Intent.EXTRA_STREAM)
        }

    @Suppress("DEPRECATION")
    private fun getStreamUris(intent: Intent): List<Uri> =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            intent.getParcelableArrayListExtra(Intent.EXTRA_STREAM, Uri::class.java).orEmpty()
        } else {
            intent.getParcelableArrayListExtra<Uri>(Intent.EXTRA_STREAM).orEmpty()
        }

    private fun readUri(context: Context, uri: Uri, fallbackMime: String?): SharedPayload.Binary? {
        val resolver = context.contentResolver
        val mime = resolver.getType(uri) ?: fallbackMime ?: "application/octet-stream"
        val name = queryDisplayName(context, uri) ?: uri.lastPathSegment ?: "shared-file"
        val bytes = runCatching {
            resolver.openInputStream(uri)?.use { input ->
                val bos = ByteArrayOutputStream()
                val buf = ByteArray(16 * 1024)
                var total = 0
                while (true) {
                    val n = input.read(buf)
                    if (n < 0) break
                    total += n
                    if (total > MAX_SHARE_BYTES) return null
                    bos.write(buf, 0, n)
                }
                bos.toByteArray()
            }
        }.getOrNull() ?: return null
        return SharedPayload.Binary(mime, name, bytes)
    }

    private fun queryDisplayName(context: Context, uri: Uri): String? = runCatching {
        context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
            if (c.moveToFirst()) c.getString(0) else null
        }
    }.getOrNull()
}

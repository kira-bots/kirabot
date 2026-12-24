package dev.kira.platform.sharein

import android.content.ContentResolver
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.OpenableColumns
import java.io.ByteArrayOutputStream

/**
 * Parses inbound Android `ACTION_SEND` / `ACTION_SEND_MULTIPLE` intents safely with a strict `content://`
 * scheme allowlist (blocking `file://` internal sandbox exfiltration) and cumulative 50 MB / 20-item caps (Issue #10).
 */
object AndroidShareIntake {
    private const val MAX_SHARE_BYTES = 50 * 1024 * 1024
    private const val MAX_SHARE_ITEMS = 20

    fun parseIntent(context: Context, intent: Intent?): List<SharedPayload> {
        if (intent == null) return emptyList()
        val out = mutableListOf<SharedPayload>()
        var remainingBytes = MAX_SHARE_BYTES
        when (intent.action) {
            Intent.ACTION_SEND -> {
                val text = intent.getStringExtra(Intent.EXTRA_TEXT)?.takeIf { it.isNotBlank() }
                val subject = intent.getStringExtra(Intent.EXTRA_SUBJECT)?.takeIf { it.isNotBlank() }
                if (text != null) out += SharedPayload.Text(text, subject)
                val streamUri = getStreamUri(intent)
                if (streamUri != null) {
                    readUri(context, streamUri, intent.type, remainingBytes)?.let { out += it }
                }
            }
            Intent.ACTION_SEND_MULTIPLE -> {
                val uris = getStreamUris(intent).take(MAX_SHARE_ITEMS)
                for (uri in uris) {
                    if (remainingBytes <= 0) break
                    val item = readUri(context, uri, intent.type, remainingBytes) ?: continue
                    remainingBytes -= item.bytes.size
                    out += item
                }
            }
        }
        return out
    }

    internal fun isAllowedShareUri(uri: Uri, ownPackageName: String): Boolean {
        if (!ContentResolver.SCHEME_CONTENT.equals(uri.scheme, ignoreCase = true)) return false
        val authority = uri.authority ?: return false
        if (authority.equals("$ownPackageName.fileprovider", ignoreCase = true)) return false
        return true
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

    private fun readUri(
        context: Context,
        uri: Uri,
        fallbackMime: String?,
        maxBytes: Int,
    ): SharedPayload.Binary? {
        if (!isAllowedShareUri(uri, context.packageName)) return null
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
                    if (total > maxBytes) return null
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

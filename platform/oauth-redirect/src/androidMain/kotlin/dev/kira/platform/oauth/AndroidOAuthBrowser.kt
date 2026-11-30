package dev.kira.platform.oauth

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.net.Uri
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.IOException

/**
 * Android: opens the authorization page in the user's browser and listens on 127.0.0.1 for the redirect (#55). The
 * browser runs on the same device, so it reaches Kira's loopback port; Kira's process keeps listening while the
 * browser is in front.
 */
class AndroidOAuthBrowser(private val context: Context) : OAuthBrowser {
    override suspend fun openLoopback(path: String): LoopbackRedirect? = withContext(Dispatchers.IO) {
        try {
            JvmLoopbackRedirect(path, ::open)
        } catch (_: IOException) {
            null
        }
    }

    private fun open(url: String): Boolean {
        val uri = Uri.parse(url)
        if (uri.scheme != "https" && uri.scheme != "http") return false
        return try {
            context.startActivity(
                Intent(Intent.ACTION_VIEW, uri)
                    .addCategory(Intent.CATEGORY_BROWSABLE)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            )
            true
        } catch (_: ActivityNotFoundException) {
            false
        } catch (_: SecurityException) {
            false
        }
    }
}

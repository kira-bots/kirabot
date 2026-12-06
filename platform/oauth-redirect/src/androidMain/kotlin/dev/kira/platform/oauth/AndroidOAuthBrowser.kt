package dev.kira.platform.oauth

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.net.Uri
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.IOException

/**
 * Android: supports both a claimed-HTTPS App Link callback when [httpsCallbackHost] is configured (#106)
 * and the loopback 127.0.0.1 redirect fallback (#55).
 */
class AndroidOAuthBrowser(
    private val context: Context,
    httpsCallbackHost: String? = null,
) : OAuthBrowser {
    private val httpsRouter: HttpsCallbackRouter? =
        HttpsCallbackConfig.fromHostOrNull(httpsCallbackHost)?.let(::HttpsCallbackRouter)

    override suspend fun openHttpsCallback(path: String): LoopbackRedirect? =
        httpsRouter?.openSession(path, launchBrowser = { url -> open(url) })

    override fun handleHttpsCallback(url: String): Boolean =
        httpsRouter?.deliver(url) is HttpsCallbackDelivery.Delivered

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

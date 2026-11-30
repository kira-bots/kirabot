package dev.kira.platform.oauth

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.awt.Desktop
import java.io.IOException
import java.net.URI

/**
 * Desktop: opens the authorization page in the default browser and listens on 127.0.0.1 for the redirect (#55).
 * [openUrl] can be replaced, e.g. by a test that plays the user in the browser.
 */
class DesktopOAuthBrowser(
    private val openUrl: (String) -> Boolean = ::openInDefaultBrowser,
) : OAuthBrowser {
    override suspend fun openLoopback(path: String): LoopbackRedirect? = withContext(Dispatchers.IO) {
        try {
            JvmLoopbackRedirect(path, openUrl)
        } catch (_: IOException) {
            null
        }
    }

    companion object {
        /** The default browser through AWT, else `xdg-open` on Linux; false when neither works. */
        fun openInDefaultBrowser(url: String): Boolean {
            val uri = runCatching { URI(url) }.getOrNull() ?: return false
            if (uri.scheme != "https" && uri.scheme != "http") return false
            val viaAwt = runCatching {
                if (Desktop.isDesktopSupported() && Desktop.getDesktop().isSupported(Desktop.Action.BROWSE)) {
                    Desktop.getDesktop().browse(uri)
                    true
                } else {
                    false
                }
            }.getOrDefault(false)
            if (viaAwt) return true
            if (!System.getProperty("os.name").orEmpty().lowercase().contains("linux")) return false
            return runCatching { ProcessBuilder("xdg-open", uri.toString()).start(); true }.getOrDefault(false)
        }
    }
}

package dev.kira.platform.oauth

import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.IO
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withContext
import platform.Foundation.NSURL
import platform.SafariServices.SFSafariViewController
import platform.SafariServices.SFSafariViewControllerDelegateProtocol
import platform.UIKit.UIViewController
import platform.darwin.NSObject

/**
 * iOS: supports both a claimed-HTTPS Universal Link callback when [httpsCallbackHost] is configured (#106)
 * and the in-app Safari loopback 127.0.0.1 redirect fallback (#55). [host] is the view controller to present from.
 */
@OptIn(ExperimentalForeignApi::class)
class IosOAuthBrowser(
    var host: () -> UIViewController? = { null },
    httpsCallbackHost: String? = null,
) : OAuthBrowser {
    private val httpsRouter: HttpsCallbackRouter? =
        HttpsCallbackConfig.fromHostOrNull(httpsCallbackHost)?.let(::HttpsCallbackRouter)

    private var activeHttpsSafari: SFSafariViewController? = null
    private var activeHttpsDelegate: NSObject? = null

    override suspend fun openHttpsCallback(path: String): LoopbackRedirect? {
        val router = httpsRouter ?: return null
        return router.openSession(
            path = path,
            launchBrowser = { url -> presentHttpsSafari(url, router) },
            onClose = { dismissHttpsSafari() },
        )
    }

    override fun handleHttpsCallback(url: String): Boolean {
        val delivered = httpsRouter?.deliver(url) is HttpsCallbackDelivery.Delivered
        if (delivered) dismissHttpsSafari()
        return delivered
    }

    override suspend fun openLoopback(path: String): LoopbackRedirect? = withContext(Dispatchers.IO) {
        PosixLoopbackListener.open()?.let { listener -> IosLoopbackRedirect(path, listener, host) }
    }

    private suspend fun presentHttpsSafari(url: String, router: HttpsCallbackRouter): Boolean = withContext(Dispatchers.Main) {
        val target = NSURL.URLWithString(url) ?: return@withContext false
        if (target.scheme != "https" && target.scheme != "http") return@withContext false
        var presenter = host() ?: return@withContext false
        while (true) presenter = presenter.presentedViewController ?: break
        val view = SFSafariViewController(uRL = target)
        val callback = object : NSObject(), SFSafariViewControllerDelegateProtocol {
            override fun safariViewControllerDidFinish(controller: SFSafariViewController) {
                router.cancelActive()
            }
        }
        activeHttpsDelegate = callback
        view.delegate = callback
        activeHttpsSafari = view
        presenter.presentViewController(view, animated = true, completion = null)
        true
    }

    private fun dismissHttpsSafari() {
        val safari = activeHttpsSafari ?: return
        activeHttpsSafari = null
        activeHttpsDelegate = null
        platform.darwin.dispatch_async(platform.darwin.dispatch_get_main_queue()) {
            safari.dismissViewControllerAnimated(true, null)
        }
    }
}

@OptIn(ExperimentalForeignApi::class)
private class IosLoopbackRedirect(
    private val path: String,
    private val listener: PosixLoopbackListener,
    private val host: () -> UIViewController?,
) : LoopbackRedirect {
    override val redirectUri: String = "http://127.0.0.1:${listener.port}$path"

    /** Completes when the user taps Done in the Safari view. */
    private val dismissed = CompletableDeferred<Unit>()
    private var safari: SFSafariViewController? = null

    /** Held while the Safari view is shown: UIKit keeps only a weak reference to its delegate. */
    private var delegate: NSObject? = null

    override suspend fun authorize(authorizationUrl: String, donePage: String): Map<String, String>? {
        if (!present(authorizationUrl)) return null
        try {
            return withContext(Dispatchers.IO) {
                while (isActive && !dismissed.isCompleted) {
                    val connection = listener.accept(POLL_MS) ?: continue
                    val head = connection.readHead(LoopbackHttp.MAX_REQUEST_HEAD, READ_TIMEOUT_MS)
                    val query = head?.let { LoopbackHttp.redirectQuery(it, path) }?.takeIf { "code" in it || "error" in it }
                    connection.write(if (query != null) LoopbackHttp.response(200, donePage) else LoopbackHttp.response(404, ""))
                    connection.close()
                    if (query != null) return@withContext query
                }
                null
            }
        } finally {
            withContext(Dispatchers.Main) {
                safari?.dismissViewControllerAnimated(true, null)
                safari = null
                delegate = null
            }
        }
    }

    private suspend fun present(url: String): Boolean = withContext(Dispatchers.Main) {
        val target = NSURL.URLWithString(url) ?: return@withContext false
        if (target.scheme != "https" && target.scheme != "http") return@withContext false
        var presenter = host() ?: return@withContext false
        while (true) presenter = presenter.presentedViewController ?: break
        val view = SFSafariViewController(uRL = target)
        val callback = object : NSObject(), SFSafariViewControllerDelegateProtocol {
            override fun safariViewControllerDidFinish(controller: SFSafariViewController) {
                dismissed.complete(Unit)
            }
        }
        delegate = callback
        view.delegate = callback
        safari = view
        presenter.presentViewController(view, animated = true, completion = null)
        true
    }

    override fun close() {
        listener.close()
    }

    private companion object {
        const val POLL_MS = 250
        const val READ_TIMEOUT_MS = 10_000
    }
}

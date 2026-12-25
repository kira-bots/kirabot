package dev.kira.platform.browser

import android.annotation.SuppressLint
import android.app.Activity
import android.app.Dialog
import android.content.Context
import android.content.MutableContextWrapper
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.Window
import android.webkit.CookieManager
import android.webkit.WebChromeClient
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebSettings
import android.webkit.WebStorage
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.Button
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import dev.kira.core.common.SimpleLock
import dev.kira.core.model.KiraError
import dev.kira.core.model.Outcome
import dev.kira.domain.orchestrator.BrowserAction
import dev.kira.domain.orchestrator.BrowserAgentStatus
import dev.kira.domain.orchestrator.BrowserPageSnapshot
import dev.kira.domain.orchestrator.BrowserScreenshot
import dev.kira.domain.orchestrator.BrowserSessionPort
import dev.kira.domain.orchestrator.BrowserSessionState
import dev.kira.domain.orchestrator.BrowserSnapshotOptions
import dev.kira.domain.orchestrator.BrowserTarget
import dev.kira.domain.orchestrator.BrowserUrlCheck
import dev.kira.domain.orchestrator.ExportedBrowserCookie
import dev.kira.domain.orchestrator.ExportedBrowserSession
import java.io.ByteArrayOutputStream
import java.util.Locale
import kotlin.coroutines.resume
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

/**
 * Android Tier 1 on-device live browser backed by an Activity-bound `android.webkit.WebView`.
 *
 * - Enforces HTTPS-only and blocks private/loopback/link-local hosts inside `shouldOverrideUrlLoading`.
 * - Disables file access, content access, mixed content, and enables Safe Browsing.
 * - Parks the `WebView` in a hidden 1x1 `FrameLayout` when collapsed so JS/DOM state stays warm,
 *   and re-parents it into a clean bottom-sheet Android `Dialog` when the user takes control.
 * - Guards incognito sessions against Android's process-wide `CookieManager` by disabling cookie
 *   acceptance, DOM storage, and disk caching during incognito runs and purging caches on close.
 */
class AndroidLiveBrowser(
    private val appContext: Context,
    private val activityProvider: () -> Activity?,
) : BrowserSessionPort {
    private val mainHandler = Handler(Looper.getMainLooper())
    private val json = Json { ignoreUnknownKeys = true }
    private val seqLock = SimpleLock()
    private var snapSeq = 0L

    private val _session = MutableStateFlow<BrowserSessionState?>(null)
    override val session: StateFlow<BrowserSessionState?> = _session.asStateFlow()
    override val supported: Boolean = true

    private var webView: WebView? = null
    private var webViewContextWrapper: MutableContextWrapper? = null
    private var parkedHost: FrameLayout? = null
    private var sheetDialog: Dialog? = null
    private var sheetWebContainer: FrameLayout? = null
    private var sheetTitleView: TextView? = null
    private var pendingNav: CompletableDeferred<Outcome<Unit>>? = null
    private var currentIncognito: Boolean = false
    private var lastActivityAtMs: Long = 0L
    private var lastUrl: String? = null
    private val idleHibernateRunnable = Runnable {
        hibernateOnMain(idleMillis = IDLE_HIBERNATE_MS, force = false)
    }

    private fun touchActivityOnMain() {
        lastActivityAtMs = System.currentTimeMillis()
        mainHandler.removeCallbacks(idleHibernateRunnable)
        mainHandler.postDelayed(idleHibernateRunnable, IDLE_HIBERNATE_MS)
    }

    private fun hibernateOnMain(idleMillis: Long, force: Boolean) {
        val wv = webView ?: return
        val st = _session.value
        if (sheetDialog != null || st?.userHasControl == true || pendingNav != null) return
        val elapsed = System.currentTimeMillis() - lastActivityAtMs
        if (!force && elapsed < idleMillis) return
        wv.url?.takeIf { it.isNotBlank() && it != "about:blank" }?.let { lastUrl = it }
        mainHandler.removeCallbacks(idleHibernateRunnable)
        runCatching {
            wv.evaluateJavascript("try{document.querySelectorAll('video,audio').forEach(function(m){m.pause();});}catch(_e){}", null)
            wv.onPause()
            wv.pauseTimers()
        }
        destroyWebViewOnMain()
    }

    override suspend fun hibernateIfIdle(idleMillis: Long, force: Boolean) {
        runOnMain { hibernateOnMain(idleMillis, force) }
    }

    override suspend fun open(
        url: String,
        incognito: Boolean,
        target: BrowserTarget,
    ): Outcome<BrowserPageSnapshot> {
        val checked = when (val c = BrowserUrlGuard.validate(url)) {
            is BrowserUrlCheck.Blocked -> return Outcome.Failure(KiraError.Policy(c.reason))
            is BrowserUrlCheck.Allowed -> c
        }
        val prev = _session.value
        _session.value = BrowserSessionState(
            url = checked.normalizedUrl,
            domain = checked.origin.host,
            title = prev?.title?.takeIf { prev.domain == checked.origin.host } ?: checked.origin.host,
            loading = true,
            status = BrowserAgentStatus.LOADING,
            target = BrowserTarget.PHONE,
            userHasControl = false,
            sheetOpen = prev?.sheetOpen ?: false,
            incognito = incognito,
            lastStepLabel = "Opening ${checked.origin.host}",
        )

        val navDeferred = CompletableDeferred<Outcome<Unit>>()
        runOnMain {
            lastUrl = checked.normalizedUrl
            touchActivityOnMain()
            val wv = ensureWebViewOnMain(incognito)
            wv.onResume()
            wv.resumeTimers()
            pendingNav?.complete(Outcome.Failure(KiraError.Cancelled))
            pendingNav = navDeferred
            wv.loadUrl(checked.normalizedUrl)
        }

        val navOutcome = try {
            withTimeoutOrNull(NAV_TIMEOUT_MILLIS) { navDeferred.await() }
                ?: Outcome.Failure(KiraError.Network("Page load timed out"))
        } finally {
            if (Looper.myLooper() == Looper.getMainLooper()) {
                if (pendingNav === navDeferred) pendingNav = null
            } else {
                mainHandler.post {
                    if (pendingNav === navDeferred) pendingNav = null
                }
            }
        }
        if (navOutcome is Outcome.Failure) {
            _session.value = _session.value?.copy(
                loading = false,
                status = BrowserAgentStatus.ERROR,
                lastStepLabel = (navOutcome.error.detail ?: navOutcome.error.messageKey).take(80),
            )
            return navOutcome
        }
        delay(200L)
        return snapshot()
    }

    override suspend fun snapshot(maxElements: Int): Outcome<BrowserPageSnapshot> =
        snapshot(BrowserSnapshotOptions(maxElements = maxElements))

    override suspend fun snapshot(options: BrowserSnapshotOptions): Outcome<BrowserPageSnapshot> {
        val current = _session.value
            ?: return Outcome.Failure(KiraError.InvalidRequest("No live browser page is open"))
        if (webView == null) {
            val resumeUrl = lastUrl ?: current.url
            if (resumeUrl.isNotBlank()) {
                val reopened = open(resumeUrl, incognito = current.incognito, target = BrowserTarget.PHONE)
                if (reopened is Outcome.Failure) return reopened
            }
        }
        runOnMain { touchActivityOnMain() }
        val snapId = nextSnapshotId()
        val raw = evaluateJs(BrowserJsScripts.snapshotScript(snapId, options))
            ?: return Outcome.Failure(KiraError.Storage("WebView snapshot evaluation failed"))
        val snap = BrowserJsScripts.parseSnapshotJson(raw)
            ?.copy(target = BrowserTarget.PHONE.wire, sessionHealth = "healthy")
            ?: return Outcome.Failure(KiraError.Storage("Malformed browser snapshot JSON"))
        val prev = _session.value
        _session.value = BrowserSessionState(
            url = snap.url,
            domain = snap.domain,
            title = snap.title.ifBlank { snap.domain },
            loading = false,
            status = if (prev?.userHasControl == true) BrowserAgentStatus.USER_CONTROL else BrowserAgentStatus.BROWSING,
            target = BrowserTarget.PHONE,
            userHasControl = prev?.userHasControl == true,
            sheetOpen = prev?.sheetOpen == true,
            incognito = current.incognito,
            lastStepLabel = snap.title.take(60),
        )
        runOnMain { sheetTitleView?.text = snap.domain.ifBlank { snap.title } }
        return Outcome.Success(snap)
    }

    override suspend fun act(action: BrowserAction): Outcome<BrowserPageSnapshot> {
        val current = _session.value
            ?: return Outcome.Failure(KiraError.InvalidRequest("No live browser page is open"))
        _session.value = current.copy(status = BrowserAgentStatus.BROWSING)
        if (action is BrowserAction.Wait) {
            delay(action.millis.coerceIn(100, 5_000).toLong())
            return snapshot()
        }
        runOnMain { touchActivityOnMain() }
        val raw = evaluateJs(BrowserJsScripts.actionScript(action))
            ?: return Outcome.Failure(KiraError.Storage("WebView action evaluation failed"))
        val res = BrowserJsScripts.parseActionResultJson(raw)
        if (!res.ok) {
            return Outcome.Failure(KiraError.InvalidRequest(res.error ?: "browser action failed"))
        }
        if (action !is BrowserAction.Scroll && action !is BrowserAction.Focus) {
            delay(POST_ACTION_SETTLE_MS)
        }
        return snapshot()
    }

    override suspend fun screenshot(highlightRef: String?): Outcome<BrowserScreenshot> {
        val capture = runOnMain {
            val wv = webView ?: return@runOnMain null
            val w = wv.width.coerceIn(1, 1080)
            val h = wv.height.coerceIn(1, 1920)
            val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
            val canvas = Canvas(bmp)
            wv.draw(canvas)
            val out = ByteArrayOutputStream()
            bmp.compress(Bitmap.CompressFormat.PNG, 90, out)
            bmp.recycle()
            BrowserScreenshot("image/png", out.toByteArray(), w, h)
        }
        return capture?.let { Outcome.Success(it) }
            ?: Outcome.Failure(KiraError.InvalidRequest("No live browser WebView active"))
    }

    override suspend fun navigateBack(): Outcome<BrowserPageSnapshot> {
        val canGoBack = runOnMain {
            val wv = webView
            if (wv != null && wv.canGoBack()) {
                wv.goBack()
                true
            } else {
                false
            }
        }
        if (!canGoBack) {
            return snapshot()
        }
        delay(500L)
        return snapshot()
    }

    override suspend fun close() {
        _session.value = null
        runOnMain {
            mainHandler.removeCallbacks(idleHibernateRunnable)
            lastUrl = null
            pendingNav?.complete(Outcome.Failure(KiraError.Cancelled))
            pendingNav = null
            dismissDialogOnMain(rePark = false)
            destroyWebViewOnMain()
        }
    }

    override fun presentInteractive(userTakeControl: Boolean) {
        val current = _session.value ?: return
        mainHandler.post { presentDialogOnMain(current.domain, current.url, userTakeControl) }
    }

    override fun dismissInteractive() {
        val current = _session.value
        if (current != null) {
            _session.value = current.copy(
                sheetOpen = false,
                userHasControl = false,
                status = BrowserAgentStatus.BROWSING,
            )
        }
        mainHandler.post { dismissDialogOnMain(rePark = true) }
    }

    override fun setUserControl(active: Boolean) {
        val current = _session.value ?: return
        _session.value = current.copy(
            userHasControl = active,
            status = if (active) BrowserAgentStatus.USER_CONTROL else BrowserAgentStatus.BROWSING,
        )
    }

    override suspend fun clearPersistentSessionData(): Outcome<Unit> = try {
        suspendCancellableCoroutine<Unit> { cont ->
            mainHandler.post {
                val cm = CookieManager.getInstance()
                cm.removeAllCookies {
                    cm.flush()
                    WebStorage.getInstance().deleteAllData()
                    webView?.clearCache(true)
                    webView?.clearHistory()
                    webView?.clearFormData()
                    if (cont.isActive) cont.resume(Unit)
                }
            }
        }
        Outcome.Success(Unit)
    } catch (e: CancellationException) {
        throw e
    } catch (t: Throwable) {
        Outcome.Failure(KiraError.Storage(t.message ?: "Failed to clear browser data"))
    }

    @SuppressLint("SetJavaScriptEnabled")
    private fun ensureWebViewOnMain(incognito: Boolean): WebView {
        val existing = webView
        if (existing != null && currentIncognito == incognito) {
            parkIfDetachedOnMain(existing)
            return existing
        }
        if (existing != null) {
            dismissDialogOnMain(rePark = false)
            destroyWebViewOnMain()
        }
        currentIncognito = incognito
        val wrapper = MutableContextWrapper(activityProvider() ?: appContext.applicationContext)
        webViewContextWrapper = wrapper
        val wv = WebView(wrapper).apply {
            settings.javaScriptEnabled = true
            settings.domStorageEnabled = !incognito
            settings.databaseEnabled = !incognito
            settings.allowFileAccess = false
            settings.allowContentAccess = false
            settings.mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
            settings.safeBrowsingEnabled = true
            settings.setSupportMultipleWindows(false)
            settings.javaScriptCanOpenWindowsAutomatically = false
            settings.cacheMode = if (incognito) WebSettings.LOAD_NO_CACHE else WebSettings.LOAD_DEFAULT
            webChromeClient = WebChromeClient()
            webViewClient = object : WebViewClient() {
                override fun shouldInterceptRequest(
                    view: WebView?,
                    request: WebResourceRequest?,
                ): android.webkit.WebResourceResponse? {
                    val targetUrl = request?.url?.toString().orEmpty()
                    if (targetUrl.isEmpty() || targetUrl == "about:blank" || targetUrl.startsWith("blob:", ignoreCase = true)) {
                        return super.shouldInterceptRequest(view, request)
                    }
                    if (targetUrl.startsWith("data:", ignoreCase = true)) {
                        val lower = targetUrl.lowercase()
                        if (lower.startsWith("data:image/") && !lower.startsWith("data:image/svg")) {
                            return super.shouldInterceptRequest(view, request)
                        }
                        return android.webkit.WebResourceResponse(
                            "text/plain",
                            "utf-8",
                            403,
                            "Forbidden",
                            emptyMap(),
                            java.io.ByteArrayInputStream(ByteArray(0)),
                        )
                    }
                    return when (BrowserUrlGuard.validate(targetUrl)) {
                        is BrowserUrlCheck.Allowed -> super.shouldInterceptRequest(view, request)
                        is BrowserUrlCheck.Blocked -> android.webkit.WebResourceResponse(
                            "text/plain",
                            "utf-8",
                            403,
                            "Forbidden",
                            emptyMap(),
                            java.io.ByteArrayInputStream(ByteArray(0)),
                        )
                    }
                }

                override fun shouldOverrideUrlLoading(view: WebView?, request: WebResourceRequest?): Boolean {
                    val targetUrl = request?.url?.toString().orEmpty()
                    return when (val check = BrowserUrlGuard.validate(targetUrl)) {
                        is BrowserUrlCheck.Allowed -> false
                        is BrowserUrlCheck.Blocked -> {
                            pendingNav?.complete(Outcome.Failure(KiraError.Policy(check.reason)))
                            pendingNav = null
                            true
                        }
                    }
                }

                override fun onPageFinished(view: WebView?, url: String?) {
                    val loaded = url.orEmpty()
                    if (loaded.isNotEmpty() && loaded != "about:blank") {
                        when (val check = BrowserUrlGuard.validate(loaded)) {
                            is BrowserUrlCheck.Blocked -> {
                                view?.stopLoading()
                                view?.loadUrl("about:blank")
                                pendingNav?.complete(Outcome.Failure(KiraError.Policy(check.reason)))
                                pendingNav = null
                                return
                            }
                            is BrowserUrlCheck.Allowed -> {
                                val title = view?.title?.takeIf { it.isNotBlank() } ?: check.origin.host
                                sheetTitleView?.text = check.origin.host
                                _session.value = _session.value?.copy(
                                    url = loaded,
                                    domain = check.origin.host,
                                    title = title,
                                    loading = false,
                                )
                            }
                        }
                    }
                    pendingNav?.complete(Outcome.Success(Unit))
                    pendingNav = null
                }

                override fun onReceivedError(
                    view: WebView?,
                    request: WebResourceRequest?,
                    error: WebResourceError?,
                ) {
                    if (request?.isForMainFrame == true) {
                        val desc = error?.description?.toString() ?: "Page load error"
                        pendingNav?.complete(Outcome.Failure(KiraError.Network(desc)))
                        pendingNav = null
                    }
                }
            }
        }
        // Guard against Android's process-wide CookieManager leaking cookies into incognito sessions.
        val cm = CookieManager.getInstance()
        if (incognito) {
            cm.setAcceptCookie(false)
            cm.setAcceptThirdPartyCookies(wv, false)
            wv.clearCache(true)
            wv.clearHistory()
            wv.clearFormData()
        } else {
            cm.setAcceptCookie(true)
            cm.setAcceptThirdPartyCookies(wv, true)
        }
        webView = wv
        parkIfDetachedOnMain(wv)
        return wv
    }

    private fun parkIfDetachedOnMain(wv: WebView) {
        if (sheetDialog?.isShowing == true) return
        val activity = activityProvider() ?: run {
            webViewContextWrapper?.baseContext = appContext.applicationContext
            return
        }
        webViewContextWrapper?.baseContext = activity
        val root = activity.findViewById<ViewGroup>(android.R.id.content) ?: return
        var host = parkedHost
        if (host == null || host.parent == null || host.context !== activity) {
            (host?.parent as? ViewGroup)?.removeView(host)
            host = FrameLayout(activity).apply {
                visibility = View.INVISIBLE
                alpha = 0f
                isClickable = false
                isFocusable = false
                clipChildren = true
            }
            root.addView(host, FrameLayout.LayoutParams(1, 1))
            parkedHost = host
        }
        if (wv.parent !== host) {
            (wv.parent as? ViewGroup)?.removeView(wv)
            val density = activity.resources.displayMetrics.density.coerceAtLeast(1f)
            val virtualWidth = (390f * density).toInt()
            val virtualHeight = (844f * density).toInt()
            host.addView(wv, FrameLayout.LayoutParams(virtualWidth, virtualHeight))
        }
    }

    private fun presentDialogOnMain(domainLabel: String, fallbackUrl: String? = null, userTakeControl: Boolean = true) {
        val activity = activityProvider()
        if (activity == null) {
            _session.value = _session.value?.copy(sheetOpen = false, userHasControl = false, status = BrowserAgentStatus.BROWSING)
            return
        }
        var wv = webView
        if (wv == null) {
            val resumeUrl = fallbackUrl?.takeIf { it.isNotBlank() } ?: lastUrl
            if (resumeUrl != null && BrowserUrlGuard.validate(resumeUrl) is BrowserUrlCheck.Allowed) {
                val recreated = ensureWebViewOnMain(currentIncognito)
                recreated.loadUrl(resumeUrl)
                lastUrl = resumeUrl
                wv = recreated
            }
        }
        if (wv == null) {
            _session.value = _session.value?.copy(sheetOpen = false, userHasControl = false, status = BrowserAgentStatus.BROWSING)
            return
        }
        _session.value = _session.value?.copy(
            sheetOpen = true,
            userHasControl = userTakeControl,
            status = if (userTakeControl) BrowserAgentStatus.USER_CONTROL else (_session.value?.status ?: BrowserAgentStatus.BROWSING),
        )
        if (sheetDialog?.isShowing == true) return
        webViewContextWrapper?.baseContext = activity

        val dialog = Dialog(activity).apply {
            requestWindowFeature(Window.FEATURE_NO_TITLE)
            setCancelable(true)
            setCanceledOnTouchOutside(true)
        }

        val root = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.parseColor("#181A1F"))
        }

        val bar = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(16, 12, 16, 12)
            setBackgroundColor(Color.parseColor("#20232A"))
        }

        fun navButton(label: String, onClick: () -> Unit): Button = Button(activity).apply {
            text = label
            setTextColor(Color.WHITE)
            setBackgroundColor(Color.TRANSPARENT)
            minWidth = 0
            minimumWidth = 0
            setPadding(16, 8, 16, 8)
            setOnClickListener { onClick() }
        }

        val backBtn = navButton("←") { if (wv.canGoBack()) wv.goBack() }
        val fwdBtn = navButton("→") { if (wv.canGoForward()) wv.goForward() }
        val reloadBtn = navButton("↻") { wv.reload() }
        val titleView = TextView(activity).apply {
            text = domainLabel
            setTextColor(Color.WHITE)
            textSize = 14f
            maxLines = 1
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                setMargins(12, 0, 12, 0)
            }
        }
        sheetTitleView = titleView
        val returnBtn = Button(activity).apply {
            text = if (Locale.getDefault().language == "ar") "العودة إلى كيرا" else "Return to Kira"
            setTextColor(Color.WHITE)
            setBackgroundColor(Color.parseColor("#3B82F6"))
            setPadding(24, 10, 24, 10)
            setOnClickListener { dialog.dismiss() }
        }

        bar.addView(backBtn)
        bar.addView(fwdBtn)
        bar.addView(reloadBtn)
        bar.addView(titleView)
        bar.addView(returnBtn)

        val container = FrameLayout(activity).apply {
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f)
        }
        sheetWebContainer = container
        (wv.parent as? ViewGroup)?.removeView(wv)
        container.addView(wv, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))

        root.addView(bar, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        root.addView(container)

        dialog.setContentView(root)
        dialog.window?.apply {
            setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
            setGravity(Gravity.BOTTOM)
            val height = (activity.resources.displayMetrics.heightPixels * 0.85f).toInt()
            setLayout(ViewGroup.LayoutParams.MATCH_PARENT, height)
        }
        dialog.setOnDismissListener {
            sheetDialog = null
            sheetWebContainer = null
            sheetTitleView = null
            webView?.let { active -> parkIfDetachedOnMain(active) }
            val cur = _session.value
            if (cur != null) {
                _session.value = cur.copy(
                    sheetOpen = false,
                    userHasControl = false,
                    status = BrowserAgentStatus.BROWSING,
                )
            }
        }
        sheetDialog = dialog
        dialog.show()
    }

    private fun dismissDialogOnMain(rePark: Boolean) {
        val dialog = sheetDialog
        sheetDialog = null
        sheetWebContainer = null
        sheetTitleView = null
        if (dialog?.isShowing == true) {
            dialog.setOnDismissListener(null)
            dialog.dismiss()
        }
        if (rePark) {
            webView?.let { parkIfDetachedOnMain(it) }
        }
    }

    override suspend fun exportSessionForSync(domainOverride: String?): Outcome<ExportedBrowserSession> {
        val current = _session.value
        if (current?.incognito == true || currentIncognito) {
            return Outcome.Failure(KiraError.Policy("Cannot export incognito browser session"))
        }
        val targetDomain = domainOverride?.trim()?.trimStart('.')?.lowercase()?.takeIf { it.isNotEmpty() }
            ?: current?.domain?.takeIf { it.isNotBlank() }
            ?: return Outcome.Failure(KiraError.InvalidRequest("No active browser domain to export"))
        val currentUrlMatchesDomain = current?.url?.takeIf { raw ->
            if (!raw.startsWith("https://", ignoreCase = true)) return@takeIf false
            val host = runCatching { android.net.Uri.parse(raw).host?.lowercase() }.getOrNull().orEmpty()
            host == targetDomain || host.endsWith(".$targetDomain")
        }
        val targetUrl = currentUrlMatchesDomain ?: "https://$targetDomain/"
        when (val chk = BrowserUrlGuard.validate(targetUrl)) {
            is BrowserUrlCheck.Blocked -> return Outcome.Failure(KiraError.Policy(chk.reason))
            is BrowserUrlCheck.Allowed -> Unit
        }
        val rootDomain = registrableDomain(targetDomain)
        val relatedDomains = buildList {
            if (rootDomain == "x.com" || rootDomain == "twitter.com") {
                add("x.com")
                add("twitter.com")
            } else {
                add(rootDomain)
            }
            if (targetDomain !in this) add(targetDomain)
        }
        val cookies = runOnMain {
            val cm = CookieManager.getInstance()
            cm.flush()
            val out = mutableListOf<ExportedBrowserCookie>()
            val seen = mutableSetOf<String>()
            for (dom in relatedDomains) {
                val urlForDom = if (dom == targetDomain) targetUrl else "https://$dom/"
                val header = cm.getCookie(urlForDom).orEmpty()
                val cookieDomain = if (dom == rootDomain || dom == "x.com" || dom == "twitter.com") ".$dom" else dom
                header.split(';')
                    .map { it.trim() }
                    .filter { '=' in it }
                    .forEach { pair ->
                        val idx = pair.indexOf('=')
                        val name = pair.substring(0, idx).trim()
                        val value = pair.substring(idx + 1).trim()
                        if (name.isNotEmpty() && seen.add("$cookieDomain:$name")) {
                            val likelyHttpOnly = name == "auth_token" ||
                                name == "kdt" ||
                                name == "sessionid" ||
                                name == "session" ||
                                name.startsWith("__Host-") ||
                                name.startsWith("__Secure-")
                            out += ExportedBrowserCookie(
                                name = name,
                                value = value,
                                domain = cookieDomain,
                                path = "/",
                                secure = true,
                                httpOnly = likelyHttpOnly,
                            )
                        }
                    }
            }
            out
        }
        val storageRaw = if (current?.domain?.equals(targetDomain, ignoreCase = true) == true) {
            evaluateJs(
                """
                (function(){
                  var out = {};
                  try {
                    var total = 0;
                    for (var i = 0; i < window.localStorage.length && i < 64; i++) {
                      var k = window.localStorage.key(i);
                      if (!k) continue;
                      var v = window.localStorage.getItem(k);
                      if (v == null) continue;
                      if (total + k.length + v.length > 65536) break;
                      out[k] = v;
                      total += k.length + v.length;
                    }
                  } catch (_e) {}
                  return JSON.stringify(out);
                })()
                """.trimIndent(),
            )
        } else {
            null
        }
        val storageMap = storageRaw?.let { raw ->
            runCatching {
                (json.parseToJsonElement(raw) as? JsonObject)?.entries
                    ?.mapNotNull { (k, v) -> v.jsonPrimitive.contentOrNull?.let { k to it } }
                    ?.toMap()
            }.getOrNull()
        }.orEmpty()
        return Outcome.Success(
            ExportedBrowserSession(
                url = targetUrl,
                domain = targetDomain,
                cookies = cookies,
                localStorage = storageMap,
            ),
        )
    }

    private fun destroyWebViewOnMain() {
        val wv = webView ?: return
        webView = null
        if (currentIncognito) {
            wv.clearCache(true)
            wv.clearHistory()
            wv.clearFormData()
            CookieManager.getInstance().setAcceptCookie(true)
        }
        (wv.parent as? ViewGroup)?.removeView(wv)
        (parkedHost?.parent as? ViewGroup)?.removeView(parkedHost)
        parkedHost = null
        webViewContextWrapper?.baseContext = appContext.applicationContext
        webViewContextWrapper = null
        wv.stopLoading()
        wv.loadUrl("about:blank")
        wv.destroy()
    }

    private suspend fun evaluateJs(script: String): String? = withTimeoutOrNull(EVAL_TIMEOUT_MILLIS) {
        suspendCancellableCoroutine { cont ->
            mainHandler.post {
                val wv = webView
                if (wv == null) {
                    if (cont.isActive) cont.resume(null)
                    return@post
                }
                wv.evaluateJavascript(script) { raw ->
                    val decoded = decodeAndroidJsResult(raw)
                    if (cont.isActive) cont.resume(decoded)
                }
            }
        }
    }

    private fun decodeAndroidJsResult(raw: String?): String? {
        if (raw == null || raw == "null") return null
        return if (raw.startsWith("\"") && raw.endsWith("\"")) {
            runCatching { json.decodeFromString<String>(raw) }.getOrNull()
        } else {
            raw
        }
    }

    private suspend fun <T> runOnMain(block: () -> T): T = suspendCancellableCoroutine { cont ->
        if (Looper.myLooper() == Looper.getMainLooper()) {
            cont.resume(block())
        } else {
            mainHandler.post {
                if (cont.isActive) cont.resume(block())
            }
        }
    }

    private fun nextSnapshotId(): String = seqLock.withLock {
        snapSeq += 1L
        "snap-$snapSeq"
    }

    private fun registrableDomain(host: String): String {
        val clean = host.trim().trimStart('.').lowercase()
        val parts = clean.split('.').filter { it.isNotEmpty() }
        if (parts.size <= 2) return clean
        val last = parts[parts.size - 1]
        val secondLast = parts[parts.size - 2]
        val multiPartTld = secondLast in setOf("co", "com", "org", "net", "gov", "edu", "ac") &&
            last in setOf("uk", "au", "jp", "nz", "br", "eg", "in", "za")
        return if (multiPartTld && parts.size >= 3) {
            "${parts[parts.size - 3]}.$secondLast.$last"
        } else {
            "$secondLast.$last"
        }
    }

    private companion object {
        const val NAV_TIMEOUT_MILLIS = 25_000L
        const val EVAL_TIMEOUT_MILLIS = 10_000L
        const val POST_ACTION_SETTLE_MS = 350L
        const val IDLE_HIBERNATE_MS = 150_000L
    }
}

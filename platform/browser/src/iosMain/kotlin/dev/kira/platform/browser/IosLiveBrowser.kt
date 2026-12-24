package dev.kira.platform.browser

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
import kotlin.coroutines.resume
import kotlin.io.encoding.Base64
import kotlin.io.encoding.ExperimentalEncodingApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put

private class NativeIosBrowserBridge(
    val execute: (
        requestId: String,
        commandJson: String,
        onComplete: (String?, String?) -> Unit,
    ) -> Unit,
    val registerEventSink: (onEvent: (String) -> Unit) -> Unit,
)

private val bridgeLock = SimpleLock()
private var registeredBridge: NativeIosBrowserBridge? = null
private var reqSeq = 0L
private var snapSeq = 0L
private val eventListeners = mutableListOf<(String) -> Unit>()
private var eventSinkAttached = false

/**
 * Registers the native Swift `WKWebView` live browser bridge from `KiraIOSApp.init()`.
 * Uses only `String` and `String?` across the Kotlin/Native ObjC boundary.
 */
fun installNativeLiveBrowserBridge(
    execute: (
        requestId: String,
        commandJson: String,
        onComplete: (String?, String?) -> Unit,
    ) -> Unit,
    registerEventSink: (onEvent: (String) -> Unit) -> Unit,
) {
    bridgeLock.withLock {
        registeredBridge = NativeIosBrowserBridge(execute, registerEventSink)
        eventSinkAttached = false
        attachSinkLocked()
    }
}

private fun attachSinkLocked() {
    val bridge = registeredBridge ?: return
    if (eventSinkAttached) return
    eventSinkAttached = true
    bridge.registerEventSink { eventJson ->
        val listeners = bridgeLock.withLock { eventListeners.toList() }
        listeners.forEach { listener -> runCatching { listener(eventJson) } }
    }
}

/**
 * iOS Tier 1 on-device live browser backed by Swift `WKWebView` + `UISheetPresentationController`.
 */
class IosLiveBrowser : BrowserSessionPort, AutoCloseable {
    private val json = Json { ignoreUnknownKeys = true }
    private val _session = MutableStateFlow<BrowserSessionState?>(null)
    override val session: StateFlow<BrowserSessionState?> = _session.asStateFlow()
    private val eventListener: (String) -> Unit = ::handleNativeEvent

    override val supported: Boolean
        get() = bridgeLock.withLock { registeredBridge != null }

    init {
        bridgeLock.withLock {
            eventListeners += eventListener
            attachSinkLocked()
        }
    }

    override fun close() {
        bridgeLock.withLock {
            eventListeners.remove(eventListener)
        }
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
        val snapId = nextSnapshotId()
        val cmd = buildJsonObject {
            put("op", "open")
            put("url", checked.normalizedUrl)
            put("incognito", incognito)
            put("snapshotScript", BrowserJsScripts.snapshotScript(snapId))
        }.toString()

        val raw = when (val res = callBridge(cmd, timeoutMillis = NAV_TIMEOUT_MILLIS)) {
            is Outcome.Failure -> {
                updateErrorState(res.error.detail ?: res.error.messageKey)
                return res
            }
            is Outcome.Success -> res.value
        }
        return parseSnapshotOutcome(raw, incognito)
    }

    override suspend fun snapshot(maxElements: Int): Outcome<BrowserPageSnapshot> =
        snapshot(BrowserSnapshotOptions(maxElements = maxElements))

    override suspend fun snapshot(options: BrowserSnapshotOptions): Outcome<BrowserPageSnapshot> {
        val current = _session.value
            ?: return Outcome.Failure(KiraError.InvalidRequest("No live browser page is open"))
        val snapId = nextSnapshotId()
        val cmd = buildJsonObject {
            put("op", "eval")
            put("script", BrowserJsScripts.snapshotScript(snapId, options))
        }.toString()
        val raw = when (val res = callBridge(cmd, timeoutMillis = EVAL_TIMEOUT_MILLIS)) {
            is Outcome.Failure -> return res
            is Outcome.Success -> res.value
        }
        return parseSnapshotOutcome(raw, current.incognito)
    }

    override suspend fun act(action: BrowserAction): Outcome<BrowserPageSnapshot> {
        val current = _session.value
            ?: return Outcome.Failure(KiraError.InvalidRequest("No live browser page is open"))
        _session.value = current.copy(status = BrowserAgentStatus.BROWSING)
        if (action is BrowserAction.Wait) {
            delay(action.millis.coerceIn(100, 5_000).toLong())
            return snapshot()
        }
        val cmd = buildJsonObject {
            put("op", "eval")
            put("script", BrowserJsScripts.actionScript(action))
        }.toString()
        val raw = when (val res = callBridge(cmd, timeoutMillis = EVAL_TIMEOUT_MILLIS)) {
            is Outcome.Failure -> return res
            is Outcome.Success -> res.value
        }
        val actionResult = BrowserJsScripts.parseActionResultJson(raw)
        if (!actionResult.ok) {
            return Outcome.Failure(KiraError.InvalidRequest(actionResult.error ?: "browser action failed"))
        }
        if (action !is BrowserAction.Scroll && action !is BrowserAction.Focus) {
            delay(POST_ACTION_SETTLE_MS)
        }
        return snapshot()
    }

    override suspend fun hibernateIfIdle(idleMillis: Long, force: Boolean) {
        val current = _session.value ?: return
        if (current.userHasControl || current.sheetOpen) return
        fireAndForget(
            buildJsonObject {
                put("op", "hibernate")
                put("idleMillis", idleMillis)
                put("force", force)
            }.toString(),
        )
    }

    @OptIn(ExperimentalEncodingApi::class)
    override suspend fun screenshot(highlightRef: String?): Outcome<BrowserScreenshot> {
        val cmd = buildJsonObject {
            put("op", "screenshot")
            highlightRef?.let { put("highlightRef", it) }
        }.toString()
        val raw = when (val res = callBridge(cmd, timeoutMillis = EVAL_TIMEOUT_MILLIS)) {
            is Outcome.Failure -> return res
            is Outcome.Success -> res.value
        }
        val obj = runCatching { json.parseToJsonElement(raw).jsonObject }.getOrNull()
            ?: return Outcome.Failure(KiraError.Storage("Invalid screenshot payload"))
        val b64 = obj["pngBase64"]?.jsonPrimitive?.contentOrNull.orEmpty()
        if (b64.isEmpty()) return Outcome.Failure(KiraError.Storage("Empty screenshot payload"))
        val bytes = runCatching { Base64.decode(b64) }.getOrNull()
            ?: return Outcome.Failure(KiraError.Storage("Failed to decode screenshot"))
        val width = obj["width"]?.jsonPrimitive?.intOrNull ?: 0
        val height = obj["height"]?.jsonPrimitive?.intOrNull ?: 0
        return Outcome.Success(BrowserScreenshot(mimeType = "image/png", bytes = bytes, width = width, height = height))
    }

    override suspend fun navigateBack(): Outcome<BrowserPageSnapshot> {
        val current = _session.value
            ?: return Outcome.Failure(KiraError.InvalidRequest("No live browser page is open"))
        val snapId = nextSnapshotId()
        val cmd = buildJsonObject {
            put("op", "navigate_back")
            put("snapshotScript", BrowserJsScripts.snapshotScript(snapId))
        }.toString()
        val raw = when (val res = callBridge(cmd, timeoutMillis = NAV_TIMEOUT_MILLIS)) {
            is Outcome.Failure -> return res
            is Outcome.Success -> res.value
        }
        return parseSnapshotOutcome(raw, current.incognito)
    }

    override suspend fun close() {
        _session.value = null
        val cmd = buildJsonObject { put("op", "close") }.toString()
        callBridge(cmd, timeoutMillis = 5_000L)
    }

    override fun presentInteractive(userTakeControl: Boolean) {
        val current = _session.value ?: return
        fireAndForget(
            buildJsonObject {
                put("op", "present")
                put("userTakeControl", userTakeControl)
                if (current.url.isNotBlank()) put("url", current.url)
            }.toString(),
        )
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
        fireAndForget(buildJsonObject { put("op", "dismiss") }.toString())
    }

    override fun setUserControl(active: Boolean) {
        val current = _session.value ?: return
        val effective = active && current.sheetOpen
        _session.value = current.copy(
            userHasControl = effective,
            status = if (effective) BrowserAgentStatus.USER_CONTROL else BrowserAgentStatus.BROWSING,
        )
        fireAndForget(
            buildJsonObject {
                put("op", "set_user_control")
                put("active", effective)
            }.toString(),
        )
    }

    override suspend fun exportSessionForSync(domainOverride: String?): Outcome<ExportedBrowserSession> {
        if (_session.value?.incognito == true) {
            return Outcome.Failure(KiraError.Policy("Cannot export incognito browser session"))
        }
        val cmd = buildJsonObject {
            put("op", "export_session")
            domainOverride?.trim()?.takeIf { it.isNotEmpty() }?.let { put("domain", it) }
        }.toString()
        val raw = when (val res = callBridge(cmd, timeoutMillis = EVAL_TIMEOUT_MILLIS)) {
            is Outcome.Failure -> return res
            is Outcome.Success -> res.value
        }
        val obj = runCatching { json.parseToJsonElement(raw).jsonObject }.getOrNull()
            ?: return Outcome.Failure(KiraError.Storage("Invalid exported browser session payload"))
        val url = obj["url"]?.jsonPrimitive?.contentOrNull.orEmpty()
        val domain = obj["domain"]?.jsonPrimitive?.contentOrNull.orEmpty()
        if (domain.isBlank()) {
            return Outcome.Failure(KiraError.InvalidRequest("No active browser domain to export"))
        }
        val cookies = obj["cookies"]?.jsonArray.orEmpty().mapNotNull { el ->
            val c = el as? kotlinx.serialization.json.JsonObject ?: return@mapNotNull null
            val name = c["name"]?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() } ?: return@mapNotNull null
            val value = c["value"]?.jsonPrimitive?.contentOrNull ?: ""
            ExportedBrowserCookie(
                name = name,
                value = value,
                domain = c["domain"]?.jsonPrimitive?.contentOrNull ?: domain,
                path = c["path"]?.jsonPrimitive?.contentOrNull ?: "/",
                secure = c["secure"]?.jsonPrimitive?.booleanOrNull ?: true,
                httpOnly = c["httpOnly"]?.jsonPrimitive?.booleanOrNull ?: false,
                sameSite = c["sameSite"]?.jsonPrimitive?.contentOrNull,
                expires = c["expires"]?.jsonPrimitive?.doubleOrNull,
            )
        }
        val storage = (obj["localStorage"] as? kotlinx.serialization.json.JsonObject)?.entries
            ?.mapNotNull { (k, v) -> v.jsonPrimitive.contentOrNull?.let { k to it } }
            ?.toMap()
            .orEmpty()
        return Outcome.Success(
            ExportedBrowserSession(
                url = url.ifBlank { "https://$domain/" },
                domain = domain,
                cookies = cookies,
                localStorage = storage,
            ),
        )
    }

    override suspend fun clearPersistentSessionData(): Outcome<Unit> {
        val cmd = buildJsonObject { put("op", "clear_data") }.toString()
        return when (val res = callBridge(cmd, timeoutMillis = 10_000L)) {
            is Outcome.Failure -> res
            is Outcome.Success -> Outcome.Success(Unit)
        }
    }

    private fun parseSnapshotOutcome(rawJson: String, incognito: Boolean): Outcome<BrowserPageSnapshot> {
        val snap = BrowserJsScripts.parseSnapshotJson(rawJson)
            ?.copy(target = BrowserTarget.PHONE.wire, sessionHealth = "healthy")
            ?: return Outcome.Failure(KiraError.Storage("Failed to parse browser snapshot"))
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
            incognito = incognito,
            lastStepLabel = snap.title.take(60),
        )
        return Outcome.Success(snap)
    }

    private fun updateErrorState(reason: String) {
        val prev = _session.value ?: return
        _session.value = prev.copy(
            loading = false,
            status = BrowserAgentStatus.ERROR,
            lastStepLabel = reason.take(80),
        )
    }

    private fun handleNativeEvent(eventJson: String) {
        val obj = runCatching { json.parseToJsonElement(eventJson).jsonObject }.getOrNull() ?: return
        when (obj["event"]?.jsonPrimitive?.contentOrNull) {
            "user_returned" -> {
                val cur = _session.value ?: return
                val url = obj["url"]?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() } ?: cur.url
                val domain = obj["domain"]?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() } ?: cur.domain
                val title = obj["title"]?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() } ?: cur.title
                _session.value = cur.copy(
                    url = url,
                    domain = domain,
                    title = title,
                    sheetOpen = false,
                    userHasControl = false,
                    loading = false,
                    status = BrowserAgentStatus.BROWSING,
                )
            }
            "state" -> {
                val cur = _session.value ?: return
                val url = obj["url"]?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() } ?: cur.url
                val domain = obj["domain"]?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() } ?: cur.domain
                val title = obj["title"]?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() } ?: cur.title
                val loading = obj["loading"]?.jsonPrimitive?.booleanOrNull ?: cur.loading
                val userControl = obj["userHasControl"]?.jsonPrimitive?.booleanOrNull ?: cur.userHasControl
                val sheetOpen = obj["sheetOpen"]?.jsonPrimitive?.booleanOrNull ?: cur.sheetOpen
                _session.value = cur.copy(
                    url = url,
                    domain = domain,
                    title = title,
                    loading = loading,
                    userHasControl = userControl,
                    sheetOpen = sheetOpen,
                    status = when {
                        userControl -> BrowserAgentStatus.USER_CONTROL
                        loading -> BrowserAgentStatus.LOADING
                        else -> BrowserAgentStatus.BROWSING
                    },
                )
            }
            "closed" -> _session.value = null
        }
    }

    private fun fireAndForget(commandJson: String) {
        val bridge = bridgeLock.withLock { registeredBridge } ?: return
        val id = nextRequestId()
        runCatching { bridge.execute(id, commandJson) { _, _ -> } }
    }

    private suspend fun callBridge(commandJson: String, timeoutMillis: Long): Outcome<String> {
        val bridge = bridgeLock.withLock { registeredBridge }
            ?: return Outcome.Failure(KiraError.Policy("Native iOS live browser bridge is not installed"))
        val id = nextRequestId()
        val result = withTimeoutOrNull(timeoutMillis) {
            suspendCancellableCoroutine<Outcome<String>> { cont ->
                val doneLock = SimpleLock()
                var settled = false
                bridge.execute(id, commandJson) { resultJson, err ->
                    val shouldResume = doneLock.withLock {
                        if (settled) false else {
                            settled = true
                            true
                        }
                    }
                    if (!shouldResume || !cont.isActive) return@execute
                    if (err != null) {
                        cont.resume(Outcome.Failure(KiraError.Network(err.ifBlank { "iOS browser bridge error" })))
                    } else {
                        cont.resume(Outcome.Success(resultJson.orEmpty()))
                    }
                }
            }
        }
        return result ?: Outcome.Failure(KiraError.Network("Live browser operation timed out"))
    }

    private fun nextRequestId(): String = bridgeLock.withLock {
        reqSeq += 1L
        "ios-browser-$reqSeq"
    }

    private fun nextSnapshotId(): String = bridgeLock.withLock {
        snapSeq += 1L
        "snap-$snapSeq"
    }

    private companion object {
        const val NAV_TIMEOUT_MILLIS = 25_000L
        const val EVAL_TIMEOUT_MILLIS = 10_000L
        const val POST_ACTION_SETTLE_MS = 350L
    }
}

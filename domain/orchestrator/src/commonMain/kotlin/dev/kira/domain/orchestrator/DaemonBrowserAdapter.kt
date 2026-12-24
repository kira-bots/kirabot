package dev.kira.domain.orchestrator

import dev.kira.core.model.KiraError
import dev.kira.core.model.Outcome
import dev.kira.domain.tools.daemon.DaemonBridgePort
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.decodeFromJsonElement
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put
import kotlin.io.encoding.Base64

@Serializable
data class RemotePasskeyHint(
    val detected: Boolean = true,
    val reason: String = "",
    val bleProximityNotice: Boolean = true,
    val suggestTier1Phone: Boolean = true,
)

data class RemoteTakeoverFrame(
    val active: Boolean,
    val jpegBytes: ByteArray?,
    val frameSessionId: Long?,
    val width: Int,
    val height: Int,
    val url: String,
    val title: String,
    val passwordFocused: Boolean,
    val passkeyHint: RemotePasskeyHint? = null,
)

data class PendingBrowserHitl(
    val summary: String,
    val matchedRule: String,
    val annotatedJpegBytes: ByteArray?,
    val action: BrowserAction,
)

/** Control plane for the live interactive mobile takeover canvas backed by `kira-cdp`. */
interface RemoteBrowserTakeoverPort {
    val pendingHitl: StateFlow<PendingBrowserHitl?>

    suspend fun startTakeover(quality: Int = 55, maxWidth: Int = 640, mobile: Boolean = true): Outcome<RemoteTakeoverFrame>

    suspend fun stopTakeover(): Outcome<Unit>

    suspend fun pollTakeoverFrame(ackSessionId: Long? = null): Outcome<RemoteTakeoverFrame>

    suspend fun sendTap(cssX: Double, cssY: Double): Outcome<Boolean>

    suspend fun sendScroll(cssX: Double, cssY: Double, deltaX: Double, deltaY: Double): Outcome<Unit>

    suspend fun sendInsertText(text: String): Outcome<Unit>

    suspend fun sendKey(key: String): Outcome<Unit>

    suspend fun setViewportMode(mobile: Boolean): Outcome<Pair<Int, Int>>

    suspend fun actWithHitlApproval(action: BrowserAction): Outcome<BrowserPageSnapshot>
}

/**
 * Tier 2 authenticated server browser adapter delegating all `browser.*` operations to a paired
 * `kira-daemon` (`kira-cdp` crate) over [DaemonBridgePort].
 *
 * Enforces LLM blindness whenever [BrowserSessionState.userHasControl] is active so screenshots,
 * DOM snapshots, and model actions cannot observe user credentials, 2FA codes, or CAPTCHAs.
 */
class DaemonBrowserAdapter(
    private val daemonBridge: DaemonBridgePort,
    private val daemonIdProvider: () -> String?,
    private val spaceIdProvider: () -> String = { "default" },
    private val profileIdProvider: () -> String = { "default" },
    private val json: Json = Json { ignoreUnknownKeys = true },
) : BrowserSessionPort, RemoteBrowserTakeoverPort {

    private val _session = MutableStateFlow<BrowserSessionState?>(null)
    override val session: StateFlow<BrowserSessionState?> = _session.asStateFlow()

    private val _pendingHitl = MutableStateFlow<PendingBrowserHitl?>(null)
    override val pendingHitl: StateFlow<PendingBrowserHitl?> = _pendingHitl.asStateFlow()

    override val supported: Boolean
        get() = daemonBridge.supported && !daemonIdProvider().isNullOrBlank()

    override suspend fun open(
        url: String,
        incognito: Boolean,
        target: BrowserTarget,
    ): Outcome<BrowserPageSnapshot> {
        val daemonId = resolveDaemonId(preferActiveSession = false) ?: return noDaemonFailure()
        val effectiveProfile = if (incognito) "incognito" else profileIdProvider()
        updateState(
            url = url,
            title = "",
            loading = true,
            status = BrowserAgentStatus.LOADING,
            incognito = incognito,
            daemonId = daemonId,
            lastStepLabel = "Opening $url",
        )
        val params = baseParams(effectiveProfile) {
            put("url", url)
            put("incognito", incognito)
        }
        return when (val res = daemonBridge.callRpc(daemonId, "browser.open", params)) {
            is Outcome.Failure -> {
                markError(res.error.detail ?: res.error.messageKey)
                res
            }
            is Outcome.Success -> parseSnapshotOutcome(res.value, daemonId, incognito)
        }
    }

    override suspend fun snapshot(maxElements: Int): Outcome<BrowserPageSnapshot> =
        snapshot(BrowserSnapshotOptions(maxElements = maxElements))

    override suspend fun snapshot(options: BrowserSnapshotOptions): Outcome<BrowserPageSnapshot> {
        if (isHumanTakeoverActive()) return llmBlindFailure()
        val daemonId = resolveDaemonId() ?: return noDaemonFailure()
        val maxEls = options.maxElements.coerceIn(1, 100)
        val effectiveOffset = options.batch?.let { ((it.coerceAtLeast(1) - 1) * maxEls) } ?: options.offset.coerceAtLeast(0)
        val params = baseParams {
            put("maxElements", maxEls)
            if (effectiveOffset > 0) put("offset", effectiveOffset)
            options.batch?.let { put("batch", it.coerceAtLeast(1)) }
            options.query?.takeIf { it.isNotBlank() }?.let { put("query", it) }
            options.selector?.takeIf { it.isNotBlank() }?.let { put("selector", it) }
        }
        return when (val res = daemonBridge.callRpc(daemonId, "browser.snapshot", params)) {
            is Outcome.Failure -> res
            is Outcome.Success -> parseSnapshotOutcome(res.value, daemonId, _session.value?.incognito ?: false)
        }
    }

    override suspend fun act(action: BrowserAction): Outcome<BrowserPageSnapshot> =
        executeAct(action, approved = false)

    override suspend fun actApproved(action: BrowserAction): Outcome<BrowserPageSnapshot> =
        actWithHitlApproval(action)

    override suspend fun actWithHitlApproval(action: BrowserAction): Outcome<BrowserPageSnapshot> {
        _pendingHitl.value = null
        return executeAct(action, approved = true)
    }

    private fun normalizeDaemonRef(ref: String): String {
        val trimmed = ref.trim()
        return if (trimmed.isEmpty() || trimmed.startsWith("@")) trimmed else "@$trimmed"
    }

    private suspend fun executeAct(action: BrowserAction, approved: Boolean): Outcome<BrowserPageSnapshot> {
        if (isHumanTakeoverActive()) return llmBlindFailure()
        val daemonId = resolveDaemonId() ?: return noDaemonFailure()
        val params = baseParams {
            if (approved) put("approved", true)
            when (action) {
                is BrowserAction.Click -> {
                    put("action", "click")
                    put("snapshotId", action.snapshotId)
                    put("ref", normalizeDaemonRef(action.ref))
                }
                is BrowserAction.Type -> {
                    put("action", "type")
                    put("snapshotId", action.snapshotId)
                    put("ref", normalizeDaemonRef(action.ref))
                    put("text", action.text)
                    put("submit", action.submit)
                }
                is BrowserAction.Select -> {
                    put("action", "select")
                    put("snapshotId", action.snapshotId)
                    put("ref", normalizeDaemonRef(action.ref))
                    put("value", action.value)
                }
                is BrowserAction.Scroll -> {
                    put("action", "scroll")
                    put("direction", action.direction)
                    put("pixels", action.pixels)
                }
                is BrowserAction.PressEnter -> {
                    put("action", "press_enter")
                    put("snapshotId", action.snapshotId)
                    put("ref", normalizeDaemonRef(action.ref))
                }
                is BrowserAction.PressKey -> {
                    put("action", "press_key")
                    put("snapshotId", action.snapshotId)
                    put("key", action.key)
                    action.ref?.takeIf { it.isNotBlank() }?.let { put("ref", normalizeDaemonRef(it)) }
                }
                is BrowserAction.Focus -> {
                    put("action", "focus")
                    put("snapshotId", action.snapshotId)
                    put("ref", normalizeDaemonRef(action.ref))
                }
                is BrowserAction.Wait -> {
                    put("action", "wait")
                    put("millis", action.millis)
                }
            }
        }
        return when (val res = daemonBridge.callRpc(daemonId, "browser.act", params)) {
            is Outcome.Failure -> res
            is Outcome.Success -> handleActResponse(res.value, daemonId, action)
        }
    }

    override suspend fun screenshot(highlightRef: String?): Outcome<BrowserScreenshot> {
        if (isHumanTakeoverActive()) return llmBlindFailure()
        val daemonId = resolveDaemonId() ?: return noDaemonFailure()
        val params = baseParams {
            if (!highlightRef.isNullOrBlank()) put("highlightRef", normalizeDaemonRef(highlightRef))
        }
        return when (val res = daemonBridge.callRpc(daemonId, "browser.screenshot", params)) {
            is Outcome.Failure -> res
            is Outcome.Success -> {
                val obj = res.value
                val b64 = obj["base64"]?.jsonPrimitive?.contentOrNull
                    ?: return Outcome.Failure(KiraError.Unknown("browser.screenshot missing base64"))
                val bytes = runCatching { Base64.decode(b64) }.getOrNull()
                    ?: return Outcome.Failure(KiraError.Unknown("browser.screenshot invalid base64"))
                val mime = obj["mimeType"]?.jsonPrimitive?.contentOrNull ?: "image/jpeg"
                val w = obj["width"]?.jsonPrimitive?.intOrNull ?: 1280
                val h = obj["height"]?.jsonPrimitive?.intOrNull ?: 800
                Outcome.Success(BrowserScreenshot(mimeType = mime, bytes = bytes, width = w, height = h))
            }
        }
    }

    override suspend fun navigateBack(): Outcome<BrowserPageSnapshot> {
        if (isHumanTakeoverActive()) return llmBlindFailure()
        val daemonId = resolveDaemonId() ?: return noDaemonFailure()
        return when (val res = daemonBridge.callRpc(daemonId, "browser.back", baseParams())) {
            is Outcome.Failure -> res
            is Outcome.Success -> parseSnapshotOutcome(res.value, daemonId, _session.value?.incognito ?: false)
        }
    }

    override suspend fun close() {
        val daemonId = resolveDaemonId()
        if (daemonId != null) {
            daemonBridge.callRpc(daemonId, "browser.close", baseParams())
        }
        _pendingHitl.value = null
        _session.value = null
    }

    override fun presentInteractive(userTakeControl: Boolean) {
        _session.update { current ->
            (current ?: BrowserSessionState(
                url = "about:blank",
                domain = "",
                title = "",
                target = BrowserTarget.DAEMON,
                daemonId = resolveDaemonId(),
            )).copy(
                sheetOpen = true,
                userHasControl = userTakeControl,
                status = if (userTakeControl) BrowserAgentStatus.USER_CONTROL else current?.status ?: BrowserAgentStatus.BROWSING,
            )
        }
    }

    override fun dismissInteractive() {
        _session.update { it?.copy(sheetOpen = false) }
    }

    override fun setUserControl(active: Boolean) {
        _session.update { current ->
            current?.copy(
                userHasControl = active,
                status = if (active) BrowserAgentStatus.USER_CONTROL else BrowserAgentStatus.BROWSING,
            )
        }
    }

    override suspend fun clearPersistentSessionData(): Outcome<Unit> {
        val daemonId = resolveDaemonId() ?: return noDaemonFailure()
        return when (val res = daemonBridge.callRpc(daemonId, "browser.clear_profile", baseParams())) {
            is Outcome.Failure -> res
            is Outcome.Success -> {
                _pendingHitl.value = null
                _session.value = null
                Outcome.Success(Unit)
            }
        }
    }

    // ---- RemoteBrowserTakeoverPort ----

    override suspend fun startTakeover(quality: Int, maxWidth: Int, mobile: Boolean): Outcome<RemoteTakeoverFrame> {
        val daemonId = resolveDaemonId() ?: return noDaemonFailure()
        val params = baseParams {
            put("quality", quality.coerceIn(45, 65))
            put("maxWidth", maxWidth.coerceIn(540, 720))
            put("mobile", mobile)
        }
        return when (val res = daemonBridge.callRpc(daemonId, "browser.takeover.start", params)) {
            is Outcome.Failure -> {
                // Never leave userHasControl/sheetOpen stuck true if daemon takeover failed to start.
                setUserControl(false)
                dismissInteractive()
                markError(res.error.detail ?: res.error.messageKey)
                res
            }
            is Outcome.Success -> {
                val obj = res.value
                val isActive = obj["active"]?.jsonPrimitive?.booleanOrNull ?: true
                val liveUrl = obj["url"]?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() }
                    ?: _session.value?.url.orEmpty()
                val liveTitle = obj["title"]?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() }
                    ?: _session.value?.title.orEmpty()
                if (liveUrl.isNotBlank()) {
                    adoptExternalSession(daemonId = daemonId, url = liveUrl, title = liveTitle)
                }
                if (isActive) {
                    presentInteractive(userTakeControl = true)
                } else {
                    setUserControl(false)
                    dismissInteractive()
                }
                val frameB64 = obj["frameBase64"]?.jsonPrimitive?.contentOrNull
                val frameBytes = frameB64?.let { runCatching { Base64.decode(it) }.getOrNull() }
                Outcome.Success(
                    RemoteTakeoverFrame(
                        active = isActive,
                        jpegBytes = frameBytes,
                        frameSessionId = obj["sessionId"]?.jsonPrimitive?.longOrNull,
                        width = obj["viewportWidth"]?.jsonPrimitive?.intOrNull ?: if (mobile) 390 else 1280,
                        height = obj["viewportHeight"]?.jsonPrimitive?.intOrNull ?: if (mobile) 844 else 800,
                        url = liveUrl,
                        title = liveTitle,
                        passwordFocused = false,
                        passkeyHint = decodePasskeyHint(obj),
                    ),
                )
            }
        }
    }

    override suspend fun stopTakeover(): Outcome<Unit> {
        // Exit local paused_user_control immediately so the UI can never hang waiting for a slow RPC.
        setUserControl(false)
        dismissInteractive()
        val daemonId = resolveDaemonId() ?: return Outcome.Success(Unit)
        val res = daemonBridge.callRpc(daemonId, "browser.takeover.stop", baseParams())
        return when (res) {
            is Outcome.Failure -> res
            is Outcome.Success -> Outcome.Success(Unit)
        }
    }

    /** Reflects a daemon browser session opened directly by `turn_runner.rs` into local client state. */
    fun adoptExternalSession(daemonId: String, url: String, title: String) {
        updateState(
            url = url,
            title = title,
            loading = false,
            status = _session.value?.status?.takeIf { it == BrowserAgentStatus.USER_CONTROL } ?: BrowserAgentStatus.BROWSING,
            incognito = false,
            daemonId = daemonId,
            lastStepLabel = null,
        )
    }

    /** Clears local daemon session state when the daemon turn executed `browser_close`. */
    fun clearExternalSession() {
        _pendingHitl.value = null
        _session.value = null
    }

    /** Injects exported domain cookies and localStorage into the paired daemon's persistent Chrome profile over E2EE Kira Link. */
    suspend fun syncSession(
        session: ExportedBrowserSession,
        spaceIdOverride: String? = null,
    ): Outcome<BrowserSessionSyncResult> {
        val daemonId = resolveDaemonId() ?: return noDaemonFailure()
        val params = baseParams(spaceOverride = spaceIdOverride) {
            put("url", session.url)
            put("domain", session.domain)
            put(
                "cookies",
                kotlinx.serialization.json.buildJsonArray {
                    session.cookies.forEach { c ->
                        add(
                            buildJsonObject {
                                put("name", c.name)
                                put("value", c.value)
                                put("domain", c.domain)
                                put("path", c.path)
                                put("secure", c.secure)
                                put("httpOnly", c.httpOnly)
                                c.sameSite?.let { put("sameSite", it) }
                                c.expires?.let { put("expires", it) }
                            },
                        )
                    }
                },
            )
            if (session.localStorage.isNotEmpty()) {
                put(
                    "localStorage",
                    buildJsonObject {
                        session.localStorage.forEach { (k, v) -> put(k, v) }
                    },
                )
            }
        }
        return when (val res = daemonBridge.callRpc(daemonId, "browser.sync_session", params)) {
            is Outcome.Failure -> res
            is Outcome.Success -> {
                val obj = res.value
                val diagList = (obj["cookieNamesApplied"] as? kotlinx.serialization.json.JsonArray)
                    .orEmpty()
                    .mapNotNull { el ->
                        runCatching { json.decodeFromJsonElement<SyncedCookieDiagnostic>(el) }.getOrNull()
                    }
                Outcome.Success(
                    BrowserSessionSyncResult(
                        synced = obj["synced"]?.jsonPrimitive?.booleanOrNull ?: true,
                        domain = obj["domain"]?.jsonPrimitive?.contentOrNull ?: session.domain,
                        cookiesApplied = obj["cookiesApplied"]?.jsonPrimitive?.intOrNull ?: 0,
                        localStorageApplied = obj["localStorageApplied"]?.jsonPrimitive?.intOrNull ?: 0,
                        verifiedInCdpJar = obj["verifiedInCdpJar"]?.jsonPrimitive?.intOrNull ?: diagList.size,
                        hasAuthCookies = obj["hasAuthCookies"]?.jsonPrimitive?.booleanOrNull ?: false,
                        cookieNamesApplied = diagList,
                    ),
                )
            }
        }
    }

    override suspend fun pollTakeoverFrame(ackSessionId: Long?): Outcome<RemoteTakeoverFrame> {
        val daemonId = resolveDaemonId() ?: return noDaemonFailure()
        val params = baseParams {
            if (ackSessionId != null) put("ackSessionId", ackSessionId)
        }
        return when (val res = daemonBridge.callRpc(daemonId, "browser.takeover.frame", params)) {
            is Outcome.Failure -> res
            is Outcome.Success -> {
                val obj = res.value
                val frameB64 = obj["frameBase64"]?.jsonPrimitive?.contentOrNull
                val bytes = frameB64?.let { runCatching { Base64.decode(it) }.getOrNull() }
                Outcome.Success(
                    RemoteTakeoverFrame(
                        active = obj["active"]?.jsonPrimitive?.booleanOrNull ?: false,
                        jpegBytes = bytes,
                        frameSessionId = obj["sessionId"]?.jsonPrimitive?.longOrNull,
                        width = obj["width"]?.jsonPrimitive?.intOrNull ?: 390,
                        height = obj["height"]?.jsonPrimitive?.intOrNull ?: 844,
                        url = obj["url"]?.jsonPrimitive?.contentOrNull ?: _session.value?.url.orEmpty(),
                        title = obj["title"]?.jsonPrimitive?.contentOrNull ?: _session.value?.title.orEmpty(),
                        passwordFocused = obj["passwordFocused"]?.jsonPrimitive?.booleanOrNull ?: false,
                        passkeyHint = decodePasskeyHint(obj),
                    ),
                )
            }
        }
    }

    override suspend fun sendTap(cssX: Double, cssY: Double): Outcome<Boolean> {
        val daemonId = resolveDaemonId() ?: return noDaemonFailure()
        val params = baseParams {
            put("kind", "tap")
            put("x", cssX)
            put("y", cssY)
        }
        return when (val res = daemonBridge.callRpc(daemonId, "browser.takeover.input", params)) {
            is Outcome.Failure -> res
            is Outcome.Success -> Outcome.Success(
                res.value["passwordFocused"]?.jsonPrimitive?.booleanOrNull ?: false,
            )
        }
    }

    override suspend fun sendScroll(
        cssX: Double,
        cssY: Double,
        deltaX: Double,
        deltaY: Double,
    ): Outcome<Unit> {
        val daemonId = resolveDaemonId() ?: return noDaemonFailure()
        val params = baseParams {
            put("kind", "scroll")
            put("x", cssX)
            put("y", cssY)
            put("deltaX", deltaX)
            put("deltaY", deltaY)
        }
        return when (val res = daemonBridge.callRpc(daemonId, "browser.takeover.input", params)) {
            is Outcome.Failure -> res
            is Outcome.Success -> Outcome.Success(Unit)
        }
    }

    override suspend fun sendInsertText(text: String): Outcome<Unit> {
        val daemonId = resolveDaemonId() ?: return noDaemonFailure()
        val params = baseParams {
            put("kind", "insert_text")
            put("text", text)
        }
        return when (val res = daemonBridge.callRpc(daemonId, "browser.takeover.input", params)) {
            is Outcome.Failure -> res
            is Outcome.Success -> Outcome.Success(Unit)
        }
    }

    override suspend fun sendKey(key: String): Outcome<Unit> {
        val daemonId = resolveDaemonId() ?: return noDaemonFailure()
        val params = baseParams {
            put("kind", "key")
            put("key", key)
        }
        return when (val res = daemonBridge.callRpc(daemonId, "browser.takeover.input", params)) {
            is Outcome.Failure -> res
            is Outcome.Success -> Outcome.Success(Unit)
        }
    }

    override suspend fun setViewportMode(mobile: Boolean): Outcome<Pair<Int, Int>> {
        val daemonId = resolveDaemonId() ?: return noDaemonFailure()
        val params = baseParams {
            put("mobile", mobile)
        }
        return when (val res = daemonBridge.callRpc(daemonId, "browser.takeover.viewport", params)) {
            is Outcome.Failure -> res
            is Outcome.Success -> {
                val w = res.value["width"]?.jsonPrimitive?.intOrNull ?: if (mobile) 390 else 1280
                val h = res.value["height"]?.jsonPrimitive?.intOrNull ?: if (mobile) 844 else 800
                Outcome.Success(w to h)
            }
        }
    }

    // ---- Internal helpers ----

    private fun handleActResponse(
        obj: JsonObject,
        daemonId: String,
        action: BrowserAction,
    ): Outcome<BrowserPageSnapshot> {
        val status = obj["status"]?.jsonPrimitive?.contentOrNull ?: "ok"
        return when (status) {
            "require_hitl" -> {
                val summary = obj["summary"]?.jsonPrimitive?.contentOrNull ?: "Confirm irreversible browser action"
                val rule = obj["matchedRule"]?.jsonPrimitive?.contentOrNull ?: "hitl_guard"
                val imgBytes = obj["annotatedScreenshotBase64"]?.jsonPrimitive?.contentOrNull
                    ?.let { runCatching { Base64.decode(it) }.getOrNull() }
                _pendingHitl.value = PendingBrowserHitl(
                    summary = summary,
                    matchedRule = rule,
                    annotatedJpegBytes = imgBytes,
                    action = action,
                )
                _session.update {
                    it?.copy(
                        status = BrowserAgentStatus.WAITING_APPROVAL,
                        lastStepLabel = summary,
                    )
                }
                Outcome.Failure(KiraError.Permission("HITL_REQUIRED: $summary"))
            }
            "require_takeover" -> {
                val reason = obj["reason"]?.jsonPrimitive?.contentOrNull ?: "human_takeover"
                val detail = obj["detail"]?.jsonPrimitive?.contentOrNull
                    ?: "Human interactive takeover required"
                presentInteractive(userTakeControl = true)
                _session.update { it?.copy(lastStepLabel = detail) }
                Outcome.Failure(KiraError.Permission("HUMAN_TAKEOVER_REQUIRED($reason): $detail"))
            }
            else -> parseSnapshotOutcome(obj, daemonId, _session.value?.incognito ?: false)
        }
    }

    private fun parseSnapshotOutcome(
        obj: JsonObject,
        daemonId: String,
        incognito: Boolean,
    ): Outcome<BrowserPageSnapshot> {
        val snapEl = obj["snapshot"] ?: obj
        val snapshot = runCatching {
            json.decodeFromJsonElement<BrowserPageSnapshot>(snapEl)
        }.getOrElse { err ->
            markError("Invalid snapshot payload: ${err.message}")
            return Outcome.Failure(KiraError.Unknown("Failed to decode browser snapshot: ${err.message}"))
        }.copy(
            target = BrowserTarget.DAEMON.wire,
            sessionHealth = "healthy",
        )
        updateState(
            url = snapshot.url,
            title = snapshot.title,
            loading = false,
            status = BrowserAgentStatus.BROWSING,
            incognito = incognito,
            daemonId = daemonId,
            lastStepLabel = null,
        )
        return Outcome.Success(snapshot)
    }

    private fun decodePasskeyHint(obj: JsonObject): RemotePasskeyHint? {
        val el = obj["passkeyHint"] ?: return null
        if (el !is JsonObject) return null
        return runCatching { json.decodeFromJsonElement<RemotePasskeyHint>(el) }.getOrNull()
    }

    private fun baseParams(
        profileOverride: String? = null,
        spaceOverride: String? = null,
        block: kotlinx.serialization.json.JsonObjectBuilder.() -> Unit = {},
    ): JsonObject = buildJsonObject {
        put("spaceId", spaceOverride?.takeIf { it.isNotBlank() } ?: spaceIdProvider())
        put("profileId", profileOverride ?: profileIdProvider())
        block()
    }

    private fun resolveDaemonId(preferActiveSession: Boolean = true): String? {
        if (!daemonBridge.supported) return null
        if (preferActiveSession) {
            _session.value?.daemonId?.takeIf { it.isNotBlank() }?.let { return it }
        }
        return daemonIdProvider()?.takeIf { it.isNotBlank() }
    }

    private fun isHumanTakeoverActive(): Boolean = _session.value?.userHasControl == true

    private fun noDaemonFailure(): Outcome<Nothing> =
        Outcome.Failure(KiraError.Policy("No paired kira-daemon available for Tier 2 server browser"))

    private fun llmBlindFailure(): Outcome<Nothing> =
        Outcome.Failure(
            KiraError.Policy("Human takeover is active; Kira is paused and blind until you hand back control"),
        )

    private fun updateState(
        url: String,
        title: String,
        loading: Boolean,
        status: BrowserAgentStatus,
        incognito: Boolean,
        daemonId: String,
        lastStepLabel: String?,
    ) {
        val domain = extractDomain(url)
        _session.update { prev ->
            BrowserSessionState(
                url = url,
                domain = domain,
                title = title,
                loading = loading,
                status = status,
                target = BrowserTarget.DAEMON,
                userHasControl = prev?.userHasControl ?: false,
                sheetOpen = prev?.sheetOpen ?: false,
                incognito = incognito,
                lastStepLabel = lastStepLabel,
                daemonId = daemonId,
            )
        }
    }

    private fun markError(message: String) {
        _session.update { prev ->
            prev?.copy(loading = false, status = BrowserAgentStatus.ERROR, lastStepLabel = message)
        }
    }

    private fun extractDomain(url: String): String {
        val noScheme = url.substringAfter("://", "")
        if (noScheme.isEmpty()) return ""
        return noScheme.substringBefore('/').substringBefore('?').substringBefore('#').substringBefore(':')
    }
}

/**
 * Unified router combining Tier 1 on-device browser ([phoneBrowser]) and Tier 2 authenticated
 * daemon browser ([daemonBrowser]) behind a single [BrowserSessionPort].
 *
 * Routing policy:
 * - [BrowserTarget.PHONE]: always uses [phoneBrowser].
 * - [BrowserTarget.DAEMON]: always uses [daemonBrowser].
 * - [BrowserTarget.AUTO]: prefers [daemonBrowser] for persistent sessions when available, falling
 *   back seamlessly to [phoneBrowser] when the daemon is offline/unpaired or when `incognito = true`.
 */
class CompositeBrowserSessionPort(
    private val phoneBrowser: BrowserSessionPort,
    private val daemonBrowser: BrowserSessionPort,
    scope: CoroutineScope? = null,
) : BrowserSessionPort {

    private var activePort: BrowserSessionPort = when {
        daemonBrowser.supported -> daemonBrowser
        phoneBrowser.supported -> phoneBrowser
        else -> BrowserSessionPort.Unsupported
    }

    private val _session = MutableStateFlow<BrowserSessionState?>(null)
    override val session: StateFlow<BrowserSessionState?> = _session.asStateFlow()
    private val _ownerChatId = MutableStateFlow<String?>(null)

    val remoteTakeover: RemoteBrowserTakeoverPort?
        get() = daemonBrowser as? RemoteBrowserTakeoverPort

    init {
        if (scope != null) {
            scope.launch {
                phoneBrowser.session.collect { state ->
                    if (activePort === phoneBrowser) _session.value = state?.copy(ownerChatId = _ownerChatId.value ?: state.ownerChatId)
                }
            }
            scope.launch {
                daemonBrowser.session.collect { state ->
                    if (activePort === daemonBrowser) _session.value = state?.copy(ownerChatId = _ownerChatId.value ?: state.ownerChatId)
                }
            }
        }
    }

    override val supported: Boolean
        get() = phoneBrowser.supported || daemonBrowser.supported

    val activeTarget: BrowserTarget
        get() = when {
            activePort === daemonBrowser -> BrowserTarget.DAEMON
            activePort === phoneBrowser -> BrowserTarget.PHONE
            else -> BrowserTarget.AUTO
        }

    override suspend fun open(
        url: String,
        incognito: Boolean,
        target: BrowserTarget,
    ): Outcome<BrowserPageSnapshot> {
        val chosen = resolvePort(target, incognito)
        if (!chosen.supported) {
            return Outcome.Failure(KiraError.Policy("Requested browser target ${target.wire} is not available"))
        }
        activePort = chosen
        val result = chosen.open(url = url, incognito = incognito, target = target)

        // Seamless AUTO fallback to Tier 1 phone browser if daemon is transiently unreachable or CDP closed.
        if (target == BrowserTarget.AUTO &&
            chosen === daemonBrowser &&
            result is Outcome.Failure &&
            shouldFallbackToPhone(result.error) &&
            phoneBrowser.supported
        ) {
            val daemonErr = result.error.detail?.take(140) ?: result.error.messageKey
            daemonBrowser.setUserControl(false)
            daemonBrowser.dismissInteractive()
            activePort = phoneBrowser
            val fallback = phoneBrowser.open(url = url, incognito = incognito, target = BrowserTarget.PHONE)
            mirrorActiveSession()
            return when (fallback) {
                is Outcome.Success -> Outcome.Success(
                    fallback.value.copy(
                        target = BrowserTarget.PHONE.wire,
                        sessionHealth = "fallback_to_phone",
                        fallbackNote = "Daemon browser was unavailable ($daemonErr); automatically fell back to phone browser.",
                    ),
                )
                is Outcome.Failure -> fallback
            }
        }

        mirrorActiveSession()
        return when (result) {
            is Outcome.Success -> Outcome.Success(
                result.value.copy(
                    target = result.value.target ?: activeTarget.wire,
                    sessionHealth = result.value.sessionHealth ?: "healthy",
                ),
            )
            is Outcome.Failure -> result
        }
    }

    /**
     * 1-tap handoff from Tier 2 server browser to Tier 1 phone browser (e.g., when a Passkey /
     * WebAuthn flow requires Bluetooth proximity or local Face ID / Touch ID).
     */
    suspend fun continueOnPhone(url: String): Outcome<BrowserPageSnapshot> {
        if (!phoneBrowser.supported) {
            return Outcome.Failure(KiraError.Policy("On-device Tier 1 browser is not available on this platform"))
        }
        if (activePort === daemonBrowser) {
            daemonBrowser.dismissInteractive()
            daemonBrowser.setUserControl(false)
        }
        activePort = phoneBrowser
        val result = phoneBrowser.open(url = url, incognito = false, target = BrowserTarget.PHONE)
        phoneBrowser.presentInteractive(userTakeControl = true)
        mirrorActiveSession()
        return result
    }

    override suspend fun snapshot(maxElements: Int): Outcome<BrowserPageSnapshot> {
        val res = activePort.snapshot(maxElements)
        mirrorActiveSession()
        return res
    }

    override suspend fun snapshot(options: BrowserSnapshotOptions): Outcome<BrowserPageSnapshot> {
        val res = activePort.snapshot(options)
        mirrorActiveSession()
        return res
    }

    override suspend fun hibernateIfIdle(idleMillis: Long, force: Boolean) {
        if (phoneBrowser.supported) phoneBrowser.hibernateIfIdle(idleMillis, force)
        if (daemonBrowser.supported) daemonBrowser.hibernateIfIdle(idleMillis, force)
        mirrorActiveSession()
    }

    override suspend fun act(action: BrowserAction): Outcome<BrowserPageSnapshot> {
        val res = activePort.act(action)
        mirrorActiveSession()
        return res
    }

    override suspend fun actApproved(action: BrowserAction): Outcome<BrowserPageSnapshot> {
        val res = activePort.actApproved(action)
        mirrorActiveSession()
        return res
    }

    override suspend fun screenshot(highlightRef: String?): Outcome<BrowserScreenshot> =
        activePort.screenshot(highlightRef)

    override suspend fun navigateBack(): Outcome<BrowserPageSnapshot> {
        val res = activePort.navigateBack()
        mirrorActiveSession()
        return res
    }

    override suspend fun close() {
        _ownerChatId.value = null
        activePort.close()
        mirrorActiveSession()
    }

    override fun setOwnerChatId(chatId: String?) {
        _ownerChatId.value = chatId
        mirrorActiveSession()
    }

    override fun presentInteractive(userTakeControl: Boolean) {
        activePort.presentInteractive(userTakeControl)
        mirrorActiveSession()
    }

    override fun dismissInteractive() {
        activePort.dismissInteractive()
        mirrorActiveSession()
    }

    override fun setUserControl(active: Boolean) {
        activePort.setUserControl(active)
        mirrorActiveSession()
    }

    override suspend fun exportSessionForSync(domainOverride: String?): Outcome<ExportedBrowserSession> =
        phoneBrowser.exportSessionForSync(domainOverride)

    /**
     * Switches the active browser target to [BrowserTarget.DAEMON] when a daemon-offloaded turn
     * opened or interacted with a page directly inside `kira-daemon`.
     */
    fun adoptDaemonSession(daemonId: String, url: String, title: String, ownerChatId: String?) {
        val adapter = daemonBrowser as? DaemonBrowserAdapter ?: return
        activePort = daemonBrowser
        if (!ownerChatId.isNullOrBlank()) _ownerChatId.value = ownerChatId
        adapter.adoptExternalSession(daemonId = daemonId, url = url, title = title)
        mirrorActiveSession()
    }

    /** Clears local daemon browser session state when a daemon-offloaded turn closed Chrome. */
    fun clearDaemonSession() {
        val adapter = daemonBrowser as? DaemonBrowserAdapter ?: return
        adapter.clearExternalSession()
        if (activePort === daemonBrowser) {
            _ownerChatId.value = null
            mirrorActiveSession()
        }
    }

    /** Exports the active domain's cookies + localStorage from the phone browser and injects them into the paired daemon over E2EE Kira Link. */
    suspend fun syncPhoneSessionToDaemon(
        domainOverride: String? = null,
        spaceIdOverride: String? = null,
    ): Outcome<BrowserSessionSyncResult> {
        if (!phoneBrowser.supported) {
            return Outcome.Failure(KiraError.Policy("Phone live browser is not available on this platform"))
        }
        val adapter = daemonBrowser as? DaemonBrowserAdapter
        if (adapter == null || !adapter.supported) {
            return Outcome.Failure(KiraError.ProviderUnavailable("No paired workspace daemon is connected"))
        }
        val exported = when (val exp = phoneBrowser.exportSessionForSync(domainOverride)) {
            is Outcome.Failure -> return exp
            is Outcome.Success -> exp.value
        }
        return adapter.syncSession(exported, spaceIdOverride = spaceIdOverride)
    }

    override suspend fun clearPersistentSessionData(): Outcome<Unit> {
        val results = listOfNotNull(
            if (phoneBrowser.supported) phoneBrowser.clearPersistentSessionData() else null,
            if (daemonBrowser.supported) daemonBrowser.clearPersistentSessionData() else null,
        )
        mirrorActiveSession()
        return results.firstOrNull { it is Outcome.Failure } ?: Outcome.Success(Unit)
    }

    private fun resolvePort(target: BrowserTarget, incognito: Boolean): BrowserSessionPort = when (target) {
        BrowserTarget.PHONE -> phoneBrowser
        BrowserTarget.DAEMON -> daemonBrowser
        BrowserTarget.AUTO -> when {
            incognito && phoneBrowser.supported -> phoneBrowser
            daemonBrowser.supported -> daemonBrowser
            phoneBrowser.supported -> phoneBrowser
            else -> BrowserSessionPort.Unsupported
        }
    }

    private fun shouldFallbackToPhone(error: KiraError): Boolean = when (error) {
        is KiraError.Network,
        is KiraError.ProviderUnavailable,
        is KiraError.Policy,
        is KiraError.InvalidRequest,
        is KiraError.Unknown,
        -> !isUrlSecurityDenial(error)
        else -> false
    }

    private fun isUrlSecurityDenial(error: KiraError): Boolean {
        val d = error.detail?.lowercase().orEmpty()
        return "ssrf" in d ||
            "blocked url" in d ||
            "blocked host" in d ||
            "blocked non-https" in d ||
            "non-public ip" in d ||
            "private ip" in d ||
            "browser_url_blocked" in d
    }

    private fun mirrorActiveSession() {
        val raw = activePort.session.value
        _session.value = raw?.copy(ownerChatId = _ownerChatId.value ?: raw.ownerChatId)
    }
}

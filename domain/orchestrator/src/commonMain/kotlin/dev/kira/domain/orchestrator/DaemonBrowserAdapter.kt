package dev.kira.domain.orchestrator

import dev.kira.browser.core.BrowserResult
import dev.kira.browser.remote.DaemonBrowserTransport
import dev.kira.core.model.Outcome
import dev.kira.domain.tools.daemon.DaemonBridgePort
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.StateFlow
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject

typealias RemotePasskeyHint = dev.kira.browser.remote.RemotePasskeyHint
typealias RemoteTakeoverFrame = dev.kira.browser.remote.RemoteTakeoverFrame
typealias PendingBrowserHitl = dev.kira.browser.remote.PendingBrowserHitl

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
 * Thin Kira adapter over `kira-browser-kit`'s [dev.kira.browser.remote.DaemonBrowserAdapter],
 * bridging [DaemonBridgePort] to [DaemonBrowserTransport].
 */
class DaemonBrowserAdapter(
    daemonBridge: DaemonBridgePort,
    daemonIdProvider: () -> String?,
    spaceIdProvider: () -> String = { "default" },
    profileIdProvider: () -> String = { "default" },
    json: Json = Json { ignoreUnknownKeys = true },
) : BrowserSessionPort, RemoteBrowserTakeoverPort {

    internal val kitAdapter = dev.kira.browser.remote.DaemonBrowserAdapter(
        daemonBridge = object : DaemonBrowserTransport {
            override val supported: Boolean get() = daemonBridge.supported
            override suspend fun callRpc(
                daemonId: String,
                method: String,
                params: JsonObject,
            ): BrowserResult<JsonObject> = daemonBridge.callRpc(daemonId, method, params).toBrowserResult()
        },
        daemonIdProvider = daemonIdProvider,
        spaceIdProvider = spaceIdProvider,
        profileIdProvider = profileIdProvider,
        json = json,
    )

    override val supported: Boolean get() = kitAdapter.supported
    override val session: StateFlow<BrowserSessionState?> get() = kitAdapter.session
    override val pendingHitl: StateFlow<PendingBrowserHitl?> get() = kitAdapter.pendingHitl

    override suspend fun open(url: String, incognito: Boolean, target: BrowserTarget): Outcome<BrowserPageSnapshot> =
        kitAdapter.open(url, incognito, target).toOutcome()

    override suspend fun snapshot(maxElements: Int): Outcome<BrowserPageSnapshot> =
        kitAdapter.snapshot(maxElements).toOutcome()

    override suspend fun snapshot(options: BrowserSnapshotOptions): Outcome<BrowserPageSnapshot> =
        kitAdapter.snapshot(options).toOutcome()

    override suspend fun act(action: BrowserAction): Outcome<BrowserPageSnapshot> =
        kitAdapter.act(action).toOutcome()

    override suspend fun actApproved(action: BrowserAction): Outcome<BrowserPageSnapshot> =
        kitAdapter.actApproved(action).toOutcome()

    override suspend fun actWithHitlApproval(action: BrowserAction): Outcome<BrowserPageSnapshot> =
        kitAdapter.actWithHitlApproval(action).toOutcome()

    override suspend fun screenshot(highlightRef: String?): Outcome<BrowserScreenshot> =
        kitAdapter.screenshot(highlightRef).toOutcome()

    override suspend fun navigateBack(): Outcome<BrowserPageSnapshot> =
        kitAdapter.navigateBack().toOutcome()

    override suspend fun close() = kitAdapter.close()

    override fun presentInteractive(userTakeControl: Boolean) = kitAdapter.presentInteractive(userTakeControl)

    override fun dismissInteractive() = kitAdapter.dismissInteractive()

    override fun setUserControl(active: Boolean) = kitAdapter.setUserControl(active)

    override suspend fun clearPersistentSessionData(): Outcome<Unit> =
        kitAdapter.clearPersistentSessionData().toOutcome()

    override suspend fun waitFor(params: JsonObject): Outcome<JsonObject> =
        kitAdapter.waitFor(params).toOutcome()

    override suspend fun batch(params: JsonObject): Outcome<JsonObject> =
        kitAdapter.batch(params).toOutcome()

    override suspend fun domQuery(params: JsonObject): Outcome<JsonObject> =
        kitAdapter.domQuery(params).toOutcome()

    override suspend fun networkLog(params: JsonObject): Outcome<JsonObject> =
        kitAdapter.networkLog(params).toOutcome()

    override suspend fun cookieStatus(params: JsonObject): Outcome<JsonObject> =
        kitAdapter.cookieStatus(params).toOutcome()

    override suspend fun startTakeover(quality: Int, maxWidth: Int, mobile: Boolean): Outcome<RemoteTakeoverFrame> =
        kitAdapter.startTakeover(quality, maxWidth, mobile).toOutcome()

    override suspend fun stopTakeover(): Outcome<Unit> =
        kitAdapter.stopTakeover().toOutcome()

    fun adoptExternalSession(daemonId: String, url: String, title: String) =
        kitAdapter.adoptExternalSession(daemonId, url, title)

    fun clearExternalSession() = kitAdapter.clearExternalSession()

    suspend fun syncSession(
        session: ExportedBrowserSession,
        spaceIdOverride: String? = null,
    ): Outcome<BrowserSessionSyncResult> =
        kitAdapter.syncSession(session, spaceIdOverride).toOutcome()

    override suspend fun pollTakeoverFrame(ackSessionId: Long?): Outcome<RemoteTakeoverFrame> =
        kitAdapter.pollTakeoverFrame(ackSessionId).toOutcome()

    override suspend fun sendTap(cssX: Double, cssY: Double): Outcome<Boolean> =
        kitAdapter.sendTap(cssX, cssY).toOutcome()

    override suspend fun sendScroll(cssX: Double, cssY: Double, deltaX: Double, deltaY: Double): Outcome<Unit> =
        kitAdapter.sendScroll(cssX, cssY, deltaX, deltaY).toOutcome()

    override suspend fun sendInsertText(text: String): Outcome<Unit> =
        kitAdapter.sendInsertText(text).toOutcome()

    override suspend fun sendKey(key: String): Outcome<Unit> =
        kitAdapter.sendKey(key).toOutcome()

    override suspend fun setViewportMode(mobile: Boolean): Outcome<Pair<Int, Int>> =
        kitAdapter.setViewportMode(mobile).toOutcome()
}

/**
 * Thin Kira adapter over `kira-browser-kit`'s [dev.kira.browser.remote.CompositeBrowserSessionPort].
 */
class CompositeBrowserSessionPort(
    phoneBrowser: BrowserSessionPort,
    private val daemonBrowser: BrowserSessionPort,
    scope: CoroutineScope? = null,
) : BrowserSessionPort {
    private val kitComposite = dev.kira.browser.remote.CompositeBrowserSessionPort(
        phoneBrowser = phoneBrowser.toKitBrowserPort(),
        daemonBrowser = if (daemonBrowser is DaemonBrowserAdapter) daemonBrowser.kitAdapter else daemonBrowser.toKitBrowserPort(),
        scope = scope,
    )

    override val supported: Boolean get() = kitComposite.supported
    override val session: StateFlow<BrowserSessionState?> get() = kitComposite.session
    val activeTarget: BrowserTarget get() = kitComposite.activeTarget

    override suspend fun open(url: String, incognito: Boolean, target: BrowserTarget): Outcome<BrowserPageSnapshot> =
        kitComposite.open(url, incognito, target).toOutcome()

    suspend fun continueOnPhone(url: String): Outcome<BrowserPageSnapshot> =
        kitComposite.continueOnPhone(url).toOutcome()

    override suspend fun snapshot(maxElements: Int): Outcome<BrowserPageSnapshot> =
        kitComposite.snapshot(maxElements).toOutcome()

    override suspend fun snapshot(options: BrowserSnapshotOptions): Outcome<BrowserPageSnapshot> =
        kitComposite.snapshot(options).toOutcome()

    override suspend fun hibernateIfIdle(idleMillis: Long, force: Boolean) =
        kitComposite.hibernateIfIdle(idleMillis, force)

    override suspend fun act(action: BrowserAction): Outcome<BrowserPageSnapshot> =
        kitComposite.act(action).toOutcome()

    override suspend fun actApproved(action: BrowserAction): Outcome<BrowserPageSnapshot> =
        kitComposite.actApproved(action).toOutcome()

    override suspend fun screenshot(highlightRef: String?): Outcome<BrowserScreenshot> =
        kitComposite.screenshot(highlightRef).toOutcome()

    override suspend fun navigateBack(): Outcome<BrowserPageSnapshot> =
        kitComposite.navigateBack().toOutcome()

    override suspend fun close() = kitComposite.close()

    override fun setOwnerChatId(chatId: String?) = kitComposite.setOwnerChatId(chatId)

    override fun presentInteractive(userTakeControl: Boolean) = kitComposite.presentInteractive(userTakeControl)

    override fun dismissInteractive() = kitComposite.dismissInteractive()

    override fun setUserControl(active: Boolean) = kitComposite.setUserControl(active)

    override suspend fun exportSessionForSync(domainOverride: String?): Outcome<ExportedBrowserSession> =
        kitComposite.exportSessionForSync(domainOverride).toOutcome()

    fun adoptDaemonSession(daemonId: String, url: String, title: String, ownerChatId: String?) =
        kitComposite.adoptDaemonSession(daemonId, url, title, ownerChatId)

    fun clearDaemonSession() = kitComposite.clearDaemonSession()

    suspend fun syncPhoneSessionToDaemon(
        domainOverride: String? = null,
        spaceIdOverride: String? = null,
    ): Outcome<BrowserSessionSyncResult> =
        kitComposite.syncPhoneSessionToDaemon(domainOverride, spaceIdOverride).toOutcome()

    override suspend fun waitFor(params: JsonObject): Outcome<JsonObject> =
        daemonBrowser.waitFor(params)

    override suspend fun batch(params: JsonObject): Outcome<JsonObject> =
        daemonBrowser.batch(params)

    override suspend fun domQuery(params: JsonObject): Outcome<JsonObject> =
        daemonBrowser.domQuery(params)

    override suspend fun networkLog(params: JsonObject): Outcome<JsonObject> =
        daemonBrowser.networkLog(params)

    override suspend fun cookieStatus(params: JsonObject): Outcome<JsonObject> =
        daemonBrowser.cookieStatus(params)

    override suspend fun clearPersistentSessionData(): Outcome<Unit> =
        kitComposite.clearPersistentSessionData().toOutcome()
}

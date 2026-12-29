package dev.kira.domain.orchestrator

import dev.kira.browser.core.BrowserError
import dev.kira.browser.core.BrowserResult
import dev.kira.core.model.KiraError
import dev.kira.core.model.Outcome
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.json.JsonObject

typealias BrowserTarget = dev.kira.browser.core.BrowserTarget
typealias BrowserAgentStatus = dev.kira.browser.core.BrowserAgentStatus
typealias BrowserSessionState = dev.kira.browser.core.BrowserSessionState
typealias BrowserRefElement = dev.kira.browser.core.BrowserRefElement
typealias BrowserSnapshotDiagnostics = dev.kira.browser.core.BrowserSnapshotDiagnostics
typealias BrowserSnapshotOptions = dev.kira.browser.core.BrowserSnapshotOptions
typealias BrowserPageSnapshot = dev.kira.browser.core.BrowserPageSnapshot
typealias BrowserAction = dev.kira.browser.core.BrowserAction
typealias BrowserScreenshot = dev.kira.browser.core.BrowserScreenshot
typealias ExportedBrowserCookie = dev.kira.browser.core.ExportedBrowserCookie
typealias ExportedBrowserSession = dev.kira.browser.core.ExportedBrowserSession
typealias SyncedCookieDiagnostic = dev.kira.browser.core.SyncedCookieDiagnostic
typealias BrowserSessionSyncResult = dev.kira.browser.core.BrowserSessionSyncResult

internal fun BrowserError.toKiraError(): KiraError = when (this) {
    is BrowserError.Policy -> KiraError.Policy(message)
    is BrowserError.InvalidRequest -> KiraError.InvalidRequest(message)
    is BrowserError.Network -> KiraError.Network(message)
    is BrowserError.Storage -> KiraError.Storage(message)
    is BrowserError.Unavailable -> KiraError.ProviderUnavailable(message)
    is BrowserError.Timeout -> KiraError.Network(message)
    is BrowserError.Permission -> KiraError.Permission(message)
    BrowserError.Cancelled -> KiraError.Cancelled
    is BrowserError.Unknown -> KiraError.Unknown(message)
}

internal fun KiraError.toBrowserError(): BrowserError = when (this) {
    is KiraError.Policy -> BrowserError.Policy(detail ?: messageKey)
    is KiraError.InvalidRequest -> BrowserError.InvalidRequest(detail ?: messageKey)
    is KiraError.Network -> BrowserError.Network(detail ?: messageKey)
    is KiraError.Storage -> BrowserError.Storage(detail ?: messageKey)
    is KiraError.ProviderUnavailable -> BrowserError.Unavailable(detail ?: messageKey)
    is KiraError.Permission -> BrowserError.Permission(detail ?: messageKey)
    KiraError.Cancelled -> BrowserError.Cancelled
    else -> BrowserError.Unknown(detail ?: messageKey)
}

internal fun <T> BrowserResult<T>.toOutcome(): Outcome<T> = when (this) {
    is BrowserResult.Success -> Outcome.Success(value)
    is BrowserResult.Failure -> Outcome.Failure(error.toKiraError())
}

internal fun <T> Outcome<T>.toBrowserResult(): BrowserResult<T> = when (this) {
    is Outcome.Success -> BrowserResult.Success(value)
    is Outcome.Failure -> BrowserResult.Failure(error.toBrowserError())
}

/**
 * Kira's domain-level [BrowserSessionPort] bridged directly to `dev.kira.browser.core.BrowserSessionPort`
 * from `kira-bots/kira-browser-kit`.
 */
interface BrowserSessionPort {
    val supported: Boolean
    val session: StateFlow<BrowserSessionState?>

    suspend fun open(
        url: String,
        incognito: Boolean = false,
        target: BrowserTarget = BrowserTarget.AUTO,
    ): Outcome<BrowserPageSnapshot>

    suspend fun snapshot(maxElements: Int = 80): Outcome<BrowserPageSnapshot>

    suspend fun snapshot(options: BrowserSnapshotOptions): Outcome<BrowserPageSnapshot> =
        snapshot(options.maxElements)

    suspend fun act(action: BrowserAction): Outcome<BrowserPageSnapshot>

    suspend fun actApproved(action: BrowserAction): Outcome<BrowserPageSnapshot> = act(action)

    suspend fun hibernateIfIdle(idleMillis: Long = 150_000L, force: Boolean = false) = Unit

    suspend fun screenshot(highlightRef: String? = null): Outcome<BrowserScreenshot>

    suspend fun navigateBack(): Outcome<BrowserPageSnapshot>

    suspend fun close()

    fun presentInteractive(userTakeControl: Boolean)

    fun dismissInteractive()

    fun setUserControl(active: Boolean)

    fun setOwnerChatId(chatId: String?) = Unit

    suspend fun exportSessionForSync(domainOverride: String? = null): Outcome<ExportedBrowserSession> =
        Outcome.Failure(KiraError.Policy("Browser session export is not supported on this platform"))

    suspend fun waitFor(params: JsonObject): Outcome<JsonObject> =
        Outcome.Failure(KiraError.Policy("browser_wait_for is only supported on daemon browser sessions"))

    suspend fun batch(params: JsonObject): Outcome<JsonObject> =
        Outcome.Failure(KiraError.Policy("browser_batch is only supported on daemon browser sessions"))

    suspend fun domQuery(params: JsonObject): Outcome<JsonObject> =
        Outcome.Failure(KiraError.Policy("browser_dom_query is only supported on daemon browser sessions"))

    suspend fun networkLog(params: JsonObject): Outcome<JsonObject> =
        Outcome.Failure(KiraError.Policy("browser_network_log is only supported on daemon browser sessions"))

    suspend fun cookieStatus(params: JsonObject): Outcome<JsonObject> =
        Outcome.Failure(KiraError.Policy("browser_cookie_status is only supported on daemon browser sessions"))

    suspend fun clearPersistentSessionData(): Outcome<Unit>

    object Unsupported : BrowserSessionPort {
        private val empty = MutableStateFlow<BrowserSessionState?>(null)
        override val supported: Boolean = false
        override val session: StateFlow<BrowserSessionState?> = empty.asStateFlow()

        override suspend fun open(url: String, incognito: Boolean, target: BrowserTarget): Outcome<BrowserPageSnapshot> =
            Outcome.Failure(KiraError.Policy("Live browser is not available on this platform"))

        override suspend fun snapshot(maxElements: Int): Outcome<BrowserPageSnapshot> =
            Outcome.Failure(KiraError.Policy("Live browser is not available on this platform"))

        override suspend fun act(action: BrowserAction): Outcome<BrowserPageSnapshot> =
            Outcome.Failure(KiraError.Policy("Live browser is not available on this platform"))

        override suspend fun screenshot(highlightRef: String?): Outcome<BrowserScreenshot> =
            Outcome.Failure(KiraError.Policy("Live browser is not available on this platform"))

        override suspend fun navigateBack(): Outcome<BrowserPageSnapshot> =
            Outcome.Failure(KiraError.Policy("Live browser is not available on this platform"))

        override suspend fun close() = Unit

        override fun presentInteractive(userTakeControl: Boolean) = Unit

        override fun dismissInteractive() = Unit

        override fun setUserControl(active: Boolean) = Unit

        override suspend fun clearPersistentSessionData(): Outcome<Unit> = Outcome.Success(Unit)
    }
}

/** Adapts a `kira-browser-kit` [dev.kira.browser.core.BrowserSessionPort] to Kira's [BrowserSessionPort]. */
fun dev.kira.browser.core.BrowserSessionPort.toKiraBrowserPort(): BrowserSessionPort =
    KitToKiraBrowserSessionPort(this)

/** Adapts Kira's [BrowserSessionPort] to `kira-browser-kit`'s [dev.kira.browser.core.BrowserSessionPort]. */
fun BrowserSessionPort.toKitBrowserPort(): dev.kira.browser.core.BrowserSessionPort =
    if (this is KitToKiraBrowserSessionPort) delegate else KiraToKitBrowserSessionPort(this)

private class KitToKiraBrowserSessionPort(
    val delegate: dev.kira.browser.core.BrowserSessionPort,
) : BrowserSessionPort {
    override val supported: Boolean get() = delegate.supported
    override val session: StateFlow<BrowserSessionState?> get() = delegate.session
    override suspend fun open(url: String, incognito: Boolean, target: BrowserTarget): Outcome<BrowserPageSnapshot> =
        delegate.open(url, incognito, target).toOutcome()
    override suspend fun snapshot(maxElements: Int): Outcome<BrowserPageSnapshot> =
        delegate.snapshot(maxElements).toOutcome()
    override suspend fun snapshot(options: BrowserSnapshotOptions): Outcome<BrowserPageSnapshot> =
        delegate.snapshot(options).toOutcome()
    override suspend fun act(action: BrowserAction): Outcome<BrowserPageSnapshot> =
        delegate.act(action).toOutcome()
    override suspend fun actApproved(action: BrowserAction): Outcome<BrowserPageSnapshot> =
        delegate.actApproved(action).toOutcome()
    override suspend fun hibernateIfIdle(idleMillis: Long, force: Boolean) =
        delegate.hibernateIfIdle(idleMillis, force)
    override suspend fun screenshot(highlightRef: String?): Outcome<BrowserScreenshot> =
        delegate.screenshot(highlightRef).toOutcome()
    override suspend fun navigateBack(): Outcome<BrowserPageSnapshot> =
        delegate.navigateBack().toOutcome()
    override suspend fun close() = delegate.close()
    override fun presentInteractive(userTakeControl: Boolean) = delegate.presentInteractive(userTakeControl)
    override fun dismissInteractive() = delegate.dismissInteractive()
    override fun setUserControl(active: Boolean) = delegate.setUserControl(active)
    override fun setOwnerChatId(chatId: String?) = delegate.setOwnerChatId(chatId)
    override suspend fun exportSessionForSync(domainOverride: String?): Outcome<ExportedBrowserSession> =
        delegate.exportSessionForSync(domainOverride).toOutcome()
    override suspend fun waitFor(params: JsonObject): Outcome<JsonObject> = delegate.waitFor(params).toOutcome()
    override suspend fun batch(params: JsonObject): Outcome<JsonObject> = delegate.batch(params).toOutcome()
    override suspend fun domQuery(params: JsonObject): Outcome<JsonObject> = delegate.domQuery(params).toOutcome()
    override suspend fun networkLog(params: JsonObject): Outcome<JsonObject> = delegate.networkLog(params).toOutcome()
    override suspend fun cookieStatus(params: JsonObject): Outcome<JsonObject> = delegate.cookieStatus(params).toOutcome()
    override suspend fun clearPersistentSessionData(): Outcome<Unit> =
        delegate.clearPersistentSessionData().toOutcome()
}

private class KiraToKitBrowserSessionPort(
    private val delegate: BrowserSessionPort,
) : dev.kira.browser.core.BrowserSessionPort {
    override val supported: Boolean get() = delegate.supported
    override val session: StateFlow<BrowserSessionState?> get() = delegate.session
    override suspend fun open(url: String, incognito: Boolean, target: BrowserTarget): BrowserResult<BrowserPageSnapshot> =
        delegate.open(url, incognito, target).toBrowserResult()
    override suspend fun snapshot(maxElements: Int): BrowserResult<BrowserPageSnapshot> =
        delegate.snapshot(maxElements).toBrowserResult()
    override suspend fun snapshot(options: BrowserSnapshotOptions): BrowserResult<BrowserPageSnapshot> =
        delegate.snapshot(options).toBrowserResult()
    override suspend fun act(action: BrowserAction): BrowserResult<BrowserPageSnapshot> =
        delegate.act(action).toBrowserResult()
    override suspend fun actApproved(action: BrowserAction): BrowserResult<BrowserPageSnapshot> =
        delegate.actApproved(action).toBrowserResult()
    override suspend fun hibernateIfIdle(idleMillis: Long, force: Boolean) =
        delegate.hibernateIfIdle(idleMillis, force)
    override suspend fun screenshot(highlightRef: String?): BrowserResult<BrowserScreenshot> =
        delegate.screenshot(highlightRef).toBrowserResult()
    override suspend fun navigateBack(): BrowserResult<BrowserPageSnapshot> =
        delegate.navigateBack().toBrowserResult()
    override suspend fun close() = delegate.close()
    override fun presentInteractive(userTakeControl: Boolean) = delegate.presentInteractive(userTakeControl)
    override fun dismissInteractive() = delegate.dismissInteractive()
    override fun setUserControl(active: Boolean) = delegate.setUserControl(active)
    override fun setOwnerChatId(chatId: String?) = delegate.setOwnerChatId(chatId)
    override suspend fun exportSessionForSync(domainOverride: String?): BrowserResult<ExportedBrowserSession> =
        delegate.exportSessionForSync(domainOverride).toBrowserResult()
    override suspend fun waitFor(params: JsonObject): BrowserResult<JsonObject> = delegate.waitFor(params).toBrowserResult()
    override suspend fun batch(params: JsonObject): BrowserResult<JsonObject> = delegate.batch(params).toBrowserResult()
    override suspend fun domQuery(params: JsonObject): BrowserResult<JsonObject> = delegate.domQuery(params).toBrowserResult()
    override suspend fun networkLog(params: JsonObject): BrowserResult<JsonObject> = delegate.networkLog(params).toBrowserResult()
    override suspend fun cookieStatus(params: JsonObject): BrowserResult<JsonObject> = delegate.cookieStatus(params).toBrowserResult()
    override suspend fun clearPersistentSessionData(): BrowserResult<Unit> =
        delegate.clearPersistentSessionData().toBrowserResult()
}

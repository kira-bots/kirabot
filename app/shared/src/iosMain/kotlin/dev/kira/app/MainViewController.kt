package dev.kira.app

import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.uikit.LocalUIViewController
import androidx.compose.ui.uikit.OnFocusBehavior
import androidx.compose.ui.window.ComposeUIViewController
import dev.kira.app.di.PlatformServices
import dev.kira.app.di.processKiraControllerOrNull
import dev.kira.app.di.startKiraOnce
import dev.kira.core.database.FileBlobStorage
import dev.kira.core.database.NativeEncryptedDriverFactory
import dev.kira.core.logging.KiraLog
import dev.kira.security.net.installNativePinnedHttpTransport
import dev.kira.platform.audio.IosAudioIO
import dev.kira.platform.audio.IosSpeechPort
import dev.kira.platform.background.IosBackgroundScheduler
import dev.kira.browser.local.IosLiveBrowser
import dev.kira.browser.local.installNativeLiveBrowserBridge
import dev.kira.domain.orchestrator.toKiraBrowserPort
import dev.kira.platform.calendar.IosCalendarPort
import dev.kira.security.keystore.IosUserPresenceVault
import dev.kira.security.keystore.KeychainSecretStore
import dev.kira.platform.notifications.IosLocalNotifier
import dev.kira.security.oauth.IosOAuthBrowser
import kotlin.coroutines.resume
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.readBytes
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import platform.AVFAudio.AVAudioSession
import platform.Foundation.NSBundle
import platform.Foundation.NSData
import platform.Foundation.NSFileManager
import platform.Foundation.NSNotificationCenter
import platform.Foundation.NSOperationQueue
import platform.Foundation.dataWithContentsOfFile
import platform.UIKit.UIApplication
import platform.UIKit.UIApplicationDidBecomeActiveNotification
import platform.UIKit.UIApplicationDidEnterBackgroundNotification
import platform.UIKit.UIApplicationProtectedDataDidBecomeAvailable
import platform.UIKit.UIApplicationState
import platform.UIKit.UIApplicationWillResignActiveNotification
import platform.UIKit.UIBackgroundTaskInvalid
import platform.UIKit.UIUserInterfaceStyle
import platform.UIKit.UIViewController
import platform.darwin.dispatch_async
import platform.darwin.dispatch_get_main_queue
import platform.UserNotifications.UNAuthorizationOptionAlert
import platform.UserNotifications.UNAuthorizationOptionBadge
import platform.UserNotifications.UNAuthorizationOptionSound
import platform.UserNotifications.UNUserNotificationCenter

/** Entry point used by the SwiftUI host in `app/ios`; starts Koin with real iOS platform services (Issue #7). */
@Suppress("FunctionName", "unused")
@OptIn(ExperimentalForeignApi::class, ExperimentalComposeUiApi::class)
fun MainViewController(
    showGallery: Boolean = false,
    seedPopulated: Boolean = false,
    seedVisualTour: Boolean = false,
): UIViewController {
    startKiraOnce(
        PlatformServices(
            driverFactory = NativeEncryptedDriverFactory(),
            secrets = KeychainSecretStore(),
            blobs = FileBlobStorage(),
            notifier = IosLocalNotifier(),
            backgroundScheduler = IosBackgroundScheduler(),
            calendar = IosCalendarPort(),
            audio = IosAudioIO(),
            speech = IosSpeechPort(),
            userPresence = IosUserPresenceVault(),
            appVersion = "1.0.0-rc.2",
            oauthBrowser = iosOAuthBrowser,
            browser = iosLiveBrowser,
            logsDir = FileBlobStorage.defaultRootPath().substringBeforeLast("/blobs") + "/logs",
            platformName = "ios",
            syncPushExtensionState = ::syncIosPushExtensionState,
            drainSeenPushEventIds = ::drainIosSeenPushEventIds,
        ),
    )
    registerResumeObservers()
    installNotificationHandling()
    flushPendingApnsCallbacks()
    return ComposeUIViewController(
        configure = {
            // KiraMobileScaffold and sheets already consume WindowInsets.safeDrawing / imePadding();
            // DoNothing prevents ComposeUIViewController from double-shifting the viewport and top bar off-screen.
            onFocusBehavior = OnFocusBehavior.DoNothing
        },
    ) {
        val host = LocalUIViewController.current
        val filePicker = remember(host) { IosFilePicker { host } }
        remember(host) { iosOAuthBrowser.host = { host } }
        var foreground by remember {
            mutableStateOf(UIApplication.sharedApplication.applicationState == UIApplicationState.UIApplicationStateActive)
        }
        DisposableEffect(host) {
            val center = NSNotificationCenter.defaultCenter
            val resignObserver = center.addObserverForName(
                UIApplicationWillResignActiveNotification, null, NSOperationQueue.mainQueue,
            ) { foreground = false }
            val backgroundObserver = center.addObserverForName(
                UIApplicationDidEnterBackgroundNotification, null, NSOperationQueue.mainQueue,
            ) { foreground = false }
            val activeObserver = center.addObserverForName(
                UIApplicationDidBecomeActiveNotification, null, NSOperationQueue.mainQueue,
            ) {
                foreground = true
                // Prompt UIKit & Skiko's CAMetalLayer hierarchy to refresh strictly after reaching `.active`.
                invalidateViewLayersRecursively(host.view)
            }
            onDispose {
                center.removeObserver(resignObserver)
                center.removeObserver(backgroundObserver)
                center.removeObserver(activeObserver)
            }
        }
        KiraApp(
            guideFirstLaunch = true,
            showGallery = showGallery,
            seedPopulated = seedPopulated,
            seedVisualTour = seedVisualTour,
            onDarkThemeChanged = { dark ->
                val style = if (dark) {
                    UIUserInterfaceStyle.UIUserInterfaceStyleDark
                } else {
                    UIUserInterfaceStyle.UIUserInterfaceStyleLight
                }
                host.overrideUserInterfaceStyle = style
                host.view.window?.overrideUserInterfaceStyle = style
            },
            requestMicrophone = ::requestMicrophonePermission,
            requestNotifications = ::requestNotificationPermission,
            deepLinks = notificationDeepLinks,
            voiceForeground = foreground,
            pickFile = filePicker::pick,
            attachmentPickers = AttachmentPickers(
                pickCamera = filePicker::pickCamera,
                pickPhotos = { filePicker.pickPhotos(5) },
                pickFiles = filePicker::pick,
            ),
            openAppSettings = ::openIosAppSettings,
            saveFile = { name, _, bytes ->
                if (name.endsWith(".jsonl", ignoreCase = true) || name.endsWith("diagnostics.txt", ignoreCase = true)) {
                    filePicker.share(name, bytes)
                } else {
                    filePicker.save(name, bytes)
                }
            },
            openBackupFile = filePicker::pickBackup,
        )
    }
}

/** One per process, like Koin: the sign-in sheet is presented from the current Compose host (#55, #106). */
private val iosOAuthBrowser = IosOAuthBrowser(
    httpsCallbackHost = NSBundle.mainBundle.objectForInfoDictionaryKey("KiraOAuthCallbackHost") as? String,
)

private val iosBackgroundScope = CoroutineScope(
    SupervisorJob() + Dispatchers.Default + CoroutineExceptionHandler { _, _ -> },
)
private val SHARE_INTAKE_UUID_REGEX = Regex("^[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}$")

/** Routes an inbound `kira://` deep link (`kira://voice/start`, `kira://chat/new`, `kira://share-intake/<uuid>`, etc.) into [KiraApp]. */
@Suppress("unused")
fun handleDeepLinkUrl(url: String): Boolean {
    val trimmed = url.trim()
    val sharePrefix = "kira://share-intake/"
    if (trimmed.startsWith(sharePrefix, ignoreCase = true)) {
        val intakeId = trimmed.substring(sharePrefix.length).substringBefore('?').substringBefore('#').trim()
        if (SHARE_INTAKE_UUID_REGEX.matches(intakeId)) {
            iosBackgroundScope.launch { ingestIosShareIntake(intakeId) }
        }
    }
    return publishIosDeepLink(url)
}

@OptIn(ExperimentalForeignApi::class)
private fun ingestIosShareIntake(intakeId: String) {
    val groupId = (NSBundle.mainBundle.objectForInfoDictionaryKey("KiraAppGroupIdentifier") as? String)
        ?.trim()
        ?.takeIf { it.isNotEmpty() }
        ?: "group.dev.kira.app"
    val fm = NSFileManager.defaultManager
    val containerUrl = fm.containerURLForSecurityApplicationGroupIdentifier(groupId) ?: return
    val basePath = containerUrl.path ?: return
    val intakeDir = "$basePath/shared-intake/$intakeId"
    val manifestPath = "$intakeDir/manifest.json"
    try {
        val manifestData = NSData.dataWithContentsOfFile(manifestPath) ?: return
        val manifestLen = manifestData.length.toInt()
        if (manifestLen <= 0 || manifestLen > 1024 * 1024) return
        val manifestBytes = manifestData.bytes?.readBytes(manifestLen) ?: return
        val root = runCatching { Json.parseToJsonElement(manifestBytes.decodeToString()) as? JsonObject }.getOrNull() ?: return
        val items = root["items"] as? JsonArray ?: return
        val payloads = mutableListOf<dev.kira.platform.sharein.SharedPayload>()
        for (el in items) {
            val obj = el as? JsonObject ?: continue
            val kind = (obj["kind"] as? JsonPrimitive)?.contentOrNull.orEmpty()
            when (kind) {
                "text", "url" -> {
                    val text = ((obj["text"] ?: obj["url"]) as? JsonPrimitive)?.contentOrNull?.takeIf { it.isNotBlank() }
                    if (text != null) payloads += dev.kira.platform.sharein.SharedPayload.Text(text)
                }
                "file" -> {
                    val fileName = (obj["fileName"] as? JsonPrimitive)?.contentOrNull?.takeIf {
                        it.isNotBlank() && '/' !in it && ".." !in it
                    } ?: continue
                    val mime = (obj["mimeType"] as? JsonPrimitive)?.contentOrNull ?: "application/octet-stream"
                    val fileData = NSData.dataWithContentsOfFile("$intakeDir/$fileName") ?: continue
                    val len = fileData.length.toInt()
                    if (len <= 0 || len > 50 * 1024 * 1024) continue
                    val fileBytes = fileData.bytes?.readBytes(len) ?: continue
                    payloads += dev.kira.platform.sharein.SharedPayload.Binary(mime, fileName, fileBytes)
                }
            }
        }
        if (payloads.isNotEmpty()) {
            dev.kira.app.di.currentKiraKoinOrNull()?.getOrNull<dev.kira.platform.sharein.ShareIntakeBridge>()?.submitAll(payloads)
        }
    } finally {
        runCatching { fm.removeItemAtPath(intakeDir, error = null) }
    }
}

/** Arms one-shot shell route restoration right before SwiftUI recreates `ComposeUIViewController` on iOS Metal recovery. */
@Suppress("unused")
fun prepareForSurfaceRebuild() {
    KiraShellNavigationMemory.armSurfaceRebuild()
}

/** Pauses notification deep-link dispatch and Compose background work when iOS leaves `.active`. */
@Suppress("unused")
fun onSceneWillResignActive() {
    setIosSceneActive(false)
}

/** Marks the iOS scene `.active` after any `ComposeRoot` rebuild and flushes queued notification deep links. */
@Suppress("unused")
fun onSceneDidBecomeActive() {
    setIosSceneActive(true)
    KiraAppEvents.notifyForeground()
    flushPendingIosDeepLinks()
}

private val iosLiveBrowser = IosLiveBrowser().toKiraBrowserPort()

/** Routes an inbound Universal Link (`NSUserActivityTypeBrowsingWeb` / `onOpenURL`) into a pending OAuth sign-in (#106). */
@Suppress("unused")
fun handleOAuthCallbackUrl(url: String): Boolean = iosOAuthBrowser.handleHttpsCallback(url)

/**
 * Registers the native Swift `WKWebView` Tier 1 Live Browser bridge from `KiraIOSApp.init()`.
 * Uses strictly `String` / `String?` across the Kotlin/Native ObjC boundary.
 */
@Suppress("unused")
fun installNativeLiveBrowser(
    execute: (
        requestId: String,
        commandJson: String,
        onComplete: (String?, String?) -> Unit,
    ) -> Unit,
    registerEventSink: (onEvent: (String) -> Unit) -> Unit,
) = installNativeLiveBrowserBridge(execute, registerEventSink)

/**
 * Registers the Swift-side `NWConnection` SSRF-pinned HTTP bridge before Koin initializes [dev.kira.security.net.EgressBroker].
 * Keeps all Apple `Network.framework` completion blocks inside Swift so `OS_nw_*` pointers never cross
 * Kotlin/Native's `Kotlin_Interop_refFromObjC` bridge on iOS 27+.
 */
@Suppress("unused")
fun installNativePinnedHttp(
    start: (
        requestId: String,
        address: String,
        port: String,
        tlsServerName: String?,
        requestBase64: String,
        maxResponseBytes: String,
        timeoutMillis: String,
        onComplete: (String?, String?) -> Unit,
    ) -> Unit,
    cancel: (requestId: String) -> Unit,
) = installNativePinnedHttpTransport(start, cancel)

@OptIn(ExperimentalForeignApi::class)
@Suppress("DEPRECATION")
private suspend fun requestMicrophonePermission(): Boolean = withContext(Dispatchers.Main) {
    suspendCancellableCoroutine { continuation ->
        AVAudioSession.sharedInstance().requestRecordPermission { granted ->
            if (continuation.isActive) continuation.resume(granted)
        }
    }
}

/**
 * Asks once for permission to post reminders, the first time Kira holds one (the Android app does the same). Until
 * this was wired, the iOS app never asked, so its scheduled reminders were never shown. iOS shows the prompt only
 * while the status is undetermined; later calls return at once.
 */
private fun requestNotificationPermission() {
    UNUserNotificationCenter.currentNotificationCenter().requestAuthorizationWithOptions(
        UNAuthorizationOptionAlert or UNAuthorizationOptionSound or UNAuthorizationOptionBadge,
    ) { _, _ -> }
}

private var resumeObserversRegistered = false

private fun invalidateViewLayersRecursively(view: platform.UIKit.UIView?) {
    if (view == null) return
    view.setNeedsLayout()
    view.setNeedsDisplay()
    view.layer.setNeedsDisplay()
    view.subviews.forEach { sub ->
        (sub as? platform.UIKit.UIView)?.let { invalidateViewLayersRecursively(it) }
    }
}

/**
 * A launch before the device's first unlock finds the Keychain locked (`errSecInteractionNotAllowed`), so the
 * store can't open. Retry when the app becomes active or protected data becomes available (Issue #37).
 */
private fun registerResumeObservers() {
    if (resumeObserversRegistered) return
    resumeObserversRegistered = true
    val center = NSNotificationCenter.defaultCenter
    listOf(UIApplicationDidBecomeActiveNotification, UIApplicationProtectedDataDidBecomeAvailable).forEach { name ->
        center.addObserverForName(name, null, NSOperationQueue.mainQueue) { _ -> KiraAppEvents.notifyResumed() }
    }
    // App lock timer (T-R1-SEC-02) + bounded iOS background task for flushing structured debug logs & live sink.
    center.addObserverForName(UIApplicationDidEnterBackgroundNotification, null, NSOperationQueue.mainQueue) { _ ->
        var bgTaskId = UIBackgroundTaskInvalid
        bgTaskId = UIApplication.sharedApplication.beginBackgroundTaskWithExpirationHandler {
            if (bgTaskId != UIBackgroundTaskInvalid) {
                UIApplication.sharedApplication.endBackgroundTask(bgTaskId)
                bgTaskId = UIBackgroundTaskInvalid
            }
        }
        KiraAppEvents.notifyBackground()
        iosBackgroundScope.launch {
            try {
                withTimeoutOrNull(3_000L) {
                    processKiraControllerOrNull()?.flushDebugLogs() ?: KiraLog.flush(1_500L)
                }
            } finally {
                dispatch_async(dispatch_get_main_queue()) {
                    if (bgTaskId != UIBackgroundTaskInvalid) {
                        UIApplication.sharedApplication.endBackgroundTask(bgTaskId)
                        bgTaskId = UIBackgroundTaskInvalid
                    }
                }
            }
        }
    }
    // `UIApplicationWillResignActiveNotification` and `UIApplicationDidBecomeActiveNotification`
    // are intentionally sequenced exclusively by `KiraIOSApp.swift` so any post-background
    // `ComposeRoot` rebuild completes BEFORE `onSceneDidBecomeActive()` flushes queued deep links
    // and notifies foreground once (avoiding double foreground reconciliation or dropped deep links).
}

private data class PendingApnsToken(
    val tokenHex: String,
    val sandbox: Boolean,
    val bundleId: String,
)

private var pendingApnsToken: PendingApnsToken? = null
private var pendingApnsError: String? = null

private fun flushPendingApnsCallbacks() {
    val ctrl = processKiraControllerOrNull() ?: return
    pendingApnsToken?.let { t ->
        pendingApnsToken = null
        ctrl.onRemotePushToken(
            platform = "apns",
            token = t.tokenHex,
            sandbox = t.sandbox,
            appId = t.bundleId.ifBlank { "dev.kira.app" },
        )
    }
    pendingApnsError?.let { reason ->
        pendingApnsError = null
        ctrl.onRemotePushRegistrationFailed(reason)
    }
}

/** Called by Swift AppDelegate when APNs mints a device token for remote daemon E2EE pushes. */
@Suppress("unused")
fun onApnsTokenRegistered(tokenHex: String, sandbox: Boolean, bundleId: String) {
    val ctrl = processKiraControllerOrNull()
    if (ctrl == null) {
        pendingApnsToken = PendingApnsToken(tokenHex, sandbox, bundleId)
        return
    }
    ctrl.onRemotePushToken(
        platform = "apns",
        token = tokenHex,
        sandbox = sandbox,
        appId = bundleId.ifBlank { "dev.kira.app" },
    )
}

/** Called by Swift AppDelegate when APNs registration is unavailable (e.g. dev profile without aps-environment). */
@Suppress("unused")
fun onApnsTokenFailed(reason: String) {
    val ctrl = processKiraControllerOrNull()
    if (ctrl == null) {
        pendingApnsError = reason
        return
    }
    ctrl.onRemotePushRegistrationFailed(reason)
}

/** Called by Swift AppDelegate on background/silent remote push wake to immediately sync & notify daemon events. */
@Suppress("unused")
fun onRemotePushWake(envelopeB64: String? = null, eventId: String? = null, onComplete: (Boolean) -> Unit) {
    eventId?.trim()?.takeIf { it.isNotEmpty() }?.let { persistIosSeenPushEventId(it) }
    CoroutineScope(Dispatchers.Default).launch {
        val hasNewData = withTimeoutOrNull(20_000L) {
            val ctrl = processKiraControllerOrNull() ?: return@withTimeoutOrNull false
            eventId?.trim()?.takeIf { it.isNotEmpty() }?.let {
                ctrl.recordSeenPushEventIdsNow(setOf(it))
            }
            if (!envelopeB64.isNullOrBlank()) {
                ctrl.decryptRemotePushEnvelope(envelopeB64)
            }
            ctrl.pollDaemonsForBackgroundWake()
        } ?: false
        dispatch_async(dispatch_get_main_queue()) {
            onComplete(hasNewData)
        }
    }
}

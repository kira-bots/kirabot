package dev.kira.app

import androidx.compose.ui.window.ComposeUIViewController
import dev.kira.app.di.PlatformServices
import dev.kira.app.di.startKiraOnce
import dev.kira.core.database.FileBlobStorage
import dev.kira.core.database.NativeEncryptedDriverFactory
import dev.kira.platform.audio.IosAudioIO
import dev.kira.platform.background.IosBackgroundScheduler
import dev.kira.platform.calendar.IosCalendarPort
import dev.kira.platform.keystore.KeychainSecretStore
import dev.kira.platform.notifications.IosLocalNotifier
import platform.Foundation.NSNotificationCenter
import platform.Foundation.NSOperationQueue
import platform.UIKit.UIApplicationDidBecomeActiveNotification
import platform.UIKit.UIApplicationProtectedDataDidBecomeAvailable
import platform.UIKit.UIViewController

/** Entry point used by the SwiftUI host in `app/ios`; starts Koin with real iOS platform services (Issue #7). */
@Suppress("FunctionName", "unused")
fun MainViewController(showGallery: Boolean = false): UIViewController {
    startKiraOnce(
        PlatformServices(
            driverFactory = NativeEncryptedDriverFactory(),
            secrets = KeychainSecretStore(),
            blobs = FileBlobStorage(),
            notifier = IosLocalNotifier(),
            backgroundScheduler = IosBackgroundScheduler(),
            calendar = IosCalendarPort(),
            audio = IosAudioIO(),
            appVersion = "0.1.0",
        ),
    )
    registerResumeObservers()
    return ComposeUIViewController { KiraApp(showGallery = showGallery) }
}

private var resumeObserversRegistered = false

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
}

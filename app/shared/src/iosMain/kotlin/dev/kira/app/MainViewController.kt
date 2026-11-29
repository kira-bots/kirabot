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
import kotlin.coroutines.resume
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import platform.AVFAudio.AVAudioSession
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
    return ComposeUIViewController {
        KiraApp(showGallery = showGallery, requestMicrophone = ::requestMicrophonePermission)
    }
}

@OptIn(ExperimentalForeignApi::class)
@Suppress("DEPRECATION")
private suspend fun requestMicrophonePermission(): Boolean = withContext(Dispatchers.Main) {
    suspendCancellableCoroutine { continuation ->
        AVAudioSession.sharedInstance().requestRecordPermission { granted ->
            if (continuation.isActive) continuation.resume(granted)
        }
    }
}

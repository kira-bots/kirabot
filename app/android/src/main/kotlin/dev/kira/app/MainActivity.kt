package dev.kira.app

import android.Manifest
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.graphics.Color
import android.os.Bundle
import androidx.activity.SystemBarStyle
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.testTagsAsResourceId
import androidx.fragment.app.FragmentActivity
import dev.kira.app.di.PlatformServices
import dev.kira.app.di.startKiraOnce
import dev.kira.core.database.AndroidEncryptedDriverFactory
import dev.kira.core.database.FileBlobStorage
import dev.kira.platform.audio.AndroidAudioIO
import dev.kira.platform.background.AndroidBackgroundScheduler
import dev.kira.platform.calendar.AndroidCalendarPort
import dev.kira.platform.keystore.AndroidKeystoreSecretStore
import dev.kira.platform.keystore.AndroidUserPresenceVault
import dev.kira.platform.notifications.AndroidLocalNotifier
import dev.kira.platform.sharein.AndroidShareIntake
import dev.kira.platform.sharein.ShareIntakeBridge
import java.io.File
import java.lang.ref.WeakReference
import kotlin.coroutines.resume
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext

/** A [FragmentActivity] so `BiometricPrompt` can host the app-lock prompt (T-R1-SEC-02). */
class MainActivity : FragmentActivity() {
    private var foreground by mutableStateOf(false)

    override fun onCreate(savedInstanceState: Bundle?) {
        applySystemBars(dark = true)
        super.onCreate(savedInstanceState)
        current = WeakReference(this)

        val appCtx = applicationContext
        val isDebuggable = (applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE) != 0
        val appVersion = runCatching {
            packageManager.getPackageInfo(packageName, 0).versionName ?: "0.1.0"
        }.getOrDefault("0.1.0")

        val koin = startKiraOnce(
            PlatformServices(
                driverFactory = AndroidEncryptedDriverFactory(appCtx),
                secrets = AndroidKeystoreSecretStore(appCtx),
                blobs = FileBlobStorage(File(appCtx.noBackupFilesDir, "blobs")),
                notifier = AndroidLocalNotifier(appCtx),
                backgroundScheduler = AndroidBackgroundScheduler(appCtx),
                calendar = AndroidCalendarPort(appCtx),
                audio = AndroidAudioIO(appCtx),
                // Koin starts once per process, so the prompt host is looked up per call: a recreated activity
                // (rotation, process restore) replaces the old one.
                userPresence = AndroidUserPresenceVault(appCtx, activity = { current?.get()?.takeUnless { it.isFinishing || it.isDestroyed } }),
                appVersion = appVersion,
            ),
        )
        handleShareIntent(intent, koin.get())

        setContent {
            var microphoneResult by remember { mutableStateOf<((Boolean) -> Unit)?>(null) }
            val microphone = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
                microphoneResult?.invoke(granted)
                microphoneResult = null
            }
            // Test tags become Android resource IDs, so UI automation selects elements by stable IDs.
            Box(Modifier.fillMaxSize().semantics { testTagsAsResourceId = true }) {
                KiraApp(
                    showGallery = isDebuggable,
                    seedPopulated = isDebuggable && (intent?.getBooleanExtra("seed_populated", false) == true),
                    onDarkThemeChanged = ::applySystemBars,
                    voiceForeground = foreground,
                    requestMicrophone = {
                        withContext(Dispatchers.Main) {
                            if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) {
                                true
                            } else {
                                suspendCancellableCoroutine { continuation ->
                                    microphoneResult = { granted ->
                                        if (continuation.isActive) continuation.resume(granted)
                                    }
                                    microphone.launch(Manifest.permission.RECORD_AUDIO)
                                }
                            }
                        }
                    },
                )
            }
        }
    }

    override fun onStart() {
        super.onStart()
        current = WeakReference(this)
        foreground = true
        KiraAppEvents.notifyForeground()
    }

    override fun onStop() {
        foreground = false
        // A configuration change restarts the activity at once; only a real trip to the background starts the lock timer.
        if (!isChangingConfigurations) KiraAppEvents.notifyBackground()
        super.onStop()
    }

    override fun onDestroy() {
        if (current?.get() === this) current = null
        super.onDestroy()
    }

    override fun onResume() {
        super.onResume()
        // Lets the app retry a store open that failed while the keystore was unavailable (Issue #37).
        KiraAppEvents.notifyResumed()
    }

    private fun applySystemBars(dark: Boolean) {
        val style = if (dark) {
            SystemBarStyle.dark(Color.TRANSPARENT)
        } else {
            SystemBarStyle.light(Color.TRANSPARENT, Color.TRANSPARENT)
        }
        enableEdgeToEdge(statusBarStyle = style, navigationBarStyle = style)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        val bridge = dev.kira.app.di.currentKiraKoinOrNull()?.get<ShareIntakeBridge>() ?: return
        handleShareIntent(intent, bridge)
    }

    private fun handleShareIntent(intent: Intent?, bridge: ShareIntakeBridge) {
        val payloads = AndroidShareIntake.parseIntent(applicationContext, intent)
        bridge.submitAll(payloads)
    }

    private companion object {
        /** The activity that hosts system prompts. Weak, so a destroyed activity is never kept alive. */
        @Volatile var current: WeakReference<MainActivity>? = null
    }
}

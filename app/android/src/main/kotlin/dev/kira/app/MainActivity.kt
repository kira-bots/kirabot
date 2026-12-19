package dev.kira.app

import android.Manifest
import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.graphics.Color
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.OpenableColumns
import androidx.activity.SystemBarStyle
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContract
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
import dev.kira.platform.audio.AndroidSpeechPort
import dev.kira.platform.background.AndroidBackgroundScheduler
import dev.kira.platform.browser.AndroidLiveBrowser
import dev.kira.platform.calendar.AndroidCalendarPort
import dev.kira.platform.keystore.AndroidKeystoreSecretStore
import dev.kira.platform.keystore.AndroidUserPresenceVault
import dev.kira.platform.notifications.AndroidLocalNotifier
import dev.kira.platform.notifications.KiraReminderReceiver
import dev.kira.platform.oauth.AndroidOAuthBrowser
import dev.kira.platform.sharein.AndroidShareIntake
import dev.kira.platform.sharein.ShareIntakeBridge
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.InputStream
import java.lang.ref.WeakReference
import kotlin.coroutines.resume
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext

/** A [FragmentActivity] so `BiometricPrompt` can host the app-lock prompt (T-R1-SEC-02). */
class MainActivity : FragmentActivity() {
    private var foreground by mutableStateOf(false)

    /** The `kira://` link a reminder notification opened Kira with; [KiraApp] routes it once. */
    private val deepLinks = MutableStateFlow<String?>(null)

    override fun onCreate(savedInstanceState: Bundle?) {
        applySystemBars(dark = true)
        super.onCreate(savedInstanceState)
        current = WeakReference(this)

        val appCtx = applicationContext
        val isDebuggable = (applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE) != 0
        val appVersion = runCatching {
            packageManager.getPackageInfo(packageName, 0).versionName ?: "0.1.0"
        }.getOrDefault("0.1.0")
        val oauthCallbackHost = runCatching {
            packageManager.getApplicationInfo(packageName, PackageManager.GET_META_DATA)
                .metaData?.getString(META_OAUTH_CALLBACK_HOST)
        }.getOrNull()

        val koin = startKiraOnce(
            PlatformServices(
                driverFactory = AndroidEncryptedDriverFactory(appCtx),
                secrets = AndroidKeystoreSecretStore(appCtx),
                blobs = FileBlobStorage(File(appCtx.noBackupFilesDir, "blobs")),
                notifier = AndroidLocalNotifier(appCtx),
                backgroundScheduler = AndroidBackgroundScheduler(appCtx),
                calendar = AndroidCalendarPort(appCtx),
                audio = AndroidAudioIO(appCtx),
                speech = AndroidSpeechPort(appCtx),
                // Koin starts once per process, so the prompt host is looked up per call: a recreated activity
                // (rotation, process restore) replaces the old one.
                userPresence = AndroidUserPresenceVault(appCtx, activity = { current?.get()?.takeUnless { it.isFinishing || it.isDestroyed } }),
                appVersion = appVersion,
                oauthBrowser = AndroidOAuthBrowser(appCtx, httpsCallbackHost = oauthCallbackHost),
                browser = AndroidLiveBrowser(
                    appContext = appCtx,
                    activityProvider = { current?.get()?.takeUnless { it.isFinishing || it.isDestroyed } },
                ),
            ),
        )
        // A recreated activity (rotation, process restore) gets its launch intent again: a share is taken once (#93).
        if (savedInstanceState == null) {
            handleShareIntent(intent, koin.get())
            handleOAuthCallbackIntent(intent, koin.get<PlatformServices>().oauthBrowser)
        }
        deepLinks.value = deepLinkOf(intent)

        setContent {
            var microphoneResult by remember { mutableStateOf<((Boolean) -> Unit)?>(null) }
            val microphone = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
                microphoneResult?.invoke(granted)
                microphoneResult = null
            }
            var documentResult by remember { mutableStateOf<((Uri?) -> Unit)?>(null) }
            // Android 13+ starts with notifications off; Kira asks once it has a reminder to show.
            val notifications = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { }
            val document = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
                documentResult?.invoke(uri)
                documentResult = null
            }
            var createResult by remember { mutableStateOf<((Uri?) -> Unit)?>(null) }
            val create = rememberLauncherForActivityResult(CreateTypedDocument()) { uri ->
                createResult?.invoke(uri)
                createResult = null
            }
            // Test tags become Android resource IDs, so UI automation selects elements by stable IDs.
            Box(Modifier.fillMaxSize().semantics { testTagsAsResourceId = true }) {
                KiraApp(
                    guideFirstLaunch = true,
                    deepLinks = deepLinks,
                    showGallery = isDebuggable,
                    seedPopulated = isDebuggable && (intent?.getBooleanExtra("seed_populated", false) == true),
                    seedVisualTour = isDebuggable && (intent?.getBooleanExtra("seed_visual_tour", false) == true),
                    onDarkThemeChanged = ::applySystemBars,
                    voiceForeground = foreground,
                    pickFile = {
                        val uri = withContext(Dispatchers.Main) {
                            suspendCancellableCoroutine { continuation ->
                                documentResult = { picked -> if (continuation.isActive) continuation.resume(picked) }
                                document.launch(PICKABLE_MIME_TYPES.toTypedArray())
                            }
                        }
                        if (uri == null) FilePickResult.Cancelled else withContext(Dispatchers.IO) { readPickedDocument(uri) }
                    },
                    saveFile = { name, mimeType, bytes ->
                        val uri = withContext(Dispatchers.Main) {
                            suspendCancellableCoroutine { continuation ->
                                createResult = { created -> if (continuation.isActive) continuation.resume(created) }
                                create.launch(name to mimeType)
                            }
                        }
                        if (uri == null) FileSaveResult.CANCELLED else withContext(Dispatchers.IO) { writeDocument(uri, bytes) }
                    },
                    openBackupFile = {
                        val uri = withContext(Dispatchers.Main) {
                            suspendCancellableCoroutine { continuation ->
                                documentResult = { picked -> if (continuation.isActive) continuation.resume(picked) }
                                document.launch(arrayOf("*/*"))
                            }
                        }
                        if (uri == null) {
                            FilePickResult.Cancelled
                        } else {
                            withContext(Dispatchers.IO) { readPickedDocument(uri, MAX_BACKUP_FILE_BYTES + 1) }
                        }
                    },
                    requestNotifications = {
                        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
                            checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
                        ) {
                            notifications.launch(Manifest.permission.POST_NOTIFICATIONS)
                        }
                    },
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

    /** Reads a picked document through the content resolver; the app never needs storage permissions. */
    private fun readPickedDocument(uri: Uri, readLimit: Int = PICK_READ_LIMIT): FilePickResult = runCatching {
        val name = contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { cursor ->
            if (cursor.moveToFirst()) cursor.getString(0) else null
        }.orEmpty()
        val type = contentResolver.getType(uri)?.takeUnless { it == "application/octet-stream" }
            ?: mimeTypeForFileName(name)
        val bytes = contentResolver.openInputStream(uri)?.use { it.readAtMost(readLimit) }
            ?: return FilePickResult.Unreadable
        FilePickResult.Picked(PickedFile(name, type, bytes))
    }.getOrElse { FilePickResult.Unreadable }

    /** Writes a document the user created with the system dialog, replacing any content it had. */
    private fun writeDocument(uri: Uri, bytes: ByteArray): FileSaveResult = runCatching {
        contentResolver.openOutputStream(uri, "wt")?.use { it.write(bytes) } ?: return FileSaveResult.FAILED
        FileSaveResult.SAVED
    }.getOrElse { FileSaveResult.FAILED }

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
        deepLinkOf(intent)?.let { deepLinks.value = it }
        val koin = dev.kira.app.di.currentKiraKoinOrNull() ?: return
        handleOAuthCallbackIntent(intent, koin.get<PlatformServices>().oauthBrowser)
        handleShareIntent(intent, koin.get<ShareIntakeBridge>())
    }

    /** Routes a claimed-HTTPS App Link callback into any pending OAuth sign-in (#106). */
    private fun handleOAuthCallbackIntent(intent: Intent?, browser: dev.kira.platform.oauth.OAuthBrowser) {
        if (intent?.action != Intent.ACTION_VIEW) return
        val uri = intent.data ?: return
        if (uri.scheme.equals("https", ignoreCase = true)) {
            browser.handleHttpsCallback(uri.toString())
        }
    }

    /** Only Kira's own notifications put a link here (an explicit intent to this activity); the app only navigates. */
    private fun deepLinkOf(intent: Intent?): String? =
        intent?.getStringExtra(KiraReminderReceiver.EXTRA_DEEP_LINK)?.takeIf { it.startsWith("kira://") }

    /** Reads a share off the main thread (a file can be up to 50 MB) and hands it to the open chat. */
    private fun handleShareIntent(intent: Intent?, bridge: ShareIntakeBridge) {
        if (intent?.action != Intent.ACTION_SEND && intent?.action != Intent.ACTION_SEND_MULTIPLE) return
        val context = applicationContext
        Thread({ bridge.submitAll(AndroidShareIntake.parseIntent(context, intent)) }, "kira-share-in").start()
    }

    private fun InputStream.readAtMost(limit: Int): ByteArray {
        val out = ByteArrayOutputStream()
        val buffer = ByteArray(64 * 1024)
        var total = 0
        while (total < limit) {
            val n = read(buffer, 0, minOf(buffer.size, limit - total))
            if (n < 0) break
            out.write(buffer, 0, n)
            total += n
        }
        return out.toByteArray()
    }

    private companion object {
        const val META_OAUTH_CALLBACK_HOST = "dev.kira.oauth.CALLBACK_HOST"

        /** The activity that hosts system prompts. Weak, so a destroyed activity is never kept alive. */
        @Volatile var current: WeakReference<MainActivity>? = null
    }
}

/** `ACTION_CREATE_DOCUMENT` with the suggested name and MIME type chosen per call: (name, MIME type). */
private class CreateTypedDocument : ActivityResultContract<Pair<String, String>, Uri?>() {
    override fun createIntent(context: Context, input: Pair<String, String>): Intent =
        Intent(Intent.ACTION_CREATE_DOCUMENT)
            .addCategory(Intent.CATEGORY_OPENABLE)
            .setType(input.second)
            .putExtra(Intent.EXTRA_TITLE, input.first)

    override fun parseResult(resultCode: Int, intent: Intent?): Uri? = intent?.data?.takeIf { resultCode == Activity.RESULT_OK }
}

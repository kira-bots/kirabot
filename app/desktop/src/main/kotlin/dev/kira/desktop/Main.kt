package dev.kira.desktop

import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.painter.ColorPainter
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Tray
import androidx.compose.ui.window.Window
import androidx.compose.ui.window.application
import androidx.compose.ui.window.isTraySupported
import androidx.compose.ui.window.rememberWindowState
import dev.kira.app.KiraApp
import dev.kira.app.KiraAppEvents
import dev.kira.app.di.PlatformServices
import dev.kira.app.di.startKiraOnce
import dev.kira.core.database.FileBlobStorage
import dev.kira.core.database.JvmEncryptedDriverFactory
import dev.kira.platform.audio.DesktopAudioIO
import dev.kira.platform.background.DesktopBackgroundScheduler
import dev.kira.platform.calendar.DesktopCalendarPort
import dev.kira.platform.keystore.DesktopSecretStores
import dev.kira.platform.notifications.DesktopLocalNotifier
import java.awt.event.WindowAdapter
import java.awt.event.WindowEvent
import java.io.File

/**
 * The desktop shell (T-R1-PLAT-02, Issue #7): boots Koin with real OS secret service, encrypted SQLite,
 * disk blob store, and tray/notification/audio adapters. Closing the window keeps Kira in the tray so
 * reminders can fire; Quit exits.
 */
fun main() {
    val dataDir = DesktopSecretStores.defaultAppDataDir()
    val dataDirFile = dataDir.toFile().apply { mkdirs() }
    val showGallery = System.getProperty("kira.debug")?.toBooleanStrictOrNull() == true

    startKiraOnce(
        PlatformServices(
            driverFactory = JvmEncryptedDriverFactory(dataDirFile),
            secrets = DesktopSecretStores.forCurrentOs(dataDir),
            blobs = FileBlobStorage(File(dataDirFile, "blobs")),
            notifier = DesktopLocalNotifier(),
            backgroundScheduler = DesktopBackgroundScheduler(),
            calendar = DesktopCalendarPort(),
            audio = DesktopAudioIO(),
            appVersion = "0.1.0",
        ),
    )

    application {
        var visible by remember { mutableStateOf(true) }
        val tray = isTraySupported
        if (tray) {
            Tray(
                icon = remember { ColorPainter(Color(0xFF3D5AFE)) },
                tooltip = "Kira",
                onAction = { visible = true },
                menu = {
                    Item("Open Kira", onClick = { visible = true })
                    Item("Quit", onClick = ::exitApplication)
                },
            )
        }
        Window(
            onCloseRequest = { if (tray) visible = false else exitApplication() },
            visible = visible,
            title = "Kira",
            state = rememberWindowState(width = 1100.dp, height = 760.dp),
        ) {
            // Retry a store open that failed while the OS secret service was locked (Issue #37).
            DisposableEffect(window) {
                val focus = object : WindowAdapter() {
                    override fun windowGainedFocus(e: WindowEvent?) = KiraAppEvents.notifyResumed()
                }
                window.addWindowFocusListener(focus)
                onDispose { window.removeWindowFocusListener(focus) }
            }
            KiraApp(showGallery = showGallery)
        }
    }
}

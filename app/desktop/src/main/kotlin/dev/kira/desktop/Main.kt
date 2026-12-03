package dev.kira.desktop

import dev.kira.app.MAX_BACKUP_FILE_BYTES
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Tray
import androidx.compose.ui.window.Window
import androidx.compose.ui.window.WindowPosition
import androidx.compose.ui.window.application
import androidx.compose.ui.window.isTraySupported
import androidx.compose.ui.window.rememberWindowState
import dev.kira.app.KiraApp
import dev.kira.app.KiraAppEvents
import dev.kira.app.di.PlatformServices
import dev.kira.app.di.startKiraOnce
import dev.kira.core.database.FileBlobStorage
import dev.kira.core.database.JvmEncryptedDriverFactory
import dev.kira.core.database.ProfileLock
import dev.kira.integrations.mcp.StdioMcpClient
import dev.kira.platform.audio.DesktopAudioIO
import dev.kira.platform.background.DesktopBackgroundScheduler
import dev.kira.platform.calendar.DesktopCalendarPort
import dev.kira.platform.keystore.DesktopSecretStores
import dev.kira.platform.notifications.DesktopLocalNotifier
import dev.kira.platform.oauth.DesktopOAuthBrowser
import java.awt.event.WindowAdapter
import java.awt.event.WindowEvent
import java.awt.GraphicsEnvironment
import java.io.File
import javax.swing.JOptionPane
import kotlin.system.exitProcess

/**
 * Crisp Cobalt-Blue Kira geometric spark icon for desktop window titlebar, taskbar, and system tray
 * (replaces the default Java coffee-cup icon on Windows and Linux).
 */
private class KiraBrandIconPainter : Painter() {
    override val intrinsicSize: Size = Size(128f, 128f)

    override fun DrawScope.onDraw() {
        val w = size.width
        val h = size.height
        drawRoundRect(
            color = Color(0xFF165DFC),
            cornerRadius = CornerRadius(w * 0.28f, h * 0.28f),
        )
        val cx = w / 2f
        val cy = h / 2f
        val spark = Path().apply {
            moveTo(cx, h * 0.16f)
            quadraticTo(cx + w * 0.06f, cy - h * 0.06f, w * 0.84f, cy)
            quadraticTo(cx + w * 0.06f, cy + h * 0.06f, cx, h * 0.84f)
            quadraticTo(cx - w * 0.06f, cy + h * 0.06f, w * 0.16f, cy)
            quadraticTo(cx - w * 0.06f, cy - h * 0.06f, cx, h * 0.16f)
            close()
        }
        drawPath(spark, color = Color.White)
    }
}

/**
 * The desktop shell (T-R1-PLAT-02, Issue #7): boots Koin with real OS secret service, encrypted SQLite,
 * disk blob store, and tray/notification/audio adapters. Closing the window keeps Kira in the tray so
 * reminders can fire; Quit exits.
 */
fun main() {
    val dataDir = DesktopSecretStores.defaultAppDataDir()
    val dataDirFile = dataDir.toFile().apply { mkdirs() }
    // One process per data directory (#126): a second one would treat the first one's live replies as left over from
    // a crash. It says Kira is already open and exits without touching the store.
    val profileLock = ProfileLock.tryAcquire(dataDirFile)
    if (profileLock == null) {
        if (!GraphicsEnvironment.isHeadless()) {
            JOptionPane.showMessageDialog(null, "Kira is already open. Use the window or the tray icon that is already running.", "Kira", JOptionPane.INFORMATION_MESSAGE)
        }
        System.err.println("Kira is already running for ${dataDirFile.path}")
        exitProcess(0)
    }
    Runtime.getRuntime().addShutdownHook(Thread { profileLock.close() })
    val showGallery = System.getProperty("kira.debug")?.toBooleanStrictOrNull() == true
    val seedPopulated = System.getProperty("kira.seedPopulated")?.toBooleanStrictOrNull() == true ||
        System.getenv("KIRA_UITEST_SEED") == "1"

    val secrets = DesktopSecretStores.forCurrentOs(dataDir)
    startKiraOnce(
        PlatformServices(
            driverFactory = JvmEncryptedDriverFactory(dataDirFile),
            secrets = secrets,
            blobs = FileBlobStorage(File(dataDirFile, "blobs")),
            notifier = DesktopLocalNotifier(),
            backgroundScheduler = DesktopBackgroundScheduler(),
            calendar = DesktopCalendarPort(),
            audio = DesktopAudioIO(),
            appVersion = "0.1.0",
            oauthBrowser = DesktopOAuthBrowser(),
            mcpStdio = StdioMcpClient(secrets),
        ),
    )

    application {
        var visible by remember { mutableStateOf(true) }
        val appIcon = remember { KiraBrandIconPainter() }
        val tray = isTraySupported
        if (tray) {
            Tray(
                icon = appIcon,
                tooltip = "Kira",
                onAction = { visible = true },
                menu = {
                    Item("Open Kira", onClick = { visible = true })
                    Item("Quit", onClick = ::exitApplication)
                },
            )
        }
        val windowState = rememberWindowState(
            width = 980.dp,
            height = 680.dp,
            position = WindowPosition.Aligned(Alignment.Center),
        )
        Window(
            onCloseRequest = { if (tray) visible = false else exitApplication() },
            visible = visible,
            title = "Kira",
            icon = appIcon,
            state = windowState,
        ) {
            // Retry a store open that failed while the OS secret service was locked (Issue #37).
            DisposableEffect(window) {
                val focus = object : WindowAdapter() {
                    override fun windowGainedFocus(e: WindowEvent?) = KiraAppEvents.notifyResumed()
                }
                window.addWindowFocusListener(focus)
                onDispose { window.removeWindowFocusListener(focus) }
            }
            KiraApp(
                showGallery = showGallery,
                seedPopulated = seedPopulated,
                voiceForeground = visible && !windowState.isMinimized,
                pickFile = { pickDesktopFile(window, "Kira") },
                saveFile = { name, _, bytes -> saveDesktopFile(window, "Kira", name, bytes) },
                openBackupFile = { pickDesktopFile(window, "Kira", readLimit = MAX_BACKUP_FILE_BYTES + 1) },
            )
        }
    }
}

package dev.kira.desktop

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

/**
 * The desktop shell (T-R1-PLAT-02): one window plus a tray or menu-bar entry where the OS has one. Closing
 * the window keeps Kira in the tray so reminders can fire (T-R1-NOTIF-*); Quit exits.
 */
fun main() = application {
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
        KiraApp()
    }
}

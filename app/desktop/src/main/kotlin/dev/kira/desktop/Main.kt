package dev.kira.desktop

import androidx.compose.ui.window.Window
import androidx.compose.ui.window.application
import dev.kira.app.KiraApp

fun main() = application {
    Window(onCloseRequest = ::exitApplication, title = "Kira") {
        KiraApp()
    }
}

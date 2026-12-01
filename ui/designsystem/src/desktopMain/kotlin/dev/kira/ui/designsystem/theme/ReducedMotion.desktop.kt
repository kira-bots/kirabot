package dev.kira.ui.designsystem.theme

import androidx.compose.runtime.Composable
import java.util.concurrent.TimeUnit

/** macOS keeps "Reduce motion" in the universal-access defaults; read once, and treated as off if unreadable. */
private val macReducesMotion: Boolean by lazy {
    if (!System.getProperty("os.name").orEmpty().startsWith("Mac")) return@lazy false
    runCatching {
        val process = ProcessBuilder("defaults", "read", "com.apple.universalaccess", "reduceMotion")
            .redirectErrorStream(true)
            .start()
        if (!process.waitFor(2, TimeUnit.SECONDS)) {
            process.destroy()
            return@runCatching false
        }
        process.inputStream.bufferedReader().readText().trim() == "1"
    }.getOrDefault(false)
}

@Composable
actual fun systemReducesMotion(): Boolean = macReducesMotion

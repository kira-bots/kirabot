package dev.kira.core.logging

import android.util.Log

internal actual fun platformConsoleLog(level: LogLevel, tag: String, message: String) {
    val fullTag = "Kira/$tag"
    runCatching {
        when (level) {
            LogLevel.DEBUG -> Log.d(fullTag, message)
            LogLevel.INFO -> Log.i(fullTag, message)
            LogLevel.WARN -> Log.w(fullTag, message)
            LogLevel.ERROR -> Log.e(fullTag, message)
        }
    }
}

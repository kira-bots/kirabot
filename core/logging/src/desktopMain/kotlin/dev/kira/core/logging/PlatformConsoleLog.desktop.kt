package dev.kira.core.logging

internal actual fun platformConsoleLog(level: LogLevel, tag: String, message: String) {
    runCatching {
        if (level == LogLevel.WARN || level == LogLevel.ERROR || System.getenv("KIRA_DIAG_LOG") == "1") {
            System.err.println("[Kira/${level.name}/$tag] $message")
        }
    }
}

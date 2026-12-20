package dev.kira.core.logging

internal actual fun platformConsoleLog(level: LogLevel, tag: String, message: String) {
    // Kotlin/Native println writes UTF-8 directly without C varargs / ObjC NSLog %@ bridging traps on arm64.
    runCatching {
        println("[Kira/${level.name}/$tag] $message")
    }
}

package dev.kira.core.logging

import platform.Foundation.NSLog

internal actual fun platformConsoleLog(level: LogLevel, tag: String, message: String) {
    NSLog("%@", "[Kira/${level.name}/$tag] $message")
}

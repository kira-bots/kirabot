package dev.kira.core.logging

import dev.kira.core.common.SimpleLock

internal expect fun platformConsoleLog(level: LogLevel, tag: String, message: String)

/**
 * Process-wide structured diagnostic logger. Every line is redacted via [LogRedactor],
 * mirrored into the active [LogRingBuffer] (for in-app Diagnostics export), and emitted
 * to the native platform console (`NSLog` on iOS, `android.util.Log` on Android, stderr on Desktop).
 */
object KiraLog {
    private val lock = SimpleLock()
    private var ringBuffer: LogRingBuffer? = null

    fun attach(buffer: LogRingBuffer) {
        lock.withLock { ringBuffer = buffer }
    }

    fun d(tag: String, message: String) = emit(LogLevel.DEBUG, tag, message)
    fun i(tag: String, message: String) = emit(LogLevel.INFO, tag, message)
    fun w(tag: String, message: String) = emit(LogLevel.WARN, tag, message)
    fun e(tag: String, message: String, error: Throwable? = null) {
        val detail = if (error != null) "$message (${error::class.simpleName}: ${error.message.orEmpty()})" else message
        emit(LogLevel.ERROR, tag, detail)
    }

    private fun emit(level: LogLevel, tag: String, message: String) {
        val safeTag = LogRedactor.redact(tag).take(64)
        val safeMsg = LogRedactor.redact(message).take(2_048)
        lock.withLock { ringBuffer }?.log(level, safeTag, safeMsg)
        platformConsoleLog(level, safeTag, safeMsg)
    }
}

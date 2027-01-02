package dev.kira.ui.designsystem.components

actual class UiCacheLock actual constructor() {
    private val monitor = Any()

    actual fun <T> withLock(block: () -> T): T = synchronized(monitor) { block() }
}

package dev.kira.ui.designsystem.components

import platform.Foundation.NSRecursiveLock

actual class UiCacheLock actual constructor() {
    private val lock = NSRecursiveLock()

    actual fun <T> withLock(block: () -> T): T {
        lock.lock()
        try {
            return block()
        } finally {
            lock.unlock()
        }
    }
}

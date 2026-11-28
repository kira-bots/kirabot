package dev.kira.core.common

import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.addressOf
import kotlinx.cinterop.usePinned
import platform.Foundation.NSRecursiveLock
import platform.Security.SecRandomCopyBytes
import platform.Security.errSecSuccess
import platform.Security.kSecRandomDefault
import kotlin.random.Random

/** Kernel-backed recursive lock on iOS (replaces busy spin-lock to avoid priority inversion; Issue #31). */
actual class SimpleLock actual constructor() {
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

actual object SecureRandomSource {
    actual val random: Random = SecRandom
}

/** [Random] backed by the Security framework's CSPRNG. */
@OptIn(ExperimentalForeignApi::class)
private object SecRandom : Random() {
    override fun nextBits(bitCount: Int): Int {
        val bytes = ByteArray(4)
        bytes.usePinned { pinned ->
            check(SecRandomCopyBytes(kSecRandomDefault, 4u, pinned.addressOf(0)) == errSecSuccess) {
                "SecRandomCopyBytes failed"
            }
        }
        val value = (bytes[0].toInt() and 0xFF shl 24) or (bytes[1].toInt() and 0xFF shl 16) or
            (bytes[2].toInt() and 0xFF shl 8) or (bytes[3].toInt() and 0xFF)
        return value ushr (32 - bitCount) and (-bitCount shr 31)
    }
}

package dev.kira.core.common

import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.addressOf
import kotlinx.cinterop.usePinned
import platform.Security.SecRandomCopyBytes
import platform.Security.errSecSuccess
import platform.Security.kSecRandomDefault
import kotlin.concurrent.AtomicInt
import kotlin.random.Random

actual class SimpleLock actual constructor() {
    private val state = AtomicInt(0)

    actual fun <T> withLock(block: () -> T): T {
        while (!state.compareAndSet(0, 1)) {
            // Short critical sections only (ID generation); spinning is acceptable here.
        }
        try {
            return block()
        } finally {
            state.value = 0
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

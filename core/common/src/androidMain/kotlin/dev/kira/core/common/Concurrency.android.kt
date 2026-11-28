package dev.kira.core.common

import java.security.SecureRandom
import kotlin.random.Random
import kotlin.random.asKotlinRandom

actual class SimpleLock actual constructor() {
    private val monitor = Any()

    actual fun <T> withLock(block: () -> T): T = synchronized(monitor) { block() }
}

actual object SecureRandomSource {
    actual val random: Random = SecureRandom().asKotlinRandom()
}

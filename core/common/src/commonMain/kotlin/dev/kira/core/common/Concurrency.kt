package dev.kira.core.common

import kotlin.random.Random

/** A small mutual-exclusion lock usable from common code (JVM monitor, or an atomic spin lock on Native). */
expect class SimpleLock() {
    fun <T> withLock(block: () -> T): T
}

/** Cryptographically secure randomness from the platform. */
expect object SecureRandomSource {
    val random: Random
}

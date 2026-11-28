package dev.kira.core.common

import kotlin.time.Clock
import kotlin.time.ExperimentalTime

/**
 * Wall-clock time in milliseconds since the Unix epoch (architecture §3). Services take a [KiraClock] instead
 * of reading the system clock, so tests control time.
 */
fun interface KiraClock {
    fun nowMillis(): Long

    companion object {
        @OptIn(ExperimentalTime::class)
        val System: KiraClock = KiraClock { Clock.System.now().toEpochMilliseconds() }
    }
}

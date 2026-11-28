package dev.kira.core.common

import kotlin.random.Random
import kotlin.time.Clock
import kotlin.time.ExperimentalTime

/**
 * ULID generator (https://github.com/ulid/spec): 48-bit millisecond time plus 80 random bits, Crockford base32.
 *
 * Monotonic within one generator: IDs created in the same millisecond increment the random part, so IDs
 * from one process always sort in creation order (architecture §3). Use one instance per process.
 */
@OptIn(ExperimentalTime::class)
class UlidFactory(
    private val nowMillis: () -> Long = { Clock.System.now().toEpochMilliseconds() },
    private val random: Random = SecureRandomSource.random,
) {
    private var lastMillis = -1L
    private val lastRandom = IntArray(RANDOM_CHARS)

    fun next(): String = synchronizedNext()

    private fun synchronizedNext(): String = lock.withLock {
        var millis = nowMillis()
        require(millis in 0..MAX_TIME) { "ULID time out of range: $millis" }
        if (millis <= lastMillis) {
            millis = lastMillis
            incrementRandom()
        } else {
            lastMillis = millis
            for (i in 0 until RANDOM_CHARS) lastRandom[i] = random.nextInt(BASE)
        }
        buildString(LENGTH) {
            var t = millis
            val time = CharArray(TIME_CHARS)
            for (i in TIME_CHARS - 1 downTo 0) {
                time[i] = ALPHABET[(t % BASE).toInt()]
                t /= BASE
            }
            append(time.concatToString())
            for (v in lastRandom) append(ALPHABET[v])
        }
    }

    private fun incrementRandom() {
        for (i in RANDOM_CHARS - 1 downTo 0) {
            if (lastRandom[i] < BASE - 1) {
                lastRandom[i]++
                return
            }
            lastRandom[i] = 0
        }
        error("ULID random component overflow within one millisecond")
    }

    private val lock = SimpleLock()

    companion object {
        const val LENGTH = 26
        private const val TIME_CHARS = 10
        private const val RANDOM_CHARS = 16
        private const val BASE = 32
        private const val MAX_TIME = (1L shl 48) - 1
        private const val ALPHABET = "0123456789ABCDEFGHJKMNPQRSTVWXYZ"

        private val pattern = Regex("^[0-7][0-9A-HJKMNP-TV-Z]{25}$")

        fun isValid(value: String): Boolean = pattern.matches(value)

        /** Milliseconds since the Unix epoch encoded in [ulid]. */
        fun timestampOf(ulid: String): Long {
            require(isValid(ulid)) { "Not a ULID" }
            return ulid.take(TIME_CHARS).fold(0L) { acc, c -> acc * BASE + ALPHABET.indexOf(c) }
        }
    }
}

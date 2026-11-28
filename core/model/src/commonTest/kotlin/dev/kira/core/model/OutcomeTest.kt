package dev.kira.core.model

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class OutcomeTest {
    @Test fun mapAndFlatMapPassFailuresThrough() {
        val failure: Outcome<Int> = KiraError.Network("timeout").asFailure()
        assertEquals(failure, failure.map { it + 1 })
        assertEquals(failure, failure.flatMap { (it + 1).asSuccess() })
        assertEquals(3, 2.asSuccess().map { it + 1 }.getOrNull())
        assertNull(failure.getOrNull())
    }

    @Test fun retryabilityFollowsTheErrorKind() {
        assertTrue(KiraError.Network().retryable)
        assertTrue(KiraError.RateLimit(retryAfterMillis = 1_000).retryable)
        assertFalse(KiraError.Auth().retryable)
        assertFalse(KiraError.Policy().retryable)
        assertFalse(KiraError.Cancelled.retryable)
    }
}

package dev.kira.core.net

import dev.kira.core.model.KiraError
import dev.kira.core.model.Outcome
import dev.kira.security.net.DenialReason
import dev.kira.security.net.EgressDeniedException
import dev.kira.security.net.NetError
import dev.kira.security.net.NetOutcome
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertTrue

class KiraNetBridgeTest {
    @Test
    fun mapsNetErrorsAndOutcomesToKiraTypes() {
        val ok = NetOutcome.Success("hello").toKiraOutcome()
        assertEquals(Outcome.Success("hello"), ok)

        val denied = EgressDeniedException(DenialReason.NON_PUBLIC_ADDRESS, "127.0.0.1").toKiraError()
        assertIs<KiraError.Policy>(denied)

        val rateLimited = NetError.RateLimit(retryAfterMillis = 5_000, detail = "HTTP 429").toKiraError()
        assertEquals(KiraError.RateLimit(retryAfterMillis = 5_000, detail = "HTTP 429"), rateLimited)

        assertTrue(isTransientNetworkFailure(KiraError.Network("Network connection was reset by peer")))
        assertFalse(isTransientNetworkFailure(KiraError.Network("SPKI pin mismatch")))
    }
}

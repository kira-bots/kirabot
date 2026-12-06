package dev.kira.platform.oauth

import kotlinx.coroutines.async
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Positive and refusal tests for mobile claimed-HTTPS OAuth callback routing (#106). */
class HttpsCallbackRouterTest {
    @Test fun configNormalizesValidHostsAndRejectsPlaceholdersAndUnsafeValues() {
        assertEquals("links.example.test", HttpsCallbackConfig.normalizeHost("  LINKS.Example.Test "))
        assertNotNull(HttpsCallbackConfig.fromHostOrNull("links.example.test"))

        val rejected = listOf(
            null,
            "",
            "   ",
            HttpsCallbackConfig.PLACEHOLDER_HOST,
            "sub.invalid",
            "localhost",
            "127.0.0.1",
            "::1",
            "app.localhost",
            "https://links.example.test",
            "links.example.test:443",
            "links.example.test/kira/t3/callback",
            "user@links.example.test",
            "singlelabel",
            "bad host.example",
        )
        rejected.forEach { raw ->
            assertNull(HttpsCallbackConfig.fromHostOrNull(raw), "must reject '$raw'")
        }
        assertFailsWith<IllegalArgumentException> { HttpsCallbackConfig(HttpsCallbackConfig.PLACEHOLDER_HOST) }
        assertFailsWith<IllegalArgumentException> {
            HttpsCallbackConfig("links.example.test", allowedPaths = setOf("/kira/../bad"))
        }
    }

    @Test fun deliversMatchingCallbackAndRefusesReplay() = runTest {
        val router = HttpsCallbackRouter(HttpsCallbackConfig("links.example.test"))
        val openedUrls = mutableListOf<String>()
        val session = assertNotNull(router.openSession("/kira/t3/callback", launchBrowser = { openedUrls += it; true }))
        assertEquals("https://links.example.test/kira/t3/callback", session.redirectUri)

        val pending = async { session.authorize("https://t3.example.test/authorize?state=st-1", "Done") }
        testScheduler.runCurrent()
        assertEquals(listOf("https://t3.example.test/authorize?state=st-1"), openedUrls)

        val delivered = router.deliver("https://LINKS.example.test/kira/t3/callback?code=abc%20123&state=st-1#frag")
        assertEquals(HttpsCallbackDelivery.Delivered("/kira/t3/callback"), delivered)
        assertEquals(mapOf("code" to "abc 123", "state" to "st-1"), pending.await())

        // Replaying the same callback after completion must be refused.
        assertEquals(
            HttpsCallbackDelivery.Refused(HttpsCallbackDelivery.RefusalReason.NO_PENDING_SESSION),
            router.deliver("https://links.example.test/kira/t3/callback?code=abc%20123&state=st-1"),
        )
    }

    @Test fun refusesSpoofedSchemeHostPortPathMissingParamsAndPathMismatchWithoutBreakingPendingSession() = runTest {
        val router = HttpsCallbackRouter(HttpsCallbackConfig("links.example.test"))
        assertNull(router.openSession("/unlisted/callback", launchBrowser = { true }))

        // Unsolicited callback with no pending session is refused.
        assertEquals(
            HttpsCallbackDelivery.Refused(HttpsCallbackDelivery.RefusalReason.NO_PENDING_SESSION),
            router.deliver("https://links.example.test/kira/t3/callback?code=early&state=s"),
        )

        val session = assertNotNull(router.openSession("/kira/t3/callback", launchBrowser = { true }))
        val pending = async { session.authorize("https://t3.example.test/authorize", "Done") }
        testScheduler.runCurrent()

        val refusals = listOf(
            "http://links.example.test/kira/t3/callback?code=1&state=s" to HttpsCallbackDelivery.RefusalReason.INVALID_SCHEME,
            "kira://links.example.test/kira/t3/callback?code=1&state=s" to HttpsCallbackDelivery.RefusalReason.INVALID_SCHEME,
            "https://evil.example.test/kira/t3/callback?code=1&state=s" to HttpsCallbackDelivery.RefusalReason.WRONG_HOST,
            "https://evil.links.example.test/kira/t3/callback?code=1&state=s" to HttpsCallbackDelivery.RefusalReason.WRONG_HOST,
            "https://links.example.test@evil.example.test/kira/t3/callback?code=1&state=s" to HttpsCallbackDelivery.RefusalReason.WRONG_HOST,
            "https://links.example.test:8443/kira/t3/callback?code=1&state=s" to HttpsCallbackDelivery.RefusalReason.NON_DEFAULT_PORT,
            "https://links.example.test/other/path?code=1&state=s" to HttpsCallbackDelivery.RefusalReason.PATH_NOT_ALLOWED,
            "https://links.example.test/kira/t3/../mcp/callback?code=1&state=s" to HttpsCallbackDelivery.RefusalReason.PATH_NOT_ALLOWED,
            "https://links.example.test/kira/t3/callback?state=only" to HttpsCallbackDelivery.RefusalReason.MISSING_OAUTH_PARAMS,
            "https://links.example.test/kira/mcp/callback?code=wrongpath&state=s" to HttpsCallbackDelivery.RefusalReason.PATH_MISMATCH,
        )
        refusals.forEach { (url, reason) ->
            assertEquals(HttpsCallbackDelivery.Refused(reason), router.deliver(url), "expected $reason for $url")
        }

        // None of the refused attempts consumed or broke the legitimate pending session.
        assertEquals(
            HttpsCallbackDelivery.Delivered("/kira/t3/callback"),
            router.deliver("https://links.example.test/kira/t3/callback?error=access_denied&state=s"),
        )
        assertEquals(mapOf("error" to "access_denied", "state" to "s"), pending.await())
    }

    @Test fun cancelActiveAndCloseClearPendingSession() = runTest {
        val router = HttpsCallbackRouter(HttpsCallbackConfig("links.example.test"))
        var closed = 0
        val session = assertNotNull(router.openSession("/kira/t3/callback", launchBrowser = { true }, onClose = { closed++ }))
        val pending = async { session.authorize("https://t3.example.test/authorize", "Done") }
        testScheduler.runCurrent()

        router.cancelActive()
        assertNull(pending.await())
        assertTrue(closed >= 1)
        assertEquals(
            HttpsCallbackDelivery.Refused(HttpsCallbackDelivery.RefusalReason.NO_PENDING_SESSION),
            router.deliver("https://links.example.test/kira/t3/callback?code=late&state=s"),
        )
    }
}

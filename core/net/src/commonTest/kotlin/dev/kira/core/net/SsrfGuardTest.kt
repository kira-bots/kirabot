package dev.kira.core.net

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs

class SsrfGuardTest {
    private val dns = mapOf(
        "example.com" to listOf("93.184.215.14"),
        "dual.example.com" to listOf("93.184.215.14", "2606:2800:21f:cb07:6820:80da:af6b:8b2c"),
        "sneaky.example.com" to listOf("93.184.215.14", "10.0.0.5"), // one private answer poisons the set
        "metadata.example.com" to listOf("169.254.169.254"),
        "v6-loopback.example.com" to listOf("::1"),
        "nas.example.com" to listOf("192.168.1.20"),
    )
    private val resolver = HostResolver { host ->
        dns[host]?.map { IpAddress.parse(it)!! } ?: throw HostResolutionException("NXDOMAIN $host")
    }

    private fun guard(allowed: Set<String> = emptySet()) = SsrfGuard(resolver, { allowed })

    private fun blocked(host: String, reason: DenialReason, g: SsrfGuard = guard()) {
        val r = g.checkHostBlocking(host)
        assertIs<GuardResult.Blocked>(r, host)
        assertEquals(reason, r.reason, host)
    }

    @Test fun allowsPublicHostsAndReturnsTheAddressesToPin() {
        val r = guard().checkHostBlocking("Dual.Example.com.")
        assertIs<GuardResult.Allowed>(r)
        assertEquals(2, r.addresses.size)
    }

    @Test fun blocksLocalNamesBeforeResolving() {
        listOf("localhost", "api.localhost", "printer.local", "metadata.google.internal", "router.lan", "intranet")
            .forEach { blocked(it, DenialReason.BLOCKED_HOST_NAME) }
    }

    @Test fun blocksAlternateNumericEncodings() {
        listOf("2130706433", "0x7f.1", "0177.0.0.1", "127.1").forEach { blocked(it, DenialReason.BLOCKED_HOST_NAME) }
    }

    @Test fun blocksNonPublicLiteralsAndResolutions() {
        listOf("127.0.0.1", "169.254.169.254", "::1", "::ffff:10.0.0.1", "0.0.0.0", "[fd00::1]")
            .forEach { blocked(it, DenialReason.NON_PUBLIC_ADDRESS) }
        blocked("metadata.example.com", DenialReason.NON_PUBLIC_ADDRESS)
        blocked("v6-loopback.example.com", DenialReason.NON_PUBLIC_ADDRESS)
        blocked("sneaky.example.com", DenialReason.NON_PUBLIC_ADDRESS)
        blocked("nas.example.com", DenialReason.NON_PUBLIC_ADDRESS)
        blocked("missing.example.com", DenialReason.RESOLUTION_FAILED)
    }

    @Test fun userAllowedLocalHostsPass() {
        assertIs<GuardResult.Allowed>(guard(setOf("nas.example.com")).checkHostBlocking("nas.example.com"))
        assertIs<GuardResult.Allowed>(guard(setOf("127.0.0.1")).checkHostBlocking("127.0.0.1"))
    }

    @Test fun onlyWebSchemesAreAllowed() {
        val r = guard().checkBlocking(Origin("wss", "example.com", 443))
        assertIs<GuardResult.Blocked>(r)
        assertEquals(DenialReason.UNSUPPORTED_SCHEME, r.reason)
    }
}

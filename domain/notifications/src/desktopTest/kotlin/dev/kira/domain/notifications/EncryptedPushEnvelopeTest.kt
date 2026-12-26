package dev.kira.domain.notifications

import dev.kira.security.crypto.SymmetricCrypto
import dev.kira.core.model.KiraError
import dev.kira.core.model.Outcome
import dev.kira.security.net.AllowedDestination
import dev.kira.security.net.EgressBroker
import dev.kira.security.net.EgressLogEntry
import dev.kira.security.net.EgressLogSink
import dev.kira.security.net.EgressPurpose
import dev.kira.security.net.Origin
import dev.kira.security.net.DestinationPolicy
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.content.OutgoingContent
import io.ktor.http.headersOf
import kotlinx.coroutines.test.runTest
import kotlin.io.encoding.Base64
import kotlin.io.encoding.ExperimentalEncodingApi
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertTrue

@OptIn(ExperimentalEncodingApi::class)
class EncryptedPushEnvelopeTest {
    @Test fun encryptDecryptRoundTripFixedBucketPaddingAndAadTamperRejection() = runTest {
        val key = ByteArray(SymmetricCrypto.KEY_BYTES) { (it * 7 + 3).toByte() }
        val handle = "sealed-opaque-push-handle-v1"
        val kid = "push-key-01"

        val smallPayload = PushNotificationPayload(
            kind = "approval",
            title = "Approve shell command",
            body = "Run pytest on staging?",
            deepLink = "kira://approvals/eff-42",
            category = PushNotificationPayload.CATEGORY_HITL_APPROVAL,
            effectId = "eff-42",
            createdAt = 1_760_000_000_000L,
        )
        val mediumPayload = smallPayload.copy(body = "A".repeat(260))
        val largePayload = smallPayload.copy(body = "B".repeat(520))
        val oversizedPayload = smallPayload.copy(body = "C".repeat(1024))

        // Verify exact fixed-bucket ciphertext sizes: 12B nonce + bucket + 16B Poly1305 tag!
        val sealedSmall = assertIs<Outcome.Success<SealedPushEnvelope>>(
            EncryptedPushEnvelope.seal(smallPayload, key, kid, handle, epoch = 1, counter = 1L),
        ).value
        val sealedMed = assertIs<Outcome.Success<SealedPushEnvelope>>(
            EncryptedPushEnvelope.seal(mediumPayload, key, kid, handle, epoch = 1, counter = 2L),
        ).value
        val sealedLarge = assertIs<Outcome.Success<SealedPushEnvelope>>(
            EncryptedPushEnvelope.seal(largePayload, key, kid, handle, epoch = 1, counter = 3L),
        ).value

        assertEquals(12 + 256 + 16, Base64.decode(sealedSmall.sealedBase64).size)
        assertEquals(12 + 512 + 16, Base64.decode(sealedMed.sealedBase64).size)
        assertEquals(12 + 1024 + 16, Base64.decode(sealedLarge.sealedBase64).size)

        // Oversized payload > 1022B rejected cleanly
        val tooBig = EncryptedPushEnvelope.seal(oversizedPayload, key, kid, handle, epoch = 1, counter = 4L)
        assertIs<Outcome.Failure>(tooBig)
        assertIs<KiraError.InvalidRequest>(tooBig.error)

        // Roundtrip base64 wire format
        val wireB64 = EncryptedPushEnvelope.encodeEnvelopeBase64(sealedSmall)
        assertFalse(Base64.decode(wireB64).decodeToString().contains("Approve shell command"))
        val opened = assertIs<Outcome.Success<PushNotificationPayload>>(
            EncryptedPushEnvelope.openFromBase64(wireB64, key, handle),
        ).value
        assertEquals(smallPayload, opened)

        // AAD tamper rejection: wrong push_handle
        val wrongHandle = EncryptedPushEnvelope.open(sealedSmall, key, "different-handle")
        assertIs<Outcome.Failure>(wrongHandle)
        assertIs<KiraError.Auth>(wrongHandle.error)

        // AAD tamper rejection: modified kid
        val wrongKid = EncryptedPushEnvelope.open(sealedSmall.copy(kid = "other-kid"), key, handle)
        assertIs<Outcome.Failure>(wrongKid)
        assertIs<KiraError.Auth>(wrongKid.error)

        // Header nonce tamper rejection: modified counter
        val wrongCounter = EncryptedPushEnvelope.open(sealedSmall.copy(counter = 99L), key, handle)
        assertIs<Outcome.Failure>(wrongCounter)
        assertIs<KiraError.Auth>(wrongCounter.error)

        // Ciphertext bitflip rejection
        val rawSealed = Base64.decode(sealedSmall.sealedBase64)
        rawSealed[rawSealed.lastIndex] = (rawSealed[rawSealed.lastIndex].toInt() xor 0x01).toByte()
        val flipped = EncryptedPushEnvelope.open(sealedSmall.copy(sealedBase64 = Base64.encode(rawSealed)), key, handle)
        assertIs<Outcome.Failure>(flipped)
        assertIs<KiraError.Auth>(flipped.error)

        // Replay guard enforces strictly increasing (epoch, counter)
        val guard = PushNonceReplayGuard()
        assertTrue(guard.accept(kid, 1, 1L))
        assertFalse(guard.accept(kid, 1, 1L))
        assertFalse(guard.accept(kid, 1, 0L))
        assertTrue(guard.accept(kid, 1, 2L))
        assertTrue(guard.accept(kid, 2, 0L))
        assertFalse(guard.accept(kid, 1, 999L))
    }

    @Test fun relayAndUnifiedPushTransportsRouteStrictlyThroughEgressBroker() = runTest {
        val relayOrigin = Origin("https", "push.kira.example", 443)
        val ntfyOrigin = Origin("https", "ntfy.example.org", 443)
        val logged = mutableListOf<EgressLogEntry>()
        val receivedBodies = mutableListOf<Pair<String, String>>()

        val mockEngine = MockEngine { req ->
            val bodyStr = when (val b = req.body) {
                is OutgoingContent.ByteArrayContent -> b.bytes().decodeToString()
                else -> ""
            }
            receivedBodies += req.url.toString() to bodyStr
            when (req.url.encodedPath) {
                "/v1/register" -> respond(
                    """{"push_handle":"opaque-handle-xyz","expires_at":1900000000}""",
                    HttpStatusCode.OK,
                    headersOf(HttpHeaders.ContentType, ContentType.Application.Json.toString()),
                )
                "/v1/push", "/up-topic-123" -> respond("""{"ok":true}""", HttpStatusCode.OK)
                else -> respond("", HttpStatusCode.NotFound)
            }
        }
        val broker = EgressBroker(
            policy = DestinationPolicy(
                listOf(
                    AllowedDestination(relayOrigin, setOf(EgressPurpose.PUSH_RELAY), label = "Push relay"),
                    AllowedDestination(ntfyOrigin, setOf(EgressPurpose.PUSH_RELAY), label = "UnifiedPush ntfy"),
                ),
            ),
            log = EgressLogSink { logged += it },
            engines = { mockEngine },
        )
        try {
            val transport = RelayPushTransport(broker, "https://push.kira.example")

            // 1. APNs/FCM via zero-knowledge relay
            val apnsReg = assertIs<Outcome.Success<PushRegistration>>(
                transport.register(PushTransportKind.APNS, "deadbeefapnstoken", "dev.kira.app", "kid-1", sandbox = true),
            ).value
            assertEquals("opaque-handle-xyz", apnsReg.endpointOrHandle)
            assertIs<Outcome.Success<Unit>>(transport.sendEncrypted(apnsReg, "ZW52ZWxvcGUtYjY0"))

            // 2. UnifiedPush (ntfy/Sunup/NextPush) directly without central relay registration
            val upReg = assertIs<Outcome.Success<PushRegistration>>(
                transport.register(
                    PushTransportKind.UNIFIED_PUSH,
                    "https://ntfy.example.org/up-topic-123",
                    "dev.kira.app",
                    "kid-1",
                    unifiedPushDistributor = "ntfy",
                ),
            ).value
            assertEquals("ntfy", upReg.unifiedPushDistributor)
            assertIs<Outcome.Success<Unit>>(transport.sendEncrypted(upReg, "ZW52ZWxvcGUtYjY0"))

            assertEquals(3, logged.size)
            assertTrue(logged.all { it.purpose == EgressPurpose.PUSH_RELAY })
            assertTrue(receivedBodies.any { it.first == "https://ntfy.example.org/up-topic-123" && it.second == "ZW52ZWxvcGUtYjY0" })
        } finally {
            broker.close()
        }
    }

    @Test fun daemonPushMetadataFieldsRoundTripAndEventDedupeCapsAt256() = runTest {
        val key = ByteArray(SymmetricCrypto.KEY_BYTES) { (it * 13 + 5).toByte() }
        val handle = "opaque-daemon-push-handle"
        val payload = PushNotificationPayload(
            kind = "routine.completed",
            title = "سعر البيتكوين",
            body = "BTC/USD = $44,788.24 من oblien",
            deepLink = "kira://chat/chat-99?space=space-7",
            category = "daemon_schedule",
            eventId = PushEventDedupe.canonicalDaemonEventId("oblien-node", 42L),
            spaceId = "space-7",
            chatId = "chat-99",
            daemonNodeId = "oblien-node",
            seq = 42L,
            createdAt = 1_760_000_001_000L,
        )
        val sealed = assertIs<Outcome.Success<SealedPushEnvelope>>(
            EncryptedPushEnvelope.seal(payload, key, "kid-d1", handle, epoch = 1, counter = 1L),
        ).value
        val wire = EncryptedPushEnvelope.encodeEnvelopeBase64(sealed)
        val opened = assertIs<Outcome.Success<PushNotificationPayload>>(
            EncryptedPushEnvelope.openFromBase64(wire, key, handle),
        ).value
        assertEquals(payload, opened)
        assertEquals("daemon:oblien-node:42", opened.eventId)
        assertEquals("space-7", opened.spaceId)
        assertEquals("chat-99", opened.chatId)

        // Reopen dedupe: once NSE marks canonical eventId, foreground catch-up must suppress OS duplicate!
        val seen = LinkedHashSet<String>()
        assertTrue(PushEventDedupe.shouldNotifyAndMark(seen, "daemon:oblien-node:42", "daemon-event:oblien-node:42"))
        assertFalse(PushEventDedupe.shouldNotifyAndMark(seen, "daemon:oblien-node:42", "daemon-event:oblien-node:42"))
        assertFalse(PushEventDedupe.shouldNotifyAndMark(seen, "daemon:oblien-node:42"))

        // Bounded at DEFAULT_MAX_ENTRIES (256)
        repeat(300) { idx ->
            PushEventDedupe.shouldNotifyAndMark(seen, "daemon:oblien-node:${idx + 100}")
        }
        assertTrue(seen.size <= PushEventDedupe.DEFAULT_MAX_ENTRIES)
        val encoded = PushEventDedupe.encodeSeenIds(seen)
        assertEquals(seen, PushEventDedupe.parseSeenIds(encoded))
    }
}

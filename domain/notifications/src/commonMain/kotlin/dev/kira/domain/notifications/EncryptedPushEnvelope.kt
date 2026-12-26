package dev.kira.domain.notifications

import dev.kira.core.common.KiraClock
import dev.kira.core.common.SimpleLock
import dev.kira.security.crypto.Sha256
import dev.kira.security.crypto.SymmetricCrypto
import dev.kira.core.model.KiraError
import dev.kira.core.model.Outcome
import dev.kira.security.net.EgressBroker
import dev.kira.security.net.EgressPurpose
import dev.kira.security.net.Origin
import io.ktor.client.request.post
import io.ktor.client.request.setBody
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.content.ByteArrayContent
import io.ktor.http.content.TextContent
import io.ktor.http.isSuccess
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put
import kotlin.io.encoding.Base64
import kotlin.io.encoding.ExperimentalEncodingApi

/** Decrypted push notification payload carried inside an E2EE [SealedPushEnvelope]. */
@Serializable
data class PushNotificationPayload(
    val kind: String,
    val title: String,
    val body: String,
    val deepLink: String,
    val category: String = CATEGORY_GENERAL,
    val threadId: String? = null,
    val effectId: String? = null,
    val createdAt: Long = 0L,
    val eventId: String? = null,
    val spaceId: String? = null,
    val chatId: String? = null,
    val daemonNodeId: String? = null,
    val seq: Long? = null,
) {
    companion object {
        const val CATEGORY_GENERAL: String = "KIRA_GENERAL"
        const val CATEGORY_HITL_APPROVAL: String = "KIRA_HITL_APPROVAL"
    }
}

/**
 * Bounded event-ID deduplicator shared between closed-app APNs/NSE push delivery and
 * foreground/reopen daemon event catch-up so reopening the app never re-fires duplicate
 * local OS notifications for events already displayed via push.
 */
object PushEventDedupe {
    const val DEFAULT_MAX_ENTRIES: Int = 256

    fun canonicalDaemonEventId(nodeId: String, seq: Long): String = "daemon:${nodeId.trim()}:$seq"

    fun parseSeenIds(raw: String?): LinkedHashSet<String> {
        val out = LinkedHashSet<String>()
        if (raw.isNullOrBlank()) return out
        raw.lineSequence()
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .forEach { out.add(it) }
        return out
    }

    fun encodeSeenIds(ids: Collection<String>, maxEntries: Int = DEFAULT_MAX_ENTRIES): String {
        val clean = ids.asSequence().map { it.trim() }.filter { it.isNotEmpty() }.toList()
        val kept = if (clean.size > maxEntries) clean.takeLast(maxEntries) else clean
        return kept.joinToString("\n")
    }

    /**
     * Returns `true` if none of [candidateIds] have been notified before (and marks all of them seen);
     * returns `false` if any candidate was already seen (e.g. displayed by NSE while closed).
     */
    fun shouldNotifyAndMark(
        seen: LinkedHashSet<String>,
        vararg candidateIds: String?,
        maxEntries: Int = DEFAULT_MAX_ENTRIES,
    ): Boolean {
        val normalized = candidateIds.mapNotNull { it?.trim()?.takeIf { s -> s.isNotEmpty() } }
        if (normalized.isEmpty()) return true
        if (normalized.any { it in seen }) {
            normalized.forEach { seen.add(it) }
            trimToLimit(seen, maxEntries)
            return false
        }
        normalized.forEach { seen.add(it) }
        trimToLimit(seen, maxEntries)
        return true
    }

    private fun trimToLimit(seen: LinkedHashSet<String>, maxEntries: Int) {
        while (seen.size > maxEntries) {
            val first = seen.firstOrNull() ?: break
            seen.remove(first)
        }
    }
}

/**
 * Outer E2EE push wire envelope (`kira-push-v1`).
 *
 * `sealed_b64` encodes `[12-byte deterministic nonce (4B BE epoch || 8B BE counter) || ciphertext || 16B Poly1305 tag]`,
 * wire-compatible with both libsodium `crypto_aead_chacha20poly1305_ietf` and Apple `CryptoKit.ChaChaPoly.SealedBox(combined:)`.
 */
@Serializable
data class SealedPushEnvelope(
    val v: Int = PROTOCOL_VERSION,
    val kid: String,
    val epoch: Int,
    val counter: Long,
    @SerialName("sealed_b64")
    val sealedBase64: String,
) {
    companion object {
        const val PROTOCOL_VERSION: Int = 1
    }
}

/**
 * E2EE push codec using RFC 8439 IETF ChaCha20-Poly1305 with:
 * - Fixed padded JSON buckets (`256 / 512 / 1024` bytes) to conceal plaintext length from push relays.
 * - Deterministic 12-byte `[4B big-endian epoch || 8B big-endian counter]` nonce.
 * - Domain-separated AAD: `"kira-push-v1:" || kid || sha256(push_handle)`.
 */
@OptIn(ExperimentalEncodingApi::class)
object EncryptedPushEnvelope {
    val BUCKET_SIZES: IntArray = intArrayOf(256, 512, 1024)
    const val MAX_PLAINTEXT_BYTES: Int = 1024 - 2
    private const val AAD_PREFIX: String = "kira-push-v1:"

    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true; explicitNulls = false }

    fun buildNonce(epoch: Int, counter: Long): ByteArray {
        require(epoch >= 0) { "epoch must be non-negative" }
        require(counter >= 0L) { "counter must be non-negative" }
        val out = ByteArray(SymmetricCrypto.IETF_NONCE_BYTES)
        out[0] = ((epoch ushr 24) and 0xFF).toByte()
        out[1] = ((epoch ushr 16) and 0xFF).toByte()
        out[2] = ((epoch ushr 8) and 0xFF).toByte()
        out[3] = (epoch and 0xFF).toByte()
        for (i in 0 until 8) {
            out[4 + i] = ((counter ushr ((7 - i) * 8)) and 0xFFL).toByte()
        }
        return out
    }

    /** Exact AAD bytes: `"kira-push-v1:" || UTF8(kid) || SHA256(UTF8(push_handle))`. */
    fun buildAad(kid: String, pushHandle: String): ByteArray {
        require(kid.isNotBlank()) { "kid cannot be blank" }
        require(pushHandle.isNotBlank()) { "pushHandle cannot be blank" }
        return AAD_PREFIX.encodeToByteArray() + kid.encodeToByteArray() + Sha256.digest(pushHandle.encodeToByteArray())
    }

    fun padToBucket(rawJsonBytes: ByteArray): Outcome<ByteArray> {
        val needed = rawJsonBytes.size + 2
        val bucket = BUCKET_SIZES.firstOrNull { it >= needed }
            ?: return Outcome.Failure(
                KiraError.InvalidRequest("push payload exceeds max bucket (${rawJsonBytes.size} > $MAX_PLAINTEXT_BYTES bytes)"),
            )
        val padded = ByteArray(bucket) // zero-filled
        padded[0] = ((rawJsonBytes.size ushr 8) and 0xFF).toByte()
        padded[1] = (rawJsonBytes.size and 0xFF).toByte()
        rawJsonBytes.copyInto(padded, destinationOffset = 2)
        return Outcome.Success(padded)
    }

    fun unpadFromBucket(padded: ByteArray): Outcome<ByteArray> {
        if (padded.size !in BUCKET_SIZES || padded.size < 2) {
            return Outcome.Failure(KiraError.Auth("invalid push bucket size: ${padded.size}"))
        }
        val len = ((padded[0].toInt() and 0xFF) shl 8) or (padded[1].toInt() and 0xFF)
        if (len <= 0 || len + 2 > padded.size) {
            return Outcome.Failure(KiraError.Auth("invalid push payload length prefix: $len"))
        }
        for (i in (len + 2) until padded.size) {
            if (padded[i] != 0.toByte()) {
                return Outcome.Failure(KiraError.Auth("non-zero padding byte in push payload"))
            }
        }
        return Outcome.Success(padded.copyOfRange(2, 2 + len))
    }

    suspend fun seal(
        payload: PushNotificationPayload,
        key: ByteArray,
        kid: String,
        pushHandle: String,
        epoch: Int,
        counter: Long,
    ): Outcome<SealedPushEnvelope> {
        if (key.size != SymmetricCrypto.KEY_BYTES) {
            return Outcome.Failure(KiraError.InvalidRequest("push key must be ${SymmetricCrypto.KEY_BYTES} bytes"))
        }
        if (kid.isBlank() || pushHandle.isBlank() || epoch < 0 || counter < 0L) {
            return Outcome.Failure(KiraError.InvalidRequest("invalid push envelope parameters"))
        }
        val raw = json.encodeToString(payload).encodeToByteArray()
        val padded = when (val p = padToBucket(raw)) {
            is Outcome.Failure -> return p
            is Outcome.Success -> p.value
        }
        val nonce = buildNonce(epoch, counter)
        val aad = buildAad(kid, pushHandle)
        val sealed = SymmetricCrypto.encryptIetf(padded, key, associatedData = aad, nonce = nonce)
        return Outcome.Success(
            SealedPushEnvelope(
                v = SealedPushEnvelope.PROTOCOL_VERSION,
                kid = kid,
                epoch = epoch,
                counter = counter,
                sealedBase64 = Base64.encode(sealed),
            ),
        )
    }

    suspend fun sealToBase64(
        payload: PushNotificationPayload,
        key: ByteArray,
        kid: String,
        pushHandle: String,
        epoch: Int,
        counter: Long,
    ): Outcome<String> = when (val res = seal(payload, key, kid, pushHandle, epoch, counter)) {
        is Outcome.Failure -> res
        is Outcome.Success -> Outcome.Success(encodeEnvelopeBase64(res.value))
    }

    fun encodeEnvelopeBase64(envelope: SealedPushEnvelope): String =
        Base64.encode(json.encodeToString(envelope).encodeToByteArray())

    fun decodeEnvelopeBase64(envelopeBase64: String): Outcome<SealedPushEnvelope> {
        val rawBytes = runCatching { Base64.decode(envelopeBase64.trim()) }.getOrNull()
            ?: return Outcome.Failure(KiraError.InvalidRequest("invalid base64 push envelope"))
        val envelope = runCatching { json.decodeFromString<SealedPushEnvelope>(rawBytes.decodeToString()) }.getOrNull()
            ?: return Outcome.Failure(KiraError.InvalidRequest("invalid JSON push envelope"))
        return Outcome.Success(envelope)
    }

    suspend fun open(
        envelope: SealedPushEnvelope,
        key: ByteArray,
        pushHandle: String,
    ): Outcome<PushNotificationPayload> {
        if (envelope.v != SealedPushEnvelope.PROTOCOL_VERSION) {
            return Outcome.Failure(KiraError.InvalidRequest("unsupported push envelope version: ${envelope.v}"))
        }
        if (key.size != SymmetricCrypto.KEY_BYTES) {
            return Outcome.Failure(KiraError.InvalidRequest("push key must be ${SymmetricCrypto.KEY_BYTES} bytes"))
        }
        if (envelope.kid.isBlank() || pushHandle.isBlank() || envelope.epoch < 0 || envelope.counter < 0L) {
            return Outcome.Failure(KiraError.InvalidRequest("invalid push envelope header"))
        }
        val sealed = runCatching { Base64.decode(envelope.sealedBase64) }.getOrNull()
            ?: return Outcome.Failure(KiraError.InvalidRequest("invalid sealed_b64 encoding"))
        if (sealed.size < SymmetricCrypto.IETF_NONCE_BYTES + 16) {
            return Outcome.Failure(KiraError.Auth("truncated sealed push ciphertext"))
        }
        val expectedNonce = buildNonce(envelope.epoch, envelope.counter)
        val embeddedNonce = sealed.copyOfRange(0, SymmetricCrypto.IETF_NONCE_BYTES)
        if (!embeddedNonce.contentEquals(expectedNonce)) {
            return Outcome.Failure(KiraError.Auth("push nonce header mismatch"))
        }
        val aad = buildAad(envelope.kid, pushHandle)
        val padded = SymmetricCrypto.decryptIetf(sealed, key, associatedData = aad)
            ?: return Outcome.Failure(KiraError.Auth("push envelope authentication failed"))
        val raw = when (val u = unpadFromBucket(padded)) {
            is Outcome.Failure -> return u
            is Outcome.Success -> u.value
        }
        val payload = runCatching { json.decodeFromString<PushNotificationPayload>(raw.decodeToString()) }.getOrNull()
            ?: return Outcome.Failure(KiraError.Storage("invalid decrypted push payload JSON"))
        return Outcome.Success(payload)
    }

    suspend fun openFromBase64(
        envelopeBase64: String,
        key: ByteArray,
        pushHandle: String,
    ): Outcome<PushNotificationPayload> = when (val decoded = decodeEnvelopeBase64(envelopeBase64)) {
        is Outcome.Failure -> decoded
        is Outcome.Success -> open(decoded.value, key, pushHandle)
    }
}

/** Monotonic `(epoch, counter)` replay guard per `kid` for incoming E2EE push envelopes. */
class PushNonceReplayGuard {
    private val lock = SimpleLock()
    private val highWater = mutableMapOf<String, Pair<Int, Long>>()

    fun accept(kid: String, epoch: Int, counter: Long): Boolean = lock.withLock {
        val prev = highWater[kid]
        if (prev != null) {
            if (epoch < prev.first) return@withLock false
            if (epoch == prev.first && counter <= prev.second) return@withLock false
        }
        highWater[kid] = epoch to counter
        true
    }
}

enum class PushTransportKind(val wire: String) {
    APNS("apns"),
    FCM("fcm"),
    /** Self-hosted / open Android push (ntfy, Sunup, NextPush) — zero Google Play dependency. */
    UNIFIED_PUSH("unified_push"),
}

@Serializable
data class PushRegistration(
    val kind: PushTransportKind,
    /** Opaque sealed relay `push_handle` for APNs/FCM, or the distributor HTTPS endpoint URL for UnifiedPush. */
    val endpointOrHandle: String,
    val unifiedPushDistributor: String? = null,
    val keyId: String,
    val registeredAt: Long,
    val expiresAt: Long? = null,
)

/**
 * Push delivery SPI supporting APNs (iOS), FCM (Android), and UnifiedPush (`ntfy`/`Sunup`/`NextPush`, Android).
 * Only opaque E2EE ciphertext envelopes cross this boundary — never plaintext notification titles or bodies.
 */
interface PushTransportPort {
    val supportedKinds: Set<PushTransportKind>

    suspend fun register(
        kind: PushTransportKind,
        platformToken: String,
        appId: String,
        keyId: String,
        sandbox: Boolean = false,
        unifiedPushDistributor: String? = null,
    ): Outcome<PushRegistration>

    suspend fun sendEncrypted(
        registration: PushRegistration,
        envelopeBase64: String,
        ttlSeconds: Int = 300,
        collapseId: String? = null,
    ): Outcome<Unit>

    suspend fun unregister(registration: PushRegistration): Outcome<Unit> = Outcome.Success(Unit)
}

/**
 * Concrete [PushTransportPort] speaking to Kira's stateless zero-knowledge push relay (for APNs/FCM)
 * AND directly to UnifiedPush distributor endpoints (`ntfy`/`Sunup`/`NextPush`), routed strictly through
 * [EgressBroker] under [EgressPurpose.PUSH_RELAY].
 */
class RelayPushTransport(
    private val egress: EgressBroker,
    private val relayBaseUrl: String,
    private val clock: KiraClock = KiraClock.System,
) : PushTransportPort {
    override val supportedKinds: Set<PushTransportKind> =
        setOf(PushTransportKind.APNS, PushTransportKind.FCM, PushTransportKind.UNIFIED_PUSH)

    private val cleanRelayUrl: String = relayBaseUrl.trimEnd('/')
    private val relayOrigin: Origin = requireNotNull(Origin.parse(cleanRelayUrl)) {
        "invalid push relay URL: $relayBaseUrl"
    }
    private val json = Json { ignoreUnknownKeys = true }

    override suspend fun register(
        kind: PushTransportKind,
        platformToken: String,
        appId: String,
        keyId: String,
        sandbox: Boolean,
        unifiedPushDistributor: String?,
    ): Outcome<PushRegistration> {
        if (platformToken.isBlank()) {
            return Outcome.Failure(KiraError.InvalidRequest("push token/endpoint cannot be blank"))
        }
        // UnifiedPush uses the user's distributor endpoint directly — zero central relay registration needed.
        if (kind == PushTransportKind.UNIFIED_PUSH) {
            if (Origin.parse(platformToken.trim()) == null) {
                return Outcome.Failure(KiraError.InvalidRequest("invalid UnifiedPush endpoint URL"))
            }
            return Outcome.Success(
                PushRegistration(
                    kind = PushTransportKind.UNIFIED_PUSH,
                    endpointOrHandle = platformToken.trim(),
                    unifiedPushDistributor = unifiedPushDistributor ?: "unifiedpush",
                    keyId = keyId,
                    registeredAt = clock.nowMillis(),
                    expiresAt = null,
                ),
            )
        }

        return try {
            val client = egress.client(EgressPurpose.PUSH_RELAY, relayOrigin)
            val body = buildJsonObject {
                put("platform", kind.wire)
                put("token", platformToken.trim())
                put("sandbox", sandbox)
                put("app_id", appId.trim())
            }.toString()
            val resp = client.post("$cleanRelayUrl/v1/register") {
                setBody(TextContent(body, ContentType.Application.Json))
            }
            if (!resp.status.isSuccess()) {
                return Outcome.Failure(KiraError.Network("push relay /v1/register failed: HTTP ${resp.status.value}"))
            }
            val parsed = json.parseToJsonElement(resp.bodyAsText()).jsonObject
            val handle = parsed["push_handle"]?.jsonPrimitive?.contentOrNull
                ?: return Outcome.Failure(KiraError.Storage("push relay response missing push_handle"))
            val exp = parsed["expires_at"]?.jsonPrimitive?.longOrNull
            Outcome.Success(
                PushRegistration(
                    kind = kind,
                    endpointOrHandle = handle,
                    unifiedPushDistributor = null,
                    keyId = keyId,
                    registeredAt = clock.nowMillis(),
                    expiresAt = exp,
                ),
            )
        } catch (e: CancellationException) {
            throw e
        } catch (t: Throwable) {
            Outcome.Failure(KiraError.Network("push register failed: ${t.message}"))
        }
    }

    override suspend fun sendEncrypted(
        registration: PushRegistration,
        envelopeBase64: String,
        ttlSeconds: Int,
        collapseId: String?,
    ): Outcome<Unit> {
        if (envelopeBase64.isBlank()) {
            return Outcome.Failure(KiraError.InvalidRequest("envelope_b64 cannot be blank"))
        }
        if (registration.kind == PushTransportKind.UNIFIED_PUSH) {
            val targetOrigin = Origin.parse(registration.endpointOrHandle)
                ?: return Outcome.Failure(KiraError.InvalidRequest("invalid UnifiedPush endpoint"))
            return try {
                val client = egress.client(EgressPurpose.PUSH_RELAY, targetOrigin)
                val resp = client.post(registration.endpointOrHandle) {
                    setBody(ByteArrayContent(envelopeBase64.encodeToByteArray(), ContentType.Application.OctetStream))
                }
                if (!resp.status.isSuccess()) {
                    return Outcome.Failure(KiraError.Network("UnifiedPush POST failed: HTTP ${resp.status.value}"))
                }
                Outcome.Success(Unit)
            } catch (e: CancellationException) {
                throw e
            } catch (t: Throwable) {
                Outcome.Failure(KiraError.Network("UnifiedPush send failed: ${t.message}"))
            }
        }

        return try {
            val client = egress.client(EgressPurpose.PUSH_RELAY, relayOrigin)
            val body = buildJsonObject {
                put("push_handle", registration.endpointOrHandle)
                put("envelope_b64", envelopeBase64)
                put("ttl_seconds", ttlSeconds.coerceIn(0, 86_400))
                collapseId?.let { put("collapse_id", it) }
            }.toString()
            val resp = client.post("$cleanRelayUrl/v1/push") {
                setBody(TextContent(body, ContentType.Application.Json))
            }
            if (!resp.status.isSuccess()) {
                return Outcome.Failure(KiraError.Network("push relay /v1/push failed: HTTP ${resp.status.value}"))
            }
            Outcome.Success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (t: Throwable) {
            Outcome.Failure(KiraError.Network("push send failed: ${t.message}"))
        }
    }
}

package dev.kira.domain.providers

import dev.kira.core.common.KiraClock
import dev.kira.security.crypto.Ed25519
import dev.kira.security.crypto.Sha256.toHex
import dev.kira.core.model.KiraError
import dev.kira.core.model.Outcome
import dev.kira.security.net.AllowedDestination
import dev.kira.security.net.DestinationPolicy
import dev.kira.security.net.EgressBroker
import dev.kira.security.net.EgressPurpose
import dev.kira.security.net.EngineFactory
import dev.kira.security.net.InMemoryEgressLog
import dev.kira.security.net.Origin
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.http.HttpStatusCode
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertTrue

/** Signed catalog verification, tamper rejection, staleness and egress refresh tests (T-R1-PROV-01). */
class CatalogServiceTest {
    private val json = Json { encodeDefaults = true }

    @Test fun verifiesValidRawAndHexSignatures() = runTest {
        val pair = Ed25519.generateKeyPair()
        val now = BundledCatalog.GENERATED_AT_MILLIS + 1_000
        val service = CatalogService(pinnedPublicKey = pair.publicKey, clock = KiraClock { now })

        val updated = BundledCatalog.default.copy(version = "2026.12.01-r1", generatedAtEpochMillis = now)
        val payload = json.encodeToString(updated).encodeToByteArray()
        val sig = Ed25519.sign(payload, pair.secretKey)

        val result = service.verifyAndLoad(payload, sig)
        assertIs<Outcome.Success<ModelCatalog>>(result)
        assertEquals("2026.12.01-r1", service.current.version)
        assertEquals(CatalogSource.FETCHED, service.state.value.source)
        assertFalse(service.state.value.isPriceStale)

        // Hex-encoded signature is accepted too.
        val updated2 = updated.copy(version = "2026.12.02-r1")
        val payload2 = json.encodeToString(updated2).encodeToByteArray()
        val hexSig = (Ed25519.sign(payload2, pair.secretKey).toHex() + "\n").encodeToByteArray()
        assertIs<Outcome.Success<ModelCatalog>>(service.verifyAndLoad(payload2, hexSig))
        assertEquals("2026.12.02-r1", service.current.version)
    }

    @Test fun tamperedPayloadOrWrongKeyIsRejectedAndKeepsBundled() = runTest {
        val trusted = Ed25519.generateKeyPair()
        val attacker = Ed25519.generateKeyPair()
        val service = CatalogService(pinnedPublicKey = trusted.publicKey)

        val updated = BundledCatalog.default.copy(version = "tampered")
        val payload = json.encodeToString(updated).encodeToByteArray()
        val goodSig = Ed25519.sign(payload, trusted.secretKey)

        // Mutate one byte of the payload
        val tampered = payload.copyOf().also { it[2] = (it[2].toInt() xor 1).toByte() }
        val r1 = service.verifyAndLoad(tampered, goodSig)
        assertIs<Outcome.Failure>(r1)
        assertIs<KiraError.Policy>(r1.error)
        assertEquals(BundledCatalog.default.version, service.current.version)
        assertEquals(CatalogSource.BUNDLED, service.state.value.source)

        // Signed by an untrusted key
        val wrongSig = Ed25519.sign(payload, attacker.secretKey)
        val r2 = service.verifyAndLoad(payload, wrongSig)
        assertIs<Outcome.Failure>(r2)
        assertIs<KiraError.Policy>(r2.error)
        assertEquals(CatalogSource.BUNDLED, service.state.value.source)

        // Unsupported schema version even with valid signature
        val future = BundledCatalog.default.copy(schemaVersion = 99)
        val futureBytes = json.encodeToString(future).encodeToByteArray()
        val futureSig = Ed25519.sign(futureBytes, trusted.secretKey)
        val r3 = service.verifyAndLoad(futureBytes, futureSig)
        assertIs<Outcome.Failure>(r3)
        assertIs<KiraError.InvalidRequest>(r3.error)
    }

    @Test fun stalePricesFlagAfter45Days() {
        val freshClock = KiraClock { BundledCatalog.GENERATED_AT_MILLIS + 10L * 86_400_000 }
        val staleClock = KiraClock { BundledCatalog.GENERATED_AT_MILLIS + 46L * 86_400_000 }
        assertFalse(CatalogService(pinnedPublicKey = null, clock = freshClock).state.value.isPriceStale)
        assertTrue(CatalogService(pinnedPublicKey = null, clock = staleClock).state.value.isPriceStale)
    }

    @Test fun rfc8032TestVectorKeyIsRejectedInProductionAndConstructor() = runTest {
        val rfcSeed = CatalogService.hexToBytes(
            "9d61b19deffd5a60ba844af492ec2cc44449c5697b326919703bac031cae7f60",
        )!!
        val rfcPair = Ed25519.keyPairFromSeed(rfcSeed)

        // Constructor refuses any published RFC 8032 test-vector public key
        assertFailsWith<IllegalArgumentException> {
            CatalogService(pinnedPublicKey = rfcPair.publicKey)
        }

        // Production default (unprovisioned key = null) fails closed and rejects RFC 8032 signatures
        val prodService = CatalogService(pinnedPublicKey = null)
        val forged = BundledCatalog.default.copy(version = "forged-rfc8032")
        val payload = json.encodeToString(forged).encodeToByteArray()
        val forgedSig = Ed25519.sign(payload, rfcPair.secretKey)
        val res = prodService.verifyAndLoad(payload, forgedSig)
        assertIs<Outcome.Failure>(res)
        assertIs<KiraError.Policy>(res.error)
        assertEquals(BundledCatalog.default.version, prodService.current.version)
        assertEquals(CatalogSource.BUNDLED, prodService.state.value.source)
    }

    @Test fun refreshFetchesThroughEgressBrokerAndFallsBackOnFailure() = runTest {
        val pair = Ed25519.generateKeyPair()
        val updated = BundledCatalog.default.copy(version = "2026.12.15-fetched")
        val payload = json.encodeToString(updated).encodeToByteArray()
        val sig = Ed25519.sign(payload, pair.secretKey)
        val origin = Origin("https", "static.kira.example", 443)
        val policy = DestinationPolicy(
            listOf(AllowedDestination(origin, setOf(EgressPurpose.KIRA_DOMAIN), label = "Kira static")),
        )
        val log = InMemoryEgressLog()
        val mockEngine = MockEngine { req ->
            when (req.url.encodedPath) {
                "/catalog.json" -> respond(payload, HttpStatusCode.OK)
                "/catalog.json.sig" -> respond(sig, HttpStatusCode.OK)
                "/broken.json" -> respond("oops", HttpStatusCode.InternalServerError)
                else -> respond("", HttpStatusCode.NotFound)
            }
        }
        val broker = EgressBroker(policy, log, engines = EngineFactory { mockEngine })
        val service = CatalogService(pinnedPublicKey = pair.publicKey)

        val ok = service.refresh(broker, "https://static.kira.example/catalog.json")
        assertIs<Outcome.Success<ModelCatalog>>(ok)
        assertEquals("2026.12.15-fetched", service.current.version)
        assertEquals(2, log.entries.value.size)

        // Failure keeps the previously verified catalog
        val failed = service.refresh(broker, "https://static.kira.example/broken.json")
        assertIs<Outcome.Failure>(failed)
        assertEquals("2026.12.15-fetched", service.current.version)
        broker.close()
    }

    @Test fun rejectsCatalogRollbackAndPersistsVerifiedCatalogAcrossRestarts() = runTest {
        val pair = Ed25519.generateKeyPair()
        var savedBlob: Pair<ByteArray, ByteArray>? = null
        val persistence = object : CatalogPersistence {
            override fun load(): Pair<ByteArray, ByteArray>? = savedBlob
            override fun save(payloadBytes: ByteArray, signatureBytes: ByteArray) {
                savedBlob = payloadBytes.copyOf() to signatureBytes.copyOf()
            }
        }
        val service1 = CatalogService(pinnedPublicKey = pair.publicKey, persistence = persistence)
        val newer = BundledCatalog.default.copy(
            version = "2026.12.20-r1",
            generatedAtEpochMillis = BundledCatalog.GENERATED_AT_MILLIS + 10_000L,
        )
        val newerBytes = json.encodeToString(newer).encodeToByteArray()
        val newerSig = Ed25519.sign(newerBytes, pair.secretKey)
        assertIs<Outcome.Success<ModelCatalog>>(service1.verifyAndLoad(newerBytes, newerSig))
        assertEquals("2026.12.20-r1", service1.current.version)

        // Older validly signed catalog is rejected as a rollback (Issue #31)
        val older = BundledCatalog.default.copy(
            version = "2026.01.01-old",
            generatedAtEpochMillis = BundledCatalog.GENERATED_AT_MILLIS - 10_000L,
        )
        val olderBytes = json.encodeToString(older).encodeToByteArray()
        val olderSig = Ed25519.sign(olderBytes, pair.secretKey)
        val rollback = service1.verifyAndLoad(olderBytes, olderSig)
        assertIs<Outcome.Failure>(rollback)
        assertIs<KiraError.Policy>(rollback.error)
        assertEquals("2026.12.20-r1", service1.current.version)

        // Fresh service instance restores the persisted verified catalog across restart
        val service2 = CatalogService(pinnedPublicKey = pair.publicKey, persistence = persistence)
        val restored = service2.restorePersisted()
        assertIs<Outcome.Success<ModelCatalog>>(restored)
        assertEquals("2026.12.20-r1", service2.current.version)
        assertEquals(CatalogSource.FETCHED, service2.state.value.source)
    }
}

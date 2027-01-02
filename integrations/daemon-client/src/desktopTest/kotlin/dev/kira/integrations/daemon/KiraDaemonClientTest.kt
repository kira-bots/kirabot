package dev.kira.integrations.daemon

import dev.kira.core.common.KiraClock
import dev.kira.security.crypto.Ed25519
import dev.kira.security.crypto.Sha256
import dev.kira.security.crypto.Sha256.toHex
import dev.kira.core.database.JvmEncryptedDriverFactory
import dev.kira.core.database.KiraStoreOpener
import dev.kira.core.database.StoreKeyProvider
import dev.kira.core.database.StoreOpenResult
import dev.kira.core.model.KiraError
import dev.kira.core.model.Outcome
import dev.kira.security.net.DestinationPolicy
import dev.kira.security.net.EgressBroker
import dev.kira.security.net.EgressPurpose
import dev.kira.security.net.EngineFactory
import dev.kira.security.net.InMemoryEgressLog
import dev.kira.security.net.Origin
import dev.kira.core.testing.InMemorySecretStore
import dev.kira.domain.tools.daemon.DaemonOtaRequest
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.content.TextContent
import io.ktor.http.headersOf
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class KiraDaemonClientTest {
    private val json = Json { ignoreUnknownKeys = true }

    @Test
    fun pairingUriParsesAndRoundTrips() {
        val spki = "a".repeat(64)
        val pk = "b".repeat(64)
        val uri = DaemonPairingUri(
            endpointUrl = "https://100.64.0.10:8443",
            nodeId = "node_0123456789abcdef",
            spkiSha256 = spki,
            hostPubkeyHex = pk,
            pairingNonce = "nonce_1234567890",
            label = "Home Server",
        )
        val parsed = DaemonPairingUri.parse(uri.toUriString())
        assertEquals(uri, parsed)
        assertNull(DaemonPairingUri.parse("https://not-a-kira-uri"))
        assertNull(DaemonPairingUri.parse("kira://pair?url=https://a&node=n&spki=short&pubkey=$pk&nonce=x"))
    }

    @Test
    fun fullPairingSignedRpcEventsOtaAndPresenceRejection() = runTest {
        val dir = Files.createTempDirectory("kira-daemon-client-test").toFile()
        val secrets = InMemorySecretStore()
        val opener = KiraStoreOpener(JvmEncryptedDriverFactory(dir), StoreKeyProvider(secrets), "0.1.0-test")
        val store = (opener.open() as StoreOpenResult.Opened).store
        val hostKeys = Ed25519.generateKeyPair()
        val hostPubHex = hostKeys.publicKey.toHex()
        val nodeId = "node_${Sha256.digest(hostKeys.publicKey).toHex().take(16)}"
        val spki = "c".repeat(64)
        val nonce = "pair_nonce_9876543210"
        val endpoint = "https://daemon.ts.net:8443"

        var pairedDevicePubHex = ""
        var verifiedSignedRpc = false
        var seenOtaVersion = ""

        val mockEngine = MockEngine { request ->
            val path = request.url.encodedPathAndQuery
            val bodyText = (request.body as? TextContent)?.text.orEmpty()
            when {
                path == "/v1/pairing/claim" -> {
                    val obj = json.parseToJsonElement(bodyText).jsonObject
                    val devId = obj["deviceId"]!!.jsonPrimitive.content
                    val devPkHex = obj["devicePubkeyHex"]!!.jsonPrimitive.content
                    val sigHex = obj["proofSignatureHex"]!!.jsonPrimitive.content
                    val expectedMsg = "kira-pair-v1\n$nodeId\n$nonce\n$devId".encodeToByteArray()
                    val ok = Ed25519.verify(
                        KiraDaemonClient.run { sigHex.hexToBytes() },
                        expectedMsg,
                        KiraDaemonClient.run { devPkHex.hexToBytes() },
                    )
                    assertTrue(ok, "client pairing proof signature must verify")
                    pairedDevicePubHex = devPkHex

                    val hostProofMsg = "kira-host-proof-v1\n$nodeId\n$spki\n$devId\n$devPkHex".encodeToByteArray()
                    val hostProofHex = Ed25519.sign(hostProofMsg, hostKeys.secretKey).toHex()
                    val resp = buildJsonObject {
                        put("nodeId", nodeId)
                        put("label", "VPS Box")
                        put("version", "0.1.0")
                        put("osArch", "linux-x86_64")
                        put("spkiSha256", spki)
                        put("hostPubkeyHex", hostPubHex)
                        put("hostProofHex", hostProofHex)
                    }.toString()
                    respond(resp, HttpStatusCode.OK, headersOf(HttpHeaders.ContentType, ContentType.Application.Json.toString()))
                }
                path == "/v1/host" -> {
                    val resp = """{"nodeId":"$nodeId","label":"VPS Box","version":"0.1.0","osArch":"linux-x86_64","spkiSha256":"$spki","hostPubkeyHex":"$hostPubHex","status":"online","capabilities":["mcp.stdio","routines.cron"],"detectedServices":["docker"]}"""
                    respond(resp, HttpStatusCode.OK, headersOf(HttpHeaders.ContentType, ContentType.Application.Json.toString()))
                }
                path == "/v1/rpc" -> {
                    val ts = request.headers["X-Kira-Timestamp"]!!
                    val reqNonce = request.headers["X-Kira-Nonce"]!!
                    val sig = request.headers["X-Kira-Signature"]!!
                    val bodyHash = Sha256.digest(bodyText.encodeToByteArray()).toHex()
                    val canonical = "POST\n/v1/rpc\n$ts\n$reqNonce\n$bodyHash".encodeToByteArray()
                    verifiedSignedRpc = Ed25519.verify(
                        KiraDaemonClient.run { sig.hexToBytes() },
                        canonical,
                        KiraDaemonClient.run { pairedDevicePubHex.hexToBytes() },
                    )
                    assertTrue(verifiedSignedRpc, "RPC Ed25519 signature must verify")
                    respond("""{"jsonrpc":"2.0","result":{"pong":true}}""", HttpStatusCode.OK, headersOf(HttpHeaders.ContentType, ContentType.Application.Json.toString()))
                }
                path.startsWith("/v1/events") -> {
                    respond(
                        """{"events":[{"seq":42,"kind":"routine.completed","runId":"occ_1","payloadJson":"{}","createdAt":1000}]}""",
                        HttpStatusCode.OK,
                        headersOf(HttpHeaders.ContentType, ContentType.Application.Json.toString()),
                    )
                }
                path == "/v1/ota/update" -> {
                    val obj = json.parseToJsonElement(bodyText).jsonObject
                    seenOtaVersion = obj["targetVersion"]!!.jsonPrimitive.content
                    respond("""{"status":"swapped"}""", HttpStatusCode.OK, headersOf(HttpHeaders.ContentType, ContentType.Application.Json.toString()))
                }
                else -> respond("""{"error":"not found"}""", HttpStatusCode.NotFound)
            }
        }

        val policy = DestinationPolicy()
        val broker = EgressBroker(policy, InMemoryEgressLog(), engines = EngineFactory { mockEngine })
        val clock = KiraClock { 1_750_000_000_000L }
        val client = KiraDaemonClient(store, secrets, broker, policy, clock)

        try {
            // 1. Claim pairing
            val uri = DaemonPairingUri(endpoint, nodeId, spki, hostPubHex, nonce, "VPS Box")
            val claimed = assertIs<Outcome.Success<*>>(client.claimPairing(uri, "Pixel 10"))
            assertNotNull(claimed.value)
            assertNotNull(store.daemons.get(nodeId))
            assertTrue(policy.destinations.value.any { it.origin == Origin.parse(endpoint) && EgressPurpose.DAEMON in it.purposes })

            // 2. Health check verifies pin and updates status
            val health = assertIs<Outcome.Success<*>>(client.health(nodeId))
            assertNotNull(health.value)

            // 3. Signed RPC
            val rpc = assertIs<Outcome.Success<JsonObject>>(client.callRpc(nodeId, "host.info", JsonObject(emptyMap())))
            assertTrue(verifiedSignedRpc)
            assertEquals("true", rpc.value["pong"]?.jsonPrimitive?.content)

            // 4. Poll events advances last_event_seq
            val events = assertIs<Outcome.Success<List<*>>>(client.pollEvents(nodeId, 0L, 50))
            assertEquals(1, events.value.size)
            assertEquals(42L, store.daemons.get(nodeId)?.last_event_seq)

            // 5. OTA update
            val ota = assertIs<Outcome.Success<String>>(
                client.requestOtaUpdate(
                    nodeId,
                    DaemonOtaRequest("0.2.0", "https://releases.example/kira-daemon", "d".repeat(64), "e".repeat(128)),
                ),
            )
            assertEquals("swapped", ota.value)
            assertEquals("0.2.0", seenOtaVersion)

            // 6. K_presence vault push is rejected locally
            val blocked = assertIs<Outcome.Failure>(
                client.pushVaultGrant(nodeId, "K_presence", "Bad", "device", "secret"),
            )
            assertIs<KiraError.Policy>(blocked.error)

            // 7. SSH bootstrap orchestrator requires TOFU fingerprint before install and defaults publicHost to spec.host
            var seenPublicHost: String? = null
            val fakeSsh = object : SshTransportPort {
                override val supported = true
                override suspend fun probeHostKey(host: String, port: Int) =
                    Outcome.Success(SshHostKeyInfo(host, port, "ssh-ed25519", "SHA256:confirmedFp"))
                override suspend fun exec(spec: SshConnectionSpec, command: String) =
                    Outcome.Success(SshExecOutput(0, "ok", ""))
                override suspend fun upload(spec: SshConnectionSpec, data: ByteArray, remotePath: String, mode: Int) =
                    Outcome.Success(Unit)
                override suspend fun bootstrapDaemon(spec: SshConnectionSpec, options: SshBootstrapOptions): Outcome<SshBootstrapBundle> {
                    seenPublicHost = options.publicHost
                    return Outcome.Success(
                        SshBootstrapBundle(
                            nodeId = nodeId,
                            label = "VPS Box",
                            version = "0.1.0",
                            osArch = "linux-x86_64",
                            endpointUrl = endpoint,
                            spkiSha256 = spki,
                            hostPubkeyHex = hostPubHex,
                            pairingNonce = nonce,
                            pairingUrl = uri.toUriString(),
                        ),
                    )
                }
            }
            val orchestrator = SshBootstrapOrchestrator(fakeSsh, client)
            val noTofu = orchestrator.installAndPair(
                SshConnectionSpec(host = "1.2.3.4", username = "ubuntu", expectedHostKeySha256 = "", password = "pw"),
            )
            assertIs<Outcome.Failure>(noTofu)
            assertIs<KiraError.Policy>(noTofu.error)

            val stages = mutableListOf<SshBootstrapStage>()
            val okSsh = assertIs<Outcome.Success<SshBootstrapResult>>(
                orchestrator.installAndPair(
                    SshConnectionSpec(
                        host = "1.2.3.4",
                        username = "ubuntu",
                        expectedHostKeySha256 = "SHA256:confirmedFp",
                        privateKeyPem = "-----BEGIN OPENSSH PRIVATE KEY-----\ntest",
                    ),
                    onStage = { stages += it },
                ),
            )
            assertEquals(nodeId, okSsh.value.daemon.id)
            assertEquals("1.2.3.4", seenPublicHost)
            assertEquals(
                listOf(SshBootstrapStage.INSTALLING_DAEMON, SshBootstrapStage.CLAIMING_PAIRING, SshBootstrapStage.COMPLETED),
                stages,
            )
        } finally {
            broker.close()
            store.close()
            dir.deleteRecursively()
        }
    }

    @Test
    fun callRpcRetriesTransientSocketDropWithFreshEd25519Nonce() = runTest {
        val dir = Files.createTempDirectory("kira-daemon-retry-test").toFile()
        val secrets = InMemorySecretStore()
        val opener = KiraStoreOpener(JvmEncryptedDriverFactory(dir), StoreKeyProvider(secrets), "0.1.0-test")
        val store = (opener.open() as StoreOpenResult.Opened).store
        val hostKeys = Ed25519.generateKeyPair()
        val hostPubHex = hostKeys.publicKey.toHex()
        val nodeId = "node_${Sha256.digest(hostKeys.publicKey).toHex().take(16)}"
        val spki = "d".repeat(64)
        val nonce = "pair_nonce_retry_test_1234"
        val endpoint = "https://daemon-retry.ts.net:8443"

        var pairedDevicePubHex = ""
        val seenRpcNonces = mutableListOf<String>()
        var rpcAttempts = 0

        val mockEngine = MockEngine { request ->
            val path = request.url.encodedPathAndQuery
            val bodyText = (request.body as? TextContent)?.text.orEmpty()
            when (path) {
                "/v1/pairing/claim" -> {
                    val obj = json.parseToJsonElement(bodyText).jsonObject
                    val devId = obj["deviceId"]!!.jsonPrimitive.content
                    val devPkHex = obj["devicePubkeyHex"]!!.jsonPrimitive.content
                    pairedDevicePubHex = devPkHex
                    val hostProofMsg = "kira-host-proof-v1\n$nodeId\n$spki\n$devId\n$devPkHex".encodeToByteArray()
                    val hostProofHex = Ed25519.sign(hostProofMsg, hostKeys.secretKey).toHex()
                    respond(
                        buildJsonObject {
                            put("nodeId", nodeId)
                            put("label", "Retry Box")
                            put("version", "0.2.0")
                            put("osArch", "linux-x86_64")
                            put("spkiSha256", spki)
                            put("hostPubkeyHex", hostPubHex)
                            put("hostProofHex", hostProofHex)
                        }.toString(),
                        HttpStatusCode.OK,
                        headersOf(HttpHeaders.ContentType, ContentType.Application.Json.toString()),
                    )
                }
                "/v1/rpc" -> {
                    rpcAttempts++
                    val ts = request.headers["X-Kira-Timestamp"]!!
                    val reqNonce = request.headers["X-Kira-Nonce"]!!
                    val sig = request.headers["X-Kira-Signature"]!!
                    seenRpcNonces += reqNonce
                    val bodyHash = Sha256.digest(bodyText.encodeToByteArray()).toHex()
                    val canonical = "POST\n/v1/rpc\n$ts\n$reqNonce\n$bodyHash".encodeToByteArray()
                    assertTrue(
                        Ed25519.verify(
                            KiraDaemonClient.run { sig.hexToBytes() },
                            canonical,
                            KiraDaemonClient.run { pairedDevicePubHex.hexToBytes() },
                        ),
                        "Every retry attempt must carry a valid Ed25519 signature",
                    )
                    if (rpcAttempts == 1) {
                        throw java.io.IOException("Connection reset by peer")
                    }
                    respond(
                        """{"jsonrpc":"2.0","result":{"recovered":true}}""",
                        HttpStatusCode.OK,
                        headersOf(HttpHeaders.ContentType, ContentType.Application.Json.toString()),
                    )
                }
                else -> respond("""{"error":"not found"}""", HttpStatusCode.NotFound)
            }
        }

        val policy = DestinationPolicy()
        val broker = EgressBroker(policy, InMemoryEgressLog(), engines = EngineFactory { mockEngine })
        val clock = KiraClock { 1_750_000_000_000L }
        val client = KiraDaemonClient(store, secrets, broker, policy, clock)
        try {
            val uri = DaemonPairingUri(endpoint, nodeId, spki, hostPubHex, nonce, "Retry Box")
            assertIs<Outcome.Success<*>>(client.claimPairing(uri, "iPhone 17"))

            val res = assertIs<Outcome.Success<JsonObject>>(client.callRpc(nodeId, "host.info", JsonObject(emptyMap())))
            assertEquals("true", res.value["recovered"]?.jsonPrimitive?.content)
            assertEquals(2, rpcAttempts, "Should automatically retry once after transient socket drop")
            assertEquals(2, seenRpcNonces.toSet().size, "Retry must mint a fresh Ed25519 nonce")
        } finally {
            broker.close()
            store.close()
            dir.deleteRecursively()
        }
    }

    @Test
    fun installSnippetsScopeEnvToShAndSecurityGuardsBlockTraversalAndOverwrite() = runTest {
        val relayCmd = DaemonInstallSnippets.oneLineCurlCommand(
            installScriptUrl = "https://example.com/install.sh",
            relayUrl = "https://relay.example.com;id",
        )
        assertTrue(relayCmd.contains("| KIRA_RELAY_URL='https://relay.example.com;id' sh"), relayCmd)
        val proxyCmd = DaemonInstallSnippets.behindProxyCurlCommand("https://host.example.com", "https://example.com/install.sh")
        assertTrue(proxyCmd.contains("| KIRA_PUBLIC_HOST='https://host.example.com' KIRA_BEHIND_PROXY=1 sh"), proxyCmd)

        val spki = "a".repeat(64)
        val pk = Ed25519.generateKeyPair().publicKey.toHex()
        assertNull(DaemonPairingUri.parse("kira://pair?url=https://a&node=../escape&spki=$spki&pubkey=$pk&nonce=x"))

        val dir = Files.createTempDirectory("kira-daemon-sec-test").toFile()
        val secrets = InMemorySecretStore()
        val opener = KiraStoreOpener(JvmEncryptedDriverFactory(dir), StoreKeyProvider(secrets), "0.1.0-test")
        val store = (opener.open() as StoreOpenResult.Opened).store
        val policy = DestinationPolicy()
        var mutatingAttempts = 0
        val mockEngine = MockEngine { request ->
            if (request.url.encodedPath == "/v1/rpc") {
                mutatingAttempts++
                throw java.io.IOException("Connection reset after send")
            }
            respond("{}", HttpStatusCode.NotFound)
        }
        val broker = EgressBroker(policy, InMemoryEgressLog(), engines = EngineFactory { mockEngine })
        val client = KiraDaemonClient(store, secrets, broker, policy, KiraClock { 1_750_000_000_000L })
        try {
            store.daemons.upsert(
                id = "node_existing1234",
                label = "Existing",
                endpointUrl = "https://existing.ts.net:8443",
                spkiSha256 = spki,
                hostPubkeyHex = pk,
                status = "online",
                version = "0.1.0",
                osArch = "linux-x86_64",
                lastSeenAt = 1_750_000_000_000L,
                enabled = true,
            )
            client.syncDestinations()
            val badEffect = client.submitApprovalDecision("node_existing1234", "../evil\ninject", true)
            assertIs<Outcome.Failure>(badEffect)
            assertIs<KiraError.InvalidRequest>(badEffect.error)

            // Non-idempotent RPC must NOT retry after a post-send socket drop.
            val mutOut = client.callRpc("node_existing1234", "mcp.call_tool", JsonObject(emptyMap()))
            assertIs<Outcome.Failure>(mutOut)
            assertEquals(1, mutatingAttempts, "non-idempotent POST RPC must never auto-retry")
        } finally {
            client.close()
            broker.close()
            store.close()
            dir.deleteRecursively()
        }
    }

    @Test
    fun isLocalOrTailscaleHostRejectsSpoofedSubdomainsAndInvalidOctets() {
        assertTrue(KiraDaemonClient.isLocalOrTailscaleHost("localhost"))
        assertTrue(KiraDaemonClient.isLocalOrTailscaleHost("127.0.0.1"))
        assertTrue(KiraDaemonClient.isLocalOrTailscaleHost("::1"))
        assertTrue(KiraDaemonClient.isLocalOrTailscaleHost("[::1]"))
        assertTrue(KiraDaemonClient.isLocalOrTailscaleHost("daemon.ts.net"))
        assertTrue(KiraDaemonClient.isLocalOrTailscaleHost("a.b.ts.net"))
        assertTrue(KiraDaemonClient.isLocalOrTailscaleHost("100.64.0.1"))
        assertTrue(KiraDaemonClient.isLocalOrTailscaleHost("100.127.255.255"))

        assertFalse(KiraDaemonClient.isLocalOrTailscaleHost("100.64.attacker.com"))
        assertFalse(KiraDaemonClient.isLocalOrTailscaleHost("100.64.256.1"))
        assertFalse(KiraDaemonClient.isLocalOrTailscaleHost("100.64.0.999"))
        assertFalse(KiraDaemonClient.isLocalOrTailscaleHost("100.63.0.1"))
        assertFalse(KiraDaemonClient.isLocalOrTailscaleHost("100.128.0.1"))
        assertFalse(KiraDaemonClient.isLocalOrTailscaleHost("100.64.+1.1"))
        assertFalse(KiraDaemonClient.isLocalOrTailscaleHost("100.64.0.1.evil.com"))
        assertFalse(KiraDaemonClient.isLocalOrTailscaleHost(".ts.net"))
        assertFalse(KiraDaemonClient.isLocalOrTailscaleHost("..ts.net"))
        assertFalse(KiraDaemonClient.isLocalOrTailscaleHost("evil.com"))
    }

    @Test
    fun semverComparisonHandlesPrereleasesAndPreventsDowngrades() {
        assertTrue(KiraDaemonClient.isNewerVersion("0.2.6-rc.7", "0.2.4-rc.3"))
        assertFalse(KiraDaemonClient.isNewerVersion("0.2.4-rc.3", "0.2.6-rc.7"))
        assertTrue(KiraDaemonClient.isNewerVersion("0.2.6", "0.2.6-rc.7"))
        assertFalse(KiraDaemonClient.isNewerVersion("0.2.6-rc.7", "0.2.6"))
        assertTrue(KiraDaemonClient.isNewerVersion("0.2.6-rc.10", "0.2.6-rc.2"))
        assertFalse(KiraDaemonClient.isNewerVersion("0.2.6-rc.2", "0.2.6-rc.10"))
        assertFalse(KiraDaemonClient.isNewerVersion("daemon-v0.2.6-rc.7", "0.2.6-rc.7"))
    }
}

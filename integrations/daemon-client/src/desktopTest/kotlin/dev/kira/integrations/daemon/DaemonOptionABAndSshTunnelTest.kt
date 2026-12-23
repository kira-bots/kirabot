package dev.kira.integrations.daemon

import dev.kira.core.common.KiraClock
import dev.kira.core.crypto.Ed25519
import dev.kira.core.crypto.Sha256.toHex
import dev.kira.core.database.JvmEncryptedDriverFactory
import dev.kira.core.database.KiraStoreOpener
import dev.kira.core.database.StoreKeyProvider
import dev.kira.core.database.StoreOpenResult
import dev.kira.core.model.Outcome
import dev.kira.core.net.DestinationPolicy
import dev.kira.core.net.EgressBroker
import dev.kira.core.net.EngineFactory
import dev.kira.core.net.InMemoryEgressLog
import dev.kira.core.testing.InMemorySecretStore
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.content.TextContent
import io.ktor.http.headersOf
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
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
import kotlin.test.assertTrue

class DaemonOptionABAndSshTunnelTest {

    private val spki = "a".repeat(64)

    @Test
    fun optionACaProxyUriParsesAndPairsOverCaVerifiedHttpsWithMutualEd25519Proof() = runTest {
        val hostKp = Ed25519.generateKeyPair()
        val hostPubHex = hostKp.publicKey.toHex()
        val rawUri = "kira://pair?url=https%3A%2F%2Fa1b2c3.preview.oblien.com&node=node_oblien01&label=oblien&spki=$spki&pubkey=$hostPubHex&nonce=nonce_123&tls=ca"
        val parsed = assertNotNull(DaemonPairingUri.parse(rawUri))
        assertTrue(parsed.isCaProxyMode)
        assertEquals("https://a1b2c3.preview.oblien.com", parsed.endpointUrl)
        assertTrue(parsed.toUriString().contains("tls=ca"))

        val dir = Files.createTempDirectory("kira-opt-a-test").toFile()
        val secrets = InMemorySecretStore()
        val opener = KiraStoreOpener(JvmEncryptedDriverFactory(dir), StoreKeyProvider(secrets), "0.1.0-test")
        val store = (opener.open() as StoreOpenResult.Opened).store
        val policy = DestinationPolicy()
        var sawCaClientRequest = false
        var sawSignedRpc = false

        val mockEngine = MockEngine { request ->
            val path = request.url.encodedPath
            val bodyText = (request.body as? TextContent)?.text.orEmpty()
            when (path) {
                "/v1/pairing/claim" -> {
                    sawCaClientRequest = request.url.host == "a1b2c3.preview.oblien.com"
                    val body = Json.parseToJsonElement(bodyText).jsonObject
                    val devId = body["deviceId"]!!.jsonPrimitive.content
                    val devPub = body["devicePubkeyHex"]!!.jsonPrimitive.content
                    val hostProofMsg = "kira-host-proof-v1\nnode_oblien01\n$spki\n$devId\n$devPub".encodeToByteArray()
                    val hostProofHex = Ed25519.sign(hostProofMsg, hostKp.secretKey).toHex()
                    val respJson = buildJsonObject {
                        put("nodeId", "node_oblien01")
                        put("label", "oblien")
                        put("version", "0.1.0")
                        put("osArch", "linux-x86_64")
                        put("spkiSha256", spki)
                        put("hostPubkeyHex", hostPubHex)
                        put("hostProofHex", hostProofHex)
                    }.toString()
                    respond(respJson, HttpStatusCode.OK, headersOf(HttpHeaders.ContentType, ContentType.Application.Json.toString()))
                }
                "/v1/rpc" -> {
                    sawSignedRpc = !request.headers["X-Kira-Signature"].isNullOrBlank() &&
                        !request.headers["X-Kira-Device-Id"].isNullOrBlank()
                    respond("""{"result":{"ok":true}}""", HttpStatusCode.OK, headersOf(HttpHeaders.ContentType, ContentType.Application.Json.toString()))
                }
                else -> respond("{}", HttpStatusCode.NotFound)
            }
        }
        val broker = EgressBroker(policy, InMemoryEgressLog(), engines = EngineFactory { mockEngine })
        try {
            val client = KiraDaemonClient(store, secrets, broker, policy, KiraClock { 1_750_000_000_000L })
            val paired = assertIs<Outcome.Success<*>>(client.claimPairing(parsed)).value
            assertNotNull(paired)
            assertTrue(sawCaClientRequest)
            val savedRow = assertNotNull(store.daemons.get("node_oblien01"))
            assertEquals("ca:$spki", savedRow.spki_sha256)

            val rpcRes = assertIs<Outcome.Success<*>>(client.callRpc("node_oblien01", "host.ping", buildJsonObject {}))
            assertNotNull(rpcRes)
            assertTrue(sawSignedRpc, "Ed25519 request signature must still be sent in Option A reverse-proxy mode")
        } finally {
            store.close()
            dir.deleteRecursively()
        }
    }

    @Test
    fun optionBSshBootstrapFallsBackToBuiltInSshTunnelWhenDirectPortBlockedAndAutoReconnects() = runTest {
        val hostKp = Ed25519.generateKeyPair()
        val hostPubHex = hostKp.publicKey.toHex()
        val dir = Files.createTempDirectory("kira-opt-b-test").toFile()
        val secrets = InMemorySecretStore()
        val opener = KiraStoreOpener(JvmEncryptedDriverFactory(dir), StoreKeyProvider(secrets), "0.1.0-test")
        val store = (opener.open() as StoreOpenResult.Opened).store
        val policy = DestinationPolicy()
        var tunnelStartCount = 0
        var tunnelAlive = true
        var installedAuthorizedKey = false

        val fakeSsh = object : SshTransportPort {
            override val supported = true
            override suspend fun probeHostKey(host: String, port: Int) =
                Outcome.Success(SshHostKeyInfo(host, port, "ssh-ed25519", "SHA256:oblien_fp"))
            override suspend fun exec(spec: SshConnectionSpec, command: String): Outcome<SshExecOutput> {
                if ("authorized_keys" in command) installedAuthorizedKey = true
                return Outcome.Success(SshExecOutput(0, "", ""))
            }
            override suspend fun upload(spec: SshConnectionSpec, data: ByteArray, remotePath: String, mode: Int) =
                Outcome.Success(Unit)
            override suspend fun bootstrapDaemon(spec: SshConnectionSpec, options: SshBootstrapOptions) =
                Outcome.Success(
                    SshBootstrapBundle(
                        nodeId = "node_tun01",
                        label = "oblien",
                        version = "0.1.0",
                        osArch = "linux-x86_64",
                        endpointUrl = "https://ssh.oblien.com:8443",
                        spkiSha256 = spki,
                        hostPubkeyHex = hostPubHex,
                        pairingNonce = "nonce_tun",
                        pairingUrl = "kira://pair?url=https%3A%2F%2Fssh.oblien.com%3A8443&node=node_tun01&spki=$spki&pubkey=$hostPubHex&nonce=nonce_tun",
                    ),
                )
            override suspend fun generateEd25519Keypair(comment: String) =
                Outcome.Success(SshEd25519Keypair("-----BEGIN OPENSSH PRIVATE KEY-----\ntest\n-----END OPENSSH PRIVATE KEY-----", "ssh-ed25519 AAAA $comment", "SHA256:client"))
            override suspend fun startTunnel(spec: SshConnectionSpec, remoteHost: String, remotePort: Int): Outcome<SshTunnelInfo> {
                tunnelStartCount++
                tunnelAlive = true
                return Outcome.Success(SshTunnelInfo("tun_$tunnelStartCount", "127.0.0.1", 40000 + tunnelStartCount))
            }
            override fun isTunnelAlive(tunnelId: String): Boolean = tunnelAlive
            override fun stopTunnel(tunnelId: String): Boolean {
                tunnelAlive = false
                return true
            }
        }

        val mockEngine = MockEngine { request ->
            if (request.url.host == "ssh.oblien.com") {
                throw RuntimeException("Connection refused")
            }
            val bodyText = (request.body as? TextContent)?.text.orEmpty()
            when (request.url.encodedPath) {
                "/v1/pairing/claim" -> {
                    val body = Json.parseToJsonElement(bodyText).jsonObject
                    val devId = body["deviceId"]!!.jsonPrimitive.content
                    val devPub = body["devicePubkeyHex"]!!.jsonPrimitive.content
                    val hostProofMsg = "kira-host-proof-v1\nnode_tun01\n$spki\n$devId\n$devPub".encodeToByteArray()
                    val hostProofHex = Ed25519.sign(hostProofMsg, hostKp.secretKey).toHex()
                    val respJson = buildJsonObject {
                        put("nodeId", "node_tun01")
                        put("label", "oblien")
                        put("version", "0.1.0")
                        put("osArch", "linux-x86_64")
                        put("spkiSha256", spki)
                        put("hostPubkeyHex", hostPubHex)
                        put("hostProofHex", hostProofHex)
                    }.toString()
                    respond(respJson, HttpStatusCode.OK, headersOf(HttpHeaders.ContentType, ContentType.Application.Json.toString()))
                }
                "/v1/host" -> {
                    val respJson = buildJsonObject {
                        put("nodeId", "node_tun01")
                        put("label", "oblien")
                        put("version", "0.1.0")
                        put("osArch", "linux-x86_64")
                        put("spkiSha256", spki)
                        put("hostPubkeyHex", hostPubHex)
                        put("status", "online")
                    }.toString()
                    respond(respJson, HttpStatusCode.OK, headersOf(HttpHeaders.ContentType, ContentType.Application.Json.toString()))
                }
                else -> respond("{}", HttpStatusCode.NotFound)
            }
        }
        val broker = EgressBroker(policy, InMemoryEgressLog(), engines = EngineFactory { mockEngine })
        try {
            val client = KiraDaemonClient(store, secrets, broker, policy, KiraClock { 1_750_000_000_000L }, sshTransport = fakeSsh)
            val orch = SshBootstrapOrchestrator(fakeSsh, client)
            val spec = SshConnectionSpec(
                host = "ssh.oblien.com",
                port = 22,
                username = "3ec5f2d049a816b5",
                expectedHostKeySha256 = "SHA256:oblien_fp",
                password = "ephemeral-password",
            )
            val res = assertIs<Outcome.Success<SshBootstrapResult>>(orch.installAndPair(spec)).value
            assertEquals("node_tun01", res.daemon.id)
            assertTrue(installedAuthorizedKey, "Should install generated Ed25519 client key into authorized_keys")
            assertEquals(1, tunnelStartCount)
            val storedTunnelJson = assertNotNull(secrets.get(KiraDaemonClient.tunnelSecretRef("node_tun01"))).decodeToString()
            assertTrue(storedTunnelJson.contains("BEGIN OPENSSH PRIVATE KEY"))
            assertFalse(storedTunnelJson.contains("ephemeral-password"))

            // Simulate tunnel drop (e.g. mobile app background/resume) -> health() auto-reconnects tunnel!
            tunnelAlive = false
            val healthRes = assertIs<Outcome.Success<*>>(client.health("node_tun01"))
            assertNotNull(healthRes)
            assertEquals(2, tunnelStartCount, "Dropped tunnel must automatically reconnect on next call/resume")

            // Simulate forced reconnect recycling an existing live tunnel and credential rotation recovery.
            val forced = assertIs<Outcome.Success<*>>(client.forceReconnect("node_tun01"))
            assertNotNull(forced)
            assertEquals(3, tunnelStartCount, "forceReconnect must tear down and re-dial a fresh SSH tunnel")

            val rotated = assertIs<Outcome.Success<*>>(
                client.updateConnectionCredentials(
                    daemonId = "node_tun01",
                    sshUsername = "rotated_user",
                    sshPassword = "fresh-oblien-password",
                ),
            )
            assertNotNull(rotated)
            assertEquals(4, tunnelStartCount, "updateConnectionCredentials must save fresh creds and reconnect immediately")
            val updatedJson = assertNotNull(secrets.get(KiraDaemonClient.tunnelSecretRef("node_tun01"))).decodeToString()
            assertTrue(updatedJson.contains("rotated_user"))
            assertTrue(updatedJson.contains("fresh-oblien-password"))
            assertEquals(null, client.lastErrorFor("node_tun01"))
        } finally {
            store.close()
            dir.deleteRecursively()
        }
    }

    @Test
    fun defaultRelayUrlUsesBuiltinZeroConfigDefaultAndHonorsCustomOrOffOverrides() = runTest {
        val dir = Files.createTempDirectory("kira-default-relay-test").toFile()
        val secrets = InMemorySecretStore()
        val opener = KiraStoreOpener(JvmEncryptedDriverFactory(dir), StoreKeyProvider(secrets), "0.1.0-test")
        val store = (opener.open() as StoreOpenResult.Opened).store
        val policy = DestinationPolicy()
        val broker = EgressBroker(policy, InMemoryEgressLog(), engines = EngineFactory { MockEngine { respond("{}", HttpStatusCode.OK) } })
        try {
            val client = KiraDaemonClient(store, secrets, broker, policy)
            assertEquals(KiraDaemonClient.BUILTIN_DEFAULT_RELAY_URL, client.defaultRelayUrl())
            assertEquals(null, client.customDefaultRelayUrl())
            assertEquals(KiraDaemonClient.BUILTIN_DEFAULT_RELAY_URL, client.effectiveRelayUrlFor("node_any"))

            client.setDefaultRelayUrl("https://self-hosted.example.workers.dev/")
            assertEquals("https://self-hosted.example.workers.dev", client.defaultRelayUrl())
            assertEquals("https://self-hosted.example.workers.dev", client.customDefaultRelayUrl())

            client.setDefaultRelayUrl("off")
            assertEquals(null, client.defaultRelayUrl())
            assertEquals(null, client.customDefaultRelayUrl())

            client.setDefaultRelayUrl(null)
            assertEquals(KiraDaemonClient.BUILTIN_DEFAULT_RELAY_URL, client.defaultRelayUrl())
        } finally {
            store.close()
            dir.deleteRecursively()
        }
    }
}

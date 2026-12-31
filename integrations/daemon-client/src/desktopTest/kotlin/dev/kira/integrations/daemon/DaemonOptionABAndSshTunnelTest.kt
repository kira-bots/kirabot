package dev.kira.integrations.daemon

import dev.kira.core.common.KiraClock
import dev.kira.security.crypto.Ed25519
import dev.kira.security.crypto.KiraLinkCrypto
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
import dev.kira.security.net.EngineFactory
import dev.kira.security.net.InMemoryEgressLog
import dev.kira.security.net.Origin
import dev.kira.core.testing.InMemorySecretStore
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.content.TextContent
import io.ktor.http.headersOf
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.encodeToString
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

    @Test
    fun relayFirstSkipsSshDialPersistsPreferenceAndCoalescesConcurrentHealthProbes() = runTest {
        val hostKp = Ed25519.generateKeyPair()
        val hostPubHex = hostKp.publicKey.toHex()
        val dir = Files.createTempDirectory("kira-relay-first-test").toFile()
        val secrets = InMemorySecretStore()
        val opener = KiraStoreOpener(JvmEncryptedDriverFactory(dir), StoreKeyProvider(secrets), "0.1.0-test")
        val store = (opener.open() as StoreOpenResult.Opened).store
        val policy = DestinationPolicy()
        var sshDialCount = 0
        var relayHealthCalls = 0

        val fakeSsh = object : SshTransportPort {
            override val supported = true
            override suspend fun probeHostKey(host: String, port: Int) =
                Outcome.Success(SshHostKeyInfo(host, port, "ssh-ed25519", "SHA256:oblien_fp"))
            override suspend fun exec(spec: SshConnectionSpec, command: String) =
                Outcome.Success(SshExecOutput(0, "", ""))
            override suspend fun upload(spec: SshConnectionSpec, data: ByteArray, remotePath: String, mode: Int) =
                Outcome.Success(Unit)
            override suspend fun bootstrapDaemon(spec: SshConnectionSpec, options: SshBootstrapOptions) =
                error("unused")
            override suspend fun generateEd25519Keypair(comment: String) = error("unused")
            override suspend fun startTunnel(spec: SshConnectionSpec, remoteHost: String, remotePort: Int): Outcome<SshTunnelInfo> {
                sshDialCount++
                return Outcome.Failure(dev.kira.core.model.KiraError.Auth("SSH auth rotated"))
            }
            override fun isTunnelAlive(tunnelId: String) = false
            override fun stopTunnel(tunnelId: String) = true
        }

        val mockEngine = MockEngine { request ->
            val path = request.url.encodedPath
            val bodyText = (request.body as? TextContent)?.text.orEmpty()
            if (path == "/v1/relay/node_oblien_relay") {
                relayHealthCalls++
                delay(40)
                val envObj = Json.parseToJsonElement(bodyText).jsonObject
                val req = KiraLinkCrypto.SealedClientRequest(
                    reqId = envObj["reqId"]!!.jsonPrimitive.content,
                    nodeId = envObj["nodeId"]!!.jsonPrimitive.content,
                    deviceId = envObj["deviceId"]!!.jsonPrimitive.content,
                    devicePubkeyHex = envObj["devicePubkeyHex"]!!.jsonPrimitive.content,
                    timestampSecs = envObj["timestampSecs"]!!.jsonPrimitive.content.toLong(),
                    ephPubHex = envObj["ephPubHex"]!!.jsonPrimitive.content,
                    sealedB64 = envObj["sealedB64"]!!.jsonPrimitive.content,
                    signatureHex = envObj["signatureHex"]!!.jsonPrimitive.content,
                    respKey = ByteArray(0),
                )
                val hostBody = buildJsonObject {
                    put("nodeId", "node_oblien_relay")
                    put("label", "oblien")
                    put("version", "0.2.2")
                    put("osArch", "linux-x86_64")
                    put("spkiSha256", spki)
                    put("hostPubkeyHex", hostPubHex)
                    put("status", "online")
                }.toString()
                val innerResp = buildJsonObject {
                    put("status", 200)
                    put("body", hostBody)
                }.toString()
                val (_, sealedPair) = assertNotNull(
                    KiraLinkCrypto.daemonOpenAndReply(
                        hostEd25519PublicKey = hostKp.publicKey,
                        hostEd25519SecretKey = hostKp.secretKey,
                        req = req,
                        replyPlaintext = innerResp.encodeToByteArray(),
                    ),
                )
                val (respSealedB64, respSigHex) = sealedPair
                val outJson = buildJsonObject {
                    put("reqId", req.reqId)
                    put("sealedB64", respSealedB64)
                    put("signatureHex", respSigHex)
                }.toString()
                respond(outJson, HttpStatusCode.OK, headersOf(HttpHeaders.ContentType, ContentType.Application.Json.toString()))
            } else {
                respond("{}", HttpStatusCode.NotFound)
            }
        }
        val broker = EgressBroker(policy, InMemoryEgressLog(), engines = EngineFactory { mockEngine })
        try {
            store.daemons.upsert(
                id = "node_oblien_relay",
                label = "oblien",
                endpointUrl = "https://ssh.oblien.com:8443",
                spkiSha256 = spki,
                hostPubkeyHex = hostPubHex,
                status = "offline",
                version = "0.2.2",
                osArch = "linux-x86_64",
                lastSeenAt = 1_750_000_000_000L,
                enabled = true,
            )
            // Seed a stale/rotated SSH tunnel secret to confirm relay-first never dials SSH on launch/resume.
            val staleTunnelJson = """{"sshHost":"ssh.oblien.com","sshPort":22,"username":"expired","expectedHostKeySha256":"SHA256:fp","remoteHost":"127.0.0.1","remotePort":8443}"""
            secrets.put(KiraDaemonClient.tunnelSecretRef("node_oblien_relay"), staleTunnelJson.encodeToByteArray())

            var clockMs = 1_750_000_000_000L
            val client = KiraDaemonClient(store, secrets, broker, policy, KiraClock { clockMs }, sshTransport = fakeSsh)
            client.syncDestinations()

            // Concurrent launch burst of 3 health() calls must coalesce into 1 single relay request and 0 SSH dials!
            val burst = listOf(
                async { client.health("node_oblien_relay") },
                async { client.health("node_oblien_relay") },
                async { client.health("node_oblien_relay") },
            ).awaitAll()
            burst.forEach { assertIs<Outcome.Success<*>>(it) }
            assertEquals(0, sshDialCount, "Relay-first must NOT dial expired SSH tunnel when Kira Link Relay succeeds")
            assertEquals(1, relayHealthCalls, "Concurrent health() burst must coalesce into a single /v1/host call")
            assertEquals("1", store.settings.get(KiraDaemonClient.relayPreferredSettingKey("node_oblien_relay")))
            assertEquals("relay", client.transportModeFor("node_oblien_relay", "online"))

            // Subsequent reconnectTunnels() after app restart uses persisted relay preference without touching SSH.
            clockMs += 5_000L
            val restartedClient = KiraDaemonClient(store, secrets, broker, policy, KiraClock { clockMs }, sshTransport = fakeSsh)
            restartedClient.syncDestinations()
            restartedClient.reconnectTunnels()
            assertEquals(0, sshDialCount, "Restarted client must preserve relay preference and skip SSH dial")
            assertEquals(2, relayHealthCalls)
        } finally {
            store.close()
            dir.deleteRecursively()
        }
    }

    @Test
    fun sshTunneledDaemonFallsBackToSshWhenDefaultRelayReturns503AndPreservesKeyPassphrase() = runTest {
        val hostKp = Ed25519.generateKeyPair()
        val hostPubHex = hostKp.publicKey.toHex()
        val dir = Files.createTempDirectory("kira-opt-b-503-test").toFile()
        val secrets = InMemorySecretStore()
        val opener = KiraStoreOpener(JvmEncryptedDriverFactory(dir), StoreKeyProvider(secrets), "0.1.0-test")
        val store = (opener.open() as StoreOpenResult.Opened).store
        val policy = DestinationPolicy()
        var tunnelStartCount = 0
        var tunnelAlive = false
        var lastTunnelSpec: SshConnectionSpec? = null
        var relay503Calls = 0

        val fakeSsh = object : SshTransportPort {
            override val supported = true
            override suspend fun probeHostKey(host: String, port: Int) =
                Outcome.Success(SshHostKeyInfo(host, port, "ssh-ed25519", "SHA256:oblien_fp"))
            override suspend fun exec(spec: SshConnectionSpec, command: String) =
                Outcome.Success(SshExecOutput(0, "", ""))
            override suspend fun upload(spec: SshConnectionSpec, data: ByteArray, remotePath: String, mode: Int) =
                Outcome.Success(Unit)
            override suspend fun bootstrapDaemon(spec: SshConnectionSpec, options: SshBootstrapOptions) =
                error("unused")
            override suspend fun startTunnel(spec: SshConnectionSpec, remoteHost: String, remotePort: Int): Outcome<SshTunnelInfo> {
                tunnelStartCount++
                tunnelAlive = true
                lastTunnelSpec = spec
                return Outcome.Success(SshTunnelInfo("tun503_$tunnelStartCount", "127.0.0.1", 41000 + tunnelStartCount))
            }
            override fun isTunnelAlive(tunnelId: String): Boolean = tunnelAlive
            override fun stopTunnel(tunnelId: String): Boolean {
                tunnelAlive = false
                return true
            }
        }

        val mockEngine = MockEngine { request ->
            when {
                request.url.encodedPath.startsWith("/v1/relay/") -> {
                    relay503Calls++
                    respond(
                        """{"error":"daemon_offline","nodeId":"node_ssh503"}""",
                        HttpStatusCode.ServiceUnavailable,
                        headersOf(HttpHeaders.ContentType, ContentType.Application.Json.toString()),
                    )
                }
                request.url.host == "127.0.0.1" && request.url.encodedPath == "/v1/host" -> {
                    val respJson = buildJsonObject {
                        put("nodeId", "node_ssh503")
                        put("label", "ssh-box")
                        put("version", "0.2.2")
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
            store.daemons.upsert(
                id = "node_ssh503",
                label = "ssh-box",
                endpointUrl = "https://ssh.oblien.com:8443",
                spkiSha256 = spki,
                hostPubkeyHex = hostPubHex,
                status = "offline",
                version = "0.2.2",
                osArch = "linux-x86_64",
                lastSeenAt = 1_750_000_000_000L,
                enabled = true,
            )
            val tunnelCfg = SshTunnelConfig(
                sshHost = "ssh.oblien.com",
                sshPort = 22,
                username = "ubuntu",
                expectedHostKeySha256 = "SHA256:oblien_fp",
                privateKeyPem = "-----BEGIN OPENSSH PRIVATE KEY-----\ntest\n-----END OPENSSH PRIVATE KEY-----",
                remoteHost = "127.0.0.1",
                remotePort = 8443,
                keyPassphrase = "initial-passphrase",
            )
            assertEquals("initial-passphrase", tunnelCfg.toConnectionSpec().keyPassphrase)
            val tunnelJson = Json.encodeToString(SshTunnelConfig.serializer(), tunnelCfg)
            secrets.put(KiraDaemonClient.tunnelSecretRef("node_ssh503"), tunnelJson.encodeToByteArray())

            var clockMs = 1_750_000_000_000L
            val client = KiraDaemonClient(store, secrets, broker, policy, KiraClock { clockMs }, sshTransport = fakeSsh)
            client.syncDestinations()

            // Default relay returns 503 daemon_offline -> must fall back to SSH tunnel and pass keyPassphrase!
            val res = assertIs<Outcome.Success<*>>(client.health("node_ssh503"))
            assertNotNull(res.value)
            assertEquals(1, tunnelStartCount, "SSH-tunneled daemon must fall back to SSH when default relay returns 503")
            assertEquals("initial-passphrase", lastTunnelSpec?.keyPassphrase)
            assertTrue(relay503Calls >= 1)

            // Updating keyPassphrase via updateConnectionCredentials persists and forwards the new passphrase.
            clockMs += 5_000L
            val updated = assertIs<Outcome.Success<*>>(
                client.updateConnectionCredentials(
                    daemonId = "node_ssh503",
                    sshKeyPassphrase = "rotated-passphrase",
                ),
            )
            assertNotNull(updated.value)
            assertEquals("rotated-passphrase", lastTunnelSpec?.keyPassphrase)

            // After tunnel drops, reconnectTunnels() must re-establish SSH even when defaultRelayUrl() is configured.
            tunnelAlive = false
            clockMs += 5_000L
            val beforeReconnect = tunnelStartCount
            client.reconnectTunnels()
            assertEquals(beforeReconnect + 1, tunnelStartCount, "reconnectTunnels must reconnect SSH for non-relay-bound daemon")
        } finally {
            store.close()
            dir.deleteRecursively()
        }
    }

    @Test
    fun concurrentSyncDestinationsDuringClaimPairingPreservesTemporaryOriginAndCleansUpAfterFailure() = runTest {
        val hostKp = Ed25519.generateKeyPair()
        val hostPubHex = hostKp.publicKey.toHex()
        val dir = Files.createTempDirectory("kira-pairing-race-test").toFile()
        val secrets = InMemorySecretStore()
        val opener = KiraStoreOpener(JvmEncryptedDriverFactory(dir), StoreKeyProvider(secrets), "0.1.0-test")
        val store = (opener.open() as StoreOpenResult.Opened).store
        val policy = DestinationPolicy()
        val tempOrigin = assertNotNull(Origin.parse("https://pairing-temp.example.com:8443"))
        var clientRef: KiraDaemonClient? = null
        var stillAllowlistedAfterSync = false

        val mockEngine = MockEngine { request ->
            if (request.url.encodedPath == "/v1/pairing/claim") {
                // Simulate concurrent background syncDestinations() while claimPairing is in flight.
                clientRef?.syncDestinations()
                stillAllowlistedAfterSync = policy.destinations.value.any { it.origin == tempOrigin }
                respond("""{"error":"expired"}""", HttpStatusCode.Unauthorized)
            } else {
                respond("{}", HttpStatusCode.NotFound)
            }
        }
        val broker = EgressBroker(policy, InMemoryEgressLog(), engines = EngineFactory { mockEngine })
        try {
            val client = KiraDaemonClient(store, secrets, broker, policy, KiraClock { 1_750_000_000_000L })
            clientRef = client
            val uri = DaemonPairingUri(
                endpointUrl = "https://pairing-temp.example.com:8443",
                nodeId = "node_0123456789abcdef",
                spkiSha256 = spki,
                hostPubkeyHex = hostPubHex,
                pairingNonce = "nonce_race_1",
                label = "Temp",
            )
            assertIs<Outcome.Failure>(client.claimPairing(uri))
            assertTrue(stillAllowlistedAfterSync, "Concurrent syncDestinations() must not drop active pairing origin")
            assertFalse(
                policy.destinations.value.any { it.origin == tempOrigin },
                "Temporary pairing origin must be removed after claimPairing finishes",
            )
        } finally {
            store.close()
            dir.deleteRecursively()
        }
    }

    @Test fun relay503OfflineWithFailedSshFallbackReportsOfflineNotRotatedSshAndAppliesBackoff() = runTest {
        val dir = Files.createTempDirectory("kira-offline-backoff-test").toFile()
        val secrets = InMemorySecretStore()
        val opener = KiraStoreOpener(JvmEncryptedDriverFactory(dir), StoreKeyProvider(secrets), "0.1.0-test")
        val store = (opener.open() as StoreOpenResult.Opened).store
        val policy = DestinationPolicy()
        val hostKeys = Ed25519.generateKeyPair()
        val hostPubHex = hostKeys.publicKey.toHex()
        val spki = Sha256.digest("offline-relay-spki".encodeToByteArray()).toHex()
        var relayCalls = 0
        var sshCalls = 0

        val fakeSsh = object : SshTransportPort {
            override val supported: Boolean = true
            override suspend fun probeHostKey(host: String, port: Int) =
                Outcome.Success(SshHostKeyInfo(host, port, "ssh-ed25519", "SHA256:oblien_fp"))
            override suspend fun exec(spec: SshConnectionSpec, command: String) =
                Outcome.Failure(KiraError.Auth("SSH authentication failed"))
            override suspend fun upload(spec: SshConnectionSpec, data: ByteArray, remotePath: String, mode: Int) =
                Outcome.Failure(KiraError.Auth("SSH authentication failed"))
            override suspend fun bootstrapDaemon(spec: SshConnectionSpec, options: SshBootstrapOptions) =
                error("unused")
            override suspend fun generateEd25519Keypair(comment: String) = error("unused")
            override suspend fun startTunnel(spec: SshConnectionSpec, remoteHost: String, remotePort: Int): Outcome<SshTunnelInfo> {
                sshCalls++
                return Outcome.Failure(KiraError.Auth("SSH authentication failed"))
            }
            override fun isTunnelAlive(tunnelId: String): Boolean = false
            override fun stopTunnel(tunnelId: String): Boolean = true
        }

        val mockEngine = MockEngine { request ->
            if (request.url.encodedPath.startsWith("/v1/relay/")) {
                relayCalls++
                respond(
                    """{"error":"daemon_offline","nodeId":"node_offline_503"}""",
                    HttpStatusCode.ServiceUnavailable,
                    headersOf(HttpHeaders.ContentType, ContentType.Application.Json.toString()),
                )
            } else {
                respond("", HttpStatusCode.BadGateway)
            }
        }
        val broker = EgressBroker(policy, InMemoryEgressLog(), engines = EngineFactory { mockEngine })
        try {
            store.daemons.upsert(
                id = "node_offline_503",
                label = "oblien",
                endpointUrl = "https://ssh.oblien.com:8443",
                spkiSha256 = spki,
                hostPubkeyHex = hostPubHex,
                status = "online",
                version = "0.2.5-rc.2",
                osArch = "linux-x86_64",
                lastSeenAt = 1_750_000_000_000L,
                enabled = true,
            )
            val tunnelJson = """{"sshHost":"ssh.oblien.com","sshPort":22,"username":"ephemeral","expectedHostKeySha256":"SHA256:fp","remoteHost":"127.0.0.1","remotePort":8443}"""
            secrets.put(KiraDaemonClient.tunnelSecretRef("node_offline_503"), tunnelJson.encodeToByteArray())

            var clockMs = 1_750_000_000_000L
            val client = KiraDaemonClient(store, secrets, broker, policy, KiraClock { clockMs }, sshTransport = fakeSsh)
            client.syncDestinations()

            assertIs<Outcome.Failure>(client.health("node_offline_503"))
            val err = client.lastErrorFor("node_offline_503").orEmpty()
            assertTrue(
                "offline" in err.lowercase() && "rotated" !in err.lowercase(),
                "Relay daemon_offline must not blame rotated SSH credentials: $err",
            )
            val callsAfterFirst = relayCalls
            // Immediate second call within offline backoff window must not hammer relay or SSH again.
            clockMs += 500L
            assertIs<Outcome.Failure>(client.health("node_offline_503"))
            assertEquals(callsAfterFirst, relayCalls, "Offline backoff must suppress immediate relay storm")
            assertEquals(1, sshCalls, "Offline backoff must suppress repeated SSH attempts")
        } finally {
            store.close()
            dir.deleteRecursively()
        }
    }
}

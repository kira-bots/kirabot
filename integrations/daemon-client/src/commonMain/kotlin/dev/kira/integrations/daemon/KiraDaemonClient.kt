package dev.kira.integrations.daemon

import dev.kira.core.common.KiraClock
import dev.kira.core.common.SecureRandomSource
import dev.kira.core.crypto.Ed25519
import dev.kira.core.crypto.Sha256
import dev.kira.core.crypto.Sha256.toHex
import dev.kira.core.database.KiraStore
import dev.kira.core.database.db.Kira_daemon
import dev.kira.core.model.KiraError
import dev.kira.core.model.Outcome
import dev.kira.core.net.AllowedDestination
import dev.kira.core.net.DestinationPolicy
import dev.kira.core.net.EgressBroker
import dev.kira.core.net.EgressPurpose
import dev.kira.core.net.Origin
import dev.kira.core.net.isValidSpkiSha256Hex
import dev.kira.core.net.statusToKiraError
import dev.kira.core.net.toKiraError
import dev.kira.core.secrets.SecretRef
import dev.kira.core.secrets.SecretStore
import dev.kira.domain.tools.daemon.DaemonBridgePort
import dev.kira.domain.tools.daemon.DaemonEventRecord
import dev.kira.domain.tools.daemon.DaemonHostInfo
import dev.kira.domain.tools.daemon.DaemonOtaRequest
import io.ktor.client.HttpClient
import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.client.request.post
import io.ktor.client.request.setBody
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.contentType
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put

/**
 * SPKI-pinned TLS + Ed25519 signed RPC client for paired `kira-daemon` companion servers.
 *
 * Strictly honors `checkEgressChokePoint`: every network call obtains its SPKI-pinned client from
 * `broker.spkiPinnedClient(EgressPurpose.DAEMON, origin, spkiSha256)` — never constructs an `HttpClient` directly.
 */
class KiraDaemonClient(
    private val store: KiraStore,
    private val secrets: SecretStore,
    private val broker: EgressBroker,
    private val egressPolicy: DestinationPolicy,
    private val clock: KiraClock = KiraClock.System,
    private val sshTransport: SshTransportPort = PlatformSshTransport.defaultTransport(),
) : DaemonBridgePort {

    private val json = Json { ignoreUnknownKeys = true; explicitNulls = false }
    private val keyMutex = Mutex()
    private val tunnelMutex = Mutex()
    private val activeTunnels = mutableMapOf<String, SshTunnelInfo>()

    @Serializable
    private data class StoredDeviceIdentity(
        val deviceId: String,
        val publicKeyHex: String,
        val secretKeyHex: String,
    )

    override val supported: Boolean = true

    /** Recomputes `EgressPurpose.DAEMON` destinations from enabled paired daemons and active SSH tunnels. */
    fun syncDestinations() {
        val daemonEntries = store.daemons.list()
            .filter { it.enabled != 0L }
            .mapNotNull { row ->
                Origin.parse(row.endpoint_url)?.let { origin ->
                    AllowedDestination(
                        origin = origin,
                        purposes = setOf(EgressPurpose.DAEMON),
                        allowCleartext = origin.isCleartext && origin.host in LOCAL_HOSTS,
                        label = row.label.ifBlank { row.id },
                    )
                }
            }
        val tunnelEntries = activeTunnels.entries.mapNotNull { (id, info) ->
            Origin.parse("https://${info.localHost}:${info.localPort}")?.let { origin ->
                AllowedDestination(
                    origin = origin,
                    purposes = setOf(EgressPurpose.DAEMON),
                    allowCleartext = false,
                    label = "ssh-tunnel-$id",
                )
            }
        }
        egressPolicy.replaceForPurposes(setOf(EgressPurpose.DAEMON), (daemonEntries + tunnelEntries).distinctBy { it.origin })
    }

    /** Stops and removes any active SSH tunnel and stored tunnel credentials for [daemonId]. */
    suspend fun disconnectTunnel(daemonId: String, clearSavedConfig: Boolean = false) {
        tunnelMutex.withLock {
            activeTunnels.remove(daemonId)?.let { sshTransport.stopTunnel(it.tunnelId) }
        }
        if (clearSavedConfig) {
            secrets.delete(tunnelSecretRef(daemonId))
        }
        syncDestinations()
    }

    /** Best-effort reconnect of all enabled SSH-tunneled daemons (called on app resume / foreground). */
    suspend fun reconnectTunnels() {
        if (!sshTransport.supported) return
        val enabledDaemons = store.daemons.list().filter { it.enabled != 0L }
        for (daemon in enabledDaemons) {
            if (loadTunnelConfig(daemon.id) != null) {
                resolveActiveEndpoint(daemon)
            }
        }
    }

    /**
     * Claims a pairing nonce through a local loopback SSH tunnel (`Option B`) when direct HTTPS
     * port access is unavailable (e.g. Oblien microVMs or firewalled VPSes).
     */
    suspend fun claimPairingViaSshTunnel(
        pairingUri: DaemonPairingUri,
        tunnelConfig: SshTunnelConfig,
        deviceLabel: String = "Kira Client",
    ): Outcome<Kira_daemon> {
        if (!sshTransport.supported) {
            return Outcome.Failure(KiraError.Policy("Native SSH tunnel is not available on this platform"))
        }
        val started = when (val t = sshTransport.startTunnel(
            spec = tunnelConfig.toConnectionSpec(timeoutSecs = 30),
            remoteHost = tunnelConfig.remoteHost,
            remotePort = tunnelConfig.remotePort,
        )) {
            is Outcome.Failure -> return t
            is Outcome.Success -> t.value
        }
        val localEndpoint = "https://${started.localHost}:${started.localPort}"
        val tunneledUri = pairingUri.copy(
            endpointUrl = localEndpoint,
            tlsMode = DaemonPairingUri.TLS_MODE_SPKI,
        )
        val claimed = claimPairing(tunneledUri, deviceLabel)
        return when (claimed) {
            is Outcome.Failure -> {
                sshTransport.stopTunnel(started.tunnelId)
                claimed
            }
            is Outcome.Success -> {
                val savedRow = claimed.value
                saveTunnelConfig(savedRow.id, tunnelConfig)
                tunnelMutex.withLock {
                    activeTunnels.put(savedRow.id, started)?.let { old ->
                        if (old.tunnelId != started.tunnelId) sshTransport.stopTunnel(old.tunnelId)
                    }
                }
                val displayEndpoint = "https://${tunnelConfig.sshHost}:${tunnelConfig.remotePort}"
                val updated = store.daemons.upsert(
                    id = savedRow.id,
                    label = savedRow.label,
                    endpointUrl = displayEndpoint,
                    spkiSha256 = savedRow.spki_sha256,
                    hostPubkeyHex = savedRow.host_pubkey_hex,
                    status = "online",
                    version = savedRow.version,
                    osArch = savedRow.os_arch,
                    lastSeenAt = clock.nowMillis(),
                    enabled = true,
                )
                syncDestinations()
                Outcome.Success(updated)
            }
        }
    }

    /**
     * Claims a 5-minute single-use pairing nonce from a [DaemonPairingUri] (QR, pasted URL, or SSH bootstrap),
     * verifies the daemon's SPKI pin + mutual Ed25519 host proof, and persists the paired daemon in `store.daemons`.
     */
    suspend fun claimPairing(
        pairingUri: DaemonPairingUri,
        deviceLabel: String = "Kira Client",
    ): Outcome<Kira_daemon> {
        val origin = Origin.parse(pairingUri.endpointUrl)
            ?: return Outcome.Failure(KiraError.InvalidRequest("invalid daemon endpoint URL"))
        if (origin.isCleartext && origin.host !in LOCAL_HOSTS) {
            return Outcome.Failure(KiraError.Policy("remote kira-daemon endpoints must use https"))
        }

        // Temporarily allowlist this daemon origin for pairing handshake; restored via syncDestinations() in finally.
        val existingDaemonEntries = egressPolicy.destinations.value
            .filter { EgressPurpose.DAEMON in it.purposes && it.origin != origin }
        egressPolicy.replaceForPurposes(
            setOf(EgressPurpose.DAEMON),
            existingDaemonEntries + AllowedDestination(
                origin = origin,
                purposes = setOf(EgressPurpose.DAEMON),
                allowCleartext = origin.isCleartext && origin.host in LOCAL_HOSTS,
                label = pairingUri.label.ifBlank { origin.host },
            ),
        )

        return try {
            val identity = ensureDeviceIdentity()
            val proofMsg = "kira-pair-v1\n${pairingUri.nodeId}\n${pairingUri.pairingNonce}\n${identity.deviceId}"
                .encodeToByteArray()
            val proofSigHex = Ed25519.sign(proofMsg, identity.secretKeyHex.hexToBytes()).toHex()

            val body = buildJsonObject {
                put("pairingNonce", pairingUri.pairingNonce)
                put("deviceId", identity.deviceId)
                put("deviceLabel", deviceLabel.trim().ifEmpty { identity.deviceId })
                put("devicePubkeyHex", identity.publicKeyHex)
                put("proofSignatureHex", proofSigHex)
            }.toString()

            val storedPin = DaemonPairingUri.encodeStoredSpkiPin(pairingUri.spkiSha256, pairingUri.tlsMode)
            val httpClient = when (val c = daemonHttpClient(origin, storedPin)) {
                is Outcome.Failure -> return c
                is Outcome.Success -> c.value
            }
            val resp = httpClient
                .post("${pairingUri.endpointUrl.trimEnd('/')}/v1/pairing/claim") {
                    contentType(ContentType.Application.Json)
                    setBody(body)
                }
            val text = resp.bodyAsText()
            resp.statusToKiraError()?.let { err ->
                return Outcome.Failure(withDetail(err, text))
            }

            val obj = json.parseToJsonElement(text).jsonObject
            val respNode = obj["nodeId"]?.jsonPrimitive?.contentOrNull.orEmpty()
            val respSpki = obj["spkiSha256"]?.jsonPrimitive?.contentOrNull?.lowercase().orEmpty()
            val respHostPk = obj["hostPubkeyHex"]?.jsonPrimitive?.contentOrNull?.lowercase().orEmpty()
            val respHostProof = obj["hostProofHex"]?.jsonPrimitive?.contentOrNull?.lowercase().orEmpty()

            if (respNode != pairingUri.nodeId ||
                respSpki != pairingUri.spkiSha256.lowercase() ||
                respHostPk != pairingUri.hostPubkeyHex.lowercase()
            ) {
                return Outcome.Failure(
                    KiraError.Auth("daemon identity or SPKI fingerprint mismatch during pairing"),
                )
            }

            // Verify mutual Ed25519 host proof signed by the pinned host public key.
            val expectedHostProofMsg =
                "kira-host-proof-v1\n$respNode\n$respSpki\n${identity.deviceId}\n${identity.publicKeyHex}"
                    .encodeToByteArray()
            val proofValid = respHostProof.length == 128 &&
                Ed25519.verify(
                    signature = respHostProof.hexToBytes(),
                    message = expectedHostProofMsg,
                    publicKey = respHostPk.hexToBytes(),
                )
            if (!proofValid) {
                return Outcome.Failure(KiraError.Auth("daemon host Ed25519 mutual proof invalid"))
            }

            val label = pairingUri.label.ifBlank {
                obj["label"]?.jsonPrimitive?.contentOrNull.orEmpty().ifBlank { origin.host }
            }
            val version = obj["version"]?.jsonPrimitive?.contentOrNull.orEmpty()
            val osArch = obj["osArch"]?.jsonPrimitive?.contentOrNull.orEmpty()

            val saved = store.daemons.upsert(
                id = respNode,
                label = label,
                endpointUrl = pairingUri.endpointUrl.trimEnd('/'),
                spkiSha256 = DaemonPairingUri.encodeStoredSpkiPin(respSpki, pairingUri.tlsMode),
                hostPubkeyHex = respHostPk,
                status = "online",
                version = version,
                osArch = osArch,
                lastSeenAt = clock.nowMillis(),
                enabled = true,
            )
            Outcome.Success(saved)
        } catch (e: CancellationException) {
            throw e
        } catch (t: Throwable) {
            Outcome.Failure(t.toKiraError())
        } finally {
            syncDestinations()
        }
    }

    override suspend fun health(daemonId: String): Outcome<DaemonHostInfo> {
        val daemon = store.daemons.get(daemonId)
            ?: return Outcome.Failure(KiraError.InvalidRequest("unknown paired daemon $daemonId"))
        val (baseUrl, origin, effectivePin) = when (val ep = resolveActiveEndpoint(daemon)) {
            is Outcome.Failure -> {
                store.daemons.updateStatus(daemonId, status = "offline")
                return ep
            }
            is Outcome.Success -> ep.value
        }
        val httpClient = when (val c = daemonHttpClient(origin, effectivePin)) {
            is Outcome.Failure -> return c
            is Outcome.Success -> c.value
        }
        return try {
            val resp = httpClient
                .get("${baseUrl.trimEnd('/')}/v1/host")
            val text = resp.bodyAsText()
            resp.statusToKiraError()?.let { err ->
                store.daemons.updateStatus(daemonId, status = "error")
                return Outcome.Failure(withDetail(err, text))
            }
            val obj = json.parseToJsonElement(text).jsonObject
            val info = DaemonHostInfo(
                nodeId = obj["nodeId"]?.jsonPrimitive?.contentOrNull ?: daemonId,
                label = obj["label"]?.jsonPrimitive?.contentOrNull ?: daemon.label,
                version = obj["version"]?.jsonPrimitive?.contentOrNull.orEmpty(),
                osArch = obj["osArch"]?.jsonPrimitive?.contentOrNull.orEmpty(),
                spkiSha256 = obj["spkiSha256"]?.jsonPrimitive?.contentOrNull.orEmpty(),
                hostPubkeyHex = obj["hostPubkeyHex"]?.jsonPrimitive?.contentOrNull.orEmpty(),
                status = obj["status"]?.jsonPrimitive?.contentOrNull ?: "online",
                capabilities = (obj["capabilities"] as? JsonArray)
                    ?.mapNotNull { it.jsonPrimitive.contentOrNull }
                    ?.toSet()
                    .orEmpty(),
                detectedServices = (obj["detectedServices"] as? JsonArray)
                    ?.mapNotNull { it.jsonPrimitive.contentOrNull }
                    .orEmpty(),
            )
            val (_, expectedSpkiHex) = DaemonPairingUri.decodeStoredSpkiPin(daemon.spki_sha256)
            if (!info.spkiSha256.equals(expectedSpkiHex, ignoreCase = true) ||
                !info.hostPubkeyHex.equals(daemon.host_pubkey_hex, ignoreCase = true)
            ) {
                store.daemons.updateStatus(daemonId, status = "error")
                return Outcome.Failure(KiraError.Auth("daemon SPKI or Ed25519 host identity mismatch"))
            }
            val capsJson = JsonObject(info.capabilities.associateWith { JsonPrimitive(true) }).toString()
            store.daemons.updateStatus(
                id = daemonId,
                status = info.status.ifBlank { "online" },
                version = info.version,
                osArch = info.osArch,
                capabilitiesJson = capsJson,
                lastSeenAt = clock.nowMillis(),
            )
            Outcome.Success(info)
        } catch (e: CancellationException) {
            throw e
        } catch (t: Throwable) {
            store.daemons.updateStatus(daemonId, status = "offline")
            Outcome.Failure(t.toKiraError())
        }
    }

    override suspend fun callRpc(
        daemonId: String,
        method: String,
        params: JsonObject,
    ): Outcome<JsonObject> {
        val daemon = store.daemons.get(daemonId)
            ?: return Outcome.Failure(KiraError.InvalidRequest("unknown paired daemon $daemonId"))
        val (baseUrl, origin, effectivePin) = when (val ep = resolveActiveEndpoint(daemon)) {
            is Outcome.Failure -> return ep
            is Outcome.Success -> ep.value
        }

        val bodyText = buildJsonObject {
            put("method", method)
            put("params", params)
        }.toString()

        val httpClient = when (val c = daemonHttpClient(origin, effectivePin)) {
            is Outcome.Failure -> return c
            is Outcome.Success -> c.value
        }
        return try {
            val headers = signHttpRequest("POST", "/v1/rpc", bodyText.encodeToByteArray())
            val resp = httpClient
                .post("${baseUrl.trimEnd('/')}/v1/rpc") {
                    contentType(ContentType.Application.Json)
                    headers.forEach { (k, v) -> header(k, v) }
                    setBody(bodyText)
                }
            val respText = resp.bodyAsText()
            val parsed = runCatching { json.parseToJsonElement(respText).jsonObject }.getOrNull()
            val rpcError = parsed?.get("error") as? JsonObject
            if (rpcError != null) {
                val code = rpcError["code"]?.jsonPrimitive?.contentOrNull.orEmpty()
                val msg = rpcError["message"]?.jsonPrimitive?.contentOrNull ?: respText
                return Outcome.Failure(mapRpcError(code, msg, resp.status.value))
            }
            resp.statusToKiraError()?.let { err ->
                return Outcome.Failure(withDetail(err, respText))
            }
            val resultObj = (parsed?.get("result") as? JsonObject) ?: JsonObject(emptyMap())
            Outcome.Success(resultObj)
        } catch (e: CancellationException) {
            throw e
        } catch (t: Throwable) {
            Outcome.Failure(t.toKiraError())
        }
    }

    override suspend fun pollEvents(
        daemonId: String,
        afterSeq: Long,
        limit: Int,
    ): Outcome<List<DaemonEventRecord>> {
        val daemon = store.daemons.get(daemonId)
            ?: return Outcome.Failure(KiraError.InvalidRequest("unknown paired daemon $daemonId"))
        val (baseUrl, origin, effectivePin) = when (val ep = resolveActiveEndpoint(daemon)) {
            is Outcome.Failure -> return ep
            is Outcome.Success -> ep.value
        }
        val clamped = limit.coerceIn(1, 1000)
        val pathAndQuery = "/v1/events?after=$afterSeq&limit=$clamped"

        val httpClient = when (val c = daemonHttpClient(origin, effectivePin)) {
            is Outcome.Failure -> return c
            is Outcome.Success -> c.value
        }
        return try {
            val headers = signHttpRequest("GET", pathAndQuery, ByteArray(0))
            val resp = httpClient
                .get("${baseUrl.trimEnd('/')}$pathAndQuery") {
                    headers.forEach { (k, v) -> header(k, v) }
                }
            val text = resp.bodyAsText()
            resp.statusToKiraError()?.let { err ->
                return Outcome.Failure(withDetail(err, text))
            }
            val root = json.parseToJsonElement(text).jsonObject
            val arr = root["events"] as? JsonArray ?: JsonArray(emptyList())
            val events = arr.mapNotNull { el ->
                val obj = el as? JsonObject ?: return@mapNotNull null
                val seq = obj["seq"]?.jsonPrimitive?.longOrNull ?: return@mapNotNull null
                DaemonEventRecord(
                    seq = seq,
                    kind = obj["kind"]?.jsonPrimitive?.contentOrNull.orEmpty(),
                    runId = obj["runId"]?.jsonPrimitive?.contentOrNull,
                    chatId = obj["chatId"]?.jsonPrimitive?.contentOrNull,
                    payloadJson = obj["payloadJson"]?.jsonPrimitive?.contentOrNull ?: "{}",
                    createdAt = obj["createdAt"]?.jsonPrimitive?.longOrNull ?: 0L,
                )
            }
            events.maxOfOrNull { it.seq }?.let { maxSeq ->
                store.daemons.advanceEventSeq(daemonId, maxSeq)
            }
            Outcome.Success(events)
        } catch (e: CancellationException) {
            throw e
        } catch (t: Throwable) {
            Outcome.Failure(t.toKiraError())
        }
    }

    override suspend fun requestOtaUpdate(
        daemonId: String,
        request: DaemonOtaRequest,
    ): Outcome<String> {
        val daemon = store.daemons.get(daemonId)
            ?: return Outcome.Failure(KiraError.InvalidRequest("unknown paired daemon $daemonId"))
        val (baseUrl, origin, effectivePin) = when (val ep = resolveActiveEndpoint(daemon)) {
            is Outcome.Failure -> return ep
            is Outcome.Success -> ep.value
        }
        val bodyText = buildJsonObject {
            put("targetVersion", request.targetVersion)
            put("artifactUrl", request.artifactUrl)
            put("expectedSha256", request.expectedSha256)
            put("releaseSignatureHex", request.releaseSignatureHex)
        }.toString()

        val httpClient = when (val c = daemonHttpClient(origin, effectivePin)) {
            is Outcome.Failure -> return c
            is Outcome.Success -> c.value
        }
        return try {
            val headers = signHttpRequest("POST", "/v1/ota/update", bodyText.encodeToByteArray())
            val resp = httpClient
                .post("${baseUrl.trimEnd('/')}/v1/ota/update") {
                    contentType(ContentType.Application.Json)
                    headers.forEach { (k, v) -> header(k, v) }
                    setBody(bodyText)
                }
            val text = resp.bodyAsText()
            resp.statusToKiraError()?.let { err ->
                return Outcome.Failure(withDetail(err, text))
            }
            val status = runCatching {
                json.parseToJsonElement(text).jsonObject["status"]?.jsonPrimitive?.contentOrNull
            }.getOrNull() ?: "swapped"
            Outcome.Success(status)
        } catch (e: CancellationException) {
            throw e
        } catch (t: Throwable) {
            Outcome.Failure(t.toKiraError())
        }
    }

    /** Pushes a scoped encrypted BYOK or MCP env grant to the daemon vault. Strictly rejects `K_presence`. */
    suspend fun pushVaultGrant(
        daemonId: String,
        scope: String,
        label: String,
        providerOrServer: String,
        secretValue: String,
        expiresAtMillis: Long? = null,
    ): Outcome<String> {
        if (scope.contains("presence", ignoreCase = true)) {
            return Outcome.Failure(KiraError.Policy("K_presence must never leave the user device"))
        }
        val daemon = store.daemons.get(daemonId)
            ?: return Outcome.Failure(KiraError.InvalidRequest("unknown paired daemon $daemonId"))
        val (baseUrl, origin, effectivePin) = when (val ep = resolveActiveEndpoint(daemon)) {
            is Outcome.Failure -> return ep
            is Outcome.Success -> ep.value
        }
        val bodyText = buildJsonObject {
            put("scope", scope)
            put("label", label)
            put("providerOrServer", providerOrServer)
            put("secretValue", secretValue)
            if (expiresAtMillis != null) put("expiresAt", expiresAtMillis)
        }.toString()

        val httpClient = when (val c = daemonHttpClient(origin, effectivePin)) {
            is Outcome.Failure -> return c
            is Outcome.Success -> c.value
        }
        return try {
            val headers = signHttpRequest("POST", "/v1/vault/grants", bodyText.encodeToByteArray())
            val resp = httpClient
                .post("${baseUrl.trimEnd('/')}/v1/vault/grants") {
                    contentType(ContentType.Application.Json)
                    headers.forEach { (k, v) -> header(k, v) }
                    setBody(bodyText)
                }
            val text = resp.bodyAsText()
            resp.statusToKiraError()?.let { err ->
                return Outcome.Failure(withDetail(err, text))
            }
            val grantId = json.parseToJsonElement(text).jsonObject["grantId"]?.jsonPrimitive?.contentOrNull
                ?: return Outcome.Failure(KiraError.Unknown("missing grantId in response"))
            Outcome.Success(grantId)
        } catch (e: CancellationException) {
            throw e
        } catch (t: Throwable) {
            Outcome.Failure(t.toKiraError())
        }
    }

    /** Submits an Ed25519-signed HITL approval decision for a paused `daemon_effects` row. */
    suspend fun submitApprovalDecision(
        daemonId: String,
        effectId: String,
        approved: Boolean,
    ): Outcome<JsonObject> {
        val daemon = store.daemons.get(daemonId)
            ?: return Outcome.Failure(KiraError.InvalidRequest("unknown paired daemon $daemonId"))
        val (baseUrl, origin, effectivePin) = when (val ep = resolveActiveEndpoint(daemon)) {
            is Outcome.Failure -> return ep
            is Outcome.Success -> ep.value
        }
        val identity = ensureDeviceIdentity()
        val decision = if (approved) "approve" else "deny"
        val tsSecs = clock.nowMillis() / 1000L
        val sigMsg = "kira-approval-v1\n${daemon.id}\n$effectId\n$decision\n$tsSecs".encodeToByteArray()
        val decisionSigHex = Ed25519.sign(sigMsg, identity.secretKeyHex.hexToBytes()).toHex()

        val path = "/v1/approvals/$effectId/decision"
        val bodyText = buildJsonObject {
            put("decision", decision)
            put("timestampSecs", tsSecs)
            put("decisionSignatureHex", decisionSigHex)
        }.toString()

        val httpClient = when (val c = daemonHttpClient(origin, effectivePin)) {
            is Outcome.Failure -> return c
            is Outcome.Success -> c.value
        }
        return try {
            val headers = signHttpRequest("POST", path, bodyText.encodeToByteArray())
            val resp = httpClient
                .post("${baseUrl.trimEnd('/')}$path") {
                    contentType(ContentType.Application.Json)
                    headers.forEach { (k, v) -> header(k, v) }
                    setBody(bodyText)
                }
            val text = resp.bodyAsText()
            resp.statusToKiraError()?.let { err ->
                return Outcome.Failure(withDetail(err, text))
            }
            Outcome.Success(json.parseToJsonElement(text).jsonObject)
        } catch (e: CancellationException) {
            throw e
        } catch (t: Throwable) {
            Outcome.Failure(t.toKiraError())
        }
    }

    internal suspend fun signHttpRequest(
        method: String,
        pathAndQuery: String,
        body: ByteArray,
    ): Map<String, String> {
        val identity = ensureDeviceIdentity()
        val tsSecs = clock.nowMillis() / 1000L
        val nonce = SecureRandomSource.random.nextBytes(16).toHex()
        val bodySha256 = Sha256.digest(body).toHex()
        val canonical = "${method.uppercase()}\n$pathAndQuery\n$tsSecs\n$nonce\n$bodySha256"
            .encodeToByteArray()
        val sigHex = Ed25519.sign(canonical, identity.secretKeyHex.hexToBytes()).toHex()
        return mapOf(
            "X-Kira-Device-Id" to identity.deviceId,
            "X-Kira-Timestamp" to tsSecs.toString(),
            "X-Kira-Nonce" to nonce,
            "X-Kira-Content-Digest" to "sha-256=$bodySha256",
            "X-Kira-Signature" to sigHex,
        )
    }

    private data class ResolvedDaemonEndpoint(
        val baseUrl: String,
        val origin: Origin,
        val spkiPin: String,
    )

    private suspend fun resolveActiveEndpoint(daemon: Kira_daemon): Outcome<ResolvedDaemonEndpoint> {
        val tunnelCfg = loadTunnelConfig(daemon.id)
        if (tunnelCfg != null && sshTransport.supported) {
            val tunnelInfo = tunnelMutex.withLock {
                val existing = activeTunnels[daemon.id]
                if (existing != null && sshTransport.isTunnelAlive(existing.tunnelId)) {
                    existing
                } else {
                    existing?.let { sshTransport.stopTunnel(it.tunnelId) }
                    when (val started = sshTransport.startTunnel(
                        spec = tunnelCfg.toConnectionSpec(timeoutSecs = 25),
                        remoteHost = tunnelCfg.remoteHost,
                        remotePort = tunnelCfg.remotePort,
                    )) {
                        is Outcome.Failure -> return started
                        is Outcome.Success -> {
                            activeTunnels[daemon.id] = started.value
                            started.value
                        }
                    }
                }
            }
            syncDestinations()
            val localUrl = "https://${tunnelInfo.localHost}:${tunnelInfo.localPort}"
            val localOrigin = Origin.parse(localUrl)
                ?: return Outcome.Failure(KiraError.InvalidRequest("invalid local tunnel origin"))
            val (_, rawHexPin) = DaemonPairingUri.decodeStoredSpkiPin(daemon.spki_sha256)
            return Outcome.Success(ResolvedDaemonEndpoint(localUrl, localOrigin, rawHexPin))
        }
        val origin = Origin.parse(daemon.endpoint_url)
            ?: return Outcome.Failure(KiraError.InvalidRequest("invalid daemon endpoint URL"))
        return Outcome.Success(ResolvedDaemonEndpoint(daemon.endpoint_url, origin, daemon.spki_sha256))
    }

    private suspend fun saveTunnelConfig(daemonId: String, config: SshTunnelConfig) {
        val encoded = json.encodeToString(config).encodeToByteArray()
        secrets.put(tunnelSecretRef(daemonId), encoded)
        encoded.fill(0)
    }

    private suspend fun loadTunnelConfig(daemonId: String): SshTunnelConfig? {
        val bytes = secrets.get(tunnelSecretRef(daemonId)) ?: return null
        return try {
            runCatching { json.decodeFromString<SshTunnelConfig>(bytes.decodeToString()) }.getOrNull()
        } finally {
            bytes.fill(0)
        }
    }

    private fun daemonHttpClient(origin: Origin, spkiSha256: String): Outcome<HttpClient> {
        val (isCaProxy, rawPin) = DaemonPairingUri.decodeStoredSpkiPin(spkiSha256)
        if (!isValidSpkiSha256Hex(rawPin)) {
            return Outcome.Failure(KiraError.Auth("daemon SPKI pin is missing or malformed"))
        }
        if (isCaProxy) {
            if (origin.isCleartext && origin.host !in LOCAL_HOSTS) {
                return Outcome.Failure(KiraError.Policy("reverse-proxy kira-daemon endpoints must use https"))
            }
            return Outcome.Success(broker.client(EgressPurpose.DAEMON, origin))
        }
        return Outcome.Success(broker.spkiPinnedClient(EgressPurpose.DAEMON, origin, rawPin))
    }

    private suspend fun ensureDeviceIdentity(): StoredDeviceIdentity = keyMutex.withLock {
        val existing = secrets.get(DEVICE_IDENTITY_SECRET_REF)
        if (existing != null) {
            val decoded = runCatching { json.decodeFromString<StoredDeviceIdentity>(existing.decodeToString()) }.getOrNull()
            existing.fill(0)
            if (decoded != null) return decoded
        }
        val pair = Ed25519.generateKeyPair()
        val pubHex = pair.publicKey.toHex()
        val secHex = pair.secretKey.toHex()
        val devId = "dev_${Sha256.digest(pair.publicKey).toHex().take(16)}"
        val created = StoredDeviceIdentity(devId, pubHex, secHex)
        val encoded = json.encodeToString(created).encodeToByteArray()
        secrets.put(DEVICE_IDENTITY_SECRET_REF, encoded)
        encoded.fill(0)
        pair.secretKey.fill(0)
        created
    }

    private fun mapRpcError(code: String, message: String, httpStatus: Int): KiraError = when (code) {
        "digest_mismatch" -> KiraError.Policy(message)
        "invalid_request", "invalid_config", "method_not_found", "server_not_found", "not_found" ->
            KiraError.InvalidRequest(message)
        "browser_unsupported" -> KiraError.Policy(message)
        "vault_error" -> KiraError.Auth(message)
        "circuit_open", "outcome_unknown", "line_limit_exceeded" -> KiraError.ProviderUnavailable(message)
        else -> when {
            httpStatus == 401 || httpStatus == 403 -> KiraError.Auth(message)
            httpStatus in 400..499 -> KiraError.InvalidRequest(message)
            else -> KiraError.ProviderUnavailable(message)
        }
    }

    private fun withDetail(err: KiraError, body: String): KiraError {
        val snippet = body.trim().take(240)
        if (snippet.isEmpty()) return err
        return when (err) {
            is KiraError.Auth -> KiraError.Auth(snippet)
            is KiraError.Policy -> KiraError.Policy(snippet)
            is KiraError.InvalidRequest -> KiraError.InvalidRequest(snippet)
            is KiraError.ProviderUnavailable -> KiraError.ProviderUnavailable(snippet)
            is KiraError.Network -> KiraError.Network(snippet)
            else -> err
        }
    }

    companion object {
        val DEVICE_IDENTITY_SECRET_REF: SecretRef = SecretRef("daemon/device_ed25519")
        fun tunnelSecretRef(daemonId: String): SecretRef = SecretRef("daemon/ssh_tunnel/$daemonId")
        private val LOCAL_HOSTS = setOf("localhost", "127.0.0.1", "::1")

        internal fun String.hexToBytes(): ByteArray {
            val clean = trim()
            require(clean.length % 2 == 0) { "odd hex string length" }
            return ByteArray(clean.length / 2) { i ->
                clean.substring(i * 2, i * 2 + 2).toInt(16).toByte()
            }
        }
    }
}

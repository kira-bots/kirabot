package dev.kira.integrations.daemon

import dev.kira.core.common.KiraClock
import dev.kira.core.common.SecureRandomSource
import dev.kira.core.common.SimpleLock
import dev.kira.core.logging.KiraLog
import dev.kira.core.logging.LogCategory
import dev.kira.security.crypto.Ed25519
import dev.kira.security.crypto.KiraLinkCrypto
import dev.kira.security.crypto.Sha256
import dev.kira.security.crypto.Sha256.toHex
import dev.kira.core.database.KiraStore
import dev.kira.core.database.db.Kira_daemon
import dev.kira.core.model.KiraError
import dev.kira.core.model.Outcome
import dev.kira.security.net.AllowedDestination
import dev.kira.security.net.DestinationPolicy
import dev.kira.security.net.EgressBroker
import dev.kira.security.net.EgressPurpose
import dev.kira.security.net.Origin
import dev.kira.security.net.isValidSpkiSha256Hex
import dev.kira.core.net.statusToKiraError
import dev.kira.core.net.toKiraError
import dev.kira.core.net.toKiraOutcome
import dev.kira.security.secrets.SecretRef
import dev.kira.security.secrets.SecretStore
import dev.kira.domain.tools.daemon.DaemonBridgePort
import dev.kira.domain.tools.daemon.DaemonEventRecord
import dev.kira.domain.tools.daemon.DaemonHostInfo
import dev.kira.domain.tools.daemon.DaemonOtaRequest
import dev.kira.agent.tools.DaemonToolEventDto
import dev.kira.agent.tools.DaemonTurnDeltaDto
import dev.kira.agent.tools.DaemonTurnPollDto
import dev.kira.agent.tools.DaemonTurnUsageDto
import dev.kira.agent.tools.ProvisionedDaemonProviderDto
import dev.kira.agent.tools.SyncedChatMessageDto
import io.ktor.client.HttpClient
import io.ktor.client.plugins.timeout
import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.client.request.post
import io.ktor.client.request.setBody
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.HttpStatusCode
import io.ktor.http.contentType
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put

/** Latest official GitHub release metadata for `kira-daemon`. */
data class DaemonReleaseInfo(
    val tag: String,
    val version: String,
    val htmlUrl: String = "",
)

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
) : DaemonBridgePort, AutoCloseable {

    private sealed interface HealthFlightOutcome {
        class Done(val outcome: Outcome<DaemonHostInfo>) : HealthFlightOutcome
        data object LeaderCancelled : HealthFlightOutcome
    }

    private val json = Json { ignoreUnknownKeys = true; explicitNulls = false; encodeDefaults = true }
    private val keyMutex = Mutex()
    private val tunnelMutex = Mutex()
    private val stateLock = SimpleLock()
    private val activeTunnels = mutableMapOf<String, SshTunnelInfo>()
    private val savedTunnelDaemonIds = mutableSetOf<String>()
    private val activePairingDestinations = mutableMapOf<Origin, Pair<AllowedDestination, Int>>()
    private val lastErrors = mutableMapOf<String, String>()
    private val relayPreferredDaemons = mutableSetOf<String>()
    private val inFlightHealth = mutableMapOf<String, CompletableDeferred<HealthFlightOutcome>>()
    private val healthGenerations = mutableMapOf<String, Long>()
    private val recentHealth = mutableMapOf<String, Pair<Long, DaemonHostInfo>>()
    /** Per-daemon exponential backoff `(nextRetryAtMs, consecutiveFailures)` when offline, preventing 503/SSH storms. */
    private val offlineBackoff = mutableMapOf<String, Pair<Long, Int>>()

    override fun close() {
        val tunnels = stateLock.withLock {
            val copy = activeTunnels.values.toList()
            activeTunnels.clear()
            copy
        }
        tunnels.forEach { t -> runCatching { sshTransport.stopTunnel(t.tunnelId) } }
    }

    @Serializable
    private data class StoredDeviceIdentity(
        val deviceId: String,
        val publicKeyHex: String,
        val secretKeyHex: String,
    )

    private data class DaemonHttpResponse(
        val status: Int,
        val body: String,
    )

    override val supported: Boolean = true

    fun relayUrlFor(daemonId: String): String? =
        store.settings.get(relayUrlSettingKey(daemonId))
            ?.trim()
            ?.trimEnd('/')
            ?.takeIf { it.isNotEmpty() }

    fun setRelayUrl(daemonId: String, relayUrl: String?) {
        val clean = relayUrl?.trim()?.trimEnd('/')?.takeIf { it.isNotEmpty() }
        if (clean == null) {
            store.settings.delete(relayUrlSettingKey(daemonId))
            setRelayPreferred(daemonId, false)
        } else {
            store.settings.put(relayUrlSettingKey(daemonId), clean)
        }
        stateLock.withLock { recentHealth.remove(daemonId) }
        syncDestinations()
    }

    private fun isRelayPreferred(daemonId: String): Boolean {
        if (stateLock.withLock { daemonId in relayPreferredDaemons }) return true
        val persisted = store.settings.get(relayPreferredSettingKey(daemonId)) == "1"
        if (persisted) {
            stateLock.withLock { relayPreferredDaemons.add(daemonId) }
        }
        return persisted
    }

    private fun setRelayPreferred(daemonId: String, preferred: Boolean) {
        val changed = stateLock.withLock {
            if (preferred) relayPreferredDaemons.add(daemonId) else relayPreferredDaemons.remove(daemonId)
        }
        if (preferred) {
            if (changed || store.settings.get(relayPreferredSettingKey(daemonId)) != "1") {
                store.settings.putQuiet(relayPreferredSettingKey(daemonId), "1")
            }
        } else {
            if (changed || store.settings.get(relayPreferredSettingKey(daemonId)) != null) {
                store.settings.delete(relayPreferredSettingKey(daemonId))
            }
        }
    }

    /** Custom self-hosted global relay override saved by the user, or null when using the built-in default. */
    fun customDefaultRelayUrl(): String? {
        val raw = store.settings.get(DEFAULT_RELAY_URL_SETTING_KEY)?.trim()?.trimEnd('/')
        return raw?.takeIf {
            it.isNotEmpty() && !it.equals("off", ignoreCase = true) && !it.equals("none", ignoreCase = true)
        }
    }

    /** Effective global default Kira Link relay URL (falls back to [BUILTIN_DEFAULT_RELAY_URL] unless explicitly disabled). */
    fun defaultRelayUrl(): String? {
        val raw = store.settings.get(DEFAULT_RELAY_URL_SETTING_KEY)?.trim()
        if (raw != null && (raw.equals("off", ignoreCase = true) || raw.equals("none", ignoreCase = true))) {
            return null
        }
        return raw?.trimEnd('/')?.takeIf { it.isNotEmpty() } ?: BUILTIN_DEFAULT_RELAY_URL
    }

    /** Effective Kira Link relay URL for [daemonId], falling back to the global default relay if set. */
    fun effectiveRelayUrlFor(daemonId: String): String? =
        relayUrlFor(daemonId) ?: defaultRelayUrl()

    /**
     * Reports the active transport mode for [daemonId] so Workspaces UI shows an honest transport badge
     * (`"relay"`, `"relay_offline"`, `"ssh_tunnel"`, `"direct"`, or `"offline"`).
     */
    fun transportModeFor(daemonId: String, status: String): String {
        val isOnline = status.equals("online", ignoreCase = true) || status.equals("connected", ignoreCase = true)
        val storedRelay = relayUrlFor(daemonId)
        val relayBound = isRelayPreferred(daemonId) || storedRelay != null
        if (!isOnline) {
            return if (relayBound) "relay_offline" else "offline"
        }
        if (isRelayPreferred(daemonId)) return "relay"
        if (stateLock.withLock { activeTunnels.containsKey(daemonId) }) return "ssh_tunnel"
        val endpoint = store.daemons.get(daemonId)?.endpoint_url?.trimEnd('/')
        if (storedRelay != null && (endpoint.isNullOrBlank() || endpoint.equals(storedRelay, ignoreCase = true))) {
            return "relay"
        }
        return "direct"
    }

    /** True when [daemonId] has an active or saved SSH tunnel configuration. */
    fun hasSavedTunnel(daemonId: String): Boolean =
        stateLock.withLock { daemonId in savedTunnelDaemonIds || activeTunnels.containsKey(daemonId) }

    /** Concise last transport/auth error recorded for [daemonId], cleared on the next successful call. */
    fun lastErrorFor(daemonId: String): String? = stateLock.withLock { lastErrors[daemonId] }

    private fun isRelayDaemonOfflineError(error: KiraError): Boolean {
        val raw = error.detail?.lowercase().orEmpty()
        return error is KiraError.ProviderUnavailable &&
            ("daemon_offline" in raw || "offline on kira link relay" in raw)
    }

    private fun recordOfflineFailure(daemonId: String) {
        val now = clock.nowMillis()
        stateLock.withLock {
            val prev = offlineBackoff[daemonId]?.second ?: 0
            val nextFailures = (prev + 1).coerceAtMost(5)
            val delayMs = (3_000L shl (nextFailures - 1).coerceAtMost(3)).coerceAtMost(30_000L)
            offlineBackoff[daemonId] = (now + delayMs) to nextFailures
        }
    }

    private fun clearOfflineBackoff(daemonId: String) {
        stateLock.withLock { offlineBackoff.remove(daemonId) }
    }

    private fun activeOfflineBackoffError(daemonId: String): KiraError? {
        val now = clock.nowMillis()
        return stateLock.withLock {
            val entry = offlineBackoff[daemonId] ?: return@withLock null
            if (now < entry.first) {
                val msg = lastErrors[daemonId]
                    ?: "Host daemon is offline — server may be restarting. Auto-reconnecting via Kira Link Relay."
                KiraError.ProviderUnavailable(msg)
            } else {
                null
            }
        }
    }

    private fun recordError(daemonId: String, error: KiraError) {
        val raw = error.detail?.trim().orEmpty().ifBlank { error.messageKey }
        val lower = raw.lowercase()
        val friendly = when {
            isRelayDaemonOfflineError(error) ->
                "Host daemon is offline — server may be restarting. Auto-reconnecting via Kira Link Relay."
            "connection reset" in lower || "disconnected" in lower || "refused" in lower ||
                "timed out" in lower || "timeout" in lower || "unreachable" in lower || "broken pipe" in lower ->
                "Host unreachable — server may be restarting. Auto-reconnecting…"
            error is KiraError.Auth && ("ssh" in lower || "auth" in lower) ->
                "SSH authentication failed — update SSH credentials or set a Kira Link Relay URL."
            else -> raw.take(180)
        }
        stateLock.withLock { lastErrors[daemonId] = friendly }
        KiraLog.w(LogCategory.NET, "Daemon", "daemon $daemonId error: $friendly")
    }

    private fun clearError(daemonId: String) {
        stateLock.withLock {
            lastErrors.remove(daemonId)
            offlineBackoff.remove(daemonId)
        }
    }

    fun setDefaultRelayUrl(relayUrl: String?) {
        val clean = relayUrl?.trim()?.trimEnd('/')?.takeIf { it.isNotEmpty() }
        if (clean == null) {
            store.settings.delete(DEFAULT_RELAY_URL_SETTING_KEY)
        } else {
            store.settings.put(DEFAULT_RELAY_URL_SETTING_KEY, clean)
        }
        stateLock.withLock { recentHealth.clear() }
        syncDestinations()
    }

    /** Recomputes `EgressPurpose.DAEMON` destinations from enabled paired daemons, Kira Link relays, and active SSH tunnels. */
    fun syncDestinations() {
        val enabledDaemons = store.daemons.list().filter { it.enabled != 0L }
        val daemonEntries = enabledDaemons.mapNotNull { row ->
            Origin.parse(row.endpoint_url)?.let { origin ->
                AllowedDestination(
                    origin = origin,
                    purposes = setOf(EgressPurpose.DAEMON),
                    allowCleartext = origin.isCleartext && isLocalOrTailscaleHost(origin.host),
                    label = row.label.ifBlank { row.id },
                )
            }
        }
        val relayEntries = (enabledDaemons.mapNotNull { relayUrlFor(it.id) } + listOfNotNull(defaultRelayUrl()))
            .distinct()
            .mapNotNull { url ->
                Origin.parse(url)?.let { origin ->
                    AllowedDestination(
                        origin = origin,
                        purposes = setOf(EgressPurpose.DAEMON),
                        allowCleartext = origin.isCleartext && isLocalOrTailscaleHost(origin.host),
                        label = "kira-link-relay",
                    )
                }
            }
        val tunnelSnapshot = stateLock.withLock { activeTunnels.toMap() }
        val tunnelEntries = tunnelSnapshot.entries.mapNotNull { (id, info) ->
            Origin.parse("https://${info.localHost}:${info.localPort}")?.let { origin ->
                AllowedDestination(
                    origin = origin,
                    purposes = setOf(EgressPurpose.DAEMON),
                    allowCleartext = false,
                    label = "ssh-tunnel-$id",
                )
            }
        }
        val pairingEntries = stateLock.withLock { activePairingDestinations.values.map { it.first } }
        egressPolicy.replaceForPurposes(
            setOf(EgressPurpose.DAEMON),
            (daemonEntries + relayEntries + tunnelEntries + pairingEntries).distinctBy { it.origin },
        )
    }

    private fun retainPairingDestinations(entries: List<AllowedDestination>) {
        if (entries.isEmpty()) return
        stateLock.withLock {
            for (entry in entries) {
                val current = activePairingDestinations[entry.origin]
                activePairingDestinations[entry.origin] = if (current == null) {
                    entry to 1
                } else {
                    current.first.copy(
                        allowCleartext = current.first.allowCleartext || entry.allowCleartext,
                    ) to (current.second + 1)
                }
            }
        }
        syncDestinations()
    }

    private fun releasePairingDestinations(entries: List<AllowedDestination>) {
        if (entries.isEmpty()) return
        stateLock.withLock {
            for (entry in entries) {
                val current = activePairingDestinations[entry.origin] ?: continue
                if (current.second <= 1) {
                    activePairingDestinations.remove(entry.origin)
                } else {
                    activePairingDestinations[entry.origin] = current.first to (current.second - 1)
                }
            }
        }
        syncDestinations()
    }

    /** Stops and removes any active SSH tunnel and stored tunnel/relay credentials for [daemonId]. */
    suspend fun disconnectTunnel(daemonId: String, clearSavedConfig: Boolean = false) {
        val stopped = tunnelMutex.withLock {
            val old = stateLock.withLock {
                recentHealth.remove(daemonId)
                activeTunnels.remove(daemonId)
            }
            if (clearSavedConfig) {
                stateLock.withLock {
                    savedTunnelDaemonIds.remove(daemonId)
                    lastErrors.remove(daemonId)
                }
            }
            syncDestinations()
            old
        }
        stopped?.let { runCatching { sshTransport.stopTunnel(it.tunnelId) } }
        if (clearSavedConfig) {
            secrets.delete(tunnelSecretRef(daemonId))
            store.settings.delete(relayUrlSettingKey(daemonId))
            setRelayPreferred(daemonId, false)
            syncDestinations()
        }
    }

    /**
     * Forces a fresh connection attempt for [daemonId]: tears down any stale/half-open SSH tunnel,
     * clears cached health and offline backoff, refreshes allowed destinations, and runs `/v1/host`.
     * Preserves Kira Link Relay preference when this daemon is relay-bound so reconnecting after a
     * server reboot tries Kira Link Relay first instead of failing on stale SSH credentials.
     */
    suspend fun forceReconnect(daemonId: String): Outcome<DaemonHostInfo> {
        invalidateTunnel(daemonId)
        val wasRelayBound = isRelayPreferred(daemonId) || relayUrlFor(daemonId) != null
        clearOfflineBackoff(daemonId)
        stateLock.withLock { recentHealth.remove(daemonId) }
        syncDestinations()
        return healthInternal(daemonId, probeDirectFirst = !wasRelayBound, bypassCache = true)
    }

    /**
     * Updates rotated SSH tunnel credentials (e.g. ephemeral Oblien bastion username/password) and/or
     * attaches a persistent Kira Link Relay URL for an already-paired daemon without losing its schedules,
     * then immediately forces a live reconnect.
     */
    suspend fun updateConnectionCredentials(
        daemonId: String,
        sshUsername: String? = null,
        sshPassword: String? = null,
        sshPrivateKeyPem: String? = null,
        relayUrl: String? = null,
        sshKeyPassphrase: String? = null,
    ): Outcome<DaemonHostInfo> {
        val daemon = store.daemons.get(daemonId)
            ?: return Outcome.Failure(KiraError.InvalidRequest("unknown paired daemon $daemonId"))
        val cleanRelay = relayUrl?.trim()?.trimEnd('/')?.takeIf { it.isNotEmpty() }
        if (cleanRelay != null) {
            setRelayUrl(daemonId, cleanRelay)
        }
        val existingTunnel = loadTunnelConfig(daemonId)
        val cleanUser = sshUsername?.trim()?.takeIf { it.isNotEmpty() }
        val cleanPass = sshPassword?.takeIf { it.isNotEmpty() }
        val cleanKey = sshPrivateKeyPem?.trim()?.takeIf { it.isNotEmpty() }
        val cleanPassphrase = sshKeyPassphrase?.takeIf { it.isNotEmpty() }
        if (existingTunnel != null && (cleanUser != null || cleanPass != null || cleanKey != null || cleanPassphrase != null)) {
            val updatedCfg = existingTunnel.copy(
                username = cleanUser ?: existingTunnel.username,
                privateKeyPem = when {
                    cleanKey != null -> cleanKey
                    cleanPass != null -> null
                    else -> existingTunnel.privateKeyPem
                },
                keyPassphrase = when {
                    cleanPassphrase != null -> cleanPassphrase
                    cleanKey != null -> null
                    cleanPass != null -> null
                    else -> existingTunnel.keyPassphrase
                },
                password = when {
                    cleanPass != null -> cleanPass
                    cleanKey != null -> null
                    else -> existingTunnel.password
                },
            )
            saveTunnelConfig(daemonId, updatedCfg)
        } else if (existingTunnel == null && cleanRelay == null) {
            KiraLog.w(LogCategory.NET, "Daemon", "updateConnectionCredentials called without saved tunnel or relay for ${daemon.id}")
        }
        return forceReconnect(daemonId)
    }

    /** Best-effort reconnect and health check for all enabled paired daemons (Kira Link relay first, legacy SSH fallback). */
    suspend fun reconnectTunnels() {
        val enabledDaemons = store.daemons.list().filter { it.enabled != 0L }
        for (daemon in enabledDaemons) {
            val boundToRelay = isRelayPreferred(daemon.id) || relayUrlFor(daemon.id) != null
            if (!boundToRelay && sshTransport.supported && loadTunnelConfig(daemon.id) != null) {
                // Recycle any tunnel whose underlying SSH session died while app was backgrounded/idle.
                val stale = tunnelMutex.withLock {
                    val cur = stateLock.withLock { activeTunnels[daemon.id] }
                    if (cur != null && !sshTransport.isTunnelAlive(cur.tunnelId)) {
                        stateLock.withLock { activeTunnels.remove(daemon.id) }
                        syncDestinations()
                        cur
                    } else {
                        null
                    }
                }
                if (stale != null) runCatching { sshTransport.stopTunnel(stale.tunnelId) }
                resolveActiveEndpoint(daemon)
            }
            try {
                health(daemon.id)
            } catch (ce: kotlinx.coroutines.CancellationException) {
                throw ce
            } catch (_: Throwable) {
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
                val oldTunnel = tunnelMutex.withLock {
                    val prev = stateLock.withLock { activeTunnels.put(savedRow.id, started) }
                    syncDestinations()
                    prev
                }
                if (oldTunnel != null && oldTunnel.tunnelId != started.tunnelId) {
                    runCatching { sshTransport.stopTunnel(oldTunnel.tunnelId) }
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
        val directOrigin = pairingUri.endpointUrl.takeIf { it.isNotBlank() }?.let { Origin.parse(it) }
        val cleanRelayUrl = pairingUri.relayUrl?.trim()?.trimEnd('/')?.takeIf { it.isNotEmpty() }
        val relayOrigin = cleanRelayUrl?.let { Origin.parse(it) }
        if (directOrigin == null && relayOrigin == null) {
            return Outcome.Failure(KiraError.InvalidRequest("invalid daemon endpoint or relay URL"))
        }
        if (directOrigin != null && directOrigin.isCleartext && !isLocalOrTailscaleHost(directOrigin.host)) {
            return Outcome.Failure(KiraError.Policy("remote kira-daemon endpoints must use https"))
        }
        if (relayOrigin != null && relayOrigin.isCleartext && !isLocalOrTailscaleHost(relayOrigin.host)) {
            return Outcome.Failure(KiraError.Policy("remote Kira Link relay URLs must use https"))
        }

        // Temporarily allowlist direct & relay origins for the pairing handshake using ref-counted tracking
        // so concurrent syncDestinations() or parallel pairings cannot race and drop active pairing origins.
        val tempAllowed = buildList {
            if (directOrigin != null) {
                add(
                    AllowedDestination(
                        origin = directOrigin,
                        purposes = setOf(EgressPurpose.DAEMON),
                        allowCleartext = directOrigin.isCleartext && isLocalOrTailscaleHost(directOrigin.host),
                        label = pairingUri.label.ifBlank { directOrigin.host },
                    ),
                )
            }
            if (relayOrigin != null) {
                add(
                    AllowedDestination(
                        origin = relayOrigin,
                        purposes = setOf(EgressPurpose.DAEMON),
                        allowCleartext = relayOrigin.isCleartext && isLocalOrTailscaleHost(relayOrigin.host),
                        label = "kira-link-relay",
                    ),
                )
            }
        }.distinctBy { it.origin }
        retainPairingDestinations(tempAllowed)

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
            var usedRelay = false
            val rawResp: DaemonHttpResponse = run {
                var directAttempt: Outcome<DaemonHttpResponse>? = null
                if (directOrigin != null) {
                    val clientOut = daemonHttpClient(directOrigin, storedPin)
                    directAttempt = when (clientOut) {
                        is Outcome.Failure -> clientOut
                        is Outcome.Success -> try {
                            val directTimeoutMs = if (cleanRelayUrl != null) DIRECT_PROBE_TIMEOUT_MS else DIRECT_REQUEST_TIMEOUT_MS
                            val postBlock: suspend () -> DaemonHttpResponse = {
                                val r = clientOut.value.post("${pairingUri.endpointUrl.trimEnd('/')}/v1/pairing/claim") {
                                    timeout {
                                        requestTimeoutMillis = directTimeoutMs
                                        socketTimeoutMillis = directTimeoutMs
                                    }
                                    contentType(ContentType.Application.Json)
                                    setBody(body)
                                }
                                DaemonHttpResponse(r.status.value, r.bodyAsText())
                            }
                            if (cleanRelayUrl != null) {
                                withTimeoutOrNull(DIRECT_PROBE_TIMEOUT_MS) { postBlock() }
                                    ?.let { Outcome.Success(it) }
                                    ?: Outcome.Failure(KiraError.Network("direct daemon probe timed out"))
                            } else {
                                Outcome.Success(postBlock())
                            }
                        } catch (e: CancellationException) {
                            throw e
                        } catch (t: Throwable) {
                            Outcome.Failure(t.toKiraError())
                        }
                    }
                }
                when {
                    directAttempt is Outcome.Success -> directAttempt.value
                    cleanRelayUrl != null && (directAttempt == null || isTransportConnectivityError((directAttempt as Outcome.Failure).error)) -> {
                        usedRelay = true
                        when (
                            val relayed = sendViaRelay(
                                nodeId = pairingUri.nodeId,
                                hostPubkeyHex = pairingUri.hostPubkeyHex,
                                relayUrl = cleanRelayUrl,
                                method = "POST",
                                pathAndQuery = "/v1/pairing/claim",
                                headers = mapOf("Content-Type" to "application/json"),
                                body = body,
                            )
                        ) {
                            is Outcome.Success -> relayed.value
                            is Outcome.Failure -> return relayed
                        }
                    }
                    directAttempt is Outcome.Failure -> return directAttempt
                    else -> return Outcome.Failure(KiraError.Network("no reachable daemon endpoint or relay"))
                }
            }

            val text = rawResp.body
            httpStatusToKiraError(rawResp.status)?.let { err ->
                return Outcome.Failure(withDetail(err, text))
            }

            val obj = json.parseToJsonElement(text).jsonObject
            val respNode = obj["nodeId"]?.jsonPrimitive?.contentOrNull.orEmpty()
            val respSpki = obj["spkiSha256"]?.jsonPrimitive?.contentOrNull?.lowercase().orEmpty()
            val respHostPk = obj["hostPubkeyHex"]?.jsonPrimitive?.contentOrNull?.lowercase().orEmpty()
            val respHostProof = obj["hostProofHex"]?.jsonPrimitive?.contentOrNull?.lowercase().orEmpty()

            if (respNode != pairingUri.nodeId ||
                !DaemonPairingUri.NODE_ID_REGEX.matches(respNode) ||
                respNode.contains("..") ||
                respSpki != pairingUri.spkiSha256.lowercase() ||
                respHostPk != pairingUri.hostPubkeyHex.lowercase()
            ) {
                return Outcome.Failure(
                    KiraError.Auth("daemon identity or SPKI fingerprint mismatch during pairing"),
                )
            }

            val existingDaemon = store.daemons.get(respNode)
            if (existingDaemon != null &&
                !existingDaemon.host_pubkey_hex.equals(respHostPk, ignoreCase = true)
            ) {
                return Outcome.Failure(
                    KiraError.Auth("daemon node '$respNode' is already paired with a different host public key; remove it first to re-pair"),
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
                obj["label"]?.jsonPrimitive?.contentOrNull.orEmpty().ifBlank { directOrigin?.host ?: respNode }
            }
            val version = obj["version"]?.jsonPrimitive?.contentOrNull.orEmpty()
            val osArch = obj["osArch"]?.jsonPrimitive?.contentOrNull.orEmpty()

            val persistedEndpoint = pairingUri.endpointUrl.trimEnd('/').ifBlank { cleanRelayUrl.orEmpty() }
            val saved = store.daemons.upsert(
                id = respNode,
                label = label,
                endpointUrl = persistedEndpoint,
                spkiSha256 = DaemonPairingUri.encodeStoredSpkiPin(respSpki, pairingUri.tlsMode),
                hostPubkeyHex = respHostPk,
                status = "online",
                version = version,
                osArch = osArch,
                lastSeenAt = clock.nowMillis(),
                enabled = true,
            )
            if (cleanRelayUrl != null) {
                store.settings.put(relayUrlSettingKey(respNode), cleanRelayUrl)
                setRelayPreferred(respNode, usedRelay)
            }
            Outcome.Success(saved)
        } catch (e: CancellationException) {
            throw e
        } catch (t: Throwable) {
            Outcome.Failure(t.toKiraError())
        } finally {
            releasePairingDestinations(tempAllowed)
        }
    }

    override suspend fun health(daemonId: String): Outcome<DaemonHostInfo> =
        healthInternal(daemonId, probeDirectFirst = false, bypassCache = false)

    private suspend fun healthInternal(
        daemonId: String,
        probeDirectFirst: Boolean,
        bypassCache: Boolean,
    ): Outcome<DaemonHostInfo> {
        if (!bypassCache) {
            val now = clock.nowMillis()
            val cached = stateLock.withLock { recentHealth[daemonId] }
            if (cached != null && now - cached.first in 0L until HEALTH_CACHE_TTL_MS) {
                val tunnelOk = isRelayPreferred(daemonId) ||
                    !hasSavedTunnel(daemonId) ||
                    stateLock.withLock { activeTunnels[daemonId] }?.let { sshTransport.isTunnelAlive(it.tunnelId) } == true
                if (tunnelOk) {
                    return Outcome.Success(cached.second)
                }
            }
            activeOfflineBackoffError(daemonId)?.let { return Outcome.Failure(it) }
        }
        while (true) {
            val (deferred, isLeader, probeGen) = stateLock.withLock {
                val existing = if (!bypassCache) inFlightHealth[daemonId] else null
                if (existing != null) {
                    Triple(existing, false, 0L)
                } else {
                    val created = CompletableDeferred<HealthFlightOutcome>()
                    val gen = (healthGenerations[daemonId] ?: 0L) + 1L
                    healthGenerations[daemonId] = gen
                    inFlightHealth[daemonId] = created
                    Triple(created, true, gen)
                }
            }
            if (!isLeader) {
                when (val awaited = deferred.await()) {
                    is HealthFlightOutcome.Done -> return awaited.outcome
                    HealthFlightOutcome.LeaderCancelled -> continue
                }
            }
            val outcome = try {
                performHealthCheck(daemonId, probeDirectFirst = probeDirectFirst)
            } catch (e: CancellationException) {
                stateLock.withLock {
                    if (inFlightHealth[daemonId] === deferred) inFlightHealth.remove(daemonId)
                }
                deferred.complete(HealthFlightOutcome.LeaderCancelled)
                throw e
            } catch (t: Throwable) {
                Outcome.Failure(t.toKiraError())
            }
            stateLock.withLock {
                if (inFlightHealth[daemonId] === deferred) inFlightHealth.remove(daemonId)
                if ((healthGenerations[daemonId] ?: 0L) == probeGen) {
                    if (outcome is Outcome.Success) {
                        recentHealth[daemonId] = clock.nowMillis() to outcome.value
                    } else {
                        recentHealth.remove(daemonId)
                    }
                }
            }
            deferred.complete(HealthFlightOutcome.Done(outcome))
            return outcome
        }
    }

    private suspend fun performHealthCheck(
        daemonId: String,
        probeDirectFirst: Boolean,
    ): Outcome<DaemonHostInfo> {
        val daemon = store.daemons.get(daemonId)
            ?: return Outcome.Failure(KiraError.InvalidRequest("unknown paired daemon $daemonId"))
        val resp = when (
            val r = executeDaemonHttp(
                daemon = daemon,
                method = "GET",
                pathAndQuery = "/v1/host",
                headersProvider = { emptyMap() },
                body = "",
                probeDirectFirst = probeDirectFirst,
            )
        ) {
            is Outcome.Failure -> {
                recordError(daemonId, r.error)
                recordOfflineFailure(daemonId)
                store.daemons.updateStatus(daemonId, status = "offline")
                return r
            }
            is Outcome.Success -> r.value
        }
        return try {
            val text = resp.body
            httpStatusToKiraError(resp.status)?.let { err ->
                val detailed = withDetail(err, text)
                recordError(daemonId, detailed)
                store.daemons.updateStatus(daemonId, status = "error")
                return Outcome.Failure(detailed)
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
                val mismatchErr = KiraError.Auth("daemon SPKI or Ed25519 host identity mismatch")
                recordError(daemonId, mismatchErr)
                store.daemons.updateStatus(daemonId, status = "error")
                return Outcome.Failure(mismatchErr)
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
            clearError(daemonId)
            Outcome.Success(info)
        } catch (e: CancellationException) {
            throw e
        } catch (t: Throwable) {
            val err = t.toKiraError()
            recordError(daemonId, err)
            store.daemons.updateStatus(daemonId, status = "offline")
            Outcome.Failure(err)
        }
    }

    override suspend fun callRpc(
        daemonId: String,
        method: String,
        params: JsonObject,
    ): Outcome<JsonObject> {
        val daemon = store.daemons.get(daemonId)
            ?: return Outcome.Failure(KiraError.InvalidRequest("unknown paired daemon $daemonId"))
        val bodyText = buildJsonObject {
            put("method", method)
            put("params", params)
        }.toString()
        val bodyBytes = bodyText.encodeToByteArray()
        val resp = when (
            val r = executeDaemonHttp(
                daemon = daemon,
                method = "POST",
                pathAndQuery = "/v1/rpc",
                headersProvider = {
                    signHttpRequest("POST", "/v1/rpc", bodyBytes) + ("Content-Type" to "application/json")
                },
                body = bodyText,
                idempotent = method in IDEMPOTENT_RPC_METHODS,
            )
        ) {
            is Outcome.Failure -> return r
            is Outcome.Success -> r.value
        }
        return try {
            val respText = resp.body
            val parsed = runCatching { json.parseToJsonElement(respText).jsonObject }.getOrNull()
            val rpcError = parsed?.get("error") as? JsonObject
            if (rpcError != null) {
                val code = rpcError["code"]?.jsonPrimitive?.contentOrNull.orEmpty()
                val msg = rpcError["message"]?.jsonPrimitive?.contentOrNull ?: respText
                return Outcome.Failure(mapRpcError(code, msg, resp.status))
            }
            httpStatusToKiraError(resp.status)?.let { err ->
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
        activeOfflineBackoffError(daemonId)?.let { return Outcome.Failure(it) }
        val clamped = limit.coerceIn(1, 1000)
        val pathAndQuery = "/v1/events?after=$afterSeq&limit=$clamped"
        val resp = when (
            val r = executeDaemonHttp(
                daemon = daemon,
                method = "GET",
                pathAndQuery = pathAndQuery,
                headersProvider = { signHttpRequest("GET", pathAndQuery, ByteArray(0)) },
                body = "",
            )
        ) {
            is Outcome.Failure -> {
                if (isTransportConnectivityError(r.error) || r.error is KiraError.Auth) {
                    recordError(daemonId, r.error)
                    recordOfflineFailure(daemonId)
                    if (daemon.status.equals("online", ignoreCase = true)) {
                        store.daemons.updateStatus(daemonId, status = "offline")
                    }
                }
                return r
            }
            is Outcome.Success -> r.value
        }
        return try {
            val text = resp.body
            httpStatusToKiraError(resp.status)?.let { err ->
                return Outcome.Failure(withDetail(err, text))
            }
            clearError(daemonId)
            if (!daemon.status.equals("online", ignoreCase = true)) {
                store.daemons.updateStatus(daemonId, status = "online", lastSeenAt = clock.nowMillis())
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
                    pushDelivered = obj["pushDelivered"]?.jsonPrimitive?.booleanOrNull ?: false,
                )
            }
            events.maxOfOrNull { it.seq }?.let { maxSeq ->
                if (maxSeq > daemon.last_event_seq) {
                    store.daemons.advanceEventSeq(daemonId, maxSeq)
                }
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
        val bodyText = buildJsonObject {
            put("targetVersion", request.targetVersion)
            put("artifactUrl", request.artifactUrl)
            put("expectedSha256", request.expectedSha256)
            put("releaseSignatureHex", request.releaseSignatureHex)
        }.toString()
        val bodyBytes = bodyText.encodeToByteArray()
        val resp = when (
            val r = executeDaemonHttp(
                daemon = daemon,
                method = "POST",
                pathAndQuery = "/v1/ota/update",
                headersProvider = {
                    signHttpRequest("POST", "/v1/ota/update", bodyBytes) + ("Content-Type" to "application/json")
                },
                body = bodyText,
            )
        ) {
            is Outcome.Failure -> return r
            is Outcome.Success -> r.value
        }
        return try {
            val text = resp.body
            httpStatusToKiraError(resp.status)?.let { err ->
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
        val bodyText = buildJsonObject {
            put("scope", scope)
            put("label", label)
            put("providerOrServer", providerOrServer)
            put("secretValue", secretValue)
            if (expiresAtMillis != null) put("expiresAt", expiresAtMillis)
        }.toString()
        val bodyBytes = bodyText.encodeToByteArray()
        val resp = when (
            val r = executeDaemonHttp(
                daemon = daemon,
                method = "POST",
                pathAndQuery = "/v1/vault/grants",
                headersProvider = {
                    signHttpRequest("POST", "/v1/vault/grants", bodyBytes) + ("Content-Type" to "application/json")
                },
                body = bodyText,
            )
        ) {
            is Outcome.Failure -> return r
            is Outcome.Success -> r.value
        }
        return try {
            val text = resp.body
            httpStatusToKiraError(resp.status)?.let { err ->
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

    /** Registers this device's E2EE `kira-push-v1` push relay subscription on a paired `kira-daemon` v0.2.0+. */
    suspend fun registerPushSubscription(
        daemonId: String,
        relayUrl: String,
        pushHandle: String,
        kid: String,
        keyBase64: String,
        epoch: Int = 1,
        redactLockScreen: Boolean = false,
        sound: String = "kira_chime.caf",
    ): Outcome<JsonObject> {
        val identity = ensureDeviceIdentity()
        return callRpc(
            daemonId = daemonId,
            method = "push.register",
            params = buildJsonObject {
                put("device_id", identity.deviceId)
                put("relay_url", relayUrl.trim().trimEnd('/'))
                put("push_handle", pushHandle)
                put("kid", kid)
                put("key_b64", keyBase64)
                put("epoch", epoch)
                put("redact_lock_screen", redactLockScreen)
                put("sound", sound)
            },
        )
    }

    /** Triggers a real daemon event + `kira-push-v1` E2EE push dispatch (`push.notify` on v0.2.2+). */
    suspend fun sendPushNotification(
        daemonId: String,
        kind: String = "turn.completed",
        title: String,
        body: String,
        spaceId: String? = null,
        chatId: String? = null,
        forceImmediate: Boolean = true,
    ): Outcome<JsonObject> =
        callRpc(
            daemonId = daemonId,
            method = "push.notify",
            params = buildJsonObject {
                put("kind", kind)
                put("title", title)
                put("body", body)
                if (!spaceId.isNullOrBlank()) put("space_id", spaceId)
                if (!chatId.isNullOrBlank()) put("chat_id", chatId)
                put("force_immediate", forceImmediate)
            },
        )

    /** Triggers signed in-place self-update on a paired `kira-daemon` over direct HTTPS or Kira Link Relay. */
    suspend fun selfUpdate(daemonId: String, tag: String? = null): Outcome<JsonObject> =
        callRpc(
            daemonId = daemonId,
            method = "daemon.self_update",
            params = buildJsonObject {
                if (!tag.isNullOrBlank()) put("tag", tag.trim())
                put("restart", true)
            },
        )

    /** Provisions or updates an encrypted LLM provider credential in `kira-daemon`'s vault (1-tap revocable). */
    suspend fun provisionTurnProviderAuth(
        daemonId: String,
        providerKey: String,
        label: String,
        secretValue: String,
    ): Outcome<String> = when (
        val res = callRpc(
            daemonId = daemonId,
            method = "turn.provision_auth",
            params = buildJsonObject {
                put("providerKey", providerKey)
                put("label", label)
                put("secretValue", secretValue)
            },
        )
    ) {
        is Outcome.Failure -> res
        is Outcome.Success -> Outcome.Success(res.value["grantId"]?.jsonPrimitive?.contentOrNull.orEmpty())
    }

    /** Revokes one (or all when [providerKey] is null) provisioned LLM provider credentials on [daemonId]. */
    suspend fun revokeTurnProviderAuth(daemonId: String, providerKey: String? = null): Outcome<Int> = when (
        val res = callRpc(
            daemonId = daemonId,
            method = "turn.revoke_auth",
            params = buildJsonObject {
                if (!providerKey.isNullOrBlank()) put("providerKey", providerKey)
            },
        )
    ) {
        is Outcome.Failure -> res
        is Outcome.Success -> Outcome.Success(res.value["revokedCount"]?.jsonPrimitive?.intOrNull ?: 0)
    }

    /** Lists currently provisioned LLM provider keys on [daemonId] (metadata only — never secrets). */
    suspend fun listTurnProviderAuth(daemonId: String): Outcome<List<ProvisionedDaemonProviderDto>> = when (
        val res = callRpc(daemonId = daemonId, method = "turn.auth_status", params = JsonObject(emptyMap()))
    ) {
        is Outcome.Failure -> res
        is Outcome.Success -> {
            val arr = res.value["providers"] as? JsonArray ?: JsonArray(emptyList())
            val list = arr.mapNotNull { el ->
                runCatching { json.decodeFromJsonElement(ProvisionedDaemonProviderDto.serializer(), el) }.getOrNull()
            }
            Outcome.Success(list)
        }
    }

    /** Starts an offloaded hybrid turn on [daemonId] that streams live while open and completes in background if closed. */
    suspend fun startDaemonTurn(daemonId: String, params: JsonObject): Outcome<JsonObject> =
        callRpc(daemonId = daemonId, method = "turn.start", params = params)

    /** Polls incremental streaming deltas (tokens, thinking, tool progress, phone-tool bridge requests) for [turnId]. */
    suspend fun pollDaemonTurn(
        daemonId: String,
        turnId: String,
        afterDeltaSeq: Long,
        waitMs: Long = 0L,
        deltasOnly: Boolean = false,
    ): Outcome<DaemonTurnPollDto> = when (
        val res = callRpc(
            daemonId = daemonId,
            method = "turn.poll",
            params = buildJsonObject {
                put("turnId", turnId)
                put("afterDeltaSeq", afterDeltaSeq)
                if (waitMs > 0L) put("waitMs", waitMs.coerceAtMost(15_000L))
                if (deltasOnly) put("deltasOnly", true)
            },
        )
    ) {
        is Outcome.Failure -> res
        is Outcome.Success -> {
            val obj = res.value
            val deltasArr = obj["deltas"] as? JsonArray ?: JsonArray(emptyList())
            val deltas = deltasArr.mapNotNull { el ->
                runCatching { json.decodeFromJsonElement(DaemonTurnDeltaDto.serializer(), el) }.getOrNull()
            }
            val usage = obj["usage"]?.let { el ->
                runCatching { json.decodeFromJsonElement(DaemonTurnUsageDto.serializer(), el) }.getOrNull()
            }
            val toolEventsArr = obj["toolEvents"] as? JsonArray ?: JsonArray(emptyList())
            val toolEvents = toolEventsArr.mapNotNull { el ->
                runCatching { json.decodeFromJsonElement(DaemonToolEventDto.serializer(), el) }.getOrNull()
            }
            Outcome.Success(
                DaemonTurnPollDto(
                    turnId = obj["turnId"]?.jsonPrimitive?.contentOrNull ?: turnId,
                    status = obj["status"]?.jsonPrimitive?.contentOrNull ?: "running",
                    finished = obj["finished"]?.jsonPrimitive?.booleanOrNull ?: false,
                    modelId = obj["modelId"]?.jsonPrimitive?.contentOrNull,
                    steps = obj["steps"]?.jsonPrimitive?.intOrNull ?: 1,
                    lastDeltaSeq = obj["lastDeltaSeq"]?.jsonPrimitive?.longOrNull ?: afterDeltaSeq,
                    deltas = deltas,
                    replyText = obj["replyText"]?.jsonPrimitive?.contentOrNull.orEmpty(),
                    thinkingText = obj["thinkingText"]?.jsonPrimitive?.contentOrNull.orEmpty(),
                    usage = usage,
                    toolEvents = toolEvents,
                    error = obj["error"]?.jsonPrimitive?.contentOrNull,
                    pausedReason = obj["pausedReason"]?.jsonPrimitive?.contentOrNull,
                    canContinue = obj["canContinue"]?.jsonPrimitive?.booleanOrNull ?: false,
                    elapsedMs = obj["elapsedMs"]?.jsonPrimitive?.longOrNull ?: 0L,
                ),
            )
        }
    }

    /** Cancels an active offloaded turn on [daemonId]. */
    suspend fun cancelDaemonTurn(daemonId: String, turnId: String): Outcome<Boolean> = when (
        val res = callRpc(
            daemonId = daemonId,
            method = "turn.cancel",
            params = buildJsonObject { put("turnId", turnId) },
        )
    ) {
        is Outcome.Failure -> res
        is Outcome.Success -> Outcome.Success(res.value["cancelled"]?.jsonPrimitive?.booleanOrNull ?: false)
    }

    /** Delivers the result of a phone-local bridged tool call back to a running daemon turn. */
    suspend fun submitDaemonTurnBridgeResult(
        daemonId: String,
        turnId: String,
        callId: String,
        resultJson: String,
        isError: Boolean,
    ): Outcome<Boolean> = when (
        val res = callRpc(
            daemonId = daemonId,
            method = "turn.bridge_result",
            params = buildJsonObject {
                put("turnId", turnId)
                put("callId", callId)
                put("resultJson", resultJson)
                put("isError", isError)
            },
        )
    ) {
        is Outcome.Failure -> res
        is Outcome.Success -> Outcome.Success(res.value["delivered"]?.jsonPrimitive?.booleanOrNull ?: false)
    }

    /** Uploads incremental local chat message deltas to [daemonId] for bi-directional sync. */
    suspend fun pushChatSyncDelta(daemonId: String, events: List<SyncedChatMessageDto>): Outcome<Long> {
        if (events.isEmpty()) return Outcome.Success(0L)
        return when (
            val res = callRpc(
                daemonId = daemonId,
                method = "sync.chat_push",
                params = buildJsonObject {
                    put("events", JsonArray(events.map { json.encodeToJsonElement(SyncedChatMessageDto.serializer(), it) }))
                },
            )
        ) {
            is Outcome.Failure -> res
            is Outcome.Success -> Outcome.Success(res.value["lastCursor"]?.jsonPrimitive?.longOrNull ?: 0L)
        }
    }

    /** Pulls cursor-based incremental chat message deltas from [daemonId]. */
    suspend fun pullChatSyncDelta(
        daemonId: String,
        afterCursor: Long,
        chatId: String? = null,
        limit: Int = 200,
    ): Outcome<Pair<List<SyncedChatMessageDto>, Long>> = when (
        val res = callRpc(
            daemonId = daemonId,
            method = "sync.chat_pull",
            params = buildJsonObject {
                put("afterCursor", afterCursor)
                if (!chatId.isNullOrBlank()) put("chatId", chatId)
                put("limit", limit.coerceIn(1, 500))
            },
        )
    ) {
        is Outcome.Failure -> res
        is Outcome.Success -> {
            val arr = res.value["events"] as? JsonArray ?: JsonArray(emptyList())
            val items = arr.mapNotNull { el ->
                runCatching { json.decodeFromJsonElement(SyncedChatMessageDto.serializer(), el) }.getOrNull()
            }
            val nextCursor = res.value["nextCursor"]?.jsonPrimitive?.longOrNull
                ?: items.maxOfOrNull { it.cursor }
                ?: afterCursor
            Outcome.Success(items to nextCursor)
        }
    }

    /** Purges daemon-side turn and chat sync data after phone ack in Ephemeral Offload mode. */
    suspend fun ackPurgeEphemeralTurn(
        daemonId: String,
        turnId: String? = null,
        chatId: String? = null,
        messageId: String? = null,
    ): Outcome<Int> = when (
        val res = callRpc(
            daemonId = daemonId,
            method = "sync.chat_ack_purge",
            params = buildJsonObject {
                if (!turnId.isNullOrBlank()) put("turnId", turnId)
                if (!chatId.isNullOrBlank()) put("chatId", chatId)
                if (!messageId.isNullOrBlank()) put("messageId", messageId)
            },
        )
    ) {
        is Outcome.Failure -> res
        is Outcome.Success -> Outcome.Success(res.value["purged"]?.jsonPrimitive?.intOrNull ?: 0)
    }

    /** Queries the latest official `kira-daemon` release from GitHub Releases via the egress broker. */
    suspend fun fetchLatestRelease(): Outcome<DaemonReleaseInfo> {
        val url = "https://api.github.com/repos/kira-bots/kira-daemon/releases/latest"
        val res = broker.urlReader().read(
            url,
            headers = mapOf(
                "Accept" to "application/vnd.github+json",
                "User-Agent" to "KiraBot-App/1.0",
            ),
        ).toKiraOutcome()
        return when (res) {
            is Outcome.Failure -> res
            is Outcome.Success -> {
                val httpStatus = res.value.status
                val bodyText = res.value.body.decodeToString()
                val obj = runCatching { json.parseToJsonElement(bodyText).jsonObject }.getOrNull()
                if (httpStatus !in 200..299) {
                    val ghMessage = obj?.get("message")?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
                    val reason = when {
                        httpStatus == 403 || httpStatus == 429 ->
                            if (ghMessage.contains("rate limit", ignoreCase = true) || httpStatus == 429) {
                                "GitHub API rate limit exceeded (HTTP $httpStatus). Try again in a few minutes."
                            } else {
                                "GitHub Releases returned HTTP $httpStatus${ghMessage.takeIf { it.isNotEmpty() }?.let { ": $it" }.orEmpty()}"
                            }
                        httpStatus == 404 ->
                            "No official kira-daemon release published yet (HTTP 404)."
                        else ->
                            "GitHub Releases returned HTTP $httpStatus${ghMessage.takeIf { it.isNotEmpty() }?.let { ": $it" }.orEmpty()}"
                    }
                    return Outcome.Failure(KiraError.ProviderUnavailable(reason))
                }
                if (obj == null) {
                    return Outcome.Failure(KiraError.ProviderUnavailable("Invalid GitHub release JSON"))
                }
                val tag = obj["tag_name"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
                if (tag.isEmpty()) {
                    val ghMessage = obj["message"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
                    val detail = if (ghMessage.isNotEmpty()) {
                        "GitHub Releases error: $ghMessage"
                    } else {
                        "Missing tag_name in release response"
                    }
                    return Outcome.Failure(KiraError.ProviderUnavailable(detail))
                }
                val version = tag.removePrefix("daemon-v").removePrefix("v")
                val htmlUrl = obj["html_url"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
                Outcome.Success(DaemonReleaseInfo(tag = tag, version = version, htmlUrl = htmlUrl))
            }
        }
    }

    /** Submits an Ed25519-signed HITL approval decision for a paused `daemon_effects` row (off-main signing, fast async TX5 dispatch). */
    suspend fun submitApprovalDecision(
        daemonId: String,
        effectId: String,
        approved: Boolean,
        escalation: String? = null,
        asyncDispatch: Boolean = true,
    ): Outcome<JsonObject> {
        if (!EFFECT_ID_REGEX.matches(effectId) || effectId.contains("..")) {
            return Outcome.Failure(KiraError.InvalidRequest("invalid effectId"))
        }
        val daemon = store.daemons.get(daemonId)
            ?: return Outcome.Failure(KiraError.InvalidRequest("unknown paired daemon $daemonId"))
        val identity = ensureDeviceIdentity()
        val decision = if (approved) "approve" else "deny"
        val tsSecs = clock.nowMillis() / 1000L
        val decisionSigHex = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Default) {
            val sigMsg = "kira-approval-v1\n${daemon.id}\n$effectId\n$decision\n$tsSecs".encodeToByteArray()
            val secretBytes = identity.secretKeyHex.hexToBytes()
            try {
                Ed25519.sign(sigMsg, secretBytes).toHex()
            } finally {
                secretBytes.fill(0)
            }
        }

        val path = "/v1/approvals/$effectId/decision"
        val bodyText = buildJsonObject {
            put("decision", decision)
            put("timestampSecs", tsSecs)
            put("decisionSignatureHex", decisionSigHex)
            if (!escalation.isNullOrBlank()) put("escalation", escalation)
            if (asyncDispatch) put("asyncDispatch", true)
        }.toString()
        val bodyBytes = bodyText.encodeToByteArray()
        val resp = when (
            val r = executeDaemonHttp(
                daemon = daemon,
                method = "POST",
                pathAndQuery = path,
                headersProvider = {
                    signHttpRequest("POST", path, bodyBytes) + ("Content-Type" to "application/json")
                },
                body = bodyText,
            )
        ) {
            is Outcome.Failure -> return r
            is Outcome.Success -> r.value
        }
        return try {
            val text = resp.body
            httpStatusToKiraError(resp.status)?.let { err ->
                return Outcome.Failure(withDetail(err, text))
            }
            Outcome.Success(json.parseToJsonElement(text).jsonObject)
        } catch (e: CancellationException) {
            throw e
        } catch (t: Throwable) {
            Outcome.Failure(t.toKiraError())
        }
    }

    /** Fetches persisted granular & master Full-Autonomy policy configuration from [daemonId]. */
    suspend fun getAutonomyConfig(daemonId: String): Outcome<JsonObject> =
        callRpc(daemonId = daemonId, method = "autonomy.get", params = buildJsonObject {})

    /** Updates persisted granular & master Full-Autonomy policy configuration on [daemonId]. */
    suspend fun updateAutonomyConfig(daemonId: String, patch: JsonObject): Outcome<JsonObject> =
        callRpc(daemonId = daemonId, method = "autonomy.update", params = patch)

    /** Grants session-scoped auto-approval for an active turn/chat on [daemonId]. */
    suspend fun setTurnSessionPolicy(
        daemonId: String,
        turnId: String? = null,
        chatId: String? = null,
        effectKind: String? = null,
        fullSession: Boolean = true,
    ): Outcome<JsonObject> = callRpc(
        daemonId = daemonId,
        method = "turn.set_session_policy",
        params = buildJsonObject {
            if (!turnId.isNullOrBlank()) put("turnId", turnId)
            if (!chatId.isNullOrBlank()) put("chatId", chatId)
            if (!effectKind.isNullOrBlank()) put("effectKind", effectKind)
            put("fullSession", fullSession)
        },
    )

    /** Syncs the user's default LLM provider profile to [daemonId] so 24/7 headless routines can wake Kira offline. */
    suspend fun setDefaultLlmProfile(daemonId: String, profile: JsonObject): Outcome<JsonObject> =
        callRpc(daemonId = daemonId, method = "turn.set_default_llm_profile", params = profile)

    /** Pulls cursor-based synced domain items (notes, checklists, reminders, life_hub, memory, calendar, calendar_mutations). */
    suspend fun pullSyncedDomainItems(
        daemonId: String,
        afterCursor: Long,
        domain: String? = null,
        spaceId: String? = null,
        limit: Int = 200,
    ): Outcome<JsonObject> = callRpc(
        daemonId = daemonId,
        method = "sync.domains_pull",
        params = buildJsonObject {
            put("afterCursor", afterCursor)
            if (!domain.isNullOrBlank()) put("domain", domain)
            if (!spaceId.isNullOrBlank()) put("spaceId", spaceId)
            put("limit", limit.coerceIn(1, 500))
        },
    )

    /** Pushes local domain items to [daemonId] for 24/7 offline headless access. */
    suspend fun pushSyncedDomainItems(daemonId: String, items: JsonArray): Outcome<JsonObject> =
        callRpc(daemonId = daemonId, method = "sync.domains_push", params = buildJsonObject { put("items", items) })

    /** Pulls cursor-based synced thread metadata created/updated headlessly on [daemonId]. */
    suspend fun pullSyncedThreads(
        daemonId: String,
        afterCursor: Long,
        spaceId: String? = null,
        limit: Int = 200,
    ): Outcome<JsonObject> = callRpc(
        daemonId = daemonId,
        method = "sync.threads_pull",
        params = buildJsonObject {
            put("afterCursor", afterCursor)
            if (!spaceId.isNullOrBlank()) put("spaceId", spaceId)
            put("limit", limit.coerceIn(1, 500))
        },
    )

    /** Pushes local thread metadata to [daemonId] so headless turns see all threads and `isMain`. */
    suspend fun pushSyncedThreads(daemonId: String, threads: JsonArray): Outcome<JsonObject> =
        callRpc(daemonId = daemonId, method = "sync.threads_push", params = buildJsonObject { put("threads", threads) })

    /** Fetches coalesced host status, routines, approvals, and autonomy config in 1 relay RPC (`host.snapshot`). */
    suspend fun fetchHostSnapshot(daemonId: String): Outcome<JsonObject> =
        callRpc(daemonId = daemonId, method = "host.snapshot", params = buildJsonObject {})

    /** Lists, upserts, or deletes authenticated real-time inbound webhook triggers on [daemonId]. */
    suspend fun listTriggers(daemonId: String): Outcome<JsonObject> =
        callRpc(daemonId = daemonId, method = "triggers.list", params = buildJsonObject {})

    suspend fun upsertTrigger(daemonId: String, params: JsonObject): Outcome<JsonObject> =
        callRpc(daemonId = daemonId, method = "triggers.upsert", params = params)

    suspend fun deleteTrigger(daemonId: String, triggerId: String): Outcome<JsonObject> =
        callRpc(daemonId = daemonId, method = "triggers.delete", params = buildJsonObject { put("triggerId", triggerId) })

    /**
     * Direct-first + automatic Kira Link (`kira-link-v1`) zero-knowledge E2EE relay transport, with
     * one automatic fresh-nonce retry (plus stale SSH tunnel recycle) on transient connectivity drops.
     *
     * When a daemon has a configured `relayUrl` and direct HTTPS failed on an earlier call, we route
     * directly over the E2EE relay (`relayPreferredDaemons`) to avoid paying repeated TCP timeouts on
     * firewalled NAT hosts (Oblien, Docker, home routers). Explicit health checks re-probe direct first.
     */
    private suspend fun executeDaemonHttp(
        daemon: Kira_daemon,
        method: String,
        pathAndQuery: String,
        headersProvider: suspend () -> Map<String, String>,
        body: String,
        probeDirectFirst: Boolean = false,
        idempotent: Boolean = method.equals("GET", ignoreCase = true),
    ): Outcome<DaemonHttpResponse> {
        val first = executeDaemonHttpOnce(
            daemon = daemon,
            method = method,
            pathAndQuery = pathAndQuery,
            headersProvider = headersProvider,
            body = body,
            probeDirectFirst = probeDirectFirst,
            idempotent = idempotent,
        )
        if (first is Outcome.Success) {
            clearOfflineBackoff(daemon.id)
            return first
        }
        // Never auto-retry non-idempotent POST mutations with a fresh nonce after an ambiguous timeout or drop.
        if (!idempotent) return first
        val firstErr = (first as Outcome.Failure).error
        // When the Kira Link Relay definitively reported `daemon_offline`, retrying 100ms later only hammers
        // the relay & SSH gateway; let the caller's backoff retry cleanly once the server finishes booting.
        if (isRelayDaemonOfflineError(firstErr)) return first
        if (!isTransportConnectivityError(firstErr)) return first

        // Recycle any potentially half-open SSH forward before retrying with a fresh Ed25519 nonce.
        invalidateTunnel(daemon.id)
        kotlinx.coroutines.delay(TRANSIENT_RETRY_BACKOFF_MS)
        val second = executeDaemonHttpOnce(
            daemon = daemon,
            method = method,
            pathAndQuery = pathAndQuery,
            headersProvider = headersProvider,
            body = body,
            probeDirectFirst = false,
            idempotent = false,
        )
        if (second is Outcome.Success) {
            clearOfflineBackoff(daemon.id)
            return second
        }
        // One final retry with longer backoff for NAT / cellular-handoff tunnel re-establishment.
        if (isTransportConnectivityError((second as Outcome.Failure).error) && loadTunnelConfig(daemon.id) != null) {
            invalidateTunnel(daemon.id)
            kotlinx.coroutines.delay(850L)
            val third = executeDaemonHttpOnce(
                daemon = daemon,
                method = method,
                pathAndQuery = pathAndQuery,
                headersProvider = headersProvider,
                body = body,
                probeDirectFirst = false,
                idempotent = false,
            )
            if (third is Outcome.Success) {
                clearOfflineBackoff(daemon.id)
            }
            return third
        }
        return second
    }

    private suspend fun executeDaemonHttpOnce(
        daemon: Kira_daemon,
        method: String,
        pathAndQuery: String,
        headersProvider: suspend () -> Map<String, String>,
        body: String,
        probeDirectFirst: Boolean = false,
        idempotent: Boolean = method.equals("GET", ignoreCase = true),
    ): Outcome<DaemonHttpResponse> {
        val relayUrl = effectiveRelayUrlFor(daemon.id)
        val hasSeparateDirect = daemon.endpoint_url.isNotBlank() &&
            !daemon.endpoint_url.trimEnd('/').equals(relayUrl, ignoreCase = true)
        val hasSavedSshTunnel = hasSavedTunnel(daemon.id) || loadTunnelConfig(daemon.id) != null
        val hasActiveSshTunnel = stateLock.withLock { activeTunnels[daemon.id] }
            ?.let { sshTransport.isTunnelAlive(it.tunnelId) } == true
        val preferRelayFirst = relayUrl != null && (
            !hasSeparateDirect ||
                (!probeDirectFirst && (
                    isRelayPreferred(daemon.id) ||
                        (hasSavedSshTunnel && (relayUrlFor(daemon.id) != null || !hasActiveSshTunnel))
                    ))
            )

        var firstRelayFailure: Outcome.Failure? = null
        if (preferRelayFirst) {
            var relayed = sendViaRelay(
                nodeId = daemon.id,
                hostPubkeyHex = daemon.host_pubkey_hex,
                relayUrl = relayUrl,
                method = method,
                pathAndQuery = pathAndQuery,
                headers = headersProvider(),
                body = body,
            )
            // If a single transient network drop hits a previously-working relay connection (e.g. stale
            // iOS wake TLS socket), recycle the relay pool and retry relay ONLY for idempotent requests.
            if (idempotent && relayed is Outcome.Failure && relayed.error is KiraError.Network) {
                Origin.parse(relayUrl)?.let { broker.resetOriginConnections(it) }
                relayed = sendViaRelay(
                    nodeId = daemon.id,
                    hostPubkeyHex = daemon.host_pubkey_hex,
                    relayUrl = relayUrl,
                    method = method,
                    pathAndQuery = pathAndQuery,
                    headers = headersProvider(),
                    body = body,
                )
            }
            if (relayed is Outcome.Success) {
                setRelayPreferred(daemon.id, true)
                return relayed
            }
            if (!hasSeparateDirect) return relayed
            // Never fall through to direct/SSH after an ambiguous relay failure on a non-idempotent POST
            // (e.g. network drop or 504 timeout after the daemon already executed the mutation). Only allow
            // fallback when the relay definitively proved the daemon never received it (`daemon_offline`).
            if (!idempotent && relayed is Outcome.Failure && !isRelayDaemonOfflineError(relayed.error)) {
                return relayed
            }
            // Never dial legacy/rotated SSH tunnel credentials on transient relay 429/503/504 or network drops
            // when this daemon is actually bound to a Kira Link Relay.
            if (relayed is Outcome.Failure &&
                (relayed.error is KiraError.Network ||
                    relayed.error is KiraError.ProviderUnavailable ||
                    relayed.error is KiraError.RateLimit) &&
                (isRelayPreferred(daemon.id) || relayUrlFor(daemon.id) != null)
            ) {
                return relayed
            }
            if (relayed is Outcome.Failure) {
                firstRelayFailure = relayed
            }
        }

        val directOutcome: Outcome<DaemonHttpResponse> = when (val ep = resolveActiveEndpoint(daemon)) {
            is Outcome.Failure -> ep
            is Outcome.Success -> {
                val (baseUrl, origin, effectivePin) = ep.value
                val rawOutcome: Outcome<DaemonHttpResponse> = when (val clientOut = daemonHttpClient(origin, effectivePin)) {
                    is Outcome.Failure -> clientOut
                    is Outcome.Success -> try {
                        val reqHeaders = headersProvider()
                        val isDirectProbe = relayUrl != null && method.equals("GET", ignoreCase = true) && pathAndQuery.startsWith("/v1/host")
                        val directTimeoutMs = if (isDirectProbe) DIRECT_PROBE_TIMEOUT_MS else DIRECT_REQUEST_TIMEOUT_MS
                        val directCall: suspend () -> DaemonHttpResponse = {
                            val httpResp = if (method.equals("GET", ignoreCase = true)) {
                                clientOut.value.get("${baseUrl.trimEnd('/')}$pathAndQuery") {
                                    timeout {
                                        requestTimeoutMillis = directTimeoutMs
                                        socketTimeoutMillis = directTimeoutMs
                                    }
                                    reqHeaders.forEach { (k, v) -> if (!k.equals("Content-Type", true)) header(k, v) }
                                }
                            } else {
                                clientOut.value.post("${baseUrl.trimEnd('/')}$pathAndQuery") {
                                    timeout {
                                        requestTimeoutMillis = directTimeoutMs
                                        socketTimeoutMillis = directTimeoutMs
                                    }
                                    contentType(ContentType.Application.Json)
                                    reqHeaders.forEach { (k, v) -> if (!k.equals("Content-Type", true)) header(k, v) }
                                    setBody(body)
                                }
                            }
                            DaemonHttpResponse(httpResp.status.value, httpResp.bodyAsText())
                        }
                        if (isDirectProbe) {
                            withContext(Dispatchers.Default) {
                                withTimeoutOrNull(DIRECT_PROBE_TIMEOUT_MS) { directCall() }
                            }?.let { Outcome.Success(it) }
                                ?: Outcome.Failure(KiraError.Network("direct daemon probe timed out"))
                        } else {
                            Outcome.Success(directCall())
                        }
                    } catch (e: CancellationException) {
                        throw e
                    } catch (t: Throwable) {
                        Outcome.Failure(t.toKiraError())
                    }
                }
                if (rawOutcome is Outcome.Failure &&
                    origin.host in LOCAL_HOSTS &&
                    isNotAllowlistedError(rawOutcome.error)
                ) {
                    Outcome.Failure(KiraError.Network("stale local tunnel origin (NOT_ALLOWLISTED)"))
                } else {
                    rawOutcome
                }
            }
        }

        if (directOutcome is Outcome.Success) {
            setRelayPreferred(daemon.id, false)
            return directOutcome
        }

        if (!preferRelayFirst && relayUrl != null && idempotent && (isTransportConnectivityError((directOutcome as Outcome.Failure).error) || directOutcome.error is KiraError.Auth)) {
            val relayed = sendViaRelay(
                nodeId = daemon.id,
                hostPubkeyHex = daemon.host_pubkey_hex,
                relayUrl = relayUrl,
                method = method,
                pathAndQuery = pathAndQuery,
                headers = headersProvider(),
                body = body,
            )
            if (relayed is Outcome.Success) {
                setRelayPreferred(daemon.id, true)
                return relayed
            }
            if (relayed is Outcome.Failure && (relayUrlFor(daemon.id) != null || isRelayDaemonOfflineError(relayed.error))) {
                return relayed
            }
        }
        // If Kira Link Relay already reported `daemon_offline` and the SSH fallback also failed, surface
        // the honest relay offline status rather than blaming rotated SSH credentials.
        if (firstRelayFailure != null && isRelayDaemonOfflineError(firstRelayFailure.error)) {
            return firstRelayFailure
        }
        return directOutcome
    }

    private suspend fun invalidateTunnel(daemonId: String) {
        val old = tunnelMutex.withLock {
            val removed = stateLock.withLock { activeTunnels.remove(daemonId) }
            if (removed != null) syncDestinations()
            removed
        } ?: return
        runCatching { sshTransport.stopTunnel(old.tunnelId) }
    }

    /**
     * Seals an inner daemon HTTP request end-to-end with `KiraLinkCrypto` (`kira-link-v1`) and forwards
     * the opaque ciphertext envelope through `POST <relayUrl>/v1/relay/<nodeId>`.
     */
    private suspend fun sendViaRelay(
        nodeId: String,
        hostPubkeyHex: String,
        relayUrl: String,
        method: String,
        pathAndQuery: String,
        headers: Map<String, String>,
        body: String,
    ): Outcome<DaemonHttpResponse> {
        val cleanRelay = relayUrl.trim().trimEnd('/')
        val relayOrigin = Origin.parse(cleanRelay)
            ?: return Outcome.Failure(KiraError.InvalidRequest("invalid Kira Link relay URL"))
        val identity = ensureDeviceIdentity()
        val innerJson = buildJsonObject {
            put("method", method.uppercase())
            put("path", pathAndQuery)
            put(
                "headers",
                buildJsonObject {
                    headers.forEach { (k, v) -> put(k, v) }
                },
            )
            put("body", body)
        }.toString()

        if (!DaemonPairingUri.NODE_ID_REGEX.matches(nodeId) || nodeId.contains("..")) {
            return Outcome.Failure(KiraError.InvalidRequest("invalid daemon nodeId"))
        }
        val secretBytes = identity.secretKeyHex.hexToBytes()
        val sealed = try {
            KiraLinkCrypto.sealRequest(
                nodeId = nodeId,
                hostEd25519PubkeyHex = hostPubkeyHex,
                deviceId = identity.deviceId,
                devicePubkeyHex = identity.publicKeyHex,
                deviceSecretKey = secretBytes,
                plaintext = innerJson.encodeToByteArray(),
                timestampSecs = clock.nowMillis() / 1000L,
            )
        } catch (e: CancellationException) {
            throw e
        } catch (t: Throwable) {
            return Outcome.Failure(KiraError.Auth("failed to seal relay request: ${t.message ?: t::class.simpleName}"))
        } finally {
            secretBytes.fill(0)
        }
        return try {
            val envelopeBody = buildJsonObject {
                put("reqId", sealed.reqId)
                put("nodeId", sealed.nodeId)
                put("deviceId", sealed.deviceId)
                put("devicePubkeyHex", sealed.devicePubkeyHex)
                put("timestampSecs", sealed.timestampSecs)
                put("ephPubHex", sealed.ephPubHex)
                put("sealedB64", sealed.sealedB64)
                put("signatureHex", sealed.signatureHex)
            }.toString()

            val resp = broker.client(EgressPurpose.DAEMON, relayOrigin)
                .post("$cleanRelay/v1/relay/$nodeId") {
                    timeout {
                        requestTimeoutMillis = RELAY_REQUEST_TIMEOUT_MS
                        socketTimeoutMillis = RELAY_REQUEST_TIMEOUT_MS
                    }
                    contentType(ContentType.Application.Json)
                    setBody(envelopeBody)
                }
            val respText = resp.bodyAsText()
            if (resp.status == HttpStatusCode.ServiceUnavailable || resp.status == HttpStatusCode.GatewayTimeout) {
                return Outcome.Failure(KiraError.ProviderUnavailable("Daemon is currently offline on Kira Link relay ($respText)"))
            }
            resp.statusToKiraError()?.let { err ->
                return Outcome.Failure(withDetail(err, respText))
            }
            val envObj = json.parseToJsonElement(respText).jsonObject
            val errMsg = envObj["error"]?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() }
            if (errMsg != null) {
                return Outcome.Failure(KiraError.ProviderUnavailable(errMsg))
            }
            val respSealedB64 = envObj["sealedB64"]?.jsonPrimitive?.contentOrNull.orEmpty()
            val respSigHex = envObj["signatureHex"]?.jsonPrimitive?.contentOrNull.orEmpty()
            val openedBytes = KiraLinkCrypto.openResponse(
                nodeId = nodeId,
                reqId = sealed.reqId,
                hostEd25519PubkeyHex = hostPubkeyHex,
                respKey = sealed.respKey,
                sealedB64 = respSealedB64,
                signatureHex = respSigHex,
            ) ?: return Outcome.Failure(KiraError.Auth("Kira Link E2EE response authentication failed"))

            val innerResp = json.parseToJsonElement(openedBytes.decodeToString()).jsonObject
            val innerStatus = innerResp["status"]?.jsonPrimitive?.intOrNull ?: 502
            val innerBody = innerResp["body"]?.jsonPrimitive?.contentOrNull.orEmpty()
            Outcome.Success(DaemonHttpResponse(innerStatus, innerBody))
        } catch (e: CancellationException) {
            throw e
        } catch (t: Throwable) {
            Outcome.Failure(t.toKiraError())
        } finally {
            sealed.zeroize()
        }
    }

    private fun isNotAllowlistedError(error: KiraError): Boolean {
        if (error !is KiraError.Policy) return false
        val detail = error.detail?.lowercase().orEmpty()
        return "not_allowlisted" in detail || "not allowlisted" in detail
    }

    private fun isTransportConnectivityError(error: KiraError): Boolean = when (error) {
        is KiraError.Network,
        is KiraError.ProviderUnavailable,
        -> true
        is KiraError.Unknown -> {
            val lower = error.detail?.lowercase().orEmpty()
            "refused" in lower || "connect" in lower || "unreachable" in lower || "timeout" in lower ||
                "timed out" in lower || "nsurlerrordomain" in lower || "kcfstreamerrorcodekey" in lower ||
                "reset" in lower || "broken pipe" in lower || "eof" in lower
        }
        else -> false
    }

    private fun httpStatusToKiraError(status: Int): KiraError? = when {
        status in 200..299 -> null
        status == 401 || status == 403 -> KiraError.Auth("HTTP $status")
        status == 408 || status == 504 -> KiraError.Network("HTTP $status")
        status == 429 -> KiraError.RateLimit()
        status in 400..499 -> KiraError.InvalidRequest("HTTP $status")
        else -> KiraError.ProviderUnavailable("HTTP $status")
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
                val existing = stateLock.withLock { activeTunnels[daemon.id] }
                if (existing != null && sshTransport.isTunnelAlive(existing.tunnelId)) {
                    syncDestinations()
                    existing
                } else {
                    existing?.let { sshTransport.stopTunnel(it.tunnelId) }
                    when (val started = sshTransport.startTunnel(
                        spec = tunnelCfg.toConnectionSpec(timeoutSecs = SSH_TUNNEL_CONNECT_TIMEOUT_SECS),
                        remoteHost = tunnelCfg.remoteHost,
                        remotePort = tunnelCfg.remotePort,
                    )) {
                        is Outcome.Failure -> {
                            stateLock.withLock { activeTunnels.remove(daemon.id) }
                            syncDestinations()
                            KiraLog.w(
                                LogCategory.NET,
                                "Daemon",
                                "SSH tunnel start failed for ${daemon.id} (${tunnelCfg.sshHost}): ${started.error.detail ?: started.error.messageKey}",
                            )
                            return started
                        }
                        is Outcome.Success -> {
                            stateLock.withLock { activeTunnels[daemon.id] = started.value }
                            syncDestinations()
                            started.value
                        }
                    }
                }
            }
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
        stateLock.withLock { savedTunnelDaemonIds.add(daemonId) }
    }

    private suspend fun loadTunnelConfig(daemonId: String): SshTunnelConfig? {
        val bytes = secrets.get(tunnelSecretRef(daemonId)) ?: return null
        return try {
            runCatching { json.decodeFromString<SshTunnelConfig>(bytes.decodeToString()) }.getOrNull()
                ?.also { stateLock.withLock { savedTunnelDaemonIds.add(daemonId) } }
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
        const val DEFAULT_RELAY_URL_SETTING_KEY: String = "daemon.default_relay_url"
        const val BUILTIN_DEFAULT_RELAY_URL: String = "https://kira-daemon-relay.abdofahmymr14.workers.dev"
        private const val DIRECT_PROBE_TIMEOUT_MS: Long = 3_500L
        private const val DIRECT_REQUEST_TIMEOUT_MS: Long = 60_000L
        private const val RELAY_REQUEST_TIMEOUT_MS: Long = 60_000L
        private const val SSH_TUNNEL_CONNECT_TIMEOUT_SECS: Int = 6
        private const val HEALTH_CACHE_TTL_MS: Long = 2_000L
        private const val TRANSIENT_RETRY_BACKOFF_MS: Long = 250L
        private val EFFECT_ID_REGEX = Regex("^[A-Za-z0-9._-]{1,128}$")
        private val IDEMPOTENT_RPC_METHODS = setOf(
            "host.info",
            "host.snapshot",
            "autonomy.get",
            "mcp.list_tools",
            "turn.poll",
            "turn.auth_status",
            "sync.chat_pull",
            "sync.domains_pull",
            "sync.threads_pull",
            "scripts.list",
            "schedules.list",
            "schedules.runs",
            "triggers.list",
            "browser.snapshot",
            "fs.list",
            "fs.read",
        )
        fun relayUrlSettingKey(daemonId: String): String = "daemon.relay_url.$daemonId"
        fun relayPreferredSettingKey(daemonId: String): String = "daemon.relay_preferred.$daemonId"
        fun tunnelSecretRef(daemonId: String): SecretRef = SecretRef("daemon/ssh_tunnel/$daemonId")
        private val LOCAL_HOSTS = setOf("localhost", "127.0.0.1", "::1")

        /** SemVer 2.0.0 comparison including `-prerelease` tags (`0.2.6` > `0.2.6-rc.7` > `0.2.4-rc.3`, `rc.10` > `rc.2`). */
        fun isNewerVersion(candidate: String, current: String): Boolean =
            compareSemver(candidate, current) > 0

        fun compareSemver(candidate: String, current: String): Int {
            val (aCore, aPre) = parseSemver(candidate)
            val (bCore, bPre) = parseSemver(current)
            if (aCore.isEmpty() || bCore.isEmpty()) return 0
            val maxCore = maxOf(aCore.size, bCore.size)
            for (i in 0 until maxCore) {
                val va = aCore.getOrElse(i) { 0 }
                val vb = bCore.getOrElse(i) { 0 }
                if (va != vb) return va.compareTo(vb)
            }
            if (aPre.isEmpty() && bPre.isEmpty()) return 0
            if (aPre.isEmpty()) return 1 // stable > prerelease
            if (bPre.isEmpty()) return -1 // prerelease < stable
            val maxPre = maxOf(aPre.size, bPre.size)
            for (i in 0 until maxPre) {
                val pa = aPre.getOrNull(i) ?: return -1
                val pb = bPre.getOrNull(i) ?: return 1
                if (pa == pb) continue
                val na = pa.toLongOrNull()
                val nb = pb.toLongOrNull()
                return when {
                    na != null && nb != null -> na.compareTo(nb)
                    na != null -> -1 // numeric < alphanumeric per SemVer 2.0.0
                    nb != null -> 1
                    else -> pa.compareTo(pb)
                }
            }
            return 0
        }

        private fun parseSemver(raw: String): Pair<List<Int>, List<String>> {
            val clean = raw.trim()
                .removePrefix("daemon-v")
                .removePrefix("v")
                .substringBefore('+')
            val dash = clean.indexOf('-')
            val coreStr = if (dash >= 0) clean.substring(0, dash) else clean
            val preStr = if (dash >= 0) clean.substring(dash + 1) else ""
            val core = coreStr.split('.').mapNotNull { it.toIntOrNull() }
            val pre = if (preStr.isEmpty()) emptyList() else preStr.split('.').filter { it.isNotEmpty() }
            return core to pre
        }

        internal fun isLocalOrTailscaleHost(host: String): Boolean {
            val clean = host.trim().lowercase().trim('[', ']')
            if (clean in LOCAL_HOSTS) return true
            if (clean.endsWith(".ts.net") && clean.length > ".ts.net".length && !clean.startsWith(".")) return true
            val parts = clean.split('.')
            if (parts.size == 4 && parts.all { it.isNotEmpty() && it.all { ch -> ch in '0'..'9' } }) {
                val a = parts[0].toIntOrNull()
                val b = parts[1].toIntOrNull()
                val c = parts[2].toIntOrNull()
                val d = parts[3].toIntOrNull()
                if (a == 100 && b != null && b in 64..127 && c != null && c in 0..255 && d != null && d in 0..255) {
                    return true
                }
            }
            return false
        }

        internal fun String.hexToBytes(): ByteArray {
            val clean = trim()
            require(clean.length % 2 == 0) { "odd hex string length" }
            return ByteArray(clean.length / 2) { i ->
                clean.substring(i * 2, i * 2 + 2).toInt(16).toByte()
            }
        }
    }
}

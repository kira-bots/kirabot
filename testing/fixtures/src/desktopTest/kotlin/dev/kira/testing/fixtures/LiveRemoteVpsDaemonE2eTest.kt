package dev.kira.testing.fixtures

import dev.kira.core.common.KiraClock
import dev.kira.core.common.SecureRandomSource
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
import dev.kira.security.net.InMemoryEgressLog
import dev.kira.security.net.Origin
import dev.kira.core.testing.InMemorySecretStore
import dev.kira.domain.backup.DaemonSyncTransport
import dev.kira.domain.backup.EncryptedSyncEngine
import dev.kira.domain.backup.SyncKeyMaterial
import dev.kira.domain.backup.SyncPullReport
import dev.kira.domain.backup.SyncPushReport
import dev.kira.domain.tools.daemon.DaemonHostInfo
import dev.kira.integrations.daemon.JnaSshTransport
import dev.kira.integrations.daemon.KiraDaemonClient
import dev.kira.integrations.daemon.PlatformSshTransport
import dev.kira.integrations.daemon.SshBootstrapOptions
import dev.kira.integrations.daemon.SshBootstrapOrchestrator
import dev.kira.integrations.daemon.SshBootstrapResult
import dev.kira.integrations.daemon.SshBootstrapStage
import dev.kira.integrations.daemon.SshConnectionSpec
import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.client.request.post
import io.ktor.client.request.setBody
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.contentType
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import java.io.File
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.fail

/**
 * Cross-runner live E2E test against a real remote `kira-daemon` host over Tailscale
 * (`.github/workflows/live-daemon-vps.yml`).
 *
 * Gated strictly by `KIRA_VPS_E2E_JSON` (either a path to a JSON file or inline JSON payload from the
 * VPS coordination server's `/ready` endpoint), so `pr.yml` and routine local `desktopTest` runs skip it
 * immediately with zero network traffic.
 */
class LiveRemoteVpsDaemonE2eTest {
    private val json = Json { ignoreUnknownKeys = true }

    @Serializable
    private data class VpsE2eConfig(
        val vpsIp: String,
        val sshPort: Int = 2222,
        val sshUser: String,
        val sshPassword: String = "",
        val sshPrivateKeyPem: String,
        val sshHostKeySha256: String,
        val daemonPort: Int = 8443,
        val releaseMirrorLocalUrl: String,
        val stdioMcpScriptPath: String,
        val debugLogsToken: String,
        val chromeInstalled: Boolean = false,
        val dataDir: String = "/home/kiraci/.kira-daemon",
    )

    @Serializable
    private data class StoredDeviceIdentityView(
        val deviceId: String,
        val publicKeyHex: String,
        val secretKeyHex: String,
    )

    @Test
    fun remoteVpsDaemonFullStackOverTailscale() {
        val rawSpec = System.getenv("KIRA_VPS_E2E_JSON")?.trim().orEmpty()
        if (rawSpec.isEmpty()) return

        val configText = if (rawSpec.startsWith("{")) rawSpec else File(rawSpec).readText(Charsets.UTF_8)
        val cfg = json.decodeFromString<VpsE2eConfig>(configText)

        val report = StringBuilder("## Live Remote VPS Daemon E2E (`${cfg.vpsIp}`)\n\n")
        report.append("| Area | Check | Result | Detail |\n| --- | --- | --- | --- |\n")
        val failures = mutableListOf<String>()
        fun check(area: String, name: String, ok: Boolean, detail: String) {
            val clean = detail.replace("|", "/").replace("\n", " ").take(260)
            report.append("| $area | $name | ${if (ok) "PASS" else "FAIL"} | $clean |\n")
            if (!ok) failures += "$area / $name: $clean"
        }
        fun info(area: String, name: String, detail: String) {
            val clean = detail.replace("|", "/").replace("\n", " ").take(260)
            report.append("| $area | $name | INFO | $clean |\n")
        }

        val dirA = Files.createTempDirectory("kira-vps-e2e-a").toFile()
        val dirB = Files.createTempDirectory("kira-vps-e2e-b").toFile()
        val secretsA = InMemorySecretStore()
        val secretsB = InMemorySecretStore()
        val storeA = runBlocking {
            (KiraStoreOpener(JvmEncryptedDriverFactory(dirA), StoreKeyProvider(secretsA), "0.1.0-vps-e2e").open() as StoreOpenResult.Opened).store
        }
        val storeB = runBlocking {
            (KiraStoreOpener(JvmEncryptedDriverFactory(dirB), StoreKeyProvider(secretsB), "0.1.0-vps-e2e").open() as StoreOpenResult.Opened).store
        }
        val policy = DestinationPolicy()
        val broker = EgressBroker(policy, InMemoryEgressLog())
        val daemonClient = KiraDaemonClient(storeA, secretsA, broker, policy, KiraClock.System)

        try {
            runBlocking {
                withTimeout(12 * 60_000L) {
                    // --- (a) Real JnaSshTransport TOFU probe + wrong-fingerprint rejection + SshBootstrapOrchestrator ---
                    val ssh = PlatformSshTransport.defaultTransport()
                    check(
                        "SSH",
                        "native libkira_ssh_bridge.so loaded via JnaSshTransport",
                        ssh.supported && ssh is JnaSshTransport,
                        "transport=${ssh::class.simpleName}, supported=${ssh.supported}",
                    )
                    if (!ssh.supported) fail("JnaSshTransport failed to load (-Dkira.ssh.bridge.path=${System.getProperty("kira.ssh.bridge.path")})")

                    val probeRes = ssh.probeHostKey(cfg.vpsIp, cfg.sshPort)
                    val probed = (probeRes as? Outcome.Success)?.value
                    val fpMatches = probed != null &&
                        normalizeFp(probed.sha256Fingerprint) == normalizeFp(cfg.sshHostKeySha256)
                    check(
                        "SSH",
                        "TOFU host-key probe over Tailscale matches VPS host key",
                        fpMatches,
                        "probed=${probed?.sha256Fingerprint} alg=${probed?.algorithm} expected=${cfg.sshHostKeySha256} raw=$probeRes",
                    )
                    if (probed == null) fail("SSH host key probe failed: $probeRes")

                    val wrongFpSpec = SshConnectionSpec(
                        host = cfg.vpsIp,
                        port = cfg.sshPort,
                        username = cfg.sshUser,
                        expectedHostKeySha256 = "SHA256:AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA",
                        privateKeyPem = cfg.sshPrivateKeyPem,
                        timeoutSecs = 30,
                    )
                    val wrongFpExec = ssh.exec(wrongFpSpec, "id")
                    check(
                        "SSH",
                        "wrong SSH host-key fingerprint rejected before auth",
                        wrongFpExec is Outcome.Failure && wrongFpExec.error is KiraError.Auth,
                        "outcome=$wrongFpExec",
                    )

                    val validSshSpec = SshConnectionSpec(
                        host = cfg.vpsIp,
                        port = cfg.sshPort,
                        username = cfg.sshUser,
                        expectedHostKeySha256 = probed.sha256Fingerprint,
                        privateKeyPem = cfg.sshPrivateKeyPem,
                        timeoutSecs = 120,
                    )
                    val unameRes = ssh.exec(validSshSpec, "uname -sm")
                    check(
                        "SSH",
                        "pinned Ed25519 SSH exec succeeds across Tailscale",
                        unameRes is Outcome.Success && unameRes.value.exitCode == 0 && "Linux" in unameRes.value.stdout,
                        "outcome=${(unameRes as? Outcome.Success)?.value?.stdout?.trim() ?: unameRes.toString()}",
                    )

                    val orchestrator = SshBootstrapOrchestrator(ssh, daemonClient)
                    val bootstrapOptions = SshBootstrapOptions(
                        releaseBaseUrl = cfg.releaseMirrorLocalUrl,
                        port = cfg.daemonPort,
                        label = "CI Remote VPS",
                        dataDir = cfg.dataDir,
                        publicHost = cfg.vpsIp,
                    )
                    val stages = mutableListOf<SshBootstrapStage>()
                    var bootOutcome = orchestrator.installAndPair(
                        spec = validSshSpec,
                        options = bootstrapOptions,
                        deviceLabel = "CI Remote Client",
                        preferTailscale = true,
                        onStage = { stages += it },
                    )
                    if (bootOutcome is Outcome.Failure && bootOutcome.error is KiraError.Network) {
                        // systemd Type=simple returns immediately on execve; retry once if TLS listener was still binding.
                        delay(2_500L)
                        stages.clear()
                        bootOutcome = orchestrator.installAndPair(
                            spec = validSshSpec,
                            options = bootstrapOptions,
                            deviceLabel = "CI Remote Client",
                            preferTailscale = true,
                            onStage = { stages += it },
                        )
                    }
                    val bootResult = (bootOutcome as? Outcome.Success<SshBootstrapResult>)?.value
                    check(
                        "SSH Bootstrap",
                        "installAndPair provisions, starts, and pairs kira-daemon over SSH + SPKI TLS",
                        bootResult != null &&
                            stages == listOf(SshBootstrapStage.INSTALLING_DAEMON, SshBootstrapStage.CLAIMING_PAIRING, SshBootstrapStage.COMPLETED) &&
                            bootResult.bundle.spkiSha256.length == 64,
                        if (bootResult != null) {
                            "node=${bootResult.daemon.id} endpoint=${bootResult.daemon.endpoint_url} spki=${bootResult.bundle.spkiSha256.take(16)}... stages=$stages"
                        } else {
                            "failed: $bootOutcome stages=$stages"
                        },
                    )
                    if (bootResult == null) fail("SshBootstrapOrchestrator.installAndPair failed: $bootOutcome")

                    val daemon = bootResult.daemon
                    val daemonId = daemon.id
                    val bundle = bootResult.bundle
                    val daemonEndpoint = daemon.endpoint_url.trimEnd('/')
                    val daemonOrigin = Origin.parse(daemonEndpoint) ?: fail("invalid daemon endpoint: $daemonEndpoint")

                    // --- (b) Real KiraDaemonClient SPKI-pinned TLS over https://$VPS_TS_IP:8443 ---
                    val replayClaim = daemonClient.claimPairing(bundle.toPairingUri(preferTailscale = true), "Replay Client")
                    check(
                        "SPKI TLS & Pairing",
                        "single-use pairing nonce replay is rejected",
                        replayClaim is Outcome.Failure,
                        "outcome=$replayClaim",
                    )

                    val healthOutcome = daemonClient.health(daemonId)
                    val hostInfo = (healthOutcome as? Outcome.Success<DaemonHostInfo>)?.value
                    check(
                        "SPKI TLS & Pairing",
                        "GET /v1/host succeeds over SPKI-pinned TLS and verifies identity",
                        hostInfo != null &&
                            hostInfo.nodeId == daemonId &&
                            hostInfo.spkiSha256.equals(bundle.spkiSha256, ignoreCase = true) &&
                            "mcp.stdio" in hostInfo.capabilities &&
                            "routines.cron" in hostInfo.capabilities &&
                            "sync.hub" in hostInfo.capabilities,
                        "node=${hostInfo?.nodeId} status=${hostInfo?.status} caps=${hostInfo?.capabilities} raw=$healthOutcome",
                    )

                    val wrongSpki = if (bundle.spkiSha256.startsWith("0")) "f".repeat(64) else "0".repeat(64)
                    val wrongPinTlsRejected = runCatching {
                        broker.spkiPinnedClient(EgressPurpose.DAEMON, daemonOrigin, wrongSpki)
                            .get("$daemonEndpoint/v1/host")
                    }.isFailure
                    val wrongPinClaim = daemonClient.claimPairing(
                        bundle.toPairingUri(preferTailscale = true).copy(spkiSha256 = wrongSpki),
                        "MITM Probe",
                    )
                    check(
                        "SPKI TLS & Pairing",
                        "wrong SPKI pin is rejected at TLS handshake (MITM protection)",
                        wrongPinTlsRejected && wrongPinClaim is Outcome.Failure,
                        "tlsRejected=$wrongPinTlsRejected claimOutcome=$wrongPinClaim",
                    )

                    val rpcHostInfo = daemonClient.callRpc(daemonId, "host.info", JsonObject(emptyMap()))
                    val rpcNodeId = (rpcHostInfo as? Outcome.Success)?.value?.get("nodeId")?.jsonPrimitive?.contentOrNull
                    check(
                        "SPKI TLS & Pairing",
                        "Ed25519-signed POST /v1/rpc (host.info) succeeds",
                        rpcHostInfo is Outcome.Success && rpcNodeId == daemonId,
                        "nodeId=$rpcNodeId outcome=$rpcHostInfo",
                    )

                    val initialEvents = daemonClient.pollEvents(daemonId, afterSeq = 0L, limit = 100)
                    val initialList = (initialEvents as? Outcome.Success)?.value.orEmpty()
                    check(
                        "SPKI TLS & Pairing",
                        "GET /v1/events returns device.paired event",
                        initialEvents is Outcome.Success && initialList.any { it.kind == "device.paired" },
                        "count=${initialList.size} kinds=${initialList.map { it.kind }.distinct()}",
                    )
                    val seqBeforeRoutine = initialList.maxOfOrNull { it.seq } ?: 0L

                    // --- (c) Real remote stdio MCP tool discovery + execution ---
                    val upsertMcp = daemonClient.callRpc(
                        daemonId,
                        "mcp.upsert_server",
                        buildJsonObject {
                            put("server_id", "ci-stdio-lab")
                            put("label", "CI Stdio Lab MCP")
                            put("transport", "stdio")
                            put("command", "python3")
                            put("args", buildJsonArray { add(JsonPrimitive(cfg.stdioMcpScriptPath)) })
                            put("cwd", cfg.dataDir)
                            put("enabled", true)
                        },
                    )
                    check("Remote stdio MCP", "mcp.upsert_server registers remote stdio script", upsertMcp is Outcome.Success, "$upsertMcp")

                    val initMcp = daemonClient.callRpc(daemonId, "mcp.initialize", buildJsonObject { put("server_id", "ci-stdio-lab") })
                    check("Remote stdio MCP", "mcp.initialize completes JSON-RPC handshake", initMcp is Outcome.Success, "$initMcp")

                    val listTools = daemonClient.callRpc(daemonId, "mcp.list_tools", buildJsonObject { put("server_id", "ci-stdio-lab") })
                    val toolsArr = (listTools as? Outcome.Success)?.value?.get("tools") as? JsonArray
                    val sumTool = toolsArr?.firstOrNull { el ->
                        (el as? JsonObject)?.get("name")?.jsonPrimitive?.contentOrNull == "vps_echo_sum"
                    } as? JsonObject
                    val sumDigest = sumTool?.get("digest_sha256")?.jsonPrimitive?.contentOrNull.orEmpty()
                    check(
                        "Remote stdio MCP",
                        "mcp.list_tools discovers vps_echo_sum with SHA-256 schema digest",
                        sumTool != null && sumDigest.length == 64,
                        "tools=${toolsArr?.size} digest=${sumDigest.take(16)}... raw=$listTools",
                    )

                    val callMcp = daemonClient.callRpc(
                        daemonId,
                        "mcp.call_tool",
                        buildJsonObject {
                            put("server_id", "ci-stdio-lab")
                            put("tool_name", "vps_echo_sum")
                            put("arguments", buildJsonObject {
                                put("a", 19)
                                put("b", 23)
                                put("tag", "tailscale-e2e")
                            })
                            if (sumDigest.length == 64) put("expected_tool_digest", sumDigest)
                        },
                    )
                    val mcpOutText = (callMcp as? Outcome.Success)?.value?.get("text")?.jsonPrimitive?.contentOrNull.orEmpty()
                    val mcpIsError = (callMcp as? Outcome.Success)?.value?.get("isError")?.jsonPrimitive?.booleanOrNull ?: true
                    check(
                        "Remote stdio MCP",
                        "mcp.call_tool executes remote stdio tool and returns sum=42",
                        callMcp is Outcome.Success && !mcpIsError && "42" in mcpOutText && "tailscale-e2e" in mcpOutText,
                        "isError=$mcpIsError text=${mcpOutText.take(140)} raw=$callMcp",
                    )

                    val badDigestCall = daemonClient.callRpc(
                        daemonId,
                        "mcp.call_tool",
                        buildJsonObject {
                            put("server_id", "ci-stdio-lab")
                            put("tool_name", "vps_echo_sum")
                            put("arguments", buildJsonObject { put("a", 1); put("b", 2) })
                            put("expected_tool_digest", "0".repeat(64))
                        },
                    )
                    check(
                        "Remote stdio MCP",
                        "rug-pull schema digest mismatch is refused",
                        badDigestCall is Outcome.Failure && badDigestCall.error is KiraError.Policy,
                        "outcome=$badDigestCall",
                    )

                    // --- (d) Real Tier 2 server browser (`browser.*` RPC on kira-daemon + kira-cdp + Chrome/Xvfb) ---
                    val ssrfBlocked = daemonClient.callRpc(
                        daemonId,
                        "browser.open",
                        buildJsonObject {
                            put("spaceId", "ci-space")
                            put("profileId", "ci-profile")
                            put("url", "http://127.0.0.1:18088/SHA256SUMS")
                        },
                    )
                    check(
                        "Tier 2 Browser",
                        "browser.open blocks loopback SSRF target",
                        ssrfBlocked is Outcome.Failure,
                        "outcome=$ssrfBlocked",
                    )

                    val hasBrowserCap = hostInfo?.capabilities?.contains("browser.cdp") == true
                    if (hasBrowserCap) {
                        val openRes = daemonClient.callRpc(
                            daemonId,
                            "browser.open",
                            buildJsonObject {
                                put("spaceId", "ci-space")
                                put("profileId", "ci-profile")
                                put("url", "https://example.com")
                            },
                        )
                        val openOk = openRes is Outcome.Success
                        check(
                            "Tier 2 Browser",
                            "browser.open launches Chrome/Xvfb via kira-cdp and opens https://example.com",
                            openOk,
                            "outcome=$openRes",
                        )
                        if (openOk) {
                            val snapRes = daemonClient.callRpc(
                                daemonId,
                                "browser.snapshot",
                                buildJsonObject {
                                    put("spaceId", "ci-space")
                                    put("profileId", "ci-profile")
                                },
                            )
                            val snapStr = (snapRes as? Outcome.Success)?.value?.toString().orEmpty()
                            check(
                                "Tier 2 Browser",
                                "browser.snapshot returns accessibility snapshot from remote Chrome",
                                snapRes is Outcome.Success && snapStr.isNotBlank(),
                                "len=${snapStr.length} sample=${snapStr.take(160)}",
                            )
                            val closeRes = daemonClient.callRpc(
                                daemonId,
                                "browser.close",
                                buildJsonObject {
                                    put("spaceId", "ci-space")
                                    put("profileId", "ci-profile")
                                },
                            )
                            check("Tier 2 Browser", "browser.close hibernates and closes browser cleanly", closeRes is Outcome.Success, "$closeRes")
                        }
                    } else {
                        info(
                            "Tier 2 Browser",
                            "Chrome/Chromium not advertised in host capabilities",
                            "chromeInstalled=${cfg.chromeInstalled} caps=${hostInfo?.capabilities}",
                        )
                        check(
                            "Tier 2 Browser",
                            "host capability accurately reflects Chrome availability",
                            !cfg.chromeInstalled,
                            "chromeInstalled=${cfg.chromeInstalled} advertised=$hasBrowserCap",
                        )
                    }

                    // --- (e) Real 24/7 scheduled routine + /v1/events replay + E2EE sync.* round-trip ---
                    val upsertRoutine = daemonClient.callRpc(
                        daemonId,
                        "routines.upsert",
                        buildJsonObject {
                            put("routine_id", "ci-vps-routine")
                            put("space_id", "default")
                            put("name", "CI VPS Echo Routine")
                            put("cron_expr", "0 */6 * * *")
                            put("timezone", "UTC")
                            put("missed_policy", "coalesce_latest")
                            put("enabled", true)
                            put(
                                "steps",
                                buildJsonArray {
                                    add(
                                        buildJsonObject {
                                            put("kind", "mcp_read")
                                            put("server_id", "ci-stdio-lab")
                                            put("tool_name", "vps_echo_sum")
                                            put("arguments", buildJsonObject {
                                                put("a", 100)
                                                put("b", 23)
                                                put("tag", "routine-run")
                                            })
                                        },
                                    )
                                    add(
                                        buildJsonObject {
                                            put("kind", "template")
                                            put("prompt", "Routine summary: {{prev}}")
                                        },
                                    )
                                },
                            )
                        },
                    )
                    check("Routines & Events", "routines.upsert registers 24/7 cron routine", upsertRoutine is Outcome.Success, "$upsertRoutine")

                    val listedRoutines = daemonClient.callRpc(daemonId, "routines.list", JsonObject(emptyMap()))
                    val hasRoutine = ((listedRoutines as? Outcome.Success)?.value?.get("routines") as? JsonArray)
                        ?.any { (it as? JsonObject)?.get("routine_id")?.jsonPrimitive?.contentOrNull == "ci-vps-routine" } == true
                    check("Routines & Events", "routines.list returns persisted routine", hasRoutine, "$listedRoutines")

                    val triggered = daemonClient.callRpc(
                        daemonId,
                        "routines.trigger_now",
                        buildJsonObject { put("routine_id", "ci-vps-routine") },
                    )
                    val trigObj = (triggered as? Outcome.Success)?.value
                    val trigStatus = trigObj?.get("status")?.jsonPrimitive?.contentOrNull
                    val trigOutput = trigObj?.get("output")?.jsonPrimitive?.contentOrNull.orEmpty()
                    check(
                        "Routines & Events",
                        "routines.trigger_now runs mcp_read + template steps end-to-end",
                        trigStatus == "completed" && "123" in trigOutput && "routine-run" in trigOutput,
                        "status=$trigStatus output=${trigOutput.take(160)} raw=$triggered",
                    )

                    val replayed = daemonClient.pollEvents(daemonId, afterSeq = seqBeforeRoutine, limit = 100)
                    val replayEvents = (replayed as? Outcome.Success)?.value.orEmpty()
                    val latestSeq = storeA.daemons.get(daemonId)?.last_event_seq ?: 0L
                    check(
                        "Routines & Events",
                        "/v1/events replays routine events and advances cursor",
                        replayed is Outcome.Success && replayEvents.isNotEmpty() && latestSeq > seqBeforeRoutine,
                        "replayed=${replayEvents.size} kinds=${replayEvents.map { it.kind }} cursor=$seqBeforeRoutine->$latestSeq",
                    )

                    // E2EE sync.* push/pull round-trip between storeA and storeB through remote kira-daemon!
                    val syncRootKey = SecureRandomSource.random.nextBytes(32)
                    val kpA = Ed25519.generateKeyPair()
                    val kpB = Ed25519.generateKeyPair()
                    val hubId = "ci-vps-e2ee-hub"
                    val syncTransport = DaemonSyncTransport(daemonClient, daemonId, endpointUrl = "$daemonEndpoint/sync")
                    val engineA = EncryptedSyncEngine(
                        store = storeA,
                        hubId = hubId,
                        deviceId = "ciDeviceA",
                        keys = SyncKeyMaterial(syncRootKey, kpA, mapOf("ciDeviceB" to kpB.publicKey)),
                        transport = syncTransport,
                    )
                    val engineB = EncryptedSyncEngine(
                        store = storeB,
                        hubId = hubId,
                        deviceId = "ciDeviceB",
                        keys = SyncKeyMaterial(syncRootKey, kpB, mapOf("ciDeviceA" to kpA.publicKey)),
                        transport = syncTransport,
                    )

                    val syncSpaceA = storeA.spaces.create("Tailscale E2EE Space")
                    val secretPlaintextMarker = "Encrypted batch crossed Tailscale via kira-daemon"
                    storeA.notes.createNote(syncSpaceA.id, "Tailscale VPS E2EE Sync Note", secretPlaintextMarker)
                    storeA.memories.create(
                        syncSpaceA.id,
                        "space",
                        "fact",
                        "user",
                        "vps_e2e_marker",
                        "e2ee-roundtrip-ok",
                        displayText = "E2EE round-trip verified over Tailscale",
                    )

                    val pushRes = engineA.pushPending()
                    val pushReport = (pushRes as? Outcome.Success<SyncPushReport>)?.value
                    check(
                        "E2EE Sync",
                        "Device A pushes encrypted batch via sync.push_batch",
                        pushReport != null && pushReport.pushedBatchId != null && pushReport.recordsPushed >= 3,
                        "batch=${pushReport?.pushedBatchId} records=${pushReport?.recordsPushed} raw=$pushRes",
                    )

                    val pullRes = engineB.pullRemote()
                    val pullReport = (pullRes as? Outcome.Success<SyncPullReport>)?.value
                    val syncedSpaceB = storeB.spaces.list().firstOrNull { it.name == "Tailscale E2EE Space" }
                    val syncedNoteB = syncedSpaceB?.let { sp ->
                        storeB.notes.listNotes(sp.id).firstOrNull { it.title == "Tailscale VPS E2EE Sync Note" }
                    }
                    val syncedMemB = syncedSpaceB?.let { sp ->
                        storeB.memories.listVisible(sp.id, true, "active")
                            .firstOrNull { it.value_text == "e2ee-roundtrip-ok" }
                    }
                    check(
                        "E2EE Sync",
                        "Device B pulls, verifies signature, decrypts, and restores note + memory",
                        pullReport != null &&
                            pullReport.batchesProcessed >= 1 &&
                            syncedNoteB?.body == secretPlaintextMarker &&
                            syncedMemB != null,
                        "batches=${pullReport?.batchesProcessed} upserts=${pullReport?.upsertsApplied} note=${syncedNoteB?.title} mem=${syncedMemB?.value_text} raw=$pullRes",
                    )

                    val zeroKnowledgeCheck = ssh.exec(
                        validSshSpec,
                        "grep -aF ${shellQuote(secretPlaintextMarker)} ${shellQuote(cfg.dataDir + "/daemon.db")} >/dev/null 2>&1 && echo LEAKED || echo OPAQUE",
                    )
                    val zkOut = (zeroKnowledgeCheck as? Outcome.Success)?.value?.stdout?.trim().orEmpty()
                    check(
                        "E2EE Sync",
                        "daemon SQLite database stores zero plaintext sync content",
                        zkOut == "OPAQUE",
                        "remoteDbCheck=$zkOut",
                    )

                    // --- (f) Real POST https://$VPS_TS_IP:8443/v1/debug-logs (Bearer + Ed25519 + 401 rejection) ---
                    val pinnedClient = broker.spkiPinnedClient(EgressPurpose.DAEMON, daemonOrigin, bundle.spkiSha256)
                    val debugUrl = "$daemonEndpoint/v1/debug-logs"
                    val unauthBody = """{"ts":"2026-12-20T00:00:00Z","lvl":"INFO","tag":"vps-e2e","msg":"must-reject"}""" + "\n"

                    val unauthResp = pinnedClient.post(debugUrl) {
                        contentType(ContentType.parse("application/x-ndjson"))
                        header("X-Kira-Device-Id", "ci-unauth-device")
                        setBody(unauthBody)
                    }
                    val wrongBearerResp = pinnedClient.post(debugUrl) {
                        contentType(ContentType.parse("application/x-ndjson"))
                        header(HttpHeaders.Authorization, "Bearer invalid-wrong-token-12345")
                        header("X-Kira-Device-Id", "ci-unauth-device")
                        setBody(unauthBody)
                    }
                    check(
                        "Debug Log Sink",
                        "POST /v1/debug-logs rejects missing and invalid Bearer tokens with 401",
                        unauthResp.status.value == 401 && wrongBearerResp.status.value == 401,
                        "unauth=${unauthResp.status.value} wrongBearer=${wrongBearerResp.status.value}",
                    )

                    val bearerDeviceId = "ci-bearer-device"
                    val bearerBody = listOf(
                        """{"ts":"2026-12-20T00:00:01Z","lvl":"INFO","tag":"vps-e2e","msg":"bearer-ingest-ok"}""",
                        """{"ts":"2026-12-20T00:00:02Z","lvl":"INFO","tag":"vps-e2e","msg":"bearer-line-2"}""",
                    ).joinToString("\n", postfix = "\n")
                    val bearerResp = pinnedClient.post(debugUrl) {
                        contentType(ContentType.parse("application/x-ndjson"))
                        header(HttpHeaders.Authorization, "Bearer ${cfg.debugLogsToken}")
                        header("X-Kira-Device-Id", bearerDeviceId)
                        setBody(bearerBody)
                    }
                    val bearerRespText = bearerResp.bodyAsText()
                    val bearerAccepted = runCatching {
                        json.parseToJsonElement(bearerRespText).jsonObject["accepted"]?.jsonPrimitive?.intOrNull
                    }.getOrNull()
                    check(
                        "Debug Log Sink",
                        "POST /v1/debug-logs accepts Bearer-authenticated NDJSON (202)",
                        bearerResp.status.value == 202 && bearerAccepted == 2,
                        "status=${bearerResp.status.value} body=$bearerRespText",
                    )

                    // Ed25519-signed POST /v1/debug-logs using the paired device key registered in claimPairing!
                    val storedIdBytes = secretsA.get(KiraDaemonClient.DEVICE_IDENTITY_SECRET_REF)
                        ?: fail("paired device identity not found in SecretStore")
                    val deviceIdObj = json.decodeFromString<StoredDeviceIdentityView>(storedIdBytes.decodeToString())
                    storedIdBytes.fill(0)
                    val ed25519Body = listOf(
                        """{"ts":"2026-12-20T00:00:03Z","lvl":"INFO","tag":"vps-e2e","msg":"ed25519-ingest-ok"}""",
                        """{"ts":"2026-12-20T00:00:04Z","lvl":"INFO","tag":"vps-e2e","msg":"ed25519-line-2"}""",
                    ).joinToString("\n", postfix = "\n")
                    val ed25519BodyBytes = ed25519Body.encodeToByteArray()
                    val tsSecs = KiraClock.System.nowMillis() / 1000L
                    val reqNonce = SecureRandomSource.random.nextBytes(16).toHex()
                    val bodySha256 = Sha256.digest(ed25519BodyBytes).toHex()
                    val canonical = "POST\n/v1/debug-logs\n$tsSecs\n$reqNonce\n$bodySha256".encodeToByteArray()
                    val sigHex = Ed25519.sign(canonical, hexToBytes(deviceIdObj.secretKeyHex)).toHex()

                    val ed25519Resp = pinnedClient.post(debugUrl) {
                        contentType(ContentType.parse("application/x-ndjson"))
                        header("X-Kira-Device-Id", deviceIdObj.deviceId)
                        header("X-Kira-Timestamp", tsSecs.toString())
                        header("X-Kira-Nonce", reqNonce)
                        header("X-Kira-Content-Digest", "sha-256=$bodySha256")
                        header("X-Kira-Signature", sigHex)
                        setBody(ed25519Body)
                    }
                    val ed25519RespText = ed25519Resp.bodyAsText()
                    val ed25519Accepted = runCatching {
                        json.parseToJsonElement(ed25519RespText).jsonObject["accepted"]?.jsonPrimitive?.intOrNull
                    }.getOrNull()
                    check(
                        "Debug Log Sink",
                        "POST /v1/debug-logs accepts Ed25519-signed NDJSON without Bearer token (202)",
                        ed25519Resp.status.value == 202 && ed25519Accepted == 2,
                        "status=${ed25519Resp.status.value} body=$ed25519RespText",
                    )

                    // Verify both NDJSON files were written with 0600 permissions on the remote VPS!
                    val bearerPath = "${cfg.dataDir}/debug-logs/$bearerDeviceId.jsonl"
                    val ed25519Path = "${cfg.dataDir}/debug-logs/${deviceIdObj.deviceId}.jsonl"
                    val verifyLogsCmd = buildString {
                        append("set -eu; ")
                        append("m1=$(stat -c '%a' ${shellQuote(bearerPath)}); ")
                        append("m2=$(stat -c '%a' ${shellQuote(ed25519Path)}); ")
                        append("echo \"MODES=\$m1,\$m2\"; ")
                        append("cat ${shellQuote(bearerPath)} ${shellQuote(ed25519Path)}")
                    }
                    val remoteLogRead = ssh.exec(validSshSpec, verifyLogsCmd)
                    val remoteLogOut = (remoteLogRead as? Outcome.Success)?.value?.stdout.orEmpty()
                    check(
                        "Debug Log Sink",
                        "remote VPS wrote 0600 NDJSON files containing Bearer and Ed25519 events",
                        remoteLogRead is Outcome.Success &&
                            remoteLogRead.value.exitCode == 0 &&
                            "MODES=600,600" in remoteLogOut &&
                            "bearer-ingest-ok" in remoteLogOut &&
                            "ed25519-ingest-ok" in remoteLogOut &&
                            "must-reject" !in remoteLogOut,
                        "exit=${(remoteLogRead as? Outcome.Success)?.value?.exitCode} out=${remoteLogOut.take(220)}",
                    )
                }
            }
        } finally {
            broker.close()
            storeA.close()
            storeB.close()
            dirA.deleteRecursively()
            dirB.deleteRecursively()
        }

        report.append(
            if (failures.isEmpty()) "\n**Result: all remote VPS daemon E2E checks passed.**\n"
            else "\n**Result: FAILED (${failures.size} failure(s))**\n",
        )
        System.getenv("KIRA_LIVE_REPORT")?.takeIf { it.isNotBlank() }?.let {
            File(it).apply { parentFile?.mkdirs() }.writeText(report.toString())
        }
        println(report)
        if (failures.isNotEmpty()) fail(failures.joinToString("\n"))
    }

    private fun normalizeFp(raw: String): String =
        raw.trim().removePrefix("SHA256:").removePrefix("sha256:").trimEnd('=')

    private fun shellQuote(raw: String): String =
        "'" + raw.replace("'", "'\\''") + "'"

    private fun hexToBytes(raw: String): ByteArray {
        val clean = raw.trim()
        require(clean.length % 2 == 0) { "odd hex length" }
        return ByteArray(clean.length / 2) { i -> clean.substring(i * 2, i * 2 + 2).toInt(16).toByte() }
    }
}

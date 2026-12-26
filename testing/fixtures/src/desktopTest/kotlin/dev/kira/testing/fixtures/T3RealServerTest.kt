package dev.kira.testing.fixtures

import dev.kira.core.common.KiraClock
import dev.kira.core.database.JvmEncryptedDriverFactory
import dev.kira.core.database.KiraStoreOpener
import dev.kira.core.database.StoreKeyProvider
import dev.kira.core.database.StoreOpenResult
import dev.kira.core.model.EffectId
import dev.kira.core.model.EffectState
import dev.kira.core.model.KiraError
import dev.kira.core.model.Outcome
import dev.kira.core.model.SpaceId
import dev.kira.security.net.AllowedDestination
import dev.kira.security.net.DestinationPolicy
import dev.kira.security.net.EgressBroker
import dev.kira.security.net.EgressPurpose
import dev.kira.security.net.InMemoryEgressLog
import dev.kira.security.net.Origin
import dev.kira.security.secrets.SecretRef
import dev.kira.core.testing.InMemorySecretStore
import dev.kira.domain.mcp.toKiraOutcome
import dev.kira.mcp.core.McpAuthKind
import dev.kira.mcp.core.McpServerEndpoint
import dev.kira.mcp.core.McpTransportKind
import dev.kira.domain.t3.MachineService
import dev.kira.domain.t3.T3ConnectionStatus
import dev.kira.domain.t3.T3EffectAdapter
import dev.kira.domain.t3.T3MachineTarget
import dev.kira.domain.t3.T3ModeLimit
import dev.kira.domain.t3.T3Monitor
import dev.kira.domain.t3.T3Projection
import dev.kira.domain.tools.effects.DispatchResult
import dev.kira.domain.tools.effects.EffectBroker
import dev.kira.domain.tools.effects.EffectExecutor
import dev.kira.domain.tools.effects.EffectRequest
import dev.kira.domain.tools.effects.Proposal
import dev.kira.domain.tools.effects.TaintTracker
import dev.kira.mcp.client.McpOAuthClient
import dev.kira.mcp.client.StreamableHttpMcpClient
import dev.kira.integrations.t3code.T3McpTransport
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import java.io.File
import java.net.URI
import java.net.URLDecoder
import java.net.URLEncoder
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.fail

/**
 * Real T3 Code integration test (T-R1-QA-02, AT-T3-02/03/05/07).
 *
 * The `t3-real` job in `integration.yml` starts the published T3 Code server (`t3` on npm, pinned version) on the
 * runner with its own database, and mints one-time agent pairing codes the way the T3 owner does. This test then
 * plays both sides of a real pairing:
 *
 * - **Kira** (production code under test): OAuth discovery from the 401 challenge (RFC 9728 and 8414), dynamic
 *   client registration (RFC 7591), PKCE, code exchange, `MachineService` pairing and health, `T3Projection`, the
 *   `T3McpTransport` and `T3EffectAdapter` behind the effect broker.
 * - **The T3 owner's browser** (test harness, plain JDK HTTP): the approval page's decision call with the pairing
 *   code, and revocation.
 *
 * Runs only when `KIRA_T3_URL` is set; elsewhere it returns at once and makes no network call.
 */
class T3RealServerTest {
    private val json = Json { ignoreUnknownKeys = true }
    private val browser: HttpClient = HttpClient.newBuilder().followRedirects(HttpClient.Redirect.NEVER).build()

    @Test fun kiraPairsWithAndControlsARealT3Server() {
        val base = System.getenv("KIRA_T3_URL")?.trim()?.trimEnd('/').orEmpty()
        if (base.isEmpty()) return
        val supervisedCode = System.getenv("KIRA_T3_PAIRING_CODE").orEmpty()
        val readOnlyCode = System.getenv("KIRA_T3_READ_CODE").orEmpty()
        val spareCode = System.getenv("KIRA_T3_SPARE_CODE").orEmpty()
        val workspaceName = System.getenv("KIRA_T3_WORKSPACE_NAME").orEmpty()
        val mcpUrl = "$base/mcp"
        val redirectUri = "http://127.0.0.1:47123/kira/t3/callback"

        val report = StringBuilder("## T3 Code real server\n\n- Server: `$base` (version from `t3_environment_read` below)\n\n| Check | Result | Detail |\n| --- | --- | --- |\n")
        val failures = mutableListOf<String>()
        fun check(name: String, ok: Boolean, detail: String) {
            report.append("| $name | ${if (ok) "PASS" else "FAIL"} | ${detail.replace("|", "\\|").replace("\n", " ").take(300)} |\n")
            if (!ok) failures += "$name: $detail"
        }
        fun note(name: String, detail: String) {
            report.append("| $name | INFO | ${detail.replace("|", "\\|").replace("\n", " ").take(300)} |\n")
        }

        val dir = Files.createTempDirectory("kira-t3-real").toFile()
        val secrets = InMemorySecretStore()
        val store = runBlocking {
            (KiraStoreOpener(JvmEncryptedDriverFactory(dir), StoreKeyProvider(secrets), "0.1.0-t3-it").open() as StoreOpenResult.Opened).store
        }
        val policy = DestinationPolicy()
        val broker = EgressBroker(policy, InMemoryEgressLog())
        val origin = Origin.parse(base) ?: fail("bad KIRA_T3_URL")
        // The pairing screen allows the machine's address for discovery before a machine exists.
        fun allowForPairing() {
            val others = policy.destinations.value.filterNot { it.origin == origin && EgressPurpose.T3 in it.purposes }
            policy.replaceAll(others + AllowedDestination(origin, setOf(EgressPurpose.T3), label = "T3 pairing", allowCleartext = true))
        }

        try {
            // The agent run (section 3b) waits on a real model, an interrupt and the Inbox, so it gets longer.
            val timeoutMs = if (System.getenv("KIRA_T3_AGENT_MODEL").isNullOrBlank()) 240_000L else 1_200_000L
            runBlocking {
                withTimeout(timeoutMs) {
                    val mcp = StreamableHttpMcpClient(broker, secrets, purpose = EgressPurpose.T3)
                    val transport = T3McpTransport(mcp)
                    val oauth = McpOAuthClient(broker, purpose = EgressPurpose.T3)
                    val machines = MachineService(store, secrets, transport, policy)
                    val projection = T3Projection(store, machines, transport)
                    val adapter = T3EffectAdapter(machines, transport)
                    val effects = EffectBroker(store, KiraClock.System, TaintTracker(store))
                    val spaceId = SpaceId(store.spaces.list().first().id)

                    /** Kira's pairing flow against the real server; the harness only plays the owner's approval. */
                    suspend fun pair(code: String, access: String, label: String): Pair<String, String>? {
                        allowForPairing()
                        val challenge = mcp.initialize(McpServerEndpoint("pairing:$label", McpTransportKind.HTTP, mcpUrl, McpAuthKind.OAUTH, null)).toKiraOutcome()
                        val www = ((challenge as? Outcome.Failure)?.error as? KiraError.Auth)?.detail.orEmpty()
                        val metadataUrl = oauth.parseResourceMetadataUrl(www)
                        check("$label: unauthenticated request gets a 401 challenge with resource_metadata", metadataUrl != null, "challenge=$www")
                        metadataUrl ?: return null
                        val prm = (oauth.discoverProtectedResource(metadataUrl).toKiraOutcome() as? Outcome.Success)?.value
                        val asm = prm?.authorizationServers?.firstOrNull()?.let { (oauth.discoverAuthServer(it).toKiraOutcome() as? Outcome.Success)?.value }
                        check(
                            "$label: RFC 9728 and RFC 8414 discovery",
                            prm != null && asm?.registrationEndpoint != null,
                            "resource=${prm?.resource}, issuer=${asm?.issuer}, registration=${asm?.registrationEndpoint}",
                        )
                        if (prm == null || asm?.registrationEndpoint == null) return null
                        val dcr = oauth.registerClient(asm.registrationEndpoint!!, clientName = "Kira Bot (CI)", redirectUri = redirectUri).toKiraOutcome()
                        check("$label: dynamic client registration", dcr is Outcome.Success, if (dcr is Outcome.Failure) dcr.error.toString().take(200) else "client registered (credentials not logged)")
                        val clientId = (dcr as? Outcome.Success)?.value?.clientId ?: return null
                        val (pkce, authorizeUrl) = oauth.beginAuthorization(asm.authorizationEndpoint, clientId, redirectUri, prm.resource)

                        // The owner opens the authorize URL; T3 sends them to its approval page.
                        val authorize = browser.send(HttpRequest.newBuilder(URI(authorizeUrl)).GET().build(), HttpResponse.BodyHandlers.ofString())
                        val location = authorize.headers().firstValue("location").orElse("")
                        check(
                            "$label: authorize redirects to T3's approval page",
                            authorize.statusCode() in 300..399 && "connect-agent" in location,
                            "HTTP ${authorize.statusCode()} -> $location",
                        )
                        // The owner enters the one-time pairing code on that page.
                        val authorization = buildJsonObject {
                            queryParams(URI(authorizeUrl).rawQuery).forEach { (k, v) -> put(k, v) }
                        }
                        val decisionBody = buildJsonObject {
                            put("authorization", authorization)
                            put("decision", buildJsonObject { put("_tag", "pairing-code"); put("access", access); put("code", code) })
                        }.toString()
                        val decision = browser.send(
                            HttpRequest.newBuilder(URI("${asm.issuer.trimEnd('/')}/oauth/mcp/decision"))
                                .header("content-type", "application/json")
                                .POST(HttpRequest.BodyPublishers.ofString(decisionBody))
                                .build(),
                            HttpResponse.BodyHandlers.ofString(),
                        )
                        val redirectTo = runCatching {
                            json.parseToJsonElement(decision.body()).jsonObject["redirectTo"]?.jsonPrimitive?.contentOrNull
                        }.getOrNull().orEmpty()
                        val back = runCatching { queryParams(URI(redirectTo).rawQuery) }.getOrDefault(emptyMap())
                        check(
                            "$label: owner approves with the pairing code",
                            decision.statusCode() == 200 && redirectTo.startsWith(redirectUri) && back["code"] != null,
                            "HTTP ${decision.statusCode()}, redirect to callback=${redirectTo.startsWith(redirectUri)}, error=${back["error"]}",
                        )
                        val authCode = back["code"] ?: return null
                        val token = oauth.exchangeCode(asm.tokenEndpoint, clientId, redirectUri, authCode, pkce.state, back["state"].orEmpty(), pkce.verifier).toKiraOutcome()
                        check("$label: PKCE code exchange", token is Outcome.Success, if (token is Outcome.Failure) token.error.toString() else "access token issued")
                        val accessToken = (token as? Outcome.Success)?.value?.accessToken ?: return null
                        return clientId to accessToken
                    }

                    // 1. Pair a supervised machine.
                    val supervised = pair(supervisedCode, "approval-required", "supervised") ?: fail("pairing failed:\n${failures.joinToString("\n")}\n$report")
                    val probeRef = SecretRef("t3/probe")
                    secrets.put(probeRef, supervised.second.encodeToByteArray())
                    val probe = T3MachineTarget("probe", mcpUrl, "", T3ModeLimit.SUPERVISED, probeRef)
                    val env = transport.readEnvironment(probe)
                    check("t3_environment_read", env is Outcome.Success, env.toString().take(240))
                    val envInfo = (env as? Outcome.Success)?.value ?: fail("no environment:\n$report")
                    note("server", "environmentId=${envInfo.environmentId}, label=${envInfo.label}, serverVersion=${envInfo.serverVersion}")
                    val paired = machines.pairMachine("CI runner", mcpUrl, envInfo.environmentId, supervised.first, supervised.second, T3ModeLimit.SUPERVISED)
                    val machineId = (paired as? Outcome.Success)?.value?.id ?: fail("pairMachine failed: $paired")
                    val health = machines.checkHealth(machineId)
                    check("health check is connected", (health as? Outcome.Success)?.value == T3ConnectionStatus.CONNECTED, health.toString())

                    // 2. Read model.
                    val refreshed = projection.refreshMachine(machineId)
                    val projects = store.t3.listProjects(machineId).map { it.name }
                    check(
                        "projects and threads are read into the cache",
                        refreshed is Outcome.Success && (workspaceName.isEmpty() || projects.any { workspaceName in it }),
                        "projects=$projects, threads=${(refreshed as? Outcome.Success)?.value?.size}, result=${if (refreshed is Outcome.Failure) refreshed.error else "ok"}",
                    )
                    // The models a launch can name, for projects without a default model (#60).
                    val catalog = transport.listModels(machines.targetFor(machineId)!!)
                    check("orchestrator_capabilities lists the machine's providers and models", catalog is Outcome.Success, catalog.toString().take(240))
                    (catalog as? Outcome.Success)?.value?.let { c ->
                        note("models", "default=${c.inheritedModel ?: "none"}, providers=${c.providers.map { "${it.providerInstanceId}:${it.models.size}" }}")
                    }
                    val poll = transport.pollEvents(machines.targetFor(machineId)!!, null)
                    check("events/poll answers with a cursor", poll is Outcome.Success && poll.value.nextCursor != null, poll.toString().take(240))

                    // 3. Launch through the effect broker after the user's approval. Whatever T3 does, Kira's record
                    // must match T3's own state: a succeeded effect names a thread T3 lists; a failed one created none.
                    val projectId = store.t3.listProjects(machineId).firstOrNull()?.project_id
                    val threadsBefore = (transport.listThreads(machines.targetFor(machineId)!!) as? Outcome.Success)?.value?.map { it.threadId }.orEmpty()
                    val launch = launchEffect(effects, adapter, spaceId, machineId, projectId, "Kira CI launch", "approval-required")
                    val threadsAfter = (transport.listThreads(machines.targetFor(machineId)!!) as? Outcome.Success)?.value?.map { it.threadId }.orEmpty()
                    val newThreads = threadsAfter - threadsBefore.toSet()
                    val launchedThread = launch.second?.removePrefix("thread:")
                    check(
                        "launch outcome matches T3's own state",
                        when (launch.first) {
                            EffectState.SUCCEEDED -> launchedThread != null && launchedThread in threadsAfter
                            EffectState.FAILED -> newThreads.isEmpty()
                            // T3's own refusal codes prove nothing ran, so they must end FAILED (#60).
                            EffectState.OUTCOME_UNKNOWN ->
                                launch.second?.contains("OrchestratorMcpFailure") != true || "orchestration_error" in launch.second.orEmpty()
                            else -> false
                        },
                        "effect=${launch.first}, receipt=${launch.second}, new threads on T3=$newThreads",
                    )

                    // 3b. A real agent run, in the dispatch-only live job that gives T3 an agent provider (the t3-agent suite
                    // of live-openai.yml). KIRA_T3_AGENT_MODEL is "<provider instance>/<model>", e.g.
                    // opencode/google/gemini-3.5-flash-lite or opencode/opencode/deepseek-v4.1-flash.
                    val agentModel = System.getenv("KIRA_T3_AGENT_MODEL")?.trim().orEmpty()
                    if (agentModel.isNotEmpty()) {
                        val target = machines.targetFor(machineId)!!
                        val instance = agentModel.substringBefore('/')
                        val requested = agentModel.substringAfter('/')
                        // The app's wiring: the adapter takes the milestone cursor before a launch and watches the thread.
                        val monitor = T3Monitor(store, projection)
                        val agentAdapter = T3EffectAdapter(machines, transport, monitor)
                        val listed = (catalog as? Outcome.Success)?.value?.providers?.firstOrNull { it.providerInstanceId == instance }
                        val listedIds = listed?.models?.map { it.id }.orEmpty()
                        // T3 lists at most 8 models per provider, the set changes between calls, and it refuses a model it
                        // does not list right now (model_unavailable). So each launch picks from the current list: the
                        // requested model when listed, else a listed model from the requested provider prefix
                        // (google/ or opencode/, matching GEMINI_API_KEY / OPENCODE_API_KEY).
                        val requestedProviderPrefix = requested.substringBefore('/', "")
                            .takeIf { '/' in requested }
                            ?.let { "$it/" }
                        fun pick(ids: List<String>) = requested.takeIf { it in ids }
                            ?: requestedProviderPrefix?.let { prefix ->
                                ids.firstOrNull { it.startsWith(prefix) && ("flash" in it || "lite" in it || "mini" in it) }
                                    ?: ids.firstOrNull { it.startsWith(prefix) }
                            }
                            ?: ids.firstOrNull { it.startsWith("opencode/") || it.startsWith("google/") }
                            ?: ids.firstOrNull()
                            ?: requested
                        suspend fun currentModel(): String = pick(
                            (transport.listModels(target) as? Outcome.Success)?.value?.providers
                                ?.firstOrNull { it.providerInstanceId == instance }?.models?.map { it.id }.orEmpty(),
                        )
                        val model = pick(listedIds)
                        check(
                            "agent: the catalog lists the agent provider and the model the run uses",
                            listed != null && model in listedIds,
                            "instance=$instance (${listed?.driverKind}), requested=$requested, using=$model, models=$listedIds",
                        )
                        suspend fun threads() = (transport.listThreads(target) as? Outcome.Success)?.value.orEmpty()
                        suspend fun waitSettled(threadId: String, seconds: Int): String {
                            val deadline = System.currentTimeMillis() + seconds * 1000L
                            var last = "unknown"
                            while (System.currentTimeMillis() < deadline) {
                                val waited = transport.waitThread(target, threadId, null, 15_000)
                                val read = (transport.readThread(target, threadId) as? Outcome.Success)?.value
                                // The latest run's own status; a thread with no run yet only has the thread status.
                                last = (read?.let { it.runStatus ?: it.status } ?: waited.toString()).lowercase()
                                if (last in setOf("completed", "failed", "interrupted", "cancelled", "rolled_back")) return last
                                if (read != null && read.runStatus == null && last == "idle" && read.items.isNotEmpty()) return last
                            }
                            return "timed out ($last)"
                        }
                        suspend fun inboxAfterPolling(threadId: String, seconds: Int, wanted: (String) -> Boolean): String? {
                            val deadline = System.currentTimeMillis() + seconds * 1000L
                            while (System.currentTimeMillis() < deadline) {
                                monitor.pollWatchedMachines()
                                store.notifications.listActiveInbox().firstOrNull { threadId in it.deep_link && wanted(it.title) }?.let { return "${it.priority}: ${it.title}" }
                                kotlinx.coroutines.delay(2_000)
                            }
                            return null
                        }

                        // The user denies the launch on Kira's approval sheet: nothing reaches T3.
                        val beforeDeny = threads().map { it.threadId }
                        val denied = launchEffect(effects, agentAdapter, spaceId, machineId, projectId, "Kira CI denied", "approval-required", instance, model, deny = true)
                        val afterDeny = threads().map { it.threadId }
                        check(
                            "agent: a launch the user denies never reaches T3",
                            denied.first != EffectState.SUCCEEDED && afterDeny.size == beforeDeny.size,
                            "effect=${denied.first}, receipt=${denied.second}, threads ${beforeDeny.size} -> ${afterDeny.size}",
                        )
                        // A runtime mode above the pairing's limit is refused by Kira before any call.
                        val overLimit = launchEffect(effects, agentAdapter, spaceId, machineId, projectId, "Kira CI full access", "full-access", instance, model)
                        check(
                            "agent: a runtime mode above the machine's limit is refused",
                            overLimit.first == EffectState.FAILED && threads().size == afterDeny.size,
                            "effect=${overLimit.first}, receipt=${overLimit.second}",
                        )

                        // A launch on the chosen model runs to completion; the reply arrives and the Inbox says so.
                        val runModel = currentModel()
                        note("agent: model for the run", runModel)
                        val run = launchEffect(
                            effects, agentAdapter, spaceId, machineId, projectId, "Kira CI agent run", "approval-required", instance, runModel,
                            message = "Reply with exactly the word ready and nothing else. Do not use any tools.",
                        )
                        val runThread = run.second?.takeIf { it.startsWith("thread:") }?.removePrefix("thread:")
                        check("agent: the launch with a model selection succeeds", run.first == EffectState.SUCCEEDED && runThread != null, "effect=${run.first}, receipt=${run.second}")
                        if (runThread != null) {
                            val started = System.currentTimeMillis()
                            val status = waitSettled(runThread, 240)
                            val items = (transport.readThread(target, runThread) as? Outcome.Success)?.value?.items.orEmpty()
                            val reply = items.lastOrNull { it.role == "assistant" }?.text.orEmpty()
                            check(
                                "agent: the run completes with the agent's reply",
                                status == "completed" && "ready" in reply.lowercase(),
                                "status=$status after ${(System.currentTimeMillis() - started) / 1000} s, reply=${reply.take(120)}, " +
                                    "items=${items.map { "${it.role}: ${it.text.take(80)}" }}",
                            )
                            val inbox = inboxAfterPolling(runThread, 60) { "completed" in it.lowercase() }
                            check("agent: the Inbox reports the completed run", inbox != null, inbox ?: "no inbox item for $runThread")
                        }

                        // An unknown model: T3 refuses the launch or the run fails; either way Kira's record matches.
                        val beforeBad = threads().map { it.threadId }.toSet()
                        val bad = launchEffect(effects, agentAdapter, spaceId, machineId, projectId, "Kira CI bad model", "approval-required", instance, "kira-no-such-model")
                        val badThread = bad.second?.takeIf { it.startsWith("thread:") }?.removePrefix("thread:")
                        if (badThread == null) {
                            check(
                                "agent: a launch on a model T3 does not have is a failure, not a success",
                                bad.first == EffectState.FAILED && threads().map { it.threadId }.toSet() == beforeBad,
                                "effect=${bad.first}, receipt=${bad.second}",
                            )
                        } else {
                            val status = waitSettled(badThread, 120)
                            val inbox = inboxAfterPolling(badThread, 60) { "failed" in it.lowercase() }
                            check("agent: a run on an unknown model fails and the Inbox says so", inbox != null, "status=$status, inbox=$inbox")
                        }

                        // A command needs the owner's permission: the Inbox flags it, and Kira cancels the run.
                        val slow = launchEffect(
                            effects, agentAdapter, spaceId, machineId, projectId, "Kira CI cancel", "approval-required", instance, currentModel(),
                            message = "Use your shell tool to run the command `sleep 150`, then reply with the word done.",
                        )
                        val slowThread = slow.second?.takeIf { it.startsWith("thread:") }?.removePrefix("thread:")
                        check("agent: the long run starts", slow.first == EffectState.SUCCEEDED && slowThread != null, "effect=${slow.first}, receipt=${slow.second}")
                        if (slowThread != null) {
                            val needsInput = inboxAfterPolling(slowThread, 90) { "input" in it.lowercase() }
                            note("agent: permission request", needsInput?.let { "Inbox: $it" } ?: "no needs-input milestone within 90 s (the agent may have run the command without asking)")
                            val pending = (transport.listPendingRequests(target, slowThread) as? Outcome.Success)?.value.orEmpty()
                            note("agent: pending requests visible to Kira", pending.joinToString { "${it.kind}: ${it.summary.take(60)}" }.ifEmpty { "none (T3 does not list approvals to outside agents)" })
                            val runId = (transport.readThread(target, slowThread) as? Outcome.Success)?.value?.activeRunId
                            val stop = if (runId == null) {
                                null to "no active run"
                            } else {
                                controlEffect(effects, agentAdapter, spaceId, T3EffectAdapter.KIND_INTERRUPT, "t3_interrupt", "$machineId/$slowThread") {
                                    put("machine_id", machineId)
                                    put("thread_id", slowThread)
                                    put("run_id", runId)
                                    put("stop", true)
                                }
                            }
                            val after = waitSettled(slowThread, 60)
                            check(
                                "agent: Kira's interrupt stops the run",
                                stop.first == EffectState.SUCCEEDED && after in setOf("interrupted", "cancelled"),
                                "run=$runId, effect=${stop.first}, receipt=${stop.second}, status after=$after",
                            )
                            val items = (transport.readThread(target, slowThread) as? Outcome.Success)?.value?.items.orEmpty()
                            check(
                                "agent: the interrupted run never reported done",
                                items.none { it.role == "assistant" && it.text.trim().lowercase().endsWith("done") },
                                "last=${items.lastOrNull()?.text?.take(120)}",
                            )
                        }
                    }

                    // 4. A read-only grant cannot launch: T3 refuses, and Kira must not report success.
                    val readOnly = pair(readOnlyCode, "read-only", "read-only")
                    if (readOnly != null) {
                        val roRef = SecretRef("t3/read-only")
                        secrets.put(roRef, readOnly.second.encodeToByteArray())
                        val roTarget = T3MachineTarget("ro", mcpUrl, envInfo.environmentId, T3ModeLimit.SUPERVISED, roRef)
                        val before = (transport.listThreads(roTarget) as? Outcome.Success)?.value?.size
                        val refused = transport.launchThread(roTarget, projectId, "Must be refused", "hello", "approval-required", "kira-ci-ro-1")
                        val after = (transport.listThreads(roTarget) as? Outcome.Success)?.value?.size
                        check(
                            "a launch T3 refuses is reported as a failure",
                            refused is Outcome.Failure && before == after,
                            "outcome=${refused.toString().take(200)}, threads before=$before after=$after",
                        )
                    }

                    // 5. A machine that answers with another environment ID is flagged, not trusted.
                    allowForPairing()
                    val impostor = machines.pairMachine("Wrong identity", mcpUrl, "env-not-this-one", supervised.first, supervised.second)
                    val impostorId = (impostor as? Outcome.Success)?.value?.id
                    val mismatch = impostorId?.let { machines.checkHealth(it) }
                    check("identity mismatch is detected", (mismatch as? Outcome.Success)?.value == T3ConnectionStatus.IDENTITY_MISMATCH, mismatch.toString())
                    val blockedWrite = impostorId?.let { machines.verifyIdentityForWrite(it) }
                    check("writes are refused on a mismatched machine", blockedWrite is Outcome.Failure, blockedWrite.toString().take(200))
                    impostorId?.let { machines.removeMachine(it) }

                    // 6. A wrong token is signed out, not connected.
                    allowForPairing()
                    val forged = machines.pairMachine("Forged token", mcpUrl, envInfo.environmentId, supervised.first, "not-a-real-token")
                    val forgedId = (forged as? Outcome.Success)?.value?.id
                    val forgedHealth = forgedId?.let { machines.checkHealth(it) }
                    check("an invalid token is signed out", (forgedHealth as? Outcome.Success)?.value == T3ConnectionStatus.SIGNED_OUT, forgedHealth.toString())
                    forgedId?.let { machines.removeMachine(it) }

                    // 7. Revocation on the T3 side signs Kira out.
                    if (spareCode.isNotEmpty()) {
                        val spare = pair(spareCode, "approval-required", "revocation")
                        if (spare != null) {
                            allowForPairing()
                            val spareId = (machines.pairMachine("To revoke", mcpUrl, envInfo.environmentId, spare.first, spare.second) as? Outcome.Success)?.value?.id
                            val revoke = browser.send(
                                HttpRequest.newBuilder(URI("$base/oauth/mcp/revoke"))
                                    .header("content-type", "application/x-www-form-urlencoded")
                                    .POST(HttpRequest.BodyPublishers.ofString("token=" + URLEncoder.encode(spare.second, Charsets.UTF_8)))
                                    .build(),
                                HttpResponse.BodyHandlers.ofString(),
                            )
                            val afterRevoke = spareId?.let { machines.checkHealth(it) }
                            check(
                                "a revoked grant is signed out",
                                revoke.statusCode() == 200 && (afterRevoke as? Outcome.Success)?.value == T3ConnectionStatus.SIGNED_OUT,
                                "revoke HTTP ${revoke.statusCode()}, status=$afterRevoke",
                            )
                        }
                    }

                    // 8. A pairing code works once.
                    val reused = pair(supervisedCode, "approval-required", "reused code")
                    report.append("| a used pairing code is refused | ${if (reused == null) "PASS" else "FAIL"} | second use ${if (reused == null) "was refused" else "issued a token"} |\n")
                    if (reused != null) failures += "a used pairing code issued a token"
                    // The refused attempt above logs its own FAIL rows for the steps it could not complete; drop them.
                    failures.removeAll { it.startsWith("reused code:") }
                }
            }
        } finally {
            store.close()
            dir.deleteRecursively()
            broker.close()
        }

        val text = report.toString().lines().filterNot { it.startsWith("| reused code: owner approves") || it.startsWith("| reused code: PKCE") }
            .joinToString("\n") + "\n${if (failures.isEmpty()) "All checks passed." else "${failures.size} check(s) failed."}\n"
        System.getenv("KIRA_T3_REPORT")?.let { File(it).writeText(text) }
        println(text)
        if (failures.isNotEmpty()) fail(failures.joinToString("\n"))
    }

    private suspend fun launchEffect(
        effects: EffectBroker,
        adapter: T3EffectAdapter,
        spaceId: SpaceId,
        machineId: String,
        projectId: String?,
        title: String,
        runtimeMode: String,
        providerInstanceId: String? = null,
        model: String? = null,
        deny: Boolean = false,
        message: String = "Reply with the word ready.",
    ): Pair<EffectState?, String?> = controlEffect(effects, adapter, spaceId, T3EffectAdapter.KIND_LAUNCH, "t3_launch_thread", "$machineId/new", deny) {
        put("machine_id", machineId)
        if (projectId != null) put("project_id", projectId)
        put("title", title)
        put("message", message)
        put("runtime_mode", runtimeMode)
        if (providerInstanceId != null && model != null) {
            put("provider_instance_id", providerInstanceId)
            put("model", model)
        }
    }

    /** Proposes a T3 effect, plays the user's choice on the approval sheet, and dispatches it through the broker. */
    private suspend fun controlEffect(
        effects: EffectBroker,
        adapter: T3EffectAdapter,
        spaceId: SpaceId,
        kind: String,
        tool: String,
        target: String,
        deny: Boolean = false,
        args: kotlinx.serialization.json.JsonObjectBuilder.() -> Unit,
    ): Pair<EffectState?, String?> {
        val request = EffectRequest(spaceId = spaceId, runId = null, kind = kind, tool = tool, target = target, args = buildJsonObject(args))
        val proposal = (effects.proposer.propose(request) as? Outcome.Success)?.value ?: return null to "propose failed"
        val id: EffectId = proposal.effect.id
        if (proposal is Proposal.NeedsApproval) {
            // The user taps Approve (or Deny) on the approval sheet.
            if (deny) {
                effects.approvalSheet.deny(id)
            } else {
                effects.approvalSheet.approve(id)
            }
        }
        var result: DispatchResult? = null
        val recording = EffectExecutor { effect -> adapter.execute(effect).also { result = it } }
        val dispatched = (effects.dispatch(id, recording) as? Outcome.Success)?.value ?: return null to "dispatch failed"
        val detail = when (val r = result) {
            is DispatchResult.Succeeded -> r.receipt
            is DispatchResult.Failed -> "failed: ${r.reason}"
            is DispatchResult.Unknown -> "unknown: ${r.reason}"
            null -> null
        }
        return dispatched.state to detail
    }

    private fun queryParams(raw: String?): Map<String, String> =
        raw.orEmpty().split('&').filter { it.isNotEmpty() }.associate {
            val k = it.substringBefore('=')
            val v = it.substringAfter('=', "")
            URLDecoder.decode(k, Charsets.UTF_8) to URLDecoder.decode(v, Charsets.UTF_8)
        }

    @Suppress("unused")
    private fun JsonObject.str(key: String): String? = (this[key] as? JsonPrimitive)?.contentOrNull
}

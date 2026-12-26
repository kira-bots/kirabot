package dev.kira.integrations.t3code

import dev.kira.core.model.KiraError
import dev.kira.core.model.Outcome
import dev.kira.security.net.DestinationPolicy
import dev.kira.security.net.EgressBroker
import dev.kira.security.net.EgressLogSink
import dev.kira.security.secrets.SecretRef
import dev.kira.security.secrets.SecretStore
import dev.kira.mcp.core.McpCallResult
import dev.kira.mcp.core.McpClientPort
import dev.kira.mcp.core.McpError
import dev.kira.mcp.core.McpOutcome
import dev.kira.mcp.core.McpServerEndpoint
import dev.kira.mcp.core.McpToolSpec
import dev.kira.domain.t3.T3MachineTarget
import dev.kira.domain.t3.T3ModeLimit
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Contract tests for T3McpTransport JSON-RPC shapes, T3-Mode-Limit, isError handling, and new tools (Issues #15, #26). */
class T3McpTransportTest {
    private val target = T3MachineTarget(
        machineId = "m1",
        endpointUrl = "https://mac.ts.net/mcp",
        expectedEnvironmentId = "env-1",
        modeLimit = T3ModeLimit.SUPERVISED,
        secretRef = SecretRef("t3/m1"),
    )

    @Test fun sendsModeLimitHeaderMapsIsErrorToFailureNeverInventsIdsAndSupportsWaitAndPendingRequests() = runTest {
        val seenCalls = mutableListOf<Triple<String, Map<String, String>, JsonObject>>()
        var failWithIsError = false
        var omitIds = false

        val fakeMcp = object : McpClientPort {
            override suspend fun initialize(server: McpServerEndpoint) = McpOutcome.Success(JsonObject(emptyMap()))
            override suspend fun listTools(server: McpServerEndpoint) = McpOutcome.Success(emptyList<McpToolSpec>())
            override suspend fun callTool(
                server: McpServerEndpoint,
                toolName: String,
                arguments: JsonObject,
            ): McpOutcome<McpCallResult> {
                seenCalls += Triple(toolName, server.extraHeaders, arguments)
                if (failWithIsError) {
                    return McpOutcome.Success(McpCallResult(text = "permission denied by T3", isError = true))
                }
                return when (toolName) {
                    "t3_environment_read" -> McpOutcome.Success(
                        McpCallResult("""{"environmentId":"env-1","label":"Mac","version":"0.2.0"}"""),
                    )
                    "t3_thread_launch" -> McpOutcome.Success(
                        McpCallResult(if (omitIds) """{"status":"ok"}""" else """{"threadId":"th-99"}"""),
                    )
                    "t3_thread_send" -> McpOutcome.Success(
                        McpCallResult(if (omitIds) """{"status":"ok"}""" else """{"runId":"run-55"}"""),
                    )
                    "t3_thread_interrupt" -> McpOutcome.Success(McpCallResult("""{"interrupted":true}"""))
                    "t3_thread_wait" -> McpOutcome.Success(McpCallResult("""{"runId":"run-55","status":"completed"}"""))
                    "t3_pending_request" -> McpOutcome.Success(
                        McpCallResult("""{"requests":[{"requestId":"req-1","kind":"question","summary":"Deploy now?"}]}"""),
                    )
                    else -> McpOutcome.Success(McpCallResult("{}"))
                }
            }

            override suspend fun callExtension(server: McpServerEndpoint, method: String, params: JsonObject): McpOutcome<JsonElement> =
                McpOutcome.Success(buildJsonObject { put("cursor", "c2"); put("truncated", false) })
        }

        val transport = T3McpTransport(fakeMcp)
        val env = assertIs<Outcome.Success<*>>(transport.readEnvironment(target))
        assertEquals("approval-required/default", seenCalls.last().second["T3-Mode-Limit"])
        // T3 parses `<runtimeMode>/<interactionMode>` and refuses anything else with 400 (#57).
        val t3RuntimeModes = setOf("approval-required", "auto-accept-edits", "auto", "full-access")
        val t3InteractionModes = setOf("default", "plan")
        for (limit in dev.kira.domain.t3.T3ModeLimit.entries) {
            val (runtime, interaction) = limit.headerValue.split('/').also { assertEquals(2, it.size, limit.name) }
            assertTrue(runtime in t3RuntimeModes && interaction in t3InteractionModes, "${limit.name}: ${limit.headerValue}")
        }
        assertTrue(env.value.toString().contains("env-1"))

        val launched = assertIs<Outcome.Success<dev.kira.domain.t3.T3ThreadDto>>(
            transport.launchThread(target, "p1", "Fix", "Go", "approval-required", "req-launch-1"),
        ).value
        assertEquals("th-99", launched.threadId)
        assertEquals("req-launch-1", seenCalls.last().third["clientRequestId"]?.jsonPrimitive?.content)

        val runId = assertIs<Outcome.Success<String>>(
            transport.sendMessage(target, "th-99", "Continue", "auto", "req-send-1"),
        ).value
        assertEquals("run-55", runId)

        val waited = assertIs<Outcome.Success<dev.kira.domain.t3.T3WaitResult>>(
            transport.waitThread(target, "th-99", "run-55"),
        ).value
        assertTrue(waited.completed)
        assertEquals("completed", waited.status)

        val pending = assertIs<Outcome.Success<List<dev.kira.domain.t3.T3PendingRequestDto>>>(
            transport.listPendingRequests(target, "th-99"),
        ).value
        assertEquals("req-1", pending.single().requestId)

        // isError=true MUST map to Outcome.Failure for launch, send, interrupt (Issue #26)
        failWithIsError = true
        assertIs<Outcome.Failure>(transport.launchThread(target, "p1", "Fix", "Go", "approval-required", "req-2"))
        assertIs<Outcome.Failure>(transport.sendMessage(target, "th-99", "Continue", "auto", "req-3"))
        assertIs<Outcome.Failure>(transport.interruptRun(target, "th-99", "run-55", stop = true, clientRequestId = "req-4"))

        // Missing threadId / runId MUST fail rather than inventing "unknown" or clientRequestId (Issue #26)
        failWithIsError = false
        omitIds = true
        val noTid = assertIs<Outcome.Failure>(transport.launchThread(target, "p1", "Fix", "Go", "approval-required", "req-5"))
        assertIs<KiraError.Unknown>(noTid.error)
        val noRid = assertIs<Outcome.Failure>(transport.sendMessage(target, "th-99", "Continue", "auto", "req-6"))
        assertIs<KiraError.Unknown>(noRid.error)
    }

    /** T3 0.1.13 serves `events/poll` only per request (MCP 2026-07-28), one event type per call (#59). */
    @Test fun pollsEachMilestoneTypeInThePerRequestFormAndKeepsACursorPerType() = runTest {
        data class Call(val method: String, val name: String?, val extensions: Set<String>, val params: JsonObject)
        val calls = mutableListOf<Call>()
        val fakeMcp = object : McpClientPort {
            override suspend fun initialize(server: McpServerEndpoint) = McpOutcome.Success(JsonObject(emptyMap()))
            override suspend fun listTools(server: McpServerEndpoint) = McpOutcome.Success(emptyList<McpToolSpec>())
            override suspend fun callTool(server: McpServerEndpoint, toolName: String, arguments: JsonObject) =
                McpOutcome.Success(McpCallResult("{}"))
            override suspend fun callExtension(server: McpServerEndpoint, method: String, params: JsonObject): McpOutcome<JsonElement> =
                error("the session form of events/poll is not served by T3")
            override suspend fun callStateless(
                server: McpServerEndpoint,
                method: String,
                params: JsonObject,
                name: String?,
                extensions: Set<String>,
            ): McpOutcome<JsonElement> {
                calls += Call(method, name, extensions, params)
                val events = when (name) {
                    "thread.run_settled" -> """[{"eventId":"evt_a","timestamp":"2026-11-30T10:00:02Z","data":{"id":"m1","type":"thread.run_settled","threadId":"th-1","runId":"run-1","outcome":"completed","occurredAt":"2026-11-30T10:00:02Z"}}]"""
                    "thread.needs_input" -> """[{"eventId":"evt_b","timestamp":"2026-11-30T10:00:01Z","data":{"id":"m2","type":"thread.needs_input","threadId":"th-1","requestId":"r1","kind":"approval"}},{"eventId":"evt_c","timestamp":"2026-11-30T10:00:03Z","data":{"id":"m3","type":"thread.needs_input","threadId":null,"requestId":"r2","kind":"user_input"}}]"""
                    else -> "[]"
                }
                return McpOutcome.Success(Json.parseToJsonElement("""{"cursor":"boot.$name","truncated":${name == "thread.input_resolved"},"hasMore":false,"events":$events}"""))
            }
        }
        val transport = T3McpTransport(fakeMcp)

        // A cursor from before #59 is not one Kira can read: start from now, as T3 does for a null cursor.
        val first = assertIs<Outcome.Success<dev.kira.domain.t3.T3PollResult>>(transport.pollEvents(target, "legacy-cursor")).value
        assertEquals(listOf("thread.run_settled", "thread.needs_input", "thread.input_resolved"), calls.map { it.name })
        calls.forEach { call ->
            assertEquals("events/poll", call.method)
            assertEquals(call.name, call.params["name"]?.jsonPrimitive?.content)
            assertEquals(JsonNull, call.params["cursor"])
            assertTrue("io.modelcontextprotocol/events" in call.extensions)
        }
        // Ordered by time, the threadless milestone dropped, kinds in the monitor's vocabulary.
        assertEquals(listOf("evt_b" to "needs_input", "evt_a" to "completed"), first.events.map { it.eventId to it.kind })
        assertEquals("Waiting for your approval", first.events.first().summary)
        assertTrue(first.events.all { it.threadId == "th-1" && it.at > 0L })
        assertTrue(first.truncated)

        // The next poll hands each type its own cursor back.
        calls.clear()
        transport.pollEvents(target, first.nextCursor)
        assertEquals(calls.map { "boot.${it.name}" }, calls.map { it.params["cursor"]?.jsonPrimitive?.content })
    }

    /** T3's refusal codes are definite failures; only `orchestration_error` and unparsed errors stay unknown (#60). */
    @Test fun classifiesT3RefusalCodes() = runTest {
        var body = ""
        val fakeMcp = object : McpClientPort {
            override suspend fun initialize(server: McpServerEndpoint) = McpOutcome.Success(JsonObject(emptyMap()))
            override suspend fun listTools(server: McpServerEndpoint) = McpOutcome.Success(emptyList<McpToolSpec>())
            override suspend fun callTool(server: McpServerEndpoint, toolName: String, arguments: JsonObject) =
                McpOutcome.Success(McpCallResult(text = body, isError = true))
            override suspend fun callExtension(server: McpServerEndpoint, method: String, params: JsonObject): McpOutcome<JsonElement> =
                McpOutcome.Success(JsonObject(emptyMap()))
        }
        val transport = T3McpTransport(fakeMcp)
        suspend fun errorFor(text: String): KiraError {
            body = text
            return assertIs<Outcome.Failure>(transport.launchThread(target, "p1", "T", "M", "approval-required", "req")).error
        }
        fun failure(code: String) = """{"_tag":"OrchestratorMcpFailure","code":"$code","message":"refused"}"""
        assertIs<KiraError.InvalidRequest>(errorFor(failure("invalid_request")))
        assertIs<KiraError.InvalidRequest>(errorFor(failure("model_unavailable")))
        assertIs<KiraError.Policy>(errorFor(failure("capability_denied")))
        assertIs<KiraError.Policy>(errorFor(failure("runtime_mode_escalation_denied")))
        assertIs<KiraError.ProviderUnavailable>(errorFor(failure("orchestration_error")))
        assertIs<KiraError.ProviderUnavailable>(errorFor("something broke"))
    }


    /**
     * A T3 project without a default model refuses every launch without `modelSelection` (#60). The models come from
     * `orchestrator_capabilities`, in T3 0.1.13's `OrchestratorMcpCapabilitiesResult` shape.
     */
    @Test fun listsTheMachinesModelsAndSendsTheChosenModelSelection() = runTest {
        val calls = mutableListOf<Pair<String, JsonObject>>()
        val fakeMcp = object : McpClientPort {
            override suspend fun initialize(server: McpServerEndpoint) = McpOutcome.Success(JsonObject(emptyMap()))
            override suspend fun listTools(server: McpServerEndpoint) = McpOutcome.Success(emptyList<McpToolSpec>())
            override suspend fun callTool(server: McpServerEndpoint, toolName: String, arguments: JsonObject): McpOutcome<McpCallResult> {
                calls += toolName to arguments
                return when (toolName) {
                    "orchestrator_capabilities" -> McpOutcome.Success(
                        McpCallResult(
                            """{"parentThreadId":null,"inheritedProviderInstanceId":null,"inheritedModel":null,""" +
                                """"runtimeMode":"approval-required","interactionMode":"default","providers":[""" +
                                """{"providerInstanceId":"codex","driverKind":"codex","displayName":"Codex","models":[{"id":"gpt-5.3-codex","label":"GPT-5.3 Codex"},{"id":"gpt-5-mini"}],"canRunChildTask":true,"canRunCrossProviderChildTask":false,"constraints":[]},""" +
                                """{"driverKind":"broken","displayName":"No id","models":[]},""" +
                                """{"providerInstanceId":"claude","driverKind":"claudeAgent","displayName":null,"models":[{"label":"no id"},{"id":"claude-sonnet-5-5"}],"canRunChildTask":true,"canRunCrossProviderChildTask":false,"constraints":[]}""" +
                                """],"features":{"appOwnedSubagents":false,"asyncPolling":true,"cancellation":true,"batchThreadCreation":false,"threadManagement":true,"incrementalThreadRead":true,"scheduledTasks":false,"maxBatchThreads":0}}""",
                        ),
                    )
                    "t3_thread_launch" -> McpOutcome.Success(McpCallResult("""{"threadId":"th-1","projectId":"p1"}"""))
                    else -> McpOutcome.Success(McpCallResult("{}"))
                }
            }
            override suspend fun callExtension(server: McpServerEndpoint, method: String, params: JsonObject): McpOutcome<JsonElement> =
                McpOutcome.Success(JsonObject(emptyMap()))
        }
        val transport = T3McpTransport(fakeMcp)

        val catalog = assertIs<Outcome.Success<dev.kira.domain.t3.T3ModelCatalog>>(transport.listModels(target)).value
        assertEquals("orchestrator_capabilities" to JsonObject(emptyMap()), calls.last())
        assertEquals(null, catalog.inheritedModel, "no default model on this machine")
        assertEquals(listOf("codex", "claude"), catalog.providers.map { it.providerInstanceId }, "a provider without an id is dropped")
        assertEquals(listOf("GPT-5.3 Codex", "gpt-5-mini"), catalog.providers[0].models.map { it.label }, "a missing label falls back to the id")
        assertEquals("claude", catalog.providers[1].displayName, "a null display name falls back to the instance id")
        assertEquals(listOf("claude-sonnet-5-5"), catalog.providers[1].models.map { it.id }, "a model without an id is dropped")

        transport.launchThread(target, "p1", "Fix", "Go", "approval-required", "req-m1", dev.kira.domain.t3.T3ModelSelection("codex", "gpt-5.3-codex"))
        val sent = calls.last().second["modelSelection"] as JsonObject
        assertEquals(mapOf("instanceId" to "codex", "model" to "gpt-5.3-codex"), sent.mapValues { it.value.jsonPrimitive.content })

        transport.launchThread(target, "p1", "Fix", "Go", "approval-required", "req-m2")
        assertEquals(null, calls.last().second["modelSelection"], "no selection leaves the project's default to T3")
    }

    /**
     * T3 0.1.13 nests the thread under `thread` and keeps run states in `recentRuns`. Reading the top level instead
     * made every thread look idle, lost the active run id an interrupt needs, and labelled the user's prompt as the
     * agent's reply (found by the live T3 agent run, 2026-12-01).
     */
    @Test fun readsT3ThreadReadResultsInT3013Shape() = runTest {
        val payload = """{"thread":{"threadId":"th-7","projectId":"p1","title":"Fix the build","createdBy":"user",""" +
            """"status":"running","latestRunId":"run-2","activeRunId":"run-2","providerInstanceId":"opencode","model":"opencode/big-pickle",""" +
            """"runCount":2,"itemCount":4,"pendingRequestCount":0,"archived":false,"settled":false},""" +
            """"recentRuns":[{"runId":"run-2","ordinal":2,"status":"running","providerInstanceId":"opencode","model":"opencode/big-pickle"},""" +
            """{"runId":"run-1","ordinal":1,"status":"interrupted","providerInstanceId":"opencode","model":"opencode/big-pickle"}],""" +
            """"items":[""" +
            """{"position":0,"itemId":"i0","runId":"run-1","createdBy":"user","type":"user_message","status":"completed","title":null,"text":"Say hello","textTruncated":false},""" +
            """{"position":1,"itemId":"i1","runId":"run-1","createdBy":"agent","type":"reasoning","status":"completed","title":null,"text":"Thinking about it","textTruncated":false},""" +
            """{"position":2,"itemId":"i2","runId":"run-1","createdBy":"agent","type":"command_execution","status":"completed","title":"ls","text":null,"textTruncated":false},""" +
            """{"position":3,"itemId":"i3","runId":"run-2","createdBy":"agent","type":"assistant_message","status":"completed","title":null,"text":"Hello","textTruncated":false}""" +
            """],"nextPosition":4,"hasMore":false}"""
        val fakeMcp = object : McpClientPort {
            override suspend fun initialize(server: McpServerEndpoint) = McpOutcome.Success(JsonObject(emptyMap()))
            override suspend fun listTools(server: McpServerEndpoint) = McpOutcome.Success(emptyList<McpToolSpec>())
            override suspend fun callTool(server: McpServerEndpoint, toolName: String, arguments: JsonObject): McpOutcome<McpCallResult> =
                McpOutcome.Success(McpCallResult(if (toolName == "t3_thread_read") payload else "{}"))
            override suspend fun callExtension(server: McpServerEndpoint, method: String, params: JsonObject): McpOutcome<JsonElement> =
                McpOutcome.Success(JsonObject(emptyMap()))
        }
        val thread = assertIs<Outcome.Success<dev.kira.domain.t3.T3ThreadDto>>(T3McpTransport(fakeMcp).readThread(target, "th-7")).value
        assertEquals("Fix the build", thread.title)
        assertEquals("p1", thread.projectId)
        assertEquals("running", thread.status, "the thread's status, not a default idle")
        assertEquals("run-2", thread.activeRunId)
        assertEquals("running", thread.runStatus, "the active run's status")
        assertEquals(mapOf("run-2" to "running", "run-1" to "interrupted"), thread.runStatuses)
        assertEquals(4L, thread.lastPosition)
        assertEquals(listOf("user", "reasoning", "command_execution", "assistant"), thread.items.map { it.role })
        assertEquals(listOf("Say hello", "Thinking about it", "ls", "Hello"), thread.items.map { it.text }, "a null text falls back to the title")
        assertEquals(listOf("Hello"), thread.items.filter { it.role == "assistant" }.map { it.text }, "only the agent's message is its reply")
    }

    @Test fun hydratesRequestIdsParsesIsoTimestampsAndFramesEffectRpcOverWs() = runTest {
        val fakeMcp = object : McpClientPort {
            override suspend fun initialize(server: McpServerEndpoint) = McpOutcome.Success(JsonObject(emptyMap()))
            override suspend fun listTools(server: McpServerEndpoint) = McpOutcome.Success(emptyList<McpToolSpec>())
            override suspend fun callTool(server: McpServerEndpoint, toolName: String, arguments: JsonObject): McpOutcome<McpCallResult> =
                when (toolName) {
                    "t3_pending_request" -> when (arguments["action"]?.jsonPrimitive?.content) {
                        "list" -> McpOutcome.Success(McpCallResult("""{"requestIds":["req-9"]}"""))
                        "read" -> McpOutcome.Success(
                            McpCallResult("""{"request":{"requestId":"req-9","kind":"user_input","questions":[{"question":"Run migrations?"}]}}"""),
                        )
                        else -> McpOutcome.Success(McpCallResult("{}"))
                    }
                    "t3_thread_read" -> McpOutcome.Success(
                        McpCallResult(
                            """{"thread":{"threadId":"th-iso","title":"ISO","status":"idle"},""" +
                                """"items":[{"position":0,"type":"assistant_message","text":"Done","createdAt":"2026-12-01T12:00:00Z"}],"nextPosition":1}""",
                        ),
                    )
                    else -> McpOutcome.Success(McpCallResult("{}"))
                }
            override suspend fun callExtension(server: McpServerEndpoint, method: String, params: JsonObject) =
                McpOutcome.Success(JsonObject(emptyMap()))
        }
        val transport = T3McpTransport(fakeMcp)
        val pending = assertIs<Outcome.Success<List<dev.kira.domain.t3.T3PendingRequestDto>>>(
            transport.listPendingRequests(target, "th-iso"),
        ).value
        assertEquals(1, pending.size)
        assertEquals("req-9", pending.single().requestId)
        assertEquals("Run migrations?", pending.single().summary)

        val thread = assertIs<Outcome.Success<dev.kira.domain.t3.T3ThreadDto>>(transport.readThread(target, "th-iso")).value
        assertTrue(thread.items.single().at > 0L, "ISO-8601 createdAt timestamp must parse to epoch millis")

        // Verify T3WsRpcBridge URL derivation + Effect RPC JSON framing + runtime approval extraction
        assertEquals("wss://mac.ts.net/ws", T3WsRpcBridge.wsUrlFor("https://mac.ts.net/mcp"))
        assertEquals("ws://127.0.0.1:3773/ws", T3WsRpcBridge.wsUrlFor("http://127.0.0.1:3773/mcp/"))
        val frame = T3WsRpcBridge.encodeRpcRequest("rpc-1", "orchestration.getFullThreadDiff", buildJsonObject { put("threadId", "th-1") })
        assertTrue("\"_tag\":\"Request\"" in frame && "\"tag\":\"orchestration.getFullThreadDiff\"" in frame)

        val okExit = assertIs<Outcome.Success<JsonElement>>(
            T3WsRpcBridge.parseRpcExit("rpc-1", """{"_tag":"Exit","requestId":"rpc-1","exit":{"_tag":"Success","value":{"diff":"+hello"}}}"""),
        )
        assertEquals("+hello", (okExit.value as JsonObject)["diff"]?.jsonPrimitive?.content)

        val projection = Json.parseToJsonElement(
            """{"thread":{"runtimeRequests":[{"requestId":"ap-1","kind":"approval_request","status":"pending","request":{"toolName":"bash","command":"rm -rf build"}},{"requestId":"ap-2","kind":"approval_request","status":"resolved","summary":"Done"}]}}""",
        ) as JsonObject
        val approvals = T3WsRpcBridge.parseRuntimeRequests("th-1", projection)
        assertEquals(1, approvals.size)
        assertEquals("ap-1", approvals.single().requestId)
        assertEquals("rm -rf build", approvals.single().summary)

        // Query strings, fragments, uppercase /MCP, and batched Effect-RPC array frames
        assertEquals("wss://mac.ts.net/ws", T3WsRpcBridge.wsUrlFor("https://mac.ts.net/mcp?foo=1#frag"))
        assertEquals("wss://mac.ts.net/ws", T3WsRpcBridge.wsUrlFor("https://mac.ts.net/MCP"))
        val batched = """[{"_tag":"Ping"},{"_tag":"Exit","requestId":"rpc-2","exit":{"_tag":"Success","value":{"ok":true}}}]"""
        val batchedExit = assertIs<Outcome.Success<JsonElement>>(T3WsRpcBridge.parseRpcExit("rpc-2", batched))
        assertEquals("true", (batchedExit.value as JsonObject)["ok"]?.jsonPrimitive?.content)
    }

    @Test fun malformedNonPrimitiveJsonFieldsDoNotThrowAndCommandIdsCarryRandomEntropy() = runTest {
        val fakeMcp = object : McpClientPort {
            override suspend fun initialize(server: McpServerEndpoint) = McpOutcome.Success(JsonObject(emptyMap()))
            override suspend fun listTools(server: McpServerEndpoint) = McpOutcome.Success(emptyList<McpToolSpec>())
            override suspend fun callTool(server: McpServerEndpoint, toolName: String, arguments: JsonObject): McpOutcome<McpCallResult> =
                when (toolName) {
                    "t3_environment_read" -> McpOutcome.Success(McpCallResult("""{"environmentId":{"nested":1}}"""))
                    "t3_thread_read" -> McpOutcome.Success(
                        McpCallResult(
                            """{"thread":{"threadId":"th-bad","title":["bad"],"status":{"x":1}},""" +
                                """"items":[{"position":0,"role":{"bad":true},"type":[],"text":"hi"}],"nextPosition":1}""",
                        ),
                    )
                    "t3_thread_launch" -> McpOutcome.Success(
                        McpCallResult(text = """{"_tag":{"bad":1},"code":[]}""", isError = true),
                    )
                    "t3_pending_request" -> McpOutcome.Success(
                        McpCallResult("""{"requests":[{"requestId":{"obj":1},"summary":"ignore me"}]}"""),
                    )
                    else -> McpOutcome.Success(McpCallResult("{}"))
                }
            override suspend fun callExtension(server: McpServerEndpoint, method: String, params: JsonObject) =
                McpOutcome.Success(JsonObject(emptyMap()))
        }
        val transport = T3McpTransport(fakeMcp)
        assertIs<KiraError.InvalidRequest>(assertIs<Outcome.Failure>(transport.readEnvironment(target)).error)
        val thread = assertIs<Outcome.Success<dev.kira.domain.t3.T3ThreadDto>>(transport.readThread(target, "th-bad")).value
        assertEquals("system", thread.items.single().role)
        assertIs<KiraError.ProviderUnavailable>(
            assertIs<Outcome.Failure>(transport.launchThread(target, "p1", "T", "M", "approval-required", "req")).error,
        )
        assertTrue(assertIs<Outcome.Success<List<*>>>(transport.listPendingRequests(target, "th-bad")).value.isEmpty())

        // Malformed WS RPC frames with non-primitive fields must not throw IllegalArgumentException.
        assertNull(T3WsRpcBridge.parseRpcExit("rpc-1", """{"_tag":{"bad":1},"requestId":[]}"""))
        val badProjection = Json.parseToJsonElement(
            """{"thread":{"runtimeRequests":[{"requestId":{"obj":1},"status":[]}]}}""",
        ) as JsonObject
        assertTrue(T3WsRpcBridge.parseRuntimeRequests("th-1", badProjection).isEmpty())

        // Two separate T3WsRpcBridge instances (simulating app restart) must generate distinct commandIds with random entropy.
        val emptySecrets = object : SecretStore {
            override suspend fun put(ref: SecretRef, value: ByteArray) {}
            override suspend fun get(ref: SecretRef): ByteArray? = null
            override suspend fun delete(ref: SecretRef) {}
            override suspend fun list(prefix: String): List<SecretRef> = emptyList()
        }
        val broker = EgressBroker(DestinationPolicy(), EgressLogSink { })
        try {
            val b1 = T3WsRpcBridge(broker, emptySecrets)
            val b2 = T3WsRpcBridge(broker, emptySecrets)
            val id1 = b1.nextCommandId()
            val id2 = b2.nextCommandId()
            assertNotEquals("kira-rt-1", id1)
            assertNotEquals(id1, id2)
            assertTrue(id1.startsWith("kira-rt-") && id1.endsWith("-1"), id1)
        } finally {
            broker.close()
        }
    }
}

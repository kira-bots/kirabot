package dev.kira.integrations.t3code

import dev.kira.core.model.KiraError
import dev.kira.core.model.Outcome
import dev.kira.core.secrets.SecretRef
import dev.kira.domain.mcp.McpCallResult
import dev.kira.domain.mcp.McpClientPort
import dev.kira.domain.mcp.McpServerEndpoint
import dev.kira.domain.mcp.McpToolSpec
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
            override suspend fun initialize(server: McpServerEndpoint) = Outcome.Success(JsonObject(emptyMap()))
            override suspend fun listTools(server: McpServerEndpoint) = Outcome.Success(emptyList<McpToolSpec>())
            override suspend fun callTool(
                server: McpServerEndpoint,
                toolName: String,
                arguments: JsonObject,
            ): Outcome<McpCallResult> {
                seenCalls += Triple(toolName, server.extraHeaders, arguments)
                if (failWithIsError) {
                    return Outcome.Success(McpCallResult(text = "permission denied by T3", isError = true))
                }
                return when (toolName) {
                    "t3_environment_read" -> Outcome.Success(
                        McpCallResult("""{"environmentId":"env-1","label":"Mac","version":"0.2.0"}"""),
                    )
                    "t3_thread_launch" -> Outcome.Success(
                        McpCallResult(if (omitIds) """{"status":"ok"}""" else """{"threadId":"th-99"}"""),
                    )
                    "t3_thread_send" -> Outcome.Success(
                        McpCallResult(if (omitIds) """{"status":"ok"}""" else """{"runId":"run-55"}"""),
                    )
                    "t3_thread_interrupt" -> Outcome.Success(McpCallResult("""{"interrupted":true}"""))
                    "t3_thread_wait" -> Outcome.Success(McpCallResult("""{"runId":"run-55","status":"completed"}"""))
                    "t3_pending_request" -> Outcome.Success(
                        McpCallResult("""{"requests":[{"requestId":"req-1","kind":"question","summary":"Deploy now?"}]}"""),
                    )
                    else -> Outcome.Success(McpCallResult("{}"))
                }
            }

            override suspend fun callExtension(server: McpServerEndpoint, method: String, params: JsonObject): Outcome<JsonElement> =
                Outcome.Success(buildJsonObject { put("cursor", "c2"); put("truncated", false) })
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
            override suspend fun initialize(server: McpServerEndpoint) = Outcome.Success(JsonObject(emptyMap()))
            override suspend fun listTools(server: McpServerEndpoint) = Outcome.Success(emptyList<McpToolSpec>())
            override suspend fun callTool(server: McpServerEndpoint, toolName: String, arguments: JsonObject) =
                Outcome.Success(McpCallResult("{}"))
            override suspend fun callExtension(server: McpServerEndpoint, method: String, params: JsonObject): Outcome<JsonElement> =
                error("the session form of events/poll is not served by T3")
            override suspend fun callStateless(
                server: McpServerEndpoint,
                method: String,
                params: JsonObject,
                name: String?,
                extensions: Set<String>,
            ): Outcome<JsonElement> {
                calls += Call(method, name, extensions, params)
                val events = when (name) {
                    "thread.run_settled" -> """[{"eventId":"evt_a","timestamp":"2026-11-30T10:00:02Z","data":{"id":"m1","type":"thread.run_settled","threadId":"th-1","runId":"run-1","outcome":"completed","occurredAt":"2026-11-30T10:00:02Z"}}]"""
                    "thread.needs_input" -> """[{"eventId":"evt_b","timestamp":"2026-11-30T10:00:01Z","data":{"id":"m2","type":"thread.needs_input","threadId":"th-1","requestId":"r1","kind":"approval"}},{"eventId":"evt_c","timestamp":"2026-11-30T10:00:03Z","data":{"id":"m3","type":"thread.needs_input","threadId":null,"requestId":"r2","kind":"user_input"}}]"""
                    else -> "[]"
                }
                return Outcome.Success(Json.parseToJsonElement("""{"cursor":"boot.$name","truncated":${name == "thread.input_resolved"},"hasMore":false,"events":$events}"""))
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
            override suspend fun initialize(server: McpServerEndpoint) = Outcome.Success(JsonObject(emptyMap()))
            override suspend fun listTools(server: McpServerEndpoint) = Outcome.Success(emptyList<McpToolSpec>())
            override suspend fun callTool(server: McpServerEndpoint, toolName: String, arguments: JsonObject) =
                Outcome.Success(McpCallResult(text = body, isError = true))
            override suspend fun callExtension(server: McpServerEndpoint, method: String, params: JsonObject): Outcome<JsonElement> =
                Outcome.Success(JsonObject(emptyMap()))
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
            override suspend fun initialize(server: McpServerEndpoint) = Outcome.Success(JsonObject(emptyMap()))
            override suspend fun listTools(server: McpServerEndpoint) = Outcome.Success(emptyList<McpToolSpec>())
            override suspend fun callTool(server: McpServerEndpoint, toolName: String, arguments: JsonObject): Outcome<McpCallResult> {
                calls += toolName to arguments
                return when (toolName) {
                    "orchestrator_capabilities" -> Outcome.Success(
                        McpCallResult(
                            """{"parentThreadId":null,"inheritedProviderInstanceId":null,"inheritedModel":null,""" +
                                """"runtimeMode":"approval-required","interactionMode":"default","providers":[""" +
                                """{"providerInstanceId":"codex","driverKind":"codex","displayName":"Codex","models":[{"id":"gpt-5.3-codex","label":"GPT-5.3 Codex"},{"id":"gpt-5-mini"}],"canRunChildTask":true,"canRunCrossProviderChildTask":false,"constraints":[]},""" +
                                """{"driverKind":"broken","displayName":"No id","models":[]},""" +
                                """{"providerInstanceId":"claude","driverKind":"claudeAgent","displayName":null,"models":[{"label":"no id"},{"id":"claude-sonnet-5-5"}],"canRunChildTask":true,"canRunCrossProviderChildTask":false,"constraints":[]}""" +
                                """],"features":{"appOwnedSubagents":false,"asyncPolling":true,"cancellation":true,"batchThreadCreation":false,"threadManagement":true,"incrementalThreadRead":true,"scheduledTasks":false,"maxBatchThreads":0}}""",
                        ),
                    )
                    "t3_thread_launch" -> Outcome.Success(McpCallResult("""{"threadId":"th-1","projectId":"p1"}"""))
                    else -> Outcome.Success(McpCallResult("{}"))
                }
            }
            override suspend fun callExtension(server: McpServerEndpoint, method: String, params: JsonObject): Outcome<JsonElement> =
                Outcome.Success(JsonObject(emptyMap()))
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
}

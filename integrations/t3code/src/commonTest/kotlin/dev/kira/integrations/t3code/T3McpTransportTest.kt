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
import kotlinx.serialization.json.JsonElement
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
}

package dev.kira.integrations.mcp

import dev.kira.core.model.KiraError
import dev.kira.core.model.Outcome
import dev.kira.security.secrets.SecretRef
import dev.kira.core.testing.InMemorySecretStore
import dev.kira.domain.mcp.McpAuthKind
import dev.kira.domain.mcp.McpServerEndpoint
import dev.kira.domain.mcp.McpStdioSpec
import dev.kira.domain.mcp.McpTransportKind
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertTrue

/**
 * A local MCP server started over stdio (X-02, AT-MCP-03, #99). The server is a small Python script speaking
 * newline-delimited JSON-RPC, run as a real child process with the scrubbed environment.
 */
class StdioMcpClientTest {
    private val serverScript = """
        import json, os, sys
        for line in sys.stdin:
            msg = json.loads(line)
            mid, method = msg.get("id"), msg.get("method")
            if mid is None:
                continue
            if method == "initialize":
                result = {"protocolVersion": "2025-06-18", "capabilities": {"tools": {}}, "serverInfo": {"name": "fixture", "version": "1"}}
            elif method == "tools/list":
                result = {"tools": [{"name": "echo", "description": "Echo text", "inputSchema": {"type": "object"}, "annotations": {"readOnlyHint": True}}]}
            elif method == "tools/call" and msg["params"]["name"] == "crash":
                sys.exit(3)
            elif method == "tools/call":
                args = msg["params"]["arguments"]
                text = "|".join([args.get("text", ""), os.environ.get("FIXTURE_TOKEN", "none"), os.environ.get("KIRA_PARENT_SECRET", "scrubbed")])
                result = {"content": [{"type": "text", "text": text}]}
            else:
                print(json.dumps({"jsonrpc": "2.0", "id": mid, "error": {"code": -32601, "message": "unknown method"}}), flush=True)
                continue
            print(json.dumps({"jsonrpc": "2.0", "id": mid, "result": result}), flush=True)
    """.trimIndent()

    @Test fun aLocalServerIsStartedListedCalledAndRestartedAfterItStops() = runBlocking<Unit> {
        val dir = Files.createTempDirectory("kira-mcp-stdio").toFile()
        val script = dir.resolve("server.py").apply { writeText(serverScript) }
        val secrets = InMemorySecretStore()
        val ref = SecretRef("mcp/fixture")
        secrets.put(ref, McpStdioSpec.encodeEnv(mapOf("FIXTURE_TOKEN" to "tok-123")))
        val server = McpServerEndpoint(
            serverId = "fixture",
            transport = McpTransportKind.STDIO,
            endpoint = McpStdioSpec("python3", listOf(script.absolutePath), dir.absolutePath, listOf("FIXTURE_TOKEN")).toJson(),
            authKind = McpAuthKind.NONE,
            secretRef = ref,
        )
        val client = StdioMcpClient(secrets, requestTimeoutMillis = 20_000)
        try {
            val init = assertIs<Outcome.Success<*>>(client.initialize(server))
            assertTrue(init.value.toString().contains("2025-06-18"))

            val tools = assertIs<Outcome.Success<List<dev.kira.domain.mcp.McpToolSpec>>>(client.listTools(server)).value
            assertEquals(listOf("echo"), tools.map { it.name })
            assertEquals(false, tools.single().isWriteLike)

            // The entered variable reaches the server (the scrubbing itself is StdioLauncherTest's job).
            val echoed = assertIs<Outcome.Success<dev.kira.domain.mcp.McpCallResult>>(
                client.callTool(server, "echo", buildJsonObject { put("text", "hi") }),
            ).value
            assertEquals("hi|tok-123|scrubbed", echoed.text)

            // An unknown method is a refusal from the server.
            assertIs<KiraError.InvalidRequest>(
                assertIs<Outcome.Failure>(client.callExtension(server, "resources/list", buildJsonObject {})).error,
            )

            // The server dies mid-call: the outcome is unknown (a network failure), never a definite failure.
            assertIs<KiraError.Network>(assertIs<Outcome.Failure>(client.callTool(server, "crash", buildJsonObject {})).error)

            // The next call starts the server again.
            val again = assertIs<Outcome.Success<dev.kira.domain.mcp.McpCallResult>>(
                client.callTool(server, "echo", buildJsonObject { put("text", "back") }),
            ).value
            assertEquals("back|tok-123|scrubbed", again.text)
        } finally {
            client.close()
            dir.deleteRecursively()
        }
    }

    @Test fun aServerThatCannotStartIsReportedNotHung() = runBlocking<Unit> {
        val dir = Files.createTempDirectory("kira-mcp-stdio-missing").toFile()
        val client = StdioMcpClient(InMemorySecretStore(), requestTimeoutMillis = 5_000)
        try {
            val server = McpServerEndpoint(
                serverId = "missing",
                transport = McpTransportKind.STDIO,
                endpoint = McpStdioSpec("kira-no-such-command-${System.nanoTime()}", emptyList(), dir.absolutePath).toJson(),
                authKind = McpAuthKind.NONE,
                secretRef = null,
            )
            assertIs<KiraError.InvalidRequest>(assertIs<Outcome.Failure>(client.initialize(server)).error)
        } finally {
            client.close()
            dir.deleteRecursively()
        }
    }

    @Test fun cancellingInitializeKillsChildProcessInsteadOfLeakingIt() = runBlocking<Unit> {
        val dir = Files.createTempDirectory("kira-mcp-stdio-cancel").toFile()
        val pidFile = dir.resolve("child.pid")
        val hangingScript = """
            import os, sys, time
            with open(${"\""}${pidFile.absolutePath.replace("\\", "\\\\")}${"\""}, "w") as f:
                f.write(str(os.getpid()))
            time.sleep(60)
        """.trimIndent()
        val script = dir.resolve("hang.py").apply { writeText(hangingScript) }
        val client = StdioMcpClient(InMemorySecretStore(), requestTimeoutMillis = 20_000)
        try {
            val server = McpServerEndpoint(
                serverId = "hanging",
                transport = McpTransportKind.STDIO,
                endpoint = McpStdioSpec("python3", listOf(script.absolutePath), dir.absolutePath).toJson(),
                authKind = McpAuthKind.NONE,
                secretRef = null,
            )
            val job = launch { client.initialize(server) }
            var pid: Long? = null
            repeat(50) {
                if (pidFile.exists()) {
                    pid = pidFile.readText().trim().toLongOrNull()
                    if (pid != null) return@repeat
                }
                delay(50)
            }
            val childPid = requireNotNull(pid) { "child process never wrote PID file" }
            job.cancelAndJoin()
            repeat(20) {
                if (!ProcessHandle.of(childPid).map { it.isAlive }.orElse(false)) return@repeat
                delay(50)
            }
            assertFalse(
                ProcessHandle.of(childPid).map { it.isAlive }.orElse(false),
                "Cancelling initialize() must terminate the spawned child process",
            )
        } finally {
            client.close()
            dir.deleteRecursively()
        }
    }
}

package dev.kira.testing.fixtures

import dev.kira.core.common.KiraClock
import dev.kira.core.database.JvmEncryptedDriverFactory
import dev.kira.core.database.KiraStoreOpener
import dev.kira.core.database.StoreKeyProvider
import dev.kira.core.database.StoreOpenResult
import dev.kira.core.model.ChatId
import dev.kira.core.model.EffectState
import dev.kira.core.model.Outcome
import dev.kira.core.model.RunId
import dev.kira.core.model.SpaceId
import dev.kira.security.net.DestinationPolicy
import dev.kira.security.net.EgressBroker
import dev.kira.security.net.EgressPurpose
import dev.kira.security.net.EgressResult
import dev.kira.security.net.InMemoryEgressLog
import dev.kira.core.testing.InMemorySecretStore
import dev.kira.mcp.core.McpAuthKind
import dev.kira.mcp.core.McpServerEndpoint
import dev.kira.domain.mcp.McpServerService
import dev.kira.domain.mcp.toKiraOutcome
import dev.kira.mcp.core.McpToolPolicyKind
import dev.kira.mcp.core.McpTransportKind
import dev.kira.mcp.core.SyncToolsReport
import dev.kira.domain.orchestrator.ToolContext
import dev.kira.domain.orchestrator.ToolOutcome
import dev.kira.domain.orchestrator.ToolRegistry
import dev.kira.domain.tools.effects.EffectBroker
import dev.kira.domain.tools.effects.Proposal
import dev.kira.domain.tools.effects.TaintSource
import dev.kira.domain.tools.effects.TaintTracker
import dev.kira.mcp.client.StreamableHttpMcpClient
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import java.io.File
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.fail

/**
 * Real-server MCP integration test (T-R1-MCP-01/02, AT-MCP-01/02/04).
 *
 * It drives Kira's own Streamable HTTP client, MCP service, tool registry and effect broker against the official
 * MCP reference server (`@modelcontextprotocol/server-everything`, Streamable HTTP) started on the CI runner. No
 * fake is involved: every call below is a real JSON-RPC exchange through the egress broker.
 *
 * It runs only when `KIRA_MCP_REFERENCE_URL` is set, which only the `mcp-reference` job in `integration.yml` does.
 * Elsewhere it returns at once and makes no network call. It writes a Markdown report to `KIRA_MCP_REPORT`.
 * `KIRA_MCP_IDLE_TIMEOUT_MS` is the server's session idle timeout; the test waits past it to exercise re-initialize.
 */
class McpReferenceServerTest {
    @Test fun kiraTalksToTheOfficialMcpReferenceServer() {
        val url = System.getenv("KIRA_MCP_REFERENCE_URL")?.trim().orEmpty()
        if (url.isEmpty()) return
        val idleTimeoutMs = System.getenv("KIRA_MCP_IDLE_TIMEOUT_MS")?.toLongOrNull() ?: 3_000L
        val report = StringBuilder("## MCP reference server (real protocol)\n\n- Endpoint: `$url`\n\n| Check | Result | Detail |\n| --- | --- | --- |\n")
        val failures = mutableListOf<String>()
        fun check(name: String, ok: Boolean, detail: String) {
            report.append("| $name | ${if (ok) "PASS" else "FAIL"} | ${detail.replace("|", "\\|").replace("\n", " ").take(240)} |\n")
            if (!ok) failures += "$name: $detail"
        }

        val dir = Files.createTempDirectory("kira-mcp-reference").toFile()
        val secrets = InMemorySecretStore()
        val store = runBlocking {
            (KiraStoreOpener(JvmEncryptedDriverFactory(dir), StoreKeyProvider(secrets), "0.1.0-mcp-it").open() as StoreOpenResult.Opened).store
        }
        val egressLog = InMemoryEgressLog()
        val policy = DestinationPolicy()
        val broker = EgressBroker(policy, egressLog)
        try {
            runBlocking {
                withTimeout(120_000) {
                    val client = StreamableHttpMcpClient(broker, secrets)
                    val svc = McpServerService(store, secrets, client, policy)
                    val effects = EffectBroker(store, KiraClock.System, TaintTracker(store))
                    val spaceId = SpaceId(store.spaces.list().first().id)
                    val chatId = ChatId(store.chats.create(spaceId.value, "MCP reference").id)
                    val runId = RunId(store.runs.start(chatId.value, "mcp-it").id)
                    val ctx = ToolContext(spaceId, chatId, runId, isTainted = false)

                    // 1. Add the server through the service (registers the egress destination) and discover tools.
                    val server = when (val added = svc.addServer("Everything", McpTransportKind.HTTP, url)) {
                        is Outcome.Failure -> fail("addServer failed: ${added.error}")
                        is Outcome.Success -> added.value
                    }
                    val sync = svc.syncTools(server.id)
                    val discovered = store.mcp.listTools(server.id).map { it.tool_name }
                    check(
                        "initialize + tools/list",
                        sync is Outcome.Success && discovered.containsAll(REQUIRED_TOOLS),
                        "discovered ${discovered.size}: ${discovered.sorted().joinToString()}" +
                            (if (sync is Outcome.Failure) " error=${sync.error}" else ""),
                    )
                    val writeLike = store.mcp.listTools(server.id).associate { it.tool_name to (it.write_like != 0L) }
                    check(
                        "write-like detection from annotations",
                        writeLike["echo"] == false && writeLike["gzip-file-as-resource"] == true && writeLike["toggle-simulated-logging"] == true,
                        "echo=${writeLike["echo"]}, gzip=${writeLike["gzip-file-as-resource"]}, toggle=${writeLike["toggle-simulated-logging"]}",
                    )
                    val resync = svc.syncTools(server.id)
                    check(
                        "digests stay pinned on an unchanged server",
                        resync is Outcome.Success && resync.value.changedTools.isEmpty(),
                        "changed=${(resync as? Outcome.Success<SyncToolsReport>)?.value?.changedTools}",
                    )

                    val registry = ToolRegistry()
                    svc.registerToolsInto(registry)
                    fun tool(name: String) = registry.get(McpServerService.kiraToolName(server.id, name))
                        ?: fail("tool $name was not registered")

                    // 2. Default policy is ask: nothing is sent without approval.
                    val before = egressLog.entries.value.size
                    val asked = tool("echo").invoke(ctx, buildJsonObject { put("message", "x") })
                    check(
                        "default policy asks before calling",
                        asked is ToolOutcome.ProposedEffect && egressLog.entries.value.size == before,
                        "outcome=${asked::class.simpleName}, requests sent=${egressLog.entries.value.size - before}",
                    )

                    // 3. Allowed read calls run against the real server and come back tainted.
                    svc.setToolPolicy(spaceId, server.id, "echo", McpToolPolicyKind.ALLOW)
                    val echo = tool("echo").invoke(ctx, buildJsonObject { put("message", "كيرا kira-ci ✓") })
                    check(
                        "echo (UTF-8 round trip, tainted)",
                        echo is ToolOutcome.Result && echo.displayText == "Echo: كيرا kira-ci ✓" && echo.tainted && echo.taintSource == TaintSource.MCP_TOOL,
                        describe(echo),
                    )
                    svc.setToolPolicy(spaceId, server.id, "get-sum", McpToolPolicyKind.ALLOW)
                    val sum = tool("get-sum").invoke(ctx, buildJsonObject { put("a", 2); put("b", 40) })
                    check("get-sum", sum is ToolOutcome.Result && "42" in sum.displayText, describe(sum))
                    svc.setToolPolicy(spaceId, server.id, "get-structured-content", McpToolPolicyKind.ALLOW)
                    val weather = tool("get-structured-content").invoke(ctx, buildJsonObject { put("location", "Chicago") })
                    check(
                        "structuredContent",
                        weather is ToolOutcome.Result && "temperature" in weather.displayText,
                        describe(weather),
                    )
                    svc.setToolPolicy(spaceId, server.id, "get-tiny-image", McpToolPolicyKind.ALLOW)
                    val image = tool("get-tiny-image").invoke(ctx, JsonObject(emptyMap()))
                    check(
                        "image content is summarized, not dumped",
                        image is ToolOutcome.Result && "[image content: image/png" in image.displayText,
                        describe(image),
                    )

                    // 4. Invalid arguments: the server rejects them and Kira reports a tool error.
                    val bad = tool("get-sum").invoke(ctx, buildJsonObject { put("a", "two"); put("b", 40) })
                    check("invalid arguments are a tool error", bad is ToolOutcome.Error, describe(bad))

                    // 5. Deny blocks the call locally.
                    svc.setToolPolicy(spaceId, server.id, "echo", McpToolPolicyKind.DENY)
                    val sentBeforeDeny = egressLog.entries.value.size
                    val denied = tool("echo").invoke(ctx, buildJsonObject { put("message", "x") })
                    check(
                        "deny blocks the call without sending",
                        denied is ToolOutcome.Error && denied.code == "policy_denied" && egressLog.entries.value.size == sentBeforeDeny,
                        describe(denied),
                    )

                    // 6. An allowed write goes through the effect broker and succeeds on the server.
                    svc.setToolPolicy(spaceId, server.id, "toggle-simulated-logging", McpToolPolicyKind.ALLOW)
                    val toggle = dispatchWrite(svc, effects, tool("toggle-simulated-logging").invoke(ctx, JsonObject(emptyMap())))
                    check("write through the effect broker succeeds", toggle == EffectState.SUCCEEDED, "effect state=$toggle")

                    // 7. A write the server refuses (isError) is recorded as failed, never as succeeded (#53).
                    svc.setToolPolicy(spaceId, server.id, "gzip-file-as-resource", McpToolPolicyKind.ALLOW)
                    val refused = dispatchWrite(
                        svc,
                        effects,
                        tool("gzip-file-as-resource").invoke(
                            ctx,
                            buildJsonObject {
                                put("name", "refused.gz")
                                put("data", "http://127.0.0.1:9/kira-must-not-fetch")
                            },
                        ),
                    )
                    check("a refused write is failed, not succeeded (#53)", refused == EffectState.FAILED, "effect state=$refused")
                    val health = store.mcp.getServer(server.id)!!
                    check(
                        "tool errors do not count as a server outage",
                        health.enabled == 1L && health.consecutive_failures == 0L,
                        "enabled=${health.enabled}, consecutive_failures=${health.consecutive_failures}",
                    )

                    // 8. Unknown tool: a protocol error, not a success.
                    val endpoint = McpServerEndpoint(server.id, McpTransportKind.HTTP, url, McpAuthKind.NONE, null)
                    val unknown = client.callTool(endpoint, "kira-no-such-tool", JsonObject(emptyMap())).toKiraOutcome()
                    check(
                        "unknown tool is refused",
                        unknown is Outcome.Failure || (unknown is Outcome.Success && unknown.value.isError),
                        unknown.toString(),
                    )

                    // 9. Session expiry: wait past the server's idle timeout; the next call re-initializes.
                    delay(idleTimeoutMs * 2 + 1_500)
                    svc.setToolPolicy(spaceId, server.id, "echo", McpToolPolicyKind.ALLOW)
                    val afterIdle = tool("echo").invoke(ctx, buildJsonObject { put("message", "after idle") })
                    check(
                        "call after the session expired re-initializes",
                        afterIdle is ToolOutcome.Result && afterIdle.displayText == "Echo: after idle",
                        describe(afterIdle),
                    )

                    // 10. Egress: everything went to the one registered destination, for the MCP purpose.
                    val entries = egressLog.entries.value
                    val origins = entries.map { it.origin }.toSet()
                    check(
                        "egress only to the registered server",
                        entries.isNotEmpty() && entries.all { it.purpose == EgressPurpose.MCP } && origins.size == 1 &&
                            entries.none { it.result == EgressResult.BLOCKED },
                        "requests=${entries.size}, origins=$origins, results=${entries.groupingBy { it.result }.eachCount()}",
                    )

                    // 11. A server Kira was never told about is refused by the egress broker.
                    val stray = client.initialize(
                        McpServerEndpoint("stray", McpTransportKind.HTTP, url.replace("127.0.0.1", "localhost"), McpAuthKind.NONE, null),
                    ).toKiraOutcome()
                    check("unregistered MCP origin is blocked by egress", stray is Outcome.Failure, stray.toString())
                }
            }
        } finally {
            store.close()
            dir.deleteRecursively()
            broker.close()
        }

        report.append("\n${if (failures.isEmpty()) "All checks passed." else "${failures.size} check(s) failed."}\n")
        System.getenv("KIRA_MCP_REPORT")?.let { File(it).writeText(report.toString()) }
        println(report)
        if (failures.isNotEmpty()) fail(failures.joinToString("\n"))
    }

    private suspend fun dispatchWrite(svc: McpServerService, effects: EffectBroker, outcome: ToolOutcome): EffectState? {
        val proposed = outcome as? ToolOutcome.ProposedEffect ?: return null
        val proposal = (effects.proposer.propose(proposed.request) as? Outcome.Success)?.value as? Proposal.PreApproved ?: return null
        return (effects.dispatch(proposal.effect.id, svc.effectExecutor()) as? Outcome.Success)?.value?.state
    }

    private fun describe(o: ToolOutcome): String = when (o) {
        is ToolOutcome.Result -> "Result: ${o.displayText.take(160)}"
        is ToolOutcome.Error -> "Error ${o.code}: ${o.message.take(160)}"
        else -> o::class.simpleName.orEmpty()
    }

    private companion object {
        val REQUIRED_TOOLS = listOf(
            "echo", "get-sum", "get-structured-content", "get-tiny-image", "gzip-file-as-resource", "toggle-simulated-logging",
        )
    }
}

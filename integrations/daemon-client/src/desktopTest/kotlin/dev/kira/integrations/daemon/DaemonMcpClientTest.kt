package dev.kira.integrations.daemon

import dev.kira.core.common.KiraClock
import dev.kira.core.database.JvmEncryptedDriverFactory
import dev.kira.core.database.KiraStoreOpener
import dev.kira.core.database.StoreKeyProvider
import dev.kira.core.database.StoreOpenResult
import dev.kira.core.model.ChatId
import dev.kira.core.model.Effect
import dev.kira.core.model.EffectState
import dev.kira.core.model.Outcome
import dev.kira.core.model.RunId
import dev.kira.core.model.SpaceId
import dev.kira.security.net.DestinationPolicy
import dev.kira.core.testing.InMemorySecretStore
import dev.kira.domain.mcp.DaemonMcpClient
import dev.kira.domain.mcp.McpServerService
import dev.kira.domain.mcp.McpStdioSpec
import dev.kira.domain.mcp.McpToolSpec
import dev.kira.domain.mcp.ToolDigest
import dev.kira.domain.orchestrator.ToolContext
import dev.kira.domain.orchestrator.ToolOutcome
import dev.kira.domain.orchestrator.ToolRegistry
import dev.kira.domain.tools.daemon.DaemonBridgePort
import dev.kira.domain.tools.daemon.DaemonEventRecord
import dev.kira.domain.tools.daemon.DaemonHostInfo
import dev.kira.domain.tools.daemon.DaemonOtaRequest
import dev.kira.domain.tools.effects.EffectBroker
import dev.kira.domain.tools.effects.Proposal
import dev.kira.domain.tools.effects.TaintTracker
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs

/**
 * Verifies that `DaemonMcpClient` lets `McpServerService` + `ToolDigest` + `EffectBroker` run unchanged
 * for `stdio` MCP servers hosted on `kira-daemon`, forwarding `expected_tool_digest` on execution.
 */
class DaemonMcpClientTest {
    @Test
    fun daemonHostedStdioMcpWorksThroughMcpServiceAndEffectBrokerWithDigestPinning() = runTest {
        val dir = Files.createTempDirectory("kira-daemon-mcp-test").toFile()
        val secrets = InMemorySecretStore()
        val opener = KiraStoreOpener(JvmEncryptedDriverFactory(dir), StoreKeyProvider(secrets), "0.1.0-test")
        val store = (opener.open() as StoreOpenResult.Opened).store
        try {
            val space = store.spaces.create("Work")
            store.daemons.upsert(
                id = "node_demo",
                label = "Home Server",
                endpointUrl = "https://home.ts.net:8443",
                spkiSha256 = "a".repeat(64),
                hostPubkeyHex = "b".repeat(64),
            )

            val toolSpec = McpToolSpec(
                name = "create_issue",
                description = "Creates a GitHub issue",
                inputSchema = buildJsonObject { put("type", "object") },
                annotations = buildJsonObject { put("readOnlyHint", false) },
            )
            val expectedDigest = ToolDigest.compute(toolSpec)
            var observedDigestOnDaemon: String? = null

            val fakeBridge = object : DaemonBridgePort {
                override val supported: Boolean = true
                override suspend fun health(daemonId: String) = Outcome.Success(
                    DaemonHostInfo(daemonId, "Home Server", "0.1.0", "linux-x86_64", "a".repeat(64), "b".repeat(64), "online"),
                )
                override suspend fun pollEvents(daemonId: String, afterSeq: Long, limit: Int) =
                    Outcome.Success(emptyList<DaemonEventRecord>())
                override suspend fun requestOtaUpdate(daemonId: String, request: DaemonOtaRequest) =
                    Outcome.Success("swapped")
                override suspend fun callRpc(daemonId: String, method: String, params: JsonObject): Outcome<JsonObject> {
                    assertEquals("node_demo", daemonId)
                    return when (method) {
                        "mcp.list_tools" -> Outcome.Success(
                            buildJsonObject {
                                put(
                                    "tools",
                                    JsonArray(
                                        listOf(
                                            buildJsonObject {
                                                put("name", toolSpec.name)
                                                put("description", toolSpec.description)
                                                put("inputSchema", toolSpec.inputSchema)
                                                put("annotations", toolSpec.annotations)
                                            },
                                        ),
                                    ),
                                )
                            },
                        )
                        "mcp.call_tool" -> {
                            observedDigestOnDaemon = params["expected_tool_digest"]?.jsonPrimitive?.content
                            Outcome.Success(buildJsonObject { put("text", "Created issue #42"); put("isError", false) })
                        }
                        else -> Outcome.Success(JsonObject(emptyMap()))
                    }
                }
            }

            val daemonMcpClient = DaemonMcpClient(fakeBridge, store)
            val mcpService = McpServerService(store, secrets, daemonMcpClient, DestinationPolicy())

            val added = assertIs<Outcome.Success<*>>(
                mcpService.addDaemonStdioServer(
                    daemonId = "node_demo",
                    label = "GitHub (Daemon)",
                    spec = McpStdioSpec("npx", listOf("-y", "@modelcontextprotocol/server-github"), "/srv/work"),
                ),
            )
            val serverId = (added.value as dev.kira.core.database.db.Mcp_server).id

            val sync = assertIs<Outcome.Success<*>>(mcpService.syncTools(serverId))
            assertEquals(1, (sync.value as dev.kira.domain.mcp.SyncToolsReport).discovered)

            val registry = ToolRegistry()
            mcpService.registerToolsInto(registry)
            val toolName = McpServerService.kiraToolName(serverId, "create_issue")
            val adapter = registry.get(toolName)!!

            // Write-like daemon-hosted MCP tool proposes an Effect through EffectBroker!
            val outcome = adapter.invoke(
                ToolContext(SpaceId(space.id), ChatId("c1"), RunId("r1"), isTainted = false),
                buildJsonObject { put("title", "Fix bug") },
            )
            val proposed = assertIs<ToolOutcome.ProposedEffect>(outcome)

            val broker = EffectBroker(store, KiraClock.System, TaintTracker(store))
            val proposalOutcome = assertIs<Outcome.Success<Proposal>>(broker.propose(proposed.request))
            val pending = assertIs<Proposal.NeedsApproval>(proposalOutcome.value)
            val approved = broker.approvalSheet.approve(pending.effect.id)
            assertIs<Outcome.Success<*>>(approved)

            val dispatched = assertIs<Outcome.Success<Effect>>(
                broker.dispatch(pending.effect.id, mcpService.effectExecutor()),
            )
            assertEquals(EffectState.SUCCEEDED, dispatched.value.state)
            assertEquals(expectedDigest, observedDigestOnDaemon)
        } finally {
            store.close()
            dir.deleteRecursively()
        }
    }
}

package dev.kira.domain.orchestrator

import dev.kira.core.common.KiraClock
import dev.kira.core.database.JvmEncryptedDriverFactory
import dev.kira.core.database.KiraStore
import dev.kira.core.database.KiraStoreOpener
import dev.kira.core.database.StoreKeyProvider
import dev.kira.core.database.StoreOpenResult
import dev.kira.core.model.ChatId
import dev.kira.core.model.KiraError
import dev.kira.core.model.Outcome
import dev.kira.core.model.RunId
import dev.kira.core.model.SpaceId
import dev.kira.core.net.DestinationPolicy
import dev.kira.core.net.EgressBroker
import dev.kira.core.net.InMemoryEgressLog
import dev.kira.core.testing.InMemorySecretStore
import java.nio.file.Files
import dev.kira.domain.tools.daemon.DaemonBridgePort
import dev.kira.domain.tools.daemon.DaemonEventRecord
import dev.kira.domain.tools.daemon.DaemonHostInfo
import dev.kira.domain.tools.daemon.DaemonOtaRequest
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertTrue

class ScriptToolsAndEfficiencyTest {

    private class FakeDaemonBridge : DaemonBridgePort {
        override val supported: Boolean = true
        val rpcLog = mutableListOf<Pair<String, JsonObject>>()

        override suspend fun health(daemonId: String): Outcome<DaemonHostInfo> =
            Outcome.Failure(KiraError.ProviderUnavailable("stub"))

        override suspend fun callRpc(daemonId: String, method: String, params: JsonObject): Outcome<JsonObject> {
            rpcLog += method to params
            return when (method) {
                "scripts.save" -> Outcome.Success(buildJsonObject { put("saved", true) })
                "scripts.run" -> Outcome.Success(buildJsonObject {
                    put("scriptId", params["script_id"]?.jsonPrimitive?.contentOrNull.orEmpty())
                    put("exitCode", 0)
                    put("stdout", "BTC=98420.50")
                    put("stderr", "")
                })
                "scripts.delete" -> Outcome.Success(buildJsonObject { put("deleted", true) })
                "routines.upsert" -> Outcome.Success(buildJsonObject { put("saved", true) })
                else -> Outcome.Success(JsonObject(emptyMap()))
            }
        }

        override suspend fun pollEvents(daemonId: String, afterSeq: Long, limit: Int): Outcome<List<DaemonEventRecord>> =
            Outcome.Success(emptyList())

        override suspend fun requestOtaUpdate(daemonId: String, request: DaemonOtaRequest): Outcome<String> =
            Outcome.Success("swapped")
    }

    private fun testCtx() = ToolContext(
        spaceId = SpaceId("default"),
        chatId = ChatId("chat_1"),
        runId = RunId("run_1"),
        isTainted = false,
    )

    private suspend fun openTestStore(): KiraStore {
        val dir = Files.createTempDirectory("kira-scripts-test").toFile().apply { deleteOnExit() }
        val opener = KiraStoreOpener(
            factory = JvmEncryptedDriverFactory(dir),
            keys = StoreKeyProvider(InMemorySecretStore()),
            appVersion = "test",
        )
        return (opener.open() as StoreOpenResult.Opened).store
    }

    @Test
    fun scriptSaveRunSelfHealDaemonScheduleAndCredentialBlock() = runTest {
        val store = openTestStore()
        val broker = EgressBroker(DestinationPolicy(), InMemoryEgressLog())
        val daemonBridge = FakeDaemonBridge()
        store.daemons.upsert(
            id = "node_qa01",
            label = "qa-vps",
            endpointUrl = "https://qa.example.com:8443",
            spkiSha256 = "a".repeat(64),
            hostPubkeyHex = "b".repeat(64),
            status = "online",
            version = "0.1.0",
            osArch = "linux-x86_64",
            lastSeenAt = 1_700_000_000_000L,
            enabled = true,
        )
        val registry = ToolRegistry()
        val scriptService = ScriptToolService(
            store = store,
            broker = broker,
            daemonBridge = daemonBridge,
            toolLookup = { registry.get(it) },
            clock = KiraClock { 1_700_000_000_000L },
        )
        registerScriptTools(registry, scriptService)
        registerDaemonWorkspaceTools(registry, store, daemonBridge, KiraClock { 1_700_000_000_000L })

        // 0 scripts -> zero prompt tokens added!
        assertEquals("", scriptService.buildSavedScriptsPromptBlock())

        // 1. CredentialFilter rejects hardcoded API keys inside script source/steps.
        val secretReject = registry.get("kira_script_save")!!.invoke(
            testCtx(),
            buildJsonObject {
                put("id", "bad_secret")
                put("name", "Bad Secret")
                put("description", "tries to store key")
                put("target", "daemon")
                put("source", "export OPENAI_API_KEY=sk-proj-1234567890abcdefghijklmnopqrstuvwxyz1234567890")
            },
        )
        assertIs<ToolOutcome.Error>(secretReject)

        // 2. Save a local deterministic pipeline with interpolation + JSON extraction + assertion + format.
        val saveLocal = registry.get("kira_script_save")!!.invoke(
            testCtx(),
            buildJsonObject {
                put("id", "quote_formatter")
                put("name", "Quote Formatter")
                put("description", "Parses JSON ticker payload and formats summary")
                put("target", "local")
                put("steps", buildJsonArray {
                    add(buildJsonObject {
                        put("kind", "format")
                        put("template", """{"data":{"symbol":"{{symbol}}","amount":"98500"}}""")
                    })
                    add(buildJsonObject {
                        put("kind", "extract")
                        put("path", "data.amount")
                        put("save_as", "price")
                    })
                    add(buildJsonObject {
                        put("kind", "assert")
                        put("equals", "99999")
                    })
                    add(buildJsonObject {
                        put("kind", "format")
                        put("template", "{{symbol}} is \${{price}}")
                    })
                })
            },
        )
        assertIs<ToolOutcome.Result>(saveLocal)
        assertTrue(scriptService.buildSavedScriptsPromptBlock().contains("quote_formatter [local]"))

        // 3. First run hits assertion failure -> returns structured diagnostic context for self-healing!
        val firstRun = registry.get("kira_script_run")!!.invoke(
            testCtx(),
            buildJsonObject {
                put("id", "quote_formatter")
                put("args", buildJsonObject { put("symbol", "BTC") })
            },
        )
        assertIs<ToolOutcome.Result>(firstRun)
        assertFalse(firstRun.data["ok"]!!.jsonPrimitive.boolean)
        assertEquals(2, firstRun.data["failed_step"]!!.jsonPrimitive.int)
        assertTrue(firstRun.data["hint"]!!.jsonPrimitive.content.contains("kira_script_update"))

        // 4. Self-heal via kira_script_update, then re-run -> succeeds in 1 step!
        val updated = registry.get("kira_script_update")!!.invoke(
            testCtx(),
            buildJsonObject {
                put("id", "quote_formatter")
                put("steps", buildJsonArray {
                    add(buildJsonObject {
                        put("kind", "format")
                        put("template", """{"data":{"symbol":"{{symbol}}","amount":"98500"}}""")
                    })
                    add(buildJsonObject {
                        put("kind", "extract")
                        put("path", "data.amount")
                        put("save_as", "price")
                    })
                    add(buildJsonObject {
                        put("kind", "assert")
                        put("not_empty", true)
                    })
                    add(buildJsonObject {
                        put("kind", "format")
                        put("template", "{{symbol}} is \${{price}}")
                    })
                })
            },
        )
        assertIs<ToolOutcome.Result>(updated)
        val healedRun = registry.get("kira_script_run")!!.invoke(
            testCtx(),
            buildJsonObject {
                put("id", "quote_formatter")
                put("args", buildJsonObject { put("symbol", "BTC") })
            },
        )
        assertIs<ToolOutcome.Result>(healedRun)
        assertTrue(healedRun.data["ok"]!!.jsonPrimitive.boolean)
        assertEquals("BTC is \$98500", healedRun.data["output"]!!.jsonPrimitive.content)

        // 5. Save daemon script -> syncs via scripts.save -> attach directly to daemon_schedule_create!
        val saveDaemon = registry.get("kira_script_save")!!.invoke(
            testCtx(),
            buildJsonObject {
                put("id", "btc_daemon_check")
                put("name", "BTC Daemon Check")
                put("description", "Fetches BTC spot price on daemon")
                put("target", "daemon")
                put("runtime", "sh")
                put("source", "echo BTC=98420.50")
            },
        )
        assertIs<ToolOutcome.Result>(saveDaemon)
        assertTrue(daemonBridge.rpcLog.any { it.first == "scripts.save" })

        // Untrusted daemon script proposes HITL approval; once marked trusted, executes in 1 call.
        val proposed = registry.get("kira_script_run")!!.invoke(
            testCtx(),
            buildJsonObject { put("id", "btc_daemon_check") },
        )
        assertIs<ToolOutcome.ProposedEffect>(proposed)

        assertTrue(scriptService.setAutoRunTrusted("btc_daemon_check", true))
        val daemonRun = registry.get("kira_script_run")!!.invoke(
            testCtx(),
            buildJsonObject { put("id", "btc_daemon_check") },
        )
        assertIs<ToolOutcome.Result>(daemonRun)
        assertEquals("BTC=98420.50", daemonRun.data["output"]!!.jsonPrimitive.content)

        // Schedule the saved daemon script via daemon_schedule_create (`script_id`).
        val schedRes = registry.get("daemon_schedule_create")!!.invoke(
            testCtx(),
            buildJsonObject {
                put("name", "BTC Check in 3m")
                put("delay_minutes", 3)
                put("script_id", "btc_daemon_check")
                put("message", "BTC Spot: {{prev}}")
            },
        )
        assertIs<ToolOutcome.Result>(schedRes)
        val upsertParams = daemonBridge.rpcLog.last { it.first == "routines.upsert" }.second
        val steps = upsertParams["steps"]!!.jsonArray
        assertEquals("script", steps[0].jsonObject["kind"]!!.jsonPrimitive.content)
        assertEquals("btc_daemon_check", steps[0].jsonObject["script_id"]!!.jsonPrimitive.content)
    }

    @Test
    fun toolBatchParallelAndSequenceWithJsonProjectionAndDomainHints() = runTest {
        val store = openTestStore()
        val registry = ToolRegistry()
        val hints = DomainHintService(store, KiraClock { 1_700_000_000_000L })

        registry.register(object : KiraTool {
            override val name = "echo_big"
            override val description = "Returns nested JSON payload"
            override val effectClass = EffectClass.READ
            override val scope = ToolScope.BASE
            override val inputSchema = JsonObject(emptyMap())
            override suspend fun invoke(ctx: ToolContext, args: JsonObject): ToolOutcome = ToolOutcome.Result(
                data = buildJsonObject {
                    put("meta", buildJsonObject { put("noise", "x".repeat(500)) })
                    put("items", buildJsonArray {
                        add(buildJsonObject { put("id", "1"); put("title", "Alpha"); put("extra", "ignore") })
                        add(buildJsonObject { put("id", "2"); put("title", "Beta"); put("extra", "ignore") })
                    })
                },
                displayText = "ok",
            )
        })
        registerAgentEfficiencyTools(registry, { registry.get(it) }, hints)

        // Save and get domain hint in 1 sequence batch!
        val seq = registry.get("tool_batch")!!.invoke(
            testCtx(),
            buildJsonObject {
                put("mode", "sequence")
                put("calls", buildJsonArray {
                    add(buildJsonObject {
                        put("tool", "domain_hint_save")
                        put("args", buildJsonObject {
                            put("domain", "https://www.x.com/home")
                            put("note", "DM button selector: [data-testid=AppTabBar_DirectMessage_Link]")
                        })
                    })
                    add(buildJsonObject {
                        put("tool", "domain_hint_get")
                        put("args", buildJsonObject { put("domain", "x.com") })
                    })
                })
            },
        )
        assertIs<ToolOutcome.Result>(seq)
        assertEquals(2, seq.data["succeeded"]!!.jsonPrimitive.int)
        val hintNote = seq.data["results"]!!.jsonArray[1].jsonObject["result"]!!.jsonObject["note"]!!.jsonPrimitive.content
        assertTrue(hintNote.contains("AppTabBar_DirectMessage_Link"))

        // Parallel batch with JQ-style path + pick_fields projection trims noise cleanly!
        val par = registry.get("tool_batch")!!.invoke(
            testCtx(),
            buildJsonObject {
                put("mode", "parallel")
                put("calls", buildJsonArray {
                    add(buildJsonObject {
                        put("tool", "echo_big")
                        put("args", JsonObject(emptyMap()))
                        put("path", "items")
                        put("pick_fields", JsonArray(listOf(JsonPrimitive("title"))))
                    })
                    add(buildJsonObject {
                        put("tool", "domain_hint_save") // write tool must be rejected in parallel mode
                        put("args", buildJsonObject { put("domain", "a.com"); put("note", "x") })
                    })
                })
            },
        )
        assertIs<ToolOutcome.Result>(par)
        val results = par.data["results"]!!.jsonArray
        assertTrue(results[0].jsonObject["ok"]!!.jsonPrimitive.boolean)
        val projectedItems = results[0].jsonObject["result"]!!.jsonArray
        assertEquals(2, projectedItems.size)
        assertEquals("Alpha", projectedItems[0].jsonObject["title"]!!.jsonPrimitive.content)
        assertFalse("extra" in projectedItems[0].jsonObject)
        assertFalse(results[1].jsonObject["ok"]!!.jsonPrimitive.boolean)
    }
}

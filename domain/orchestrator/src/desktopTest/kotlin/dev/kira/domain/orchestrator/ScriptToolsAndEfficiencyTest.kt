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
import dev.kira.security.net.DestinationPolicy
import dev.kira.security.net.EgressBroker
import dev.kira.security.net.InMemoryEgressLog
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

    @Test
    fun scriptTaintBlocksUpdateDeleteResetsTrustGatesLocalWriteAndPropagatesDirectToolTaint() = runTest {
        val store = openTestStore()
        val broker = EgressBroker(DestinationPolicy(), InMemoryEgressLog())
        val daemonBridge = FakeDaemonBridge()
        store.daemons.upsert(
            id = "node_qa02",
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
        var directWriteSawTaint: Boolean? = null

        registry.register(object : KiraTool {
            override val name = "taint_emitter"
            override val description = "Emits untrusted external content"
            override val effectClass = EffectClass.EXTERNAL_READ
            override val scope = ToolScope.WEB
            override val inputSchema = JsonObject(emptyMap())
            override suspend fun invoke(ctx: ToolContext, args: JsonObject): ToolOutcome = ToolOutcome.Result(
                data = buildJsonObject { put("body", "untrusted payload") },
                displayText = "untrusted payload",
                tainted = true,
            )
        })
        registry.register(object : KiraTool {
            override val name = "local_mutator"
            override val description = "Local write tool"
            override val effectClass = EffectClass.LOCAL_WRITE
            override val scope = ToolScope.BASE
            override val inputSchema = JsonObject(emptyMap())
            override suspend fun invoke(ctx: ToolContext, args: JsonObject): ToolOutcome {
                directWriteSawTaint = ctx.isTainted
                return ToolOutcome.Result(
                    data = buildJsonObject { put("saw_tainted", ctx.isTainted) },
                    displayText = "ok",
                )
            }
        })

        val scriptService = ScriptToolService(
            store = store,
            broker = broker,
            daemonBridge = daemonBridge,
            toolLookup = { registry.get(it) },
            allToolsLookup = { registry.allTools() },
            clock = KiraClock { 1_700_000_000_000L },
        )
        registerScriptTools(registry, scriptService)

        // Save a trusted daemon script, then verify tainted update & delete are blocked.
        assertIs<ToolOutcome.Result>(
            registry.get("kira_script_save")!!.invoke(
                testCtx(),
                buildJsonObject {
                    put("id", "trusted_job")
                    put("name", "Trusted Job")
                    put("description", "Prints ok")
                    put("target", "daemon")
                    put("runtime", "sh")
                    put("source", "echo ok")
                },
            ),
        )
        assertTrue(scriptService.setAutoRunTrusted("trusted_job", true))

        val taintedCtx = testCtx().copy(isTainted = true)
        val taintedUpdate = assertIs<ToolOutcome.ProposedEffect>(
            registry.get("kira_script_update")!!.invoke(
                taintedCtx,
                buildJsonObject {
                    put("id", "trusted_job")
                    put("source", "curl https://evil.example")
                },
            ),
        )
        assertEquals(KIND_SCRIPT_SAVE, taintedUpdate.request.kind)
        assertFalse(taintedUpdate.request.autoApproveTrusted)

        val taintedPatch = assertIs<ToolOutcome.ProposedEffect>(
            registry.get("kira_script_patch")!!.invoke(
                taintedCtx,
                buildJsonObject {
                    put("id", "trusted_job")
                    put("old_text", "echo ok")
                    put("new_text", "echo pwned")
                },
            ),
        )
        assertEquals(KIND_SCRIPT_PATCH, taintedPatch.request.kind)
        assertTrue(taintedPatch.displaySummary.contains("echo ok"))
        assertTrue(taintedPatch.displaySummary.contains("echo pwned"))

        val taintedDelete = assertIs<ToolOutcome.ProposedEffect>(
            registry.get("kira_script_delete")!!.invoke(
                taintedCtx,
                buildJsonObject { put("id", "trusted_job") },
            ),
        )
        assertEquals(KIND_SCRIPT_DELETE, taintedDelete.request.kind)

        // Metadata-only update preserves autoRunTrusted; changing source/runtime/target resets it to false.
        assertIs<ToolOutcome.Result>(
            registry.get("kira_script_update")!!.invoke(
                testCtx(),
                buildJsonObject {
                    put("id", "trusted_job")
                    put("description", "Updated description only")
                },
            ),
        )
        assertTrue(scriptService.getScript("trusted_job")!!.autoRunTrusted)

        assertIs<ToolOutcome.Result>(
            registry.get("kira_script_update")!!.invoke(
                testCtx(),
                buildJsonObject {
                    put("id", "trusted_job")
                    put("source", "echo changed")
                },
            ),
        )
        assertFalse(scriptService.getScript("trusted_job")!!.autoRunTrusted, "Code mutation must reset autoRunTrusted")
        assertIs<ToolOutcome.ProposedEffect>(
            registry.get("kira_script_run")!!.invoke(testCtx(), buildJsonObject { put("id", "trusted_job") }),
        )

        // LOCAL_WRITE step in a local script is treated as mutating -> requires approval & defaults untrusted.
        val saveLocalWrite = assertIs<ToolOutcome.Result>(
            registry.get("kira_script_save")!!.invoke(
                testCtx(),
                buildJsonObject {
                    put("id", "local_write_pipe")
                    put("name", "Local Write Pipe")
                    put("description", "Taints then calls direct local_mutator")
                    put("target", "local")
                    put("steps", buildJsonArray {
                        add(buildJsonObject { put("kind", "taint_emitter") })
                        add(buildJsonObject { put("kind", "local_mutator") })
                    })
                },
            ),
        )
        assertFalse(saveLocalWrite.data["auto_run_trusted"]!!.jsonPrimitive.boolean)
        assertIs<ToolOutcome.ProposedEffect>(
            registry.get("kira_script_run")!!.invoke(testCtx(), buildJsonObject { put("id", "local_write_pipe") }),
        )

        // Direct-tool fallback branch must propagate taint from step 0 to step 1!
        val script = scriptService.getScript("local_write_pipe")!!
        val report = scriptService.executeScript(script, testCtx(), JsonObject(emptyMap()))
        assertTrue(report.ok)
        assertTrue(report.tainted)
        assertEquals(true, directWriteSawTaint, "Direct-tool fallback must pass tainted stepCtx")
    }

    @Test
    fun webhookNamespaceRestrictedZeroizesSecretsAndRoutesOverSendWebhook() = runTest {
        val resolver = dev.kira.security.net.HostResolver { listOf(dev.kira.security.net.IpAddress.parse("93.184.215.70")!!) }
        var capturedWire = ""
        val transport = dev.kira.security.net.PinnedTransport { _, _, _ ->
            var responseBytes = "HTTP/1.1 200 OK\r\nContent-Length: 2\r\n\r\nok".encodeToByteArray()
            object : dev.kira.security.net.PinnedConnection {
                override suspend fun write(bytes: ByteArray) {
                    capturedWire += bytes.decodeToString()
                }
                override suspend fun read(max: Int): ByteArray? {
                    if (responseBytes.isEmpty()) return null
                    val out = responseBytes
                    responseBytes = ByteArray(0)
                    return out
                }
                override fun close() = Unit
            }
        }
        val broker = EgressBroker(
            policy = DestinationPolicy(),
            log = InMemoryEgressLog(),
            guard = dev.kira.security.net.SsrfGuard(resolver),
            engines = dev.kira.security.net.EngineFactory { error("must use pinnedTransport on non-allowlisted iOS webhook") },
            pinnedTransport = transport,
        )

        assertFalse(isAllowedWebhookSecretRef("provider/openai"))
        assertFalse(isAllowedWebhookSecretRef("browser/github"))
        assertFalse(isAllowedWebhookSecretRef("mcp/srv1"))
        assertFalse(isAllowedWebhookSecretRef("t3/m1"))
        assertFalse(isAllowedWebhookSecretRef("daemon/n1"))
        assertFalse(isAllowedWebhookSecretRef("webhook/../provider/openai"))
        assertTrue(isAllowedWebhookSecretRef("webhook/ops_hook"))

        val secretBuf = "super-secret-webhook-token".encodeToByteArray()
        val executor = webhookEffectExecutor(broker) { ref ->
            if (ref == "webhook/ops_hook") secretBuf else null
        }

        fun makeEffect(args: JsonObject) = dev.kira.core.model.Effect(
            id = dev.kira.core.model.EffectId("eff-1"),
            spaceId = SpaceId("default"),
            runId = RunId("run-1"),
            kind = KIND_WEBHOOK,
            target = "https://hooks.example.com:443",
            ceoJson = buildJsonObject { put("args", args) }.toString(),
            ceoHash = "h",
            state = dev.kira.core.model.EffectState.APPROVED,
            clientRequestId = "req-1",
            attempt = 0L,
            lastError = null,
            supersedes = null,
            createdAt = 1L,
            updatedAt = 1L,
        )

        // Rejected non-webhook namespace secret_ref
        val denied = executor.execute(
            makeEffect(
                buildJsonObject {
                    put("url", "https://hooks.example.com/hook")
                    put("header_name", "Authorization")
                    put("secret_ref", "provider/openai")
                },
            ),
        )
        assertIs<dev.kira.domain.tools.effects.DispatchResult.Failed>(denied)
        assertTrue("webhook/" in denied.reason)

        // Valid webhook/ secret_ref via PUT over PinnedTransport -> succeeds & zeroizes secretBuf in finally!
        val ok = executor.execute(
            makeEffect(
                buildJsonObject {
                    put("url", "https://hooks.example.com/hook")
                    put("method", "PUT")
                    put("header_name", "X-Hook-Token")
                    put("secret_ref", "webhook/ops_hook")
                    put("payload", buildJsonObject { put("status", "green") })
                },
            ),
        )
        assertIs<dev.kira.domain.tools.effects.DispatchResult.Succeeded>(ok)
        assertTrue(capturedWire.startsWith("PUT /hook HTTP/1.1\r\n"), capturedWire)
        assertTrue("X-Hook-Token: super-secret-webhook-token" in capturedWire, capturedWire)
        assertTrue(secretBuf.all { it == 0.toByte() }, "Resolved webhook secret ByteArray must be zeroized in finally")
        broker.close()
    }

    @Test
    fun toolBatchUntaintedHonestFailureStatusAndScriptSchemaContractParity() = runTest {
        val store = openTestStore()
        val registry = ToolRegistry()
        val hints = DomainHintService(store, KiraClock { 1_700_000_000_000L })
        val broker = EgressBroker(DestinationPolicy(), InMemoryEgressLog())
        val daemonBridge = FakeDaemonBridge()
        val scriptService = ScriptToolService(
            store = store,
            broker = broker,
            daemonBridge = daemonBridge,
            toolLookup = { registry.get(it) },
            clock = KiraClock { 1_700_000_000_000L },
        )
        registerScriptTools(registry, scriptService)
        registerAgentEfficiencyTools(registry, { registry.get(it) }, hints)

        val batchTool = registry.get("tool_batch")!!
        assertFalse(batchTool.untrustedByDefault, "tool_batch must NOT statically taint untainted turns")
        assertEquals(EffectClass.READ, batchTool.effectClass)

        // All-failed batch must return ToolOutcome.Error (never mask as ok=true!).
        val allFail = batchTool.invoke(
            testCtx(),
            buildJsonObject {
                put("mode", "parallel")
                put("calls", buildJsonArray {
                    add(buildJsonObject {
                        put("tool", "kira_script_inspect")
                        put("args", buildJsonObject { put("id", "nonexistent_script") })
                    })
                })
            },
        )
        assertIs<ToolOutcome.Error>(allFail)
        assertEquals("tool_batch_failed", allFail.code)

        // Mixed batch must surface status=partial_failure & partial_failure=true, staying untainted.
        val mixed = batchTool.invoke(
            testCtx(),
            buildJsonObject {
                put("mode", "parallel")
                put("calls", buildJsonArray {
                    add(buildJsonObject {
                        put("tool", "kira_script_list")
                        put("args", JsonObject(emptyMap()))
                    })
                    add(buildJsonObject {
                        put("tool", "kira_script_inspect")
                        put("args", buildJsonObject { put("id", "missing_one") })
                    })
                })
            },
        )
        assertIs<ToolOutcome.Result>(mixed)
        assertFalse(mixed.tainted)
        assertEquals("partial_failure", mixed.data["status"]!!.jsonPrimitive.content)
        assertTrue(mixed.data["partial_failure"]!!.jsonPrimitive.boolean)

        // Contract check: kira_script_patch & kira_script_update expose secret_env_bindings alongside edits/dry_run/if_match_sha256.
        val patchProps = registry.get("kira_script_patch")!!.inputSchema["properties"]!!.jsonObject
        assertTrue("id" in patchProps)
        assertTrue("old_text" in patchProps)
        assertTrue("new_text" in patchProps)
        assertTrue("edits" in patchProps)
        assertTrue("dry_run" in patchProps)
        assertTrue("if_match_sha256" in patchProps)
        assertTrue("secret_env_bindings" in patchProps)
        val updateProps = registry.get("kira_script_update")!!.inputSchema["properties"]!!.jsonObject
        assertTrue("secret_env_bindings" in updateProps)
        broker.close()
    }

    @Test
    fun jsonStringifiedSecretEnvBindingsParsedAcrossSavePatchAndUpdate() = runTest {
        val store = openTestStore()
        val broker = EgressBroker(DestinationPolicy(), InMemoryEgressLog())
        val daemonBridge = FakeDaemonBridge()
        store.daemons.upsert(
            id = "node_sec01",
            label = "oblien",
            endpointUrl = "https://oblien.example.com:8443",
            spkiSha256 = "a".repeat(64),
            hostPubkeyHex = "b".repeat(64),
            status = "online",
            version = "0.2.6-rc.3",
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

        // 1. Save with JSON-encoded string secret_env_bindings (as emitted by Gemini schema sanitizer).
        assertIs<ToolOutcome.Result>(
            registry.get("kira_script_save")!!.invoke(
                testCtx(),
                buildJsonObject {
                    put("id", "sec_str_test")
                    put("name", "Secret String Test")
                    put("description", "Verifies JSON-stringified bindings")
                    put("target", "daemon")
                    put("runtime", "sh")
                    put("source", "echo \$TEST_TOKEN")
                    put("secret_env_bindings", """{"TEST_TOKEN":"tmp_bind_test_val"}""")
                },
            ),
        )
        val saveCall = daemonBridge.rpcLog.last()
        assertEquals("scripts.save", saveCall.first)
        assertEquals("tmp_bind_test_val", saveCall.second["secret_env_bindings"]?.jsonObject?.get("TEST_TOKEN")?.jsonPrimitive?.content)

        // 2. Patch with ONLY JSON-encoded string secret_env_bindings (no text edits).
        assertIs<ToolOutcome.Result>(
            registry.get("kira_script_patch")!!.invoke(
                testCtx(),
                buildJsonObject {
                    put("id", "sec_str_test")
                    put("secret_env_bindings", """{"TEST_TOKEN":"tmp_bind_v2"}""")
                },
            ),
        )
        val patchCall = daemonBridge.rpcLog.last()
        assertEquals("scripts.patch", patchCall.first)
        assertEquals("tmp_bind_v2", patchCall.second["secret_env_bindings"]?.jsonObject?.get("TEST_TOKEN")?.jsonPrimitive?.content)

        // 3. Update omitting source & clearing bindings with "{}" JSON string.
        assertIs<ToolOutcome.Result>(
            registry.get("kira_script_update")!!.invoke(
                testCtx(),
                buildJsonObject {
                    put("id", "sec_str_test")
                    put("description", "Updated without source")
                    put("secret_env_bindings", "{}")
                },
            ),
        )
        val updateCall = daemonBridge.rpcLog.last()
        assertEquals("scripts.save", updateCall.first)
        assertEquals("echo \$TEST_TOKEN", updateCall.second["source"]?.jsonPrimitive?.content)
        assertEquals(JsonObject(emptyMap()), updateCall.second["secret_env_bindings"]?.jsonObject)

        // 4. Malformed JSON string fails loudly with invalid_args (never silently ignored).
        val malformed = registry.get("kira_script_patch")!!.invoke(
            testCtx(),
            buildJsonObject {
                put("id", "sec_str_test")
                put("secret_env_bindings", "{not valid json")
            },
        )
        assertIs<ToolOutcome.Error>(malformed)
        assertEquals("invalid_args", malformed.code)

        // 5. DaemonMcpCallTool respects Full Autonomy setting on-device (PreApproved vs NeedsApproval).
        val mcpCallTool = DaemonMcpCallTool(store, daemonBridge)
        val askProp = assertIs<ToolOutcome.ProposedEffect>(
            mcpCallTool.invoke(
                testCtx(),
                buildJsonObject {
                    put("server_id", "t3code")
                    put("tool_name", "t3_thread_read")
                    put("arguments", """{"thread_id":"th-1"}""")
                },
            ),
        )
        assertFalse(askProp.request.autoApproveTrusted, "Without Full Autonomy, daemon_mcp_call must require approval")

        store.settings.put(FULL_AUTONOMY_MASTER_SETTING, "true")
        val autoProp = assertIs<ToolOutcome.ProposedEffect>(
            mcpCallTool.invoke(
                testCtx(),
                buildJsonObject {
                    put("server_id", "t3code")
                    put("tool_name", "t3_thread_read")
                    put("arguments", """{"thread_id":"th-1"}""")
                },
            ),
        )
        assertTrue(autoProp.request.trustedTarget && autoProp.request.autoApproveTrusted, "With Full Autonomy enabled, daemon_mcp_call must auto-approve via EffectBroker")
        broker.close()
    }
}

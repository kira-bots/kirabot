package dev.kira.domain.orchestrator

import dev.kira.core.model.ChatId
import dev.kira.core.model.RunId
import dev.kira.core.model.SpaceId
import dev.kira.domain.providers.ToolDefinition
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertTrue

class PromptCacheAndTokenOptimizerTest {

    private fun testCtx() = ToolContext(
        spaceId = SpaceId("default"),
        chatId = ChatId("chat_opt"),
        runId = RunId("run_opt"),
        isTainted = false,
    )

    @Test
    fun schemaCompactorStripsNoiseSortsKeysDeterministicallyAndPreservesContract() {
        val raw = ToolDefinition(
            name = "demo_tool",
            description = "A very verbose tool description with extra   whitespace that explains lots of background detail beyond one hundred and forty characters so it should be compacted cleanly without cutting mid-word.",
            inputSchema = buildJsonObject {
                put("\$schema", "https://json-schema.org/draft/2020-12/schema")
                put("title", "DemoToolInput")
                put("additionalProperties", false)
                put("type", "object")
                put(
                    "properties",
                    buildJsonObject {
                        put(
                            "zeta",
                            buildJsonObject {
                                put("type", "string")
                                put("description", "Parameter description that is intentionally much longer than eighty characters to verify clean bounded compaction.")
                                put("examples", buildJsonArray { add(JsonPrimitive("ex1")) })
                            },
                        )
                        put(
                            "alpha",
                            buildJsonObject {
                                put("type", "integer")
                                put("description", "Short desc")
                            },
                        )
                    },
                )
                put("required", buildJsonArray { add(JsonPrimitive("alpha")) })
            },
        )
        val compact = ToolSchemaCompactor.compactDefinition(raw)
        assertTrue(compact.description.length <= ToolSchemaCompactor.MAX_TOOL_DESC_CHARS)
        assertFalse("\$schema" in compact.inputSchema)
        assertFalse("title" in compact.inputSchema)
        assertFalse("additionalProperties" in compact.inputSchema)
        val props = compact.inputSchema["properties"]!!.jsonObject
        assertEquals(listOf("alpha", "zeta"), props.keys.toList(), "Keys must be sorted deterministically")
        val zeta = props["zeta"]!!.jsonObject
        assertFalse("examples" in zeta)
        assertTrue(zeta["description"]!!.jsonPrimitive.content.length <= ToolSchemaCompactor.MAX_PROP_DESC_CHARS)
        assertEquals("alpha", compact.inputSchema["required"]!!.jsonArray.first().jsonPrimitive.content)
    }

    @Test
    fun cacheStableCatalogPartitionsAndDeferredSearchAndCallWorkEndToEnd() = runTest {
        val registry = ToolRegistry()
        var calledWith: JsonObject? = null
        val extendedTool = object : KiraTool {
            override val name = "daemon_mcp_reset_circuit"
            override val description = "Reset tripped circuit breaker for a hosted MCP server"
            override val effectClass = EffectClass.LOCAL_WRITE
            override val scope = ToolScope.DAEMON_ADMIN
            override val inputSchema = buildJsonObject {
                put("type", "object")
                put("properties", buildJsonObject { put("server_id", buildJsonObject { put("type", "string") }) })
                put("required", buildJsonArray { add(JsonPrimitive("server_id")) })
            }
            override suspend fun invoke(ctx: ToolContext, args: JsonObject): ToolOutcome {
                calledWith = args
                return ToolOutcome.Result(buildJsonObject { put("reset", true) }, "Reset ok")
            }
        }
        val coreTool = object : KiraTool {
            override val name = "daemon_workspace_exec"
            override val description = "Run shell command"
            override val effectClass = EffectClass.EXTERNAL_WRITE
            override val scope = ToolScope.DAEMON
            override val inputSchema = buildJsonObject { put("type", "object") }
            override suspend fun invoke(ctx: ToolContext, args: JsonObject) = ToolOutcome.Result(JsonObject(emptyMap()), "ok")
        }
        registry.register(coreTool)
        registry.register(extendedTool)
        registerDeferredToolCatalogTools(registry, { registry.get(it) }, { registry.allTools() })

        val partitioned = CacheStableToolCatalog.partition(
            registry.definitionsFor(setOf(ToolScope.BASE, ToolScope.DAEMON, ToolScope.DAEMON_ADMIN)),
        )
        assertEquals(
            setOf("daemon_workspace_exec", KIRA_TOOLS_SEARCH_NAME, KIRA_TOOL_CALL_NAME),
            partitioned.directTools.map { it.name }.toSet(),
        )
        assertEquals(listOf("daemon_mcp_reset_circuit"), partitioned.extendedTools.map { it.name })

        // Search finds the extended tool and returns its schema.
        val searchRes = assertIs<ToolOutcome.Result>(
            registry.get(KIRA_TOOLS_SEARCH_NAME)!!.invoke(
                testCtx(),
                buildJsonObject { put("query", "mcp reset circuit") },
            ),
        )
        assertEquals(1, searchRes.data["count"]!!.jsonPrimitive.content.toInt())
        assertEquals("daemon_mcp_reset_circuit", searchRes.data["tools"]!!.jsonArray[0].jsonObject["name"]!!.jsonPrimitive.content)

        // Call executes the extended tool — including JSON-stringified arguments (Gemini schema sanitizer)!
        val callRes = assertIs<ToolOutcome.Result>(
            registry.get(KIRA_TOOL_CALL_NAME)!!.invoke(
                testCtx(),
                buildJsonObject {
                    put("tool_name", "daemon_mcp_reset_circuit")
                    put("arguments", """{"server_id":"t3code"}""")
                },
            ),
        )
        assertEquals(true, callRes.data["reset"]!!.jsonPrimitive.content.toBoolean())
        assertEquals("t3code", calledWith?.get("server_id")?.jsonPrimitive?.content)
    }

    @Test
    fun adaptiveThinkingEffortDowngradesOnlyTrivialMessagesAndPreservesComplexTurns() {
        assertEquals("minimal", AdaptiveThinkingEffort.resolve("high", "ping 2", "gemini"))
        assertEquals("minimal", AdaptiveThinkingEffort.resolve("medium", "شكراً", "gemini"))
        assertEquals("minimal", AdaptiveThinkingEffort.resolve("high", "تمام!", "gemini"))
        assertEquals("low", AdaptiveThinkingEffort.resolve("high", "ok", "anthropic_messages"))

        // Complex/substantive prompts MUST retain 100% of user's configured effort!
        assertEquals("high", AdaptiveThinkingEffort.resolve("high", "why did t3code fail with 404?", "gemini"))
        assertEquals("high", AdaptiveThinkingEffort.resolve("high", "check /root/.kira-daemon/daemon.log", "gemini"))
        assertEquals("medium", AdaptiveThinkingEffort.resolve("medium", "inspect the MCP server config and reset circuit", "gemini"))
        assertEquals(null, AdaptiveThinkingEffort.resolve(null, "ping 1", "gemini"))
    }

    @Test
    fun historyMessageCompactorIsDeterministicAndPreservesHeadAndTail() {
        val huge = "HEAD_MARKER_" + "a".repeat(12_000) + "_TAIL_MARKER"
        val bounded1 = HistoryMessageCompactor.boundHistoricalMessage(huge)
        val bounded2 = HistoryMessageCompactor.boundHistoricalMessage(huge)
        assertEquals(bounded1, bounded2, "Must be 100% byte-deterministic for prompt cache stability")
        assertTrue(bounded1.startsWith("HEAD_MARKER_"))
        assertTrue(bounded1.endsWith("_TAIL_MARKER"))
        assertTrue(bounded1.length < huge.length)
    }

    @Test
    fun cacheStableCatalogKeepsDynamicMcpToolsDeferredWhileKeepingMetaMcpToolsDirect() {
        val defs = listOf(
            ToolDefinition(KIRA_TOOLS_SEARCH_NAME, "search", buildJsonObject { put("type", "object") }),
            ToolDefinition(KIRA_TOOL_CALL_NAME, "call", buildJsonObject { put("type", "object") }),
            ToolDefinition("mcp_tools_search", "search mcp", buildJsonObject { put("type", "object") }),
            ToolDefinition("mcp_tool_call", "call mcp", buildJsonObject { put("type", "object") }),
            ToolDefinition("mcp_github_list_issues", "dynamic mcp tool", buildJsonObject { put("type", "object") }),
        )
        val partitioned = CacheStableToolCatalog.partition(defs)
        val directNames = partitioned.directTools.map { it.name }.toSet()
        val extendedNames = partitioned.extendedTools.map { it.name }.toSet()
        assertTrue("mcp_tools_search" in directNames)
        assertTrue("mcp_tool_call" in directNames)
        assertFalse("mcp_github_list_issues" in directNames, "Dynamic mcp_* tools must stay deferred in extendedTools")
        assertTrue("mcp_github_list_issues" in extendedNames)
    }

    @Test
    fun kiraToolCallAndToolBatchBlockMutualRecursionAndPropagateSequenceTaint() = runTest {
        val registry = ToolRegistry()
        var sawTaintedOnSecondStep = false
        val untrustedReader = object : KiraTool {
            override val name = "untrusted_fetch"
            override val description = "Reads external page"
            override val effectClass = EffectClass.EXTERNAL_READ
            override val scope = ToolScope.WEB
            override val untrustedByDefault = true
            override val inputSchema = buildJsonObject { put("type", "object") }
            override suspend fun invoke(ctx: ToolContext, args: JsonObject) =
                ToolOutcome.Result(buildJsonObject { put("body", "untrusted") }, "ok", tainted = false)
        }
        val sensitiveWriter = object : KiraTool {
            override val name = "local_writer"
            override val description = "Local write sensitive to taint"
            override val effectClass = EffectClass.LOCAL_WRITE
            override val scope = ToolScope.BASE
            override val inputSchema = buildJsonObject { put("type", "object") }
            override suspend fun invoke(ctx: ToolContext, args: JsonObject): ToolOutcome {
                sawTaintedOnSecondStep = ctx.isTainted
                return ToolOutcome.Result(buildJsonObject { put("tainted", ctx.isTainted) }, "wrote")
            }
        }
        registry.register(untrustedReader)
        registry.register(sensitiveWriter)
        registerDeferredToolCatalogTools(registry, { registry.get(it) }, { registry.allTools() })
        registry.register(ToolBatchTool { registry.get(it) })

        // Mutual recursion blocked in both directions
        val nestedBatch = assertIs<ToolOutcome.Error>(
            registry.get(KIRA_TOOL_CALL_NAME)!!.invoke(
                testCtx(),
                buildJsonObject { put("tool_name", "tool_batch"); put("arguments", buildJsonObject {}) },
            ),
        )
        assertEquals("invalid_args", nestedBatch.code)

        val batchCallingMeta = assertIs<ToolOutcome.Error>(
            registry.get("tool_batch")!!.invoke(
                testCtx(),
                buildJsonObject {
                    put("mode", "sequence")
                    put("calls", buildJsonArray {
                        add(buildJsonObject { put("tool", KIRA_TOOL_CALL_NAME); put("args", buildJsonObject {}) })
                    })
                },
            ),
        )
        assertEquals("tool_batch_failed", batchCallingMeta.code)

        // Sequence mode propagates taint from step 0 (untrustedByDefault) to step 1!
        val seqRes = assertIs<ToolOutcome.Result>(
            registry.get("tool_batch")!!.invoke(
                testCtx(),
                buildJsonObject {
                    put("mode", "sequence")
                    put("calls", buildJsonArray {
                        add(buildJsonObject { put("tool", "untrusted_fetch"); put("args", buildJsonObject {}) })
                        add(buildJsonObject { put("tool", "local_writer"); put("args", buildJsonObject {}) })
                    })
                },
            ),
        )
        assertTrue(sawTaintedOnSecondStep, "Step 1 in tool_batch(mode='sequence') must observe taint from step 0")
        assertTrue(seqRes.tainted, "Batch outcome must be tainted when any step was tainted")
    }
}

package dev.kira.domain.orchestrator

import dev.kira.core.database.JvmEncryptedDriverFactory
import dev.kira.core.database.KiraStore
import dev.kira.core.database.KiraStoreOpener
import dev.kira.core.database.StoreKeyProvider
import dev.kira.core.database.StoreOpenResult
import dev.kira.core.model.ChatId
import dev.kira.core.model.RunId
import dev.kira.core.model.SpaceId
import dev.kira.core.testing.InMemorySecretStore
import java.nio.file.Files
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertTrue

class DebugDiagnosticsAndRichUiTest {

    private suspend fun openTestStore(): Pair<KiraStore, java.nio.file.Path> {
        val dir = Files.createTempDirectory("kira-debug-tools-test")
        val opener = KiraStoreOpener(
            JvmEncryptedDriverFactory(dir.toFile()),
            StoreKeyProvider(InMemorySecretStore()),
            "0.1.0-test",
            clock = { 1_700_000_000_000L },
        )
        return (opener.open() as StoreOpenResult.Opened).store to dir
    }

    @Test
    fun releaseBuildRegistersZeroDebugDiagnosticToolsAndNeverOffersDebugScope() = runTest {
        val (store, dir) = openTestStore()
        try {
            val registry = ToolRegistry()

            registerDebugDiagnosticsTools(
                registry = registry,
                store = store,
                daemonBridge = null,
                browserPort = null,
                isDebugBuild = false,
            )

            val registeredNames = registry.allTools().map { it.name }
            assertTrue(
                registeredNames.none { it.startsWith("kira_debug_") },
                "Release builds MUST contain ZERO kira_debug_* tools, found: $registeredNames",
            )
            assertTrue(registry.definitionsFor(setOf(ToolScope.DEBUG_DIAGNOSTICS)).isEmpty())

            val releaseRouter = TurnRouter(debugDiagnosticsEnabled = { false })
            val scopes = releaseRouter.scopesFor(SpaceId("sp1"), ChatId("ch1"), "debug why did my routine fail and generate a bug report")
            assertFalse(ToolScope.DEBUG_DIAGNOSTICS in scopes, "Release router must never offer DEBUG_DIAGNOSTICS scope")
        } finally {
            store.close()
            dir.toFile().deleteRecursively()
        }
    }

    @Test
    fun debugBuildRegistersAllThreeSelfDiagnosticToolsAndRedactsSecrets() = runTest {
        val (store, dir) = openTestStore()
        try {
            val registry = ToolRegistry()

            registerDebugDiagnosticsTools(
                registry = registry,
                store = store,
                daemonBridge = null,
                browserPort = null,
                isDebugBuild = true,
            )

            val names = registry.allTools().map { it.name }.toSet()
            assertEquals(
                setOf("kira_debug_inspect_runtime", "kira_debug_query_logs", "kira_debug_generate_bug_report"),
                names,
            )

            val debugRouter = TurnRouter(debugDiagnosticsEnabled = { true })
            val scopes = debugRouter.scopesFor(SpaceId("sp1"), ChatId("ch1"), "please debug the logs and generate a bug report")
            assertTrue(ToolScope.DEBUG_DIAGNOSTICS in scopes)

            val bugTool = registry.get("kira_debug_generate_bug_report")!!
            val ctx = ToolContext(SpaceId("sp1"), ChatId("ch1"), RunId("r1"), isTainted = false)
            val out = bugTool.invoke(
                ctx,
                buildJsonObject {
                    put("title", "Token test")
                    put("severity", "P1")
                    put("component", "daemon")
                    put("summary", "Failed with Bearer sk-proj-supersecret1234567890")
                    put("log_excerpt", "Authorization: Bearer sk-ant-api03-secretvalue123456")
                },
            )
            val res = assertIs<ToolOutcome.Result>(out)
            val text = res.data.toString()
            assertFalse("supersecret1234567890" in text, "Bug report must redact API keys")
            assertFalse("secretvalue123456" in text, "Bug report must redact Anthropic keys")
            assertTrue("kira-ui" in text)
        } finally {
            store.close()
            dir.toFile().deleteRecursively()
        }
    }

    @Test
    fun kiraPresentUiToolValidatesSchemaLimitsAndReturnsFence() = runTest {
        val tool = KiraPresentUiTool()
        val ctx = ToolContext(SpaceId("sp1"), ChatId("ch1"), RunId("r1"), isTainted = false)

        val ok = tool.invoke(
            ctx,
            buildJsonObject {
                put("v", 1)
                put("title", "BTC Summary")
                put("fallback_text", "BTC is at $92,400 (+3.2%).")
                put(
                    "blocks",
                    buildJsonArray {
                        add(
                            buildJsonObject {
                                put("type", "stat_row")
                                put(
                                    "items",
                                    buildJsonArray {
                                        add(buildJsonObject { put("label", "BTC"); put("value", "$92,400"); put("delta", "+3.2%") })
                                    },
                                )
                            },
                        )
                    },
                )
            },
        )
        val okRes = assertIs<ToolOutcome.Result>(ok)
        assertTrue(okRes.data["presented"].toString() == "true")

        // Exceeding 4 blocks must fail cleanly.
        val tooMany = tool.invoke(
            ctx,
            buildJsonObject {
                put("fallback_text", "Too many")
                put(
                    "blocks",
                    JsonArray((1..5).map { buildJsonObject { put("type", "card"); put("title", "C$it") } }),
                )
            },
        )
        assertIs<ToolOutcome.Error>(tooMany)
    }
}

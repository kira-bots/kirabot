package dev.kira.domain.orchestrator

import dev.kira.core.common.KiraClock
import dev.kira.core.database.KiraStore
import dev.kira.core.logging.KiraLog
import dev.kira.core.logging.LogRedactor
import dev.kira.core.model.Outcome
import dev.kira.domain.tools.daemon.DaemonBridgePort
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put

private fun debugStrProp(description: String): JsonObject = buildJsonObject {
    put("type", "string")
    put("description", description)
}

private fun debugObjSchema(
    properties: Map<String, JsonObject>,
    required: List<String> = emptyList(),
): JsonObject = buildJsonObject {
    put("type", "object")
    put("properties", JsonObject(properties))
    if (required.isNotEmpty()) put("required", JsonArray(required.map(::JsonPrimitive)))
}

/**
 * Debug-only toolset (`ToolScope.DEBUG_DIAGNOSTICS`) enabling in-app self-diagnostics and structured
 * bug-report generation during Debug / internal QA builds.
 *
 * SECURITY INVARIANT: [registerDebugDiagnosticsTools] MUST ONLY register these tools when
 * `isDebugBuild == true` (verified by unit tests and Release build stripping checks).
 */
class KiraDebugInspectRuntimeTool(
    private val store: KiraStore,
    private val daemonBridge: DaemonBridgePort?,
    private val browserPort: BrowserSessionPort?,
    private val clock: KiraClock = KiraClock.System,
) : KiraTool {
    override val name = "kira_debug_inspect_runtime"
    override val description =
        "DEBUG-ONLY: Inspect live Kira runtime diagnostics (paired daemons, active browser target & autonomy mode, pending HITL approvals, recent runs/errors, saved scripts count, and SQLite egress/log health). Strictly redacted."
    override val effectClass = EffectClass.READ
    override val scope = ToolScope.DEBUG_DIAGNOSTICS
    override val untrustedByDefault = false
    override val inputSchema = debugObjSchema(
        mapOf(
            "include_daemon_status" to buildJsonObject {
                put("type", "boolean")
                put("description", "Query live host.status from the active paired daemon (default true)")
            },
        ),
    )

    override suspend fun invoke(ctx: ToolContext, args: JsonObject): ToolOutcome {
        val daemons = store.daemons.list()
        val pendingEffects = store.effects.inState("awaiting_approval")
        val failedEffects = store.effects.inState("failed").takeLast(10)
        val browserFullAutonomy = store.settings.get(BROWSER_FULL_AUTONOMY_SETTING) == "true"
        val thinkingEffort = store.settings.get("chat.thinking_effort") ?: store.settings.get("ai.thinking_effort") ?: "default"
        val browserState = browserPort?.session?.value

        val liveDaemonStatus: JsonObject? = if (daemonBridge != null && daemonBridge.supported) {
            val active = daemons.firstOrNull { it.enabled != 0L }
            if (active != null) {
                when (val res = daemonBridge.callRpc(active.id, "host.status", JsonObject(emptyMap()))) {
                    is Outcome.Success -> res.value
                    is Outcome.Failure -> buildJsonObject {
                        put("error", LogRedactor.redact(res.error.detail ?: res.error.messageKey))
                    }
                }
            } else {
                null
            }
        } else {
            null
        }

        val data = buildJsonObject {
            put("ts_ms", clock.nowMillis())
            put("chat_id", ctx.chatId.value)
            put("space_id", ctx.spaceId.value)
            put("browser_autonomy", if (browserFullAutonomy) "full" else "ask")
            put("thinking_effort", thinkingEffort)
            put("browser_session", buildJsonObject {
                put("active", browserState != null)
                put("target", browserState?.target?.wire ?: "none")
                put("domain", browserState?.domain.orEmpty())
                put("status", browserState?.status?.wire ?: "idle")
                put("user_has_control", browserState?.userHasControl ?: false)
            })
            put("pending_approvals_count", pendingEffects.size)
            put("recent_failed_effects_count", failedEffects.size)
            put("paired_daemons", buildJsonArray {
                daemons.forEach { d ->
                    add(buildJsonObject {
                        put("id", d.id)
                        put("label", d.label)
                        put("status", d.status)
                        put("version", d.version)
                        put("enabled", d.enabled != 0L)
                    })
                }
            })
            if (liveDaemonStatus != null) {
                put("daemon_host_status", liveDaemonStatus)
            }
            put("redacted", true)
        }
        return ToolOutcome.Result(
            data = data,
            displayText = "Runtime snapshot: ${daemons.size} daemon(s), browser_autonomy=${if (browserFullAutonomy) "full" else "ask"}, pending_approvals=${pendingEffects.size}.",
        )
    }
}

class KiraDebugQueryLogsTool(
    private val store: KiraStore,
    private val daemonBridge: DaemonBridgePort?,
) : KiraTool {
    override val name = "kira_debug_query_logs"
    override val description =
        "DEBUG-ONLY: Search and slice strictly redacted local mobile logs and paired daemon logs by keyword, level, source ('mobile'|'daemon'|'routine'|'turn_runner'|'browser'), and limit."
    override val effectClass = EffectClass.READ
    override val scope = ToolScope.DEBUG_DIAGNOSTICS
    override val untrustedByDefault = false
    override val inputSchema = debugObjSchema(
        mapOf(
            "source" to debugStrProp("Log source: 'mobile' (default), 'daemon', 'routine', 'turn_runner', or 'browser'"),
            "query" to debugStrProp("Optional case-insensitive keyword filter"),
            "limit" to buildJsonObject { put("type", "integer"); put("description", "Max lines/entries (1..100, default 40)") },
        ),
    )

    override suspend fun invoke(ctx: ToolContext, args: JsonObject): ToolOutcome {
        val source = args["source"]?.jsonPrimitive?.contentOrNull?.trim()?.lowercase() ?: "mobile"
        val query = args["query"]?.jsonPrimitive?.contentOrNull?.trim()?.lowercase()?.takeIf { it.isNotEmpty() }
        val limit = (args["limit"]?.jsonPrimitive?.intOrNull ?: 40).coerceIn(1, 100)

        if (source != "mobile" && daemonBridge != null && daemonBridge.supported) {
            val active = store.daemons.list().firstOrNull { it.enabled != 0L }
            if (active != null) {
                val res = daemonBridge.callRpc(
                    active.id,
                    "logs.read",
                    buildJsonObject {
                        put("source", source)
                        put("limit", limit)
                    },
                )
                if (res is Outcome.Success) {
                    return ToolOutcome.Result(
                        data = res.value,
                        displayText = "Queried ${res.value["count"]} redacted daemon ($source) log entries.",
                    )
                }
            }
        }

        val collected = StringBuilder()
        runCatching {
            KiraLog.exportDiskLogsChunkedSuspending { chunk ->
                if (collected.length < 131_072) {
                    collected.append(chunk)
                }
            }
        }
        val rawLines = collected.toString()
            .lineSequence()
            .map { line -> LogRedactor.redact(line.trim()) }
            .filter { line -> line.isNotEmpty() && !LogRedactor.containsSensitivePattern(line) }
            .filter { line -> query == null || line.lowercase().contains(query) }
            .toList()
        val tail = rawLines.takeLast(limit)
        return ToolOutcome.Result(
            data = buildJsonObject {
                put("source", "mobile")
                put("redacted", true)
                put("total_matched", rawLines.size)
                put("count", tail.size)
                put("lines", buildJsonArray { tail.forEach { line -> add(JsonPrimitive(line)) } })
            },
            displayText = "Matched ${tail.size} of ${rawLines.size} redacted mobile log lines.",
        )
    }
}

class KiraDebugGenerateBugReportTool(
    private val store: KiraStore,
    private val clock: KiraClock = KiraClock.System,
) : KiraTool {
    override val name = "kira_debug_generate_bug_report"
    override val description =
        "DEBUG-ONLY: Generate a structured, strictly redacted Bug Report Card (title, severity, suspected root cause, reproduction steps, environment summary, and copyable Markdown) ready for issue filing."
    override val effectClass = EffectClass.LOCAL_WRITE
    override val scope = ToolScope.DEBUG_DIAGNOSTICS
    override val untrustedByDefault = false
    override val inputSchema = debugObjSchema(
        mapOf(
            "title" to debugStrProp("Concise bug report title"),
            "severity" to debugStrProp("Severity: P0 | P1 | P2"),
            "component" to debugStrProp("Affected component, e.g. 'kira-daemon/turn_runner', 'ios/browser', 'routines'"),
            "summary" to debugStrProp("What failed and expected vs actual behavior"),
            "root_cause" to debugStrProp("Suspected root cause with evidence from runtime/logs"),
            "repro_steps" to buildJsonObject {
                put("type", "array")
                put("description", "Ordered list of reproduction steps")
                put("items", buildJsonObject { put("type", "string") })
            },
            "log_excerpt" to debugStrProp("Optional short redacted log snippet supporting the diagnosis"),
        ),
        required = listOf("title", "summary"),
    )

    override suspend fun invoke(ctx: ToolContext, args: JsonObject): ToolOutcome {
        val title = LogRedactor.redact(args["title"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()).ifEmpty { "Kira Bug Report" }
        val severity = args["severity"]?.jsonPrimitive?.contentOrNull?.trim()?.uppercase()?.takeIf { it in setOf("P0", "P1", "P2") } ?: "P1"
        val component = LogRedactor.redact(args["component"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()).ifEmpty { "runtime" }
        val summary = LogRedactor.redact(args["summary"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty())
        val rootCause = LogRedactor.redact(args["root_cause"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty())
        val logExcerpt = LogRedactor.redact(args["log_excerpt"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()).take(1_800)
        val steps = (args["repro_steps"] as? JsonArray)
            ?.mapNotNull { it.jsonPrimitive.contentOrNull?.trim()?.takeIf(String::isNotEmpty)?.let(LogRedactor::redact) }
            .orEmpty()
        val daemons = store.daemons.list().joinToString(", ") { "${it.label} (${it.version}, ${it.status})" }.ifEmpty { "none" }
        val markdown = buildString {
            appendLine("## [$severity] $title")
            appendLine("- **Component:** `$component`")
            appendLine("- **Timestamp (ms):** `${clock.nowMillis()}`")
            appendLine("- **Paired Daemons:** $daemons")
            appendLine()
            appendLine("### Summary")
            appendLine(summary)
            if (rootCause.isNotEmpty()) {
                appendLine()
                appendLine("### Suspected Root Cause")
                appendLine(rootCause)
            }
            if (steps.isNotEmpty()) {
                appendLine()
                appendLine("### Reproduction Steps")
                steps.forEachIndexed { i, step -> appendLine("${i + 1}. $step") }
            }
            if (logExcerpt.isNotEmpty()) {
                appendLine()
                appendLine("### Redacted Evidence")
                appendLine("```")
                appendLine(logExcerpt)
                appendLine("```")
            }
        }.trimEnd()

        val uiCard = buildJsonObject {
            put("v", 1)
            put("title", "[$severity] $title")
            put("fallback_text", "[$severity] $title ($component): ${summary.take(180)}")
            put(
                "blocks",
                buildJsonArray {
                    add(
                        buildJsonObject {
                            put("type", "bug_report")
                            put("title", title)
                            put("severity", severity)
                            put("component", component)
                            put("summary", summary)
                            put("root_cause", rootCause)
                            put("repro_steps", buildJsonArray { steps.forEach { add(JsonPrimitive(it)) } })
                            put("log_excerpt", logExcerpt)
                            put("markdown", markdown)
                        },
                    )
                },
            )
        }
        return ToolOutcome.Result(
            data = buildJsonObject {
                put("status", "ok")
                put("redacted", true)
                put("markdown", markdown)
                put("kira_ui_fence", "```kira-ui\n$uiCard\n```")
            },
            displayText = "Generated redacted [$severity] bug report for $component.",
        )
    }
}

/**
 * Registers Debug-only self-diagnostic tools ONLY when [isDebugBuild] is true.
 * In Release builds (`isDebugBuild == false`), ZERO `kira_debug_*` tools are ever registered.
 */
fun registerDebugDiagnosticsTools(
    registry: ToolRegistrar,
    store: KiraStore,
    daemonBridge: DaemonBridgePort?,
    browserPort: BrowserSessionPort?,
    clock: KiraClock = KiraClock.System,
    isDebugBuild: Boolean,
) {
    if (!isDebugBuild) return
    registry.register(KiraDebugInspectRuntimeTool(store, daemonBridge, browserPort, clock))
    registry.register(KiraDebugQueryLogsTool(store, daemonBridge))
    registry.register(KiraDebugGenerateBugReportTool(store, clock))
}

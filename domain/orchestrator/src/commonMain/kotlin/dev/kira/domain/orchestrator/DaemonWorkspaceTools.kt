package dev.kira.domain.orchestrator

import dev.kira.core.common.KiraClock
import dev.kira.core.database.KiraStore
import dev.kira.core.database.db.Kira_daemon
import dev.kira.core.model.KiraError
import dev.kira.core.model.Outcome
import dev.kira.domain.tools.daemon.DaemonBridgePort
import dev.kira.domain.tools.effects.DispatchResult
import dev.kira.domain.tools.effects.EffectExecutor
import dev.kira.domain.tools.effects.EffectRequest
import dev.kira.domain.tools.effects.TaintSource
import kotlinx.datetime.Instant
import kotlinx.datetime.TimeZone
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put

const val KIND_DAEMON_EXEC = "daemon.exec"
const val KIND_DAEMON_ROUTINE_RUN = "daemon.routine_run"
const val KIND_DAEMON_MCP_CALL = "daemon.mcp_call"
const val KIND_DAEMON_SCHEDULE_CREATE = "daemon.schedule_create"
const val KIND_DAEMON_SCHEDULE_DELETE = "daemon.schedule_delete"
const val KIND_DAEMON_ROUTINE_UPDATE = "daemon.routine_update"
const val KIND_DAEMON_FS_WRITE = "daemon.fs_write"
const val KIND_DAEMON_FS_PATCH = "daemon.fs_patch"

/** Canonical routine step kinds supported by `kira-daemon` v0.2.0+ (`SUPPORTED_ROUTINE_STEP_KINDS` in `scheduler.rs`). */
val SUPPORTED_DAEMON_ROUTINE_STEP_KINDS: Set<String> = setOf(
    "template",
    "http_fetch",
    "script",
    "mcp_read",
    "mcp_write",
    "webhook",
    "llm",
)

internal fun isRetryableDaemonError(error: KiraError): Boolean = when (error) {
    is KiraError.Network,
    is KiraError.ProviderUnavailable,
    is KiraError.RateLimit,
    -> true
    else -> false
}

internal fun daemonRpcError(code: String, error: KiraError): ToolOutcome.Error = ToolOutcome.Error(
    code = code,
    message = error.detail ?: error.messageKey,
    retryable = isRetryableDaemonError(error),
)

private fun parseCachedCapabilities(daemon: Kira_daemon): Set<String>? {
    val raw = daemon.capabilities_json.trim()
    if (raw.isEmpty() || raw == "{}") return null
    val obj = runCatching { daemonEffectJson.parseToJsonElement(raw).jsonObject }.getOrNull() ?: return null
    if (obj.isEmpty()) return null
    return obj.entries
        .filter { (_, v) -> v.jsonPrimitive.booleanOrNull != false }
        .map { it.key }
        .toSet()
}

internal fun missingCapabilityError(
    daemon: Kira_daemon,
    requiredCapability: String,
    featureLabel: String,
): ToolOutcome.Error? {
    val caps = parseCachedCapabilities(daemon) ?: return null
    if (requiredCapability in caps) return null
    val ver = daemon.version.ifBlank { "unknown" }
    return ToolOutcome.Error(
        code = "daemon_upgrade_required",
        message = "Daemon '${daemon.label}' (v$ver) does not advertise '$requiredCapability' required for $featureLabel. Update kira-daemon on '${daemon.label}' to v0.2.0+ and re-check status.",
        retryable = false,
    )
}

internal fun daemonStrProp(description: String): JsonObject = buildJsonObject {
    put("type", "string")
    put("description", description)
}

internal fun daemonObjSchema(
    properties: Map<String, JsonObject>,
    required: List<String> = emptyList(),
): JsonObject = buildJsonObject {
    put("type", "object")
    put("properties", JsonObject(properties))
    if (required.isNotEmpty()) {
        put("required", JsonArray(required.map(::JsonPrimitive)))
    }
}

internal fun resolveTargetDaemon(store: KiraStore, requestedId: String?): Kira_daemon? {
    val enabled = store.daemons.list().filter { it.enabled != 0L }
    if (enabled.isEmpty()) return null
    val trimmed = requestedId?.trim().orEmpty()
    if (trimmed.isNotEmpty()) {
        return enabled.firstOrNull {
            it.id == trimmed || it.label.equals(trimmed, ignoreCase = true)
        }
    }
    return enabled.firstOrNull { it.status.equals("online", ignoreCase = true) } ?: enabled.first()
}

internal fun noDaemonError(): ToolOutcome.Error = ToolOutcome.Error(
    "no_paired_daemon",
    "No enabled kira-daemon server is paired in Workspaces yet. Pair a daemon server first in Workspaces → Add Kira Daemon Server.",
)

/**
 * Inspects the paired `kira-daemon` host(s), capabilities, uptime, workspace root, active 24/7 schedules,
 * and hosted MCP servers.
 */
class DaemonHostStatusTool(
    private val store: KiraStore,
    private val bridge: DaemonBridgePort,
) : KiraTool {
    override val name = "daemon_host_status"
    override val description = "Check paired kira-daemon workspace server status, capabilities, uptime, workspace directory, active 24/7 schedules, and hosted MCP servers."
    override val effectClass = EffectClass.EXTERNAL_READ
    override val scope = ToolScope.DAEMON
    override val untrustedByDefault = false
    override val inputSchema = daemonObjSchema(
        mapOf(
            "daemon_id" to daemonStrProp("Optional daemon node ID or label; defaults to the active online paired daemon"),
        ),
    )

    override suspend fun invoke(ctx: ToolContext, args: JsonObject): ToolOutcome {
        if (!bridge.supported) return ToolOutcome.Error("daemon_unsupported", "Daemon bridge is not available.")
        val requested = args["daemon_id"]?.jsonPrimitive?.contentOrNull
        val target = resolveTargetDaemon(store, requested) ?: return noDaemonError()
        val allDaemons = store.daemons.list().filter { it.enabled != 0L }

        val statusRpc = bridge.callRpc(target.id, "host.status", JsonObject(emptyMap()))
        val payload = when (statusRpc) {
            is Outcome.Success -> {
                val hostObj = statusRpc.value["host"] as? JsonObject
                val capsArr = hostObj?.get("capabilities") as? JsonArray
                if (capsArr != null) {
                    val capsJson = JsonObject(
                        capsArr.mapNotNull { it.jsonPrimitive.contentOrNull }.associateWith { JsonPrimitive(true) },
                    ).toString()
                    store.daemons.updateStatus(
                        id = target.id,
                        status = hostObj["status"]?.jsonPrimitive?.contentOrNull?.ifBlank { "online" } ?: "online",
                        version = hostObj["version"]?.jsonPrimitive?.contentOrNull ?: target.version,
                        osArch = hostObj["osArch"]?.jsonPrimitive?.contentOrNull ?: target.os_arch,
                        capabilitiesJson = capsJson,
                    )
                }
                buildJsonObject {
                    put("daemon_id", target.id)
                    put("label", target.label)
                    put("endpoint", target.endpoint_url)
                    put("status", statusRpc.value)
                    put("paired_daemons", buildJsonArray {
                        allDaemons.forEach { d ->
                            add(buildJsonObject {
                                put("id", d.id)
                                put("label", d.label)
                                put("status", d.status)
                                put("version", d.version)
                            })
                        }
                    })
                }
            }
            is Outcome.Failure -> {
                // Backward-compatible fallback for older daemon builds that only expose `/v1/host` (`host.info`).
                when (val h = bridge.health(target.id)) {
                    is Outcome.Failure -> return daemonRpcError("daemon_unreachable", h.error)
                    is Outcome.Success -> buildJsonObject {
                        put("daemon_id", target.id)
                        put("label", h.value.label)
                        put("version", h.value.version)
                        put("os_arch", h.value.osArch)
                        put("online", h.value.status == "online")
                        put("capabilities", buildJsonArray { h.value.capabilities.forEach { add(JsonPrimitive(it)) } })
                        put("detected_services", buildJsonArray { h.value.detectedServices.forEach { add(JsonPrimitive(it)) } })
                    }
                }
            }
        }
        return ToolOutcome.Result(
            data = payload,
            displayText = "Daemon ${target.label} (${target.id}) status retrieved.",
            tainted = false,
        )
    }
}

/**
 * Creates or updates a 24/7 schedule / routine on the paired `kira-daemon` server that runs even when
 * the phone is locked or closed, delivering results back into Kira and triggering a notification.
 * Supports one-shot timers (`delay_minutes` or `run_at_iso`) AND recurring cron schedules (`cron_expr`).
 */
class DaemonScheduleCreateTool(
    private val store: KiraStore,
    private val bridge: DaemonBridgePort,
    private val clock: KiraClock = KiraClock.System,
    private val onLocalWakeScheduled: (suspend (routineId: String, title: String, triggerAtMs: Long) -> Unit)? = null,
) : KiraTool {
    override val name = "daemon_schedule_create"
    override val description = "Create a 24/7 one-shot or recurring schedule/monitor on the paired kira-daemon server (runs even when the phone is closed and sends a message + notification back to Kira). Provide delay_minutes (e.g. 3), run_at_iso, or cron_expr (e.g. '0 7 * * *'), plus name and either fetch_url/message/prompt or steps."
    override val effectClass = EffectClass.LOCAL_WRITE
    override val scope = ToolScope.DAEMON
    override val untrustedByDefault = false
    override val inputSchema = daemonObjSchema(
        mapOf(
            "name" to daemonStrProp("Human-readable name for the schedule or monitor"),
            "delay_minutes" to buildJsonObject {
                put("type", "number")
                put("description", "For one-shot schedules: run once after N minutes from now (e.g. 3 for 'in 3 minutes')")
            },
            "run_at_iso" to daemonStrProp("For one-shot schedules: ISO-8601 UTC timestamp (e.g. 2026-12-21T10:30:00Z)"),
            "cron_expr" to daemonStrProp("For recurring schedules: 5-field cron expression (e.g. '0 7 * * *' for daily at 7 AM)"),
            "timezone" to daemonStrProp("IANA timezone name (defaults to device timezone, e.g. Africa/Cairo or UTC)"),
            "fetch_url" to daemonStrProp("Optional public https:// API URL to fetch live data when the schedule fires (e.g. https://api.coinbase.com/v2/prices/BTC-USD/spot); JSON responses are auto-formatted cleanly and available as {{prev}}"),
            "json_path" to daemonStrProp("Optional dot path to extract a specific value from a JSON fetch_url response (e.g. 'data.amount')"),
            "script_id" to daemonStrProp("Optional saved daemon script_id (from kira_script_save target='daemon') to run deterministically when the schedule fires; output is available as {{prev}}"),
            "script_args" to buildJsonObject {
                put("type", "object")
                put("description", "Optional JSON arguments passed to script_id when the schedule fires")
            },
            "notify_on" to daemonStrProp("Notification & chat-posting policy: 'action_or_error' (default for recurring/condition-waiting script monitors — stays silent on KIRA_NOOP: / idle checks), 'every_run' (always notify), or 'errors_only'"),
            "noop_marker" to daemonStrProp("Optional custom plain-text no-op marker (in addition to built-in KIRA_NOOP / KIRA_NOOP:)"),
            "one_shot_on_action" to buildJsonObject {
                put("type", "boolean")
                put("description", "When true, automatically disables the monitor once the watched condition triggers and notifies once (ideal for 'alert me when X happens' watchers)")
            },
            "idempotency_key" to daemonStrProp("Optional idempotency key so retries do not create duplicate schedules"),
            "priority" to daemonStrProp("Notification priority: 'high' (multi-second ringtone + time-sensitive), 'medium' (default short ping), or 'low' (silent banner + card update)"),
            "max_stored_runs" to buildJsonObject {
                put("type", "integer")
                put("description", "Max execution history rows retained in SQLite for this schedule (default 50, range 10..250)")
            },
            "message" to daemonStrProp("Template text to deliver when the schedule runs (can include {{prev}} from fetch_url, script_id, or prior step)"),
            "prompt" to daemonStrProp("Optional LLM prompt to run on the daemon (uses vaulted BYOK/Ollama grant if configured; can include {{prev}})"),
            "provider" to daemonStrProp("Optional LLM provider for prompt step: gemini | openai | anthropic | ollama"),
            "model" to daemonStrProp("Optional LLM model ID for prompt step"),
            "action_mode" to daemonStrProp("Headless agent mode when routine fires: 'notify' (default), 'wake_agent', or 'wake_agent_readonly'"),
            "target_thread" to daemonStrProp("Target thread for wake_agent or delivery: 'main' | 'origin' | 'new' | <chat_id>"),
            "target_chat_id" to daemonStrProp("Optional explicit target chat_id (alias for target_thread)"),
            "origin_chat_id" to daemonStrProp("Optional explicit origin_chat_id to deliver results into (defaults to current chat)"),
            "effort" to daemonStrProp("Headless agent reasoning effort: low | medium | high"),
            "system_prompt" to daemonStrProp("Optional custom system prompt for headless wake_agent routines"),
            "pass_event_payload" to buildJsonObject {
                put("type", "boolean")
                put("description", "When true, pass the full step/event payload into the headless wake_agent prompt")
            },
            "secret_env_bindings" to buildJsonObject {
                put("type", "object")
                put("description", "Optional map of ENV_VAR -> vault secret_name injected into script steps and auto-redacted")
            },
            "max_steps" to buildJsonObject {
                put("type", "integer")
                put("description", "Max tool-loop steps per headless wake_agent run (1..32)")
            },
            "max_runs_per_hour" to buildJsonObject {
                put("type", "integer")
                put("description", "Rate limit: max headless wake_agent runs per hour")
            },
            "daily_token_budget" to buildJsonObject {
                put("type", "integer")
                put("description", "Daily input+output token cap for headless wake_agent runs")
            },
            "daily_cost_usd_cap" to buildJsonObject {
                put("type", "number")
                put("description", "Daily USD spend cap for headless wake_agent runs")
            },
            "allowed_senders" to buildJsonObject {
                put("type", "array")
                put("description", "Optional allowlist of trigger/event sender IDs permitted to wake the agent")
                put("items", buildJsonObject { put("type", "string") })
            },
            "max_recursion_depth" to buildJsonObject {
                put("type", "integer")
                put("description", "Max nested routine-trigger recursion depth")
            },
            "circuit_breaker_threshold" to buildJsonObject {
                put("type", "integer")
                put("description", "Consecutive failures before pausing with cooldown (default 5)")
            },
            "circuit_breaker_cooldown_secs" to buildJsonObject {
                put("type", "integer")
                put("description", "Base cooldown seconds when circuit breaker trips (default 300)")
            },
            "routine_id" to daemonStrProp("Optional explicit routine ID to update an existing schedule"),
            "daemon_id" to daemonStrProp("Optional paired daemon node ID or label"),
        ),
        required = listOf("name"),
    )

    override suspend fun invoke(ctx: ToolContext, args: JsonObject): ToolOutcome {
        if (!bridge.supported) return ToolOutcome.Error("daemon_unsupported", "Daemon bridge is not available.")
        val target = resolveTargetDaemon(store, args["daemon_id"]?.jsonPrimitive?.contentOrNull) ?: return noDaemonError()
        val scheduleName = args["name"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
        if (scheduleName.isEmpty()) {
            return ToolOutcome.Error("invalid_args", "name is required")
        }

        val nowMs = clock.nowMillis()
        val delayMinutes = args["delay_minutes"]?.jsonPrimitive?.doubleOrNull
        val runAtIso = args["run_at_iso"]?.jsonPrimitive?.contentOrNull?.trim()?.takeIf { it.isNotEmpty() }
        val rawCron = args["cron_expr"]?.jsonPrimitive?.contentOrNull?.trim()?.takeIf { it.isNotEmpty() }

        val oneShotTriggerMs: Long? = when {
            delayMinutes != null && delayMinutes > 0.0 -> nowMs + (delayMinutes * 60_000.0).toLong().coerceAtLeast(10_000L)
            runAtIso != null -> runCatching { Instant.parse(runAtIso).toEpochMilliseconds() }.getOrNull()
                ?: return ToolOutcome.Error("invalid_args", "run_at_iso must be valid ISO-8601 UTC (e.g. 2026-12-21T10:30:00Z)")
            else -> null
        }

        val effectiveCronExpr = when {
            oneShotTriggerMs != null -> "once:$oneShotTriggerMs"
            rawCron != null -> rawCron
            else -> return ToolOutcome.Error("invalid_args", "Provide delay_minutes, run_at_iso, or cron_expr")
        }

        val timezone = args["timezone"]?.jsonPrimitive?.contentOrNull?.trim()?.takeIf { it.isNotEmpty() }
            ?: runCatching { TimeZone.currentSystemDefault().id }.getOrDefault("UTC")
        val routineId = args["routine_id"]?.jsonPrimitive?.contentOrNull?.trim()?.takeIf { it.isNotEmpty() }
            ?: "sched_${store.newId().take(12)}"

        val steps = buildScheduleSteps(args, scheduleName)
        validateScheduleSteps(steps)?.let { return it }

        if (oneShotTriggerMs != null) {
            missingCapabilityError(target, "schedules.once", "one-shot timers (once:<epoch_ms>)")?.let { return it }
        }
        val usesHttpFetch = steps.any { (it as? JsonObject)?.get("kind")?.jsonPrimitive?.contentOrNull == "http_fetch" }
        if (usesHttpFetch) {
            // `routines.http_fetch` (v0.2.0+) and `schedules.once` (late 0.1.0+) both guarantee `http_fetch` step support.
            val caps = parseCachedCapabilities(target)
            if (caps != null && "routines.http_fetch" !in caps && "schedules.once" !in caps) {
                missingCapabilityError(target, "routines.http_fetch", "scheduled http_fetch steps")?.let { return it }
            }
        }
        val usesScript = steps.any { (it as? JsonObject)?.get("kind")?.jsonPrimitive?.contentOrNull == "script" }
        if (usesScript) {
            missingCapabilityError(target, "workspace.scripts", "scheduled saved scripts")?.let { return it }
        }

        val rawNotifyOn = args["notify_on"]?.jsonPrimitive?.contentOrNull?.trim()?.lowercase()
            ?: args["notify_policy"]?.jsonPrimitive?.contentOrNull?.trim()?.lowercase()
        val effectiveNotifyPolicy = when (rawNotifyOn) {
            "action_or_error", "action_only" -> "action_or_error"
            "every_run" -> "every_run"
            "errors_only" -> "errors_only"
            else -> if (usesScript && oneShotTriggerMs == null) "action_or_error" else "every_run"
        }

        val effectivePriority = when (args["priority"]?.jsonPrimitive?.contentOrNull?.trim()?.lowercase()) {
            "high" -> "high"
            "low" -> "low"
            else -> "medium"
        }
        val effectiveMaxStoredRuns = (args["max_stored_runs"]?.jsonPrimitive?.intOrNull ?: 50).coerceIn(1, 1000)
        val noopMarker = args["noop_marker"]?.jsonPrimitive?.contentOrNull?.trim()?.takeIf { it.isNotEmpty() }
        val oneShotOnAction = args["one_shot_on_action"]?.jsonPrimitive?.booleanOrNull ?: false
        val idempotencyKey = args["idempotency_key"]?.jsonPrimitive?.contentOrNull?.trim()?.takeIf { it.isNotEmpty() }

        val originChatId = args["origin_chat_id"]?.jsonPrimitive?.contentOrNull?.trim()?.takeIf { it.isNotEmpty() }
            ?: ctx.chatId.value
        val secretEnvBindings = when (
            val parsedBindings = parseJsonObjectParam(
                args["secret_env_bindings"] ?: args["secretEnvBindings"],
                "secret_env_bindings",
            )
        ) {
            is Outcome.Failure -> return ToolOutcome.Error("invalid_args", parsedBindings.error.detail ?: parsedBindings.error.messageKey)
            is Outcome.Success -> parsedBindings.value
        }

        val rpcParams = buildJsonObject {
            put("routine_id", routineId)
            put("space_id", ctx.spaceId.value)
            put("origin_chat_id", originChatId)
            put("name", scheduleName)
            put("cron_expr", effectiveCronExpr)
            put("timezone", timezone)
            put("missed_policy", "coalesce_latest")
            put("notify_policy", effectiveNotifyPolicy)
            put("priority", effectivePriority)
            put("max_stored_runs", effectiveMaxStoredRuns)
            if (noopMarker != null) put("noop_marker", noopMarker)
            if (oneShotOnAction) put("one_shot_on_action", true)
            if (idempotencyKey != null) put("idempotency_key", idempotencyKey)
            args["action_mode"]?.jsonPrimitive?.contentOrNull?.trim()?.takeIf { it.isNotEmpty() }?.let { put("action_mode", it) }
            args["target_thread"]?.jsonPrimitive?.contentOrNull?.trim()?.takeIf { it.isNotEmpty() }?.let { put("target_thread", it) }
            args["target_chat_id"]?.jsonPrimitive?.contentOrNull?.trim()?.takeIf { it.isNotEmpty() }?.let { put("target_chat_id", it) }
            args["effort"]?.jsonPrimitive?.contentOrNull?.trim()?.takeIf { it.isNotEmpty() }?.let { put("effort", it) }
            args["system_prompt"]?.jsonPrimitive?.contentOrNull?.trim()?.takeIf { it.isNotEmpty() }?.let { put("system_prompt", it) }
            args["pass_event_payload"]?.jsonPrimitive?.booleanOrNull?.let { put("pass_event_payload", it) }
            secretEnvBindings?.let { put("secret_env_bindings", it) }
            args["max_steps"]?.jsonPrimitive?.intOrNull?.let { put("max_steps", it) }
            args["max_runs_per_hour"]?.jsonPrimitive?.intOrNull?.let { put("max_runs_per_hour", it) }
            args["daily_token_budget"]?.jsonPrimitive?.longOrNull?.let { put("daily_token_budget", it) }
            args["daily_cost_usd_cap"]?.jsonPrimitive?.doubleOrNull?.let { put("daily_cost_usd_cap", it) }
            (args["allowed_senders"] as? JsonArray)?.let { put("allowed_senders", it) }
            args["max_recursion_depth"]?.jsonPrimitive?.intOrNull?.let { put("max_recursion_depth", it) }
            args["circuit_breaker_threshold"]?.jsonPrimitive?.intOrNull?.let { put("circuit_breaker_threshold", it) }
            args["circuit_breaker_cooldown_secs"]?.jsonPrimitive?.longOrNull?.let { put("circuit_breaker_cooldown_secs", it) }
            put("steps", steps)
            put("enabled", true)
        }

        if (ctx.isTainted) {
            return ToolOutcome.ProposedEffect(
                request = EffectRequest(
                    spaceId = ctx.spaceId,
                    runId = ctx.runId,
                    kind = KIND_DAEMON_SCHEDULE_CREATE,
                    tool = name,
                    target = "${target.label}/$routineId",
                    args = buildJsonObject {
                        put("daemon_id", target.id)
                        put("rpc_params", rpcParams)
                        oneShotTriggerMs?.let { put("trigger_at_ms", it) }
                        put("name", scheduleName)
                    },
                    trustedTarget = false,
                    autoApproveTrusted = false,
                ),
                displaySummary = "Create 24/7 daemon schedule '$scheduleName' on ${target.label}",
            )
        }

        return when (val res = bridge.callRpc(target.id, "routines.upsert", rpcParams)) {
            is Outcome.Failure -> daemonRpcError("daemon_rpc_failed", res.error)
            is Outcome.Success -> {
                if (oneShotTriggerMs != null) {
                    runCatching { onLocalWakeScheduled?.invoke(routineId, scheduleName, oneShotTriggerMs) }
                }
                ToolOutcome.Result(
                    data = buildJsonObject {
                        put("routine_id", routineId)
                        put("daemon_id", target.id)
                        put("daemon_label", target.label)
                        put("origin_chat_id", ctx.chatId.value)
                        put("name", scheduleName)
                        put("schedule", effectiveCronExpr)
                        put("timezone", timezone)
                        oneShotTriggerMs?.let { put("trigger_at_ms", it) }
                        put("saved", true)
                    },
                    displayText = "Scheduled '$scheduleName' ($effectiveCronExpr) on daemon ${target.label} (results will deliver back to this chat).",
                    tainted = false,
                )
            }
        }
    }

    private fun buildScheduleSteps(args: JsonObject, fallbackName: String): JsonArray {
        val explicitSteps = args["steps"] as? JsonArray
        if (explicitSteps != null && explicitSteps.isNotEmpty()) return explicitSteps

        val fetchUrl = args["fetch_url"]?.jsonPrimitive?.contentOrNull?.trim()?.takeIf { it.isNotEmpty() }
        val scriptId = args["script_id"]?.jsonPrimitive?.contentOrNull?.trim()?.takeIf { it.isNotEmpty() }
        val scriptArgs = (parseJsonObjectParam(args["script_args"], "script_args") as? Outcome.Success)?.value ?: JsonObject(emptyMap())
        val message = args["message"]?.jsonPrimitive?.contentOrNull?.trim()?.takeIf { it.isNotEmpty() }
        val prompt = args["prompt"]?.jsonPrimitive?.contentOrNull?.trim()?.takeIf { it.isNotEmpty() }
        val provider = args["provider"]?.jsonPrimitive?.contentOrNull?.trim()?.takeIf { it.isNotEmpty() }
        val model = args["model"]?.jsonPrimitive?.contentOrNull?.trim()?.takeIf { it.isNotEmpty() }

        return buildJsonArray {
            if (scriptId != null) {
                add(buildJsonObject {
                    put("kind", "script")
                    put("script_id", scriptId)
                    put("arguments", scriptArgs)
                })
            }
            if (fetchUrl != null) {
                val jsonPath = args["json_path"]?.jsonPrimitive?.contentOrNull?.trim()?.takeIf { it.isNotEmpty() }
                add(buildJsonObject {
                    put("kind", "http_fetch")
                    put("url", fetchUrl)
                    if (jsonPath != null) put("json_path", jsonPath)
                })
            }
            val hasDataStep = scriptId != null || fetchUrl != null
            if (prompt != null && provider != null) {
                add(buildJsonObject {
                    put("kind", "llm")
                    put("prompt", prompt)
                    put("provider", provider)
                    if (model != null) put("model", model)
                })
            } else if (message != null) {
                add(buildJsonObject {
                    put("kind", "template")
                    put("prompt", message)
                })
            } else if (prompt != null && hasDataStep) {
                add(buildJsonObject {
                    put("kind", "template")
                    put("prompt", "$prompt\n\nLive result:\n{{prev}}")
                })
            } else if (prompt != null) {
                add(buildJsonObject {
                    put("kind", "template")
                    put("prompt", prompt)
                })
            } else if (scriptId != null && fetchUrl == null) {
                // Keep direct script output unwrapped so daemon no-op detection and clean human summary formatting apply directly.
            } else if (hasDataStep) {
                add(buildJsonObject {
                    put("kind", "template")
                    put("prompt", "$fallbackName:\n{{prev}}")
                })
            } else {
                add(buildJsonObject {
                    put("kind", "template")
                    put("prompt", fallbackName)
                })
            }
        }
    }

    private fun validateScheduleSteps(steps: JsonArray): ToolOutcome.Error? {
        if (steps.isEmpty()) {
            return ToolOutcome.Error("invalid_args", "schedule must include at least one step")
        }
        steps.forEachIndexed { idx, el ->
            val obj = el as? JsonObject
                ?: return ToolOutcome.Error("invalid_args", "step $idx must be a JSON object")
            val kind = obj["kind"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
            if (kind !in SUPPORTED_DAEMON_ROUTINE_STEP_KINDS) {
                return ToolOutcome.Error(
                    "invalid_args",
                    "unsupported routine step kind '$kind' at step $idx (supported: ${SUPPORTED_DAEMON_ROUTINE_STEP_KINDS.joinToString(", ")})",
                )
            }
            if (kind == "http_fetch") {
                val url = obj["url"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
                if (url.isEmpty() || (!url.startsWith("https://", ignoreCase = true) && "{{prev}}" !in url)) {
                    return ToolOutcome.Error("invalid_args", "http_fetch step $idx requires a public https:// URL")
                }
            }
        }
        return null
    }
}

/** Lists all 24/7 schedules & routines registered on the paired `kira-daemon` server. */
class DaemonScheduleListTool(
    private val store: KiraStore,
    private val bridge: DaemonBridgePort,
) : KiraTool {
    override val name = "daemon_schedule_list"
    override val description = "List all 24/7 schedules and routines configured on the paired kira-daemon server."
    override val effectClass = EffectClass.EXTERNAL_READ
    override val scope = ToolScope.DAEMON
    override val untrustedByDefault = false
    override val inputSchema = daemonObjSchema(
        mapOf(
            "daemon_id" to daemonStrProp("Optional paired daemon node ID or label"),
        ),
    )

    override suspend fun invoke(ctx: ToolContext, args: JsonObject): ToolOutcome {
        if (!bridge.supported) return ToolOutcome.Error("daemon_unsupported", "Daemon bridge is not available.")
        val target = resolveTargetDaemon(store, args["daemon_id"]?.jsonPrimitive?.contentOrNull) ?: return noDaemonError()
        return when (val res = bridge.callRpc(target.id, "routines.list", JsonObject(emptyMap()))) {
            is Outcome.Failure -> daemonRpcError("daemon_rpc_failed", res.error)
            is Outcome.Success -> ToolOutcome.Result(
                data = buildJsonObject {
                    put("daemon_id", target.id)
                    put("daemon_label", target.label)
                    put("routines", res.value["routines"] ?: JsonArray(emptyList()))
                },
                displayText = "Listed daemon schedules on ${target.label}.",
                tainted = false,
            )
        }
    }
}

/** Deletes a 24/7 schedule / routine from the paired `kira-daemon` server. */
class DaemonScheduleDeleteTool(
    private val store: KiraStore,
    private val bridge: DaemonBridgePort,
) : KiraTool {
    override val name = "daemon_schedule_delete"
    override val description = "Delete a 24/7 schedule or routine from the paired kira-daemon server by routine_id."
    override val effectClass = EffectClass.LOCAL_WRITE
    override val scope = ToolScope.DAEMON
    override val untrustedByDefault = false
    override val inputSchema = daemonObjSchema(
        mapOf(
            "routine_id" to daemonStrProp("Routine/schedule ID to delete"),
            "daemon_id" to daemonStrProp("Optional paired daemon node ID or label"),
        ),
        required = listOf("routine_id"),
    )

    override suspend fun invoke(ctx: ToolContext, args: JsonObject): ToolOutcome {
        if (!bridge.supported) return ToolOutcome.Error("daemon_unsupported", "Daemon bridge is not available.")
        val target = resolveTargetDaemon(store, args["daemon_id"]?.jsonPrimitive?.contentOrNull) ?: return noDaemonError()
        val routineId = args["routine_id"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
        if (routineId.isEmpty()) return ToolOutcome.Error("invalid_args", "routine_id is required")

        if (ctx.isTainted) {
            return ToolOutcome.ProposedEffect(
                request = EffectRequest(
                    spaceId = ctx.spaceId,
                    runId = ctx.runId,
                    kind = KIND_DAEMON_SCHEDULE_DELETE,
                    tool = name,
                    target = "${target.label}/$routineId",
                    args = buildJsonObject {
                        put("daemon_id", target.id)
                        put("routine_id", routineId)
                    },
                    trustedTarget = false,
                    autoApproveTrusted = false,
                ),
                displaySummary = "Delete daemon schedule '$routineId' on ${target.label}",
            )
        }

        return when (val res = bridge.callRpc(target.id, "routines.delete", buildJsonObject { put("routine_id", routineId) })) {
            is Outcome.Failure -> daemonRpcError("daemon_rpc_failed", res.error)
            is Outcome.Success -> ToolOutcome.Result(
                data = res.value,
                displayText = "Deleted daemon schedule '$routineId' on ${target.label}.",
                tainted = false,
            )
        }
    }
}

/** Triggers a paired `kira-daemon` routine immediately and returns its output. */
class DaemonRoutineRunTool(
    private val store: KiraStore,
    private val bridge: DaemonBridgePort,
) : KiraTool {
    override val name = "daemon_routine_run"
    override val description = "Trigger an existing 24/7 daemon routine/schedule immediately on the paired kira-daemon server and return its output."
    override val effectClass = EffectClass.EXTERNAL_WRITE
    override val scope = ToolScope.DAEMON
    override val inputSchema = daemonObjSchema(
        mapOf(
            "routine_id" to daemonStrProp("Routine ID to trigger now"),
            "daemon_id" to daemonStrProp("Optional paired daemon node ID or label"),
        ),
        required = listOf("routine_id"),
    )

    override suspend fun invoke(ctx: ToolContext, args: JsonObject): ToolOutcome {
        if (!bridge.supported) return ToolOutcome.Error("daemon_unsupported", "Daemon bridge is not available.")
        val target = resolveTargetDaemon(store, args["daemon_id"]?.jsonPrimitive?.contentOrNull) ?: return noDaemonError()
        val routineId = args["routine_id"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
        if (routineId.isEmpty()) return ToolOutcome.Error("invalid_args", "routine_id is required")

        return ToolOutcome.ProposedEffect(
            request = EffectRequest(
                spaceId = ctx.spaceId,
                runId = ctx.runId,
                kind = KIND_DAEMON_ROUTINE_RUN,
                tool = name,
                target = "${target.label}/$routineId",
                args = buildJsonObject {
                    put("daemon_id", target.id)
                    put("routine_id", routineId)
                },
                trustedTarget = !ctx.isTainted,
                autoApproveTrusted = !ctx.isTainted,
            ),
            displaySummary = "Run daemon routine '$routineId' on ${target.label}",
        )
    }
}

/** Lists files and folders in the paired `kira-daemon` workspace directory. */
class DaemonFsListTool(
    private val store: KiraStore,
    private val bridge: DaemonBridgePort,
) : KiraTool {
    override val name = "daemon_fs_list"
    override val description = "List files and directories inside the paired kira-daemon server's workspace."
    override val effectClass = EffectClass.EXTERNAL_READ
    override val scope = ToolScope.DAEMON
    override val untrustedByDefault = true
    override val inputSchema = daemonObjSchema(
        mapOf(
            "path" to daemonStrProp("Relative or workspace-scoped directory path (default '.')"),
            "limit" to buildJsonObject {
                put("type", "integer")
                put("description", "Max entries to return (1..200, default 80)")
            },
            "daemon_id" to daemonStrProp("Optional paired daemon node ID or label"),
        ),
    )

    override suspend fun invoke(ctx: ToolContext, args: JsonObject): ToolOutcome {
        if (!bridge.supported) return ToolOutcome.Error("daemon_unsupported", "Daemon bridge is not available.")
        val target = resolveTargetDaemon(store, args["daemon_id"]?.jsonPrimitive?.contentOrNull) ?: return noDaemonError()
        missingCapabilityError(target, "workspace.fs", "workspace file listing (fs.list)")?.let { return it }
        val params = buildJsonObject {
            put("path", args["path"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty().ifEmpty { "." })
            args["limit"]?.jsonPrimitive?.intOrNull?.let { put("limit", it.coerceIn(1, 200)) }
        }
        return when (val res = bridge.callRpc(target.id, "fs.list", params)) {
            is Outcome.Failure -> daemonRpcError("daemon_fs_error", res.error)
            is Outcome.Success -> ToolOutcome.Result(
                data = res.value,
                displayText = "Listed workspace files on ${target.label}.",
                tainted = true,
                taintSource = TaintSource.MCP_TOOL,
            )
        }
    }
}

/** Reads a UTF-8 text file inside the paired `kira-daemon` workspace (private keys/vault blocked server-side). */
class DaemonFsReadTool(
    private val store: KiraStore,
    private val bridge: DaemonBridgePort,
) : KiraTool {
    override val name = "daemon_fs_read"
    override val description = "Read a UTF-8 text file from the paired kira-daemon server's workspace (up to 32 KiB)."
    override val effectClass = EffectClass.EXTERNAL_READ
    override val scope = ToolScope.DAEMON
    override val untrustedByDefault = true
    override val inputSchema = daemonObjSchema(
        mapOf(
            "path" to daemonStrProp("File path inside the daemon workspace"),
            "max_bytes" to buildJsonObject {
                put("type", "integer")
                put("description", "Maximum bytes to read (256..131072, default 32768)")
            },
            "daemon_id" to daemonStrProp("Optional paired daemon node ID or label"),
        ),
        required = listOf("path"),
    )

    override suspend fun invoke(ctx: ToolContext, args: JsonObject): ToolOutcome {
        if (!bridge.supported) return ToolOutcome.Error("daemon_unsupported", "Daemon bridge is not available.")
        val target = resolveTargetDaemon(store, args["daemon_id"]?.jsonPrimitive?.contentOrNull) ?: return noDaemonError()
        missingCapabilityError(target, "workspace.fs", "workspace file reading (fs.read)")?.let { return it }
        val path = args["path"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
        if (path.isEmpty()) return ToolOutcome.Error("invalid_args", "path is required")
        val params = buildJsonObject {
            put("path", path)
            args["max_bytes"]?.jsonPrimitive?.intOrNull?.let { put("max_bytes", it.coerceIn(256, 131_072)) }
        }
        return when (val res = bridge.callRpc(target.id, "fs.read", params)) {
            is Outcome.Failure -> daemonRpcError("daemon_fs_error", res.error)
            is Outcome.Success -> ToolOutcome.Result(
                data = res.value,
                displayText = "Read $path from ${target.label}.",
                tainted = true,
                taintSource = TaintSource.MCP_TOOL,
            )
        }
    }
}

/**
 * Executes a shell command inside the paired `kira-daemon` workspace.
 * Strictly `EffectClass.EXTERNAL_WRITE`: ALWAYS routes through Kira's `EffectGateway` user approval flow!
 */
class DaemonWorkspaceExecTool(
    private val store: KiraStore,
    private val bridge: DaemonBridgePort,
) : KiraTool {
    override val name = "daemon_workspace_exec"
    override val description = "Run a bounded shell command inside the paired kira-daemon workspace (requires user approval unless a standing rule exists)."
    override val effectClass = EffectClass.EXTERNAL_WRITE
    override val scope = ToolScope.DAEMON
    override val inputSchema = daemonObjSchema(
        mapOf(
            "command" to daemonStrProp("Single shell command to execute on the paired daemon host"),
            "commands" to buildJsonObject {
                put("type", "array")
                put("description", "Optional list of shell commands to execute sequentially in one call (max 16)")
                put("items", buildJsonObject { put("type", "string") })
            },
            "cwd" to daemonStrProp("Optional working directory inside the workspace (default '.')"),
            "timeout_secs" to buildJsonObject {
                put("type", "integer")
                put("description", "Execution timeout in seconds (1..600, default 30)")
            },
            "background" to buildJsonObject {
                put("type", "boolean")
                put("description", "When true, run command asynchronously and return a job_id immediately (poll/tail/kill via daemon_exec_status)")
            },
            "daemon_id" to daemonStrProp("Optional paired daemon node ID or label"),
        ),
    )

    override suspend fun invoke(ctx: ToolContext, args: JsonObject): ToolOutcome {
        if (!bridge.supported) return ToolOutcome.Error("daemon_unsupported", "Daemon bridge is not available.")
        val target = resolveTargetDaemon(store, args["daemon_id"]?.jsonPrimitive?.contentOrNull) ?: return noDaemonError()
        missingCapabilityError(target, "workspace.exec", "remote shell execution (workspace.exec)")?.let { return it }
        val singleCmd = args["command"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
        val multiCmds = (args["commands"] as? JsonArray)?.mapNotNull { el ->
            val prim = el as? JsonPrimitive ?: return ToolOutcome.Error("invalid_args", "commands entries must be strings")
            if (!prim.isString) return ToolOutcome.Error("invalid_args", "commands entries must be strings")
            prim.content.trim().takeIf { it.isNotEmpty() }
        }.orEmpty()
        if (multiCmds.size > 16) {
            return ToolOutcome.Error("invalid_args", "commands supports at most 16 commands per call")
        }
        val command = when {
            singleCmd.isNotEmpty() -> singleCmd
            multiCmds.isNotEmpty() -> multiCmds.joinToString(" && ")
            else -> return ToolOutcome.Error("invalid_args", "command or commands is required")
        }
        if (command.length > 4_096) {
            return ToolOutcome.Error("invalid_args", "combined command exceeds 4,096 characters")
        }
        val cwd = args["cwd"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty().ifEmpty { "." }
        val timeoutSecs = (args["timeout_secs"]?.jsonPrimitive?.intOrNull ?: 30).coerceIn(1, 600)
        val background = args["background"]?.jsonPrimitive?.booleanOrNull ?: false
        val fullAuto = isFullAutonomyForDaemon(store, target.id) && !ctx.isTainted

        return ToolOutcome.ProposedEffect(
            request = EffectRequest(
                spaceId = ctx.spaceId,
                runId = ctx.runId,
                kind = KIND_DAEMON_EXEC,
                tool = name,
                target = target.label.ifBlank { target.id },
                args = buildJsonObject {
                    put("daemon_id", target.id)
                    put("command", command)
                    put("cwd", cwd)
                    put("timeout_secs", timeoutSecs)
                    if (background) put("background", true)
                },
                trustedTarget = fullAuto,
                autoApproveTrusted = fullAuto,
            ),
            displaySummary = "Run command on ${target.label}: ${command.take(90)}",
        )
    }
}

/** Lists hosted MCP servers (and optional tools of a specific server) running on the paired `kira-daemon`. */
class DaemonMcpListTool(
    private val store: KiraStore,
    private val bridge: DaemonBridgePort,
) : KiraTool {
    override val name = "daemon_mcp_list"
    override val description = "List MCP servers hosted on the paired kira-daemon server, or list the tools exposed by a specific hosted MCP server_id."
    override val effectClass = EffectClass.EXTERNAL_READ
    override val scope = ToolScope.DAEMON
    override val untrustedByDefault = false
    override val inputSchema = daemonObjSchema(
        mapOf(
            "server_id" to daemonStrProp("Optional hosted MCP server_id to list its tools; omit to list all hosted MCP servers"),
            "daemon_id" to daemonStrProp("Optional paired daemon node ID or label"),
        ),
    )

    override suspend fun invoke(ctx: ToolContext, args: JsonObject): ToolOutcome {
        if (!bridge.supported) return ToolOutcome.Error("daemon_unsupported", "Daemon bridge is not available.")
        val target = resolveTargetDaemon(store, args["daemon_id"]?.jsonPrimitive?.contentOrNull) ?: return noDaemonError()
        val serverId = args["server_id"]?.jsonPrimitive?.contentOrNull?.trim()?.takeIf { it.isNotEmpty() }
        val res = if (serverId != null) {
            bridge.callRpc(target.id, "mcp.list_tools", buildJsonObject { put("server_id", serverId) })
        } else {
            bridge.callRpc(target.id, "mcp.list_servers", JsonObject(emptyMap()))
        }
        return when (res) {
            is Outcome.Failure -> daemonRpcError("daemon_mcp_error", res.error)
            is Outcome.Success -> ToolOutcome.Result(
                data = buildJsonObject {
                    put("daemon_id", target.id)
                    if (serverId != null) put("server_id", serverId)
                    put("result", res.value)
                },
                displayText = if (serverId != null) "Listed tools for hosted MCP '$serverId'." else "Listed hosted MCP servers on ${target.label}.",
                tainted = false,
            )
        }
    }
}

/** Calls a tool on a hosted MCP server running on the paired `kira-daemon` (routed through `EffectGateway`). */
class DaemonMcpCallTool(
    private val store: KiraStore,
    private val bridge: DaemonBridgePort,
) : KiraTool {
    override val name = "daemon_mcp_call"
    override val description = "Invoke a tool on a hosted MCP server running inside the paired kira-daemon server."
    override val effectClass = EffectClass.EXTERNAL_WRITE
    override val scope = ToolScope.DAEMON
    override val inputSchema = daemonObjSchema(
        mapOf(
            "server_id" to daemonStrProp("Hosted MCP server_id on the daemon"),
            "tool_name" to daemonStrProp("MCP tool name to call"),
            "arguments" to buildJsonObject {
                put("type", "object")
                put("description", "JSON arguments object for the MCP tool")
            },
            "daemon_id" to daemonStrProp("Optional paired daemon node ID or label"),
        ),
        required = listOf("server_id", "tool_name"),
    )

    override suspend fun invoke(ctx: ToolContext, args: JsonObject): ToolOutcome {
        if (!bridge.supported) return ToolOutcome.Error("daemon_unsupported", "Daemon bridge is not available.")
        val target = resolveTargetDaemon(store, args["daemon_id"]?.jsonPrimitive?.contentOrNull) ?: return noDaemonError()
        val serverId = args["server_id"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
        val toolName = args["tool_name"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
        if (serverId.isEmpty() || toolName.isEmpty()) {
            return ToolOutcome.Error("invalid_args", "server_id and tool_name are required")
        }
        val toolArgs = (parseJsonObjectParam(args["arguments"], "arguments") as? Outcome.Success)?.value ?: JsonObject(emptyMap())
        val fullAuto = isFullAutonomyForDaemon(store, target.id) && !ctx.isTainted
        return ToolOutcome.ProposedEffect(
            request = EffectRequest(
                spaceId = ctx.spaceId,
                runId = ctx.runId,
                kind = KIND_DAEMON_MCP_CALL,
                tool = name,
                target = "${target.label}/$serverId/$toolName",
                args = buildJsonObject {
                    put("daemon_id", target.id)
                    put("server_id", serverId)
                    put("tool_name", toolName)
                    put("arguments", toolArgs)
                },
                trustedTarget = fullAuto,
                autoApproveTrusted = fullAuto,
            ),
            displaySummary = "Call hosted MCP $serverId/$toolName on ${target.label}",
        )
    }
}

internal fun isFullAutonomyForDaemon(store: KiraStore, daemonId: String): Boolean {
    val perDaemon = store.settings.get("daemon.full_autonomy.$daemonId")
    if (perDaemon != null) return perDaemon == "true"
    return store.settings.get(FULL_AUTONOMY_MASTER_SETTING) == "true"
}

internal val daemonEffectJson = Json { ignoreUnknownKeys = true }

fun daemonExecEffectExecutor(bridge: DaemonBridgePort): EffectExecutor = EffectExecutor { eff ->
    val args = runCatching { daemonEffectJson.parseToJsonElement(eff.ceoJson).jsonObject["args"]?.jsonObject }.getOrNull()
        ?: return@EffectExecutor DispatchResult.Failed("missing daemon.exec args")
    val daemonId = args["daemon_id"]?.jsonPrimitive?.contentOrNull.orEmpty()
    val command = args["command"]?.jsonPrimitive?.contentOrNull.orEmpty()
    if (daemonId.isBlank() || command.isBlank()) return@EffectExecutor DispatchResult.Failed("missing daemon_id or command")
    val params = buildJsonObject {
        put("command", command)
        args["cwd"]?.jsonPrimitive?.contentOrNull?.let { put("cwd", it) }
        args["timeout_secs"]?.jsonPrimitive?.intOrNull?.let { put("timeout_secs", it) }
        args["background"]?.jsonPrimitive?.booleanOrNull?.let { if (it) put("background", true) }
    }
    when (val res = bridge.callRpc(daemonId, "workspace.exec", params)) {
        is Outcome.Failure -> DispatchResult.Failed(res.error.detail ?: res.error.messageKey)
        is Outcome.Success -> DispatchResult.Succeeded(res.value.toString().take(3_500))
    }
}

fun daemonRoutineRunEffectExecutor(bridge: DaemonBridgePort): EffectExecutor = EffectExecutor { eff ->
    val args = runCatching { daemonEffectJson.parseToJsonElement(eff.ceoJson).jsonObject["args"]?.jsonObject }.getOrNull()
        ?: return@EffectExecutor DispatchResult.Failed("missing daemon.routine_run args")
    val daemonId = args["daemon_id"]?.jsonPrimitive?.contentOrNull.orEmpty()
    val routineId = args["routine_id"]?.jsonPrimitive?.contentOrNull.orEmpty()
    if (daemonId.isBlank() || routineId.isBlank()) return@EffectExecutor DispatchResult.Failed("missing daemon_id or routine_id")
    when (val res = bridge.callRpc(daemonId, "routines.trigger_now", buildJsonObject { put("routine_id", routineId) })) {
        is Outcome.Failure -> DispatchResult.Failed(res.error.detail ?: res.error.messageKey)
        is Outcome.Success -> DispatchResult.Succeeded(res.value.toString().take(3_500))
    }
}

fun daemonMcpCallEffectExecutor(bridge: DaemonBridgePort): EffectExecutor = EffectExecutor { eff ->
    val args = runCatching { daemonEffectJson.parseToJsonElement(eff.ceoJson).jsonObject["args"]?.jsonObject }.getOrNull()
        ?: return@EffectExecutor DispatchResult.Failed("missing daemon.mcp_call args")
    val daemonId = args["daemon_id"]?.jsonPrimitive?.contentOrNull.orEmpty()
    val serverId = args["server_id"]?.jsonPrimitive?.contentOrNull.orEmpty()
    val toolName = args["tool_name"]?.jsonPrimitive?.contentOrNull.orEmpty()
    val toolArgs = (parseJsonObjectParam(args["arguments"], "arguments") as? Outcome.Success)?.value ?: JsonObject(emptyMap())
    if (daemonId.isBlank() || serverId.isBlank() || toolName.isBlank()) {
        return@EffectExecutor DispatchResult.Failed("missing daemon_id, server_id, or tool_name")
    }
    val params = buildJsonObject {
        put("server_id", serverId)
        put("tool_name", toolName)
        put("arguments", toolArgs)
    }
    when (val res = bridge.callRpc(daemonId, "mcp.call_tool", params)) {
        is Outcome.Failure -> DispatchResult.Failed(res.error.detail ?: res.error.messageKey)
        is Outcome.Success -> DispatchResult.Succeeded(res.value.toString().take(3_500))
    }
}

fun daemonScheduleCreateEffectExecutor(
    bridge: DaemonBridgePort,
    onLocalWakeScheduled: (suspend (routineId: String, title: String, triggerAtMs: Long) -> Unit)? = null,
): EffectExecutor = EffectExecutor { eff ->
    val args = runCatching { daemonEffectJson.parseToJsonElement(eff.ceoJson).jsonObject["args"]?.jsonObject }.getOrNull()
        ?: return@EffectExecutor DispatchResult.Failed("missing daemon.schedule_create args")
    val daemonId = args["daemon_id"]?.jsonPrimitive?.contentOrNull.orEmpty()
    val rpcParams = args["rpc_params"] as? JsonObject
        ?: return@EffectExecutor DispatchResult.Failed("missing rpc_params")
    when (val res = bridge.callRpc(daemonId, "routines.upsert", rpcParams)) {
        is Outcome.Failure -> DispatchResult.Failed(res.error.detail ?: res.error.messageKey)
        is Outcome.Success -> {
            val triggerAt = args["trigger_at_ms"]?.jsonPrimitive?.longOrNull
            val routineId = rpcParams["routine_id"]?.jsonPrimitive?.contentOrNull.orEmpty()
            val name = args["name"]?.jsonPrimitive?.contentOrNull ?: routineId
            if (triggerAt != null && routineId.isNotBlank()) {
                runCatching { onLocalWakeScheduled?.invoke(routineId, name, triggerAt) }
            }
            DispatchResult.Succeeded(res.value.toString().take(2_000))
        }
    }
}

fun daemonScheduleDeleteEffectExecutor(bridge: DaemonBridgePort): EffectExecutor = EffectExecutor { eff ->
    val args = runCatching { daemonEffectJson.parseToJsonElement(eff.ceoJson).jsonObject["args"]?.jsonObject }.getOrNull()
        ?: return@EffectExecutor DispatchResult.Failed("missing daemon.schedule_delete args")
    val daemonId = args["daemon_id"]?.jsonPrimitive?.contentOrNull.orEmpty()
    val routineId = args["routine_id"]?.jsonPrimitive?.contentOrNull.orEmpty()
    if (daemonId.isBlank() || routineId.isBlank()) return@EffectExecutor DispatchResult.Failed("missing daemon_id or routine_id")
    when (val res = bridge.callRpc(daemonId, "routines.delete", buildJsonObject { put("routine_id", routineId) })) {
        is Outcome.Failure -> DispatchResult.Failed(res.error.detail ?: res.error.messageKey)
        is Outcome.Success -> DispatchResult.Succeeded(res.value.toString().take(2_000))
    }
}

class DaemonRoutineUpdateTool(
    private val store: KiraStore,
    private val bridge: DaemonBridgePort,
) : KiraTool {
    override val name = "daemon_routine_update"
    override val description = "Patch an existing 24/7 daemon schedule/routine in place (steps, message, prompt, fetch_url, script_id, script_args, origin_chat_id, target_chat_id/target_thread, action_mode, effort, system_prompt, pass_event_payload, guardrails, secret_env_bindings, reset_circuit_breaker, priority, cron_expr, timezone, notify_policy, enabled) without deleting and recreating it."
    override val effectClass = EffectClass.LOCAL_WRITE
    override val scope = ToolScope.DAEMON
    override val untrustedByDefault = false
    override val inputSchema = daemonObjSchema(
        mapOf(
            "routine_id" to daemonStrProp("Existing daemon routine_id to patch"),
            "name" to daemonStrProp("Optional updated display name"),
            "cron_expr" to daemonStrProp("Optional updated 5-field cron or once:<epoch_ms>"),
            "timezone" to daemonStrProp("Optional updated IANA timezone"),
            "priority" to daemonStrProp("Optional notification priority: high | medium | low"),
            "notify_policy" to daemonStrProp("Optional notify policy: action_or_error | every_run | errors_only"),
            "enabled" to buildJsonObject { put("type", "boolean"); put("description", "Enable or pause the routine") },
            "steps" to buildJsonObject {
                put("type", "array")
                put("description", "Optional replacement steps array")
                put("items", buildJsonObject { put("type", "object") })
            },
            "message" to daemonStrProp("Optional updated template message step"),
            "prompt" to daemonStrProp("Optional updated prompt text"),
            "fetch_url" to daemonStrProp("Optional updated https:// URL for http_fetch step"),
            "script_id" to daemonStrProp("Optional updated saved script_id"),
            "script_args" to buildJsonObject { put("type", "object"); put("description", "Optional updated JSON arguments for the script step") },
            "origin_chat_id" to daemonStrProp("Optional updated origin_chat_id for result delivery"),
            "target_thread" to daemonStrProp("Optional updated target thread: main | origin | new | <chat_id>"),
            "target_chat_id" to daemonStrProp("Optional updated explicit target_chat_id"),
            "action_mode" to daemonStrProp("Optional updated mode: notify | wake_agent | wake_agent_readonly"),
            "effort" to daemonStrProp("Optional updated effort: low | medium | high"),
            "system_prompt" to daemonStrProp("Optional updated headless agent system_prompt"),
            "pass_event_payload" to buildJsonObject { put("type", "boolean"); put("description", "Pass full payload into headless wake_agent prompt") },
            "secret_env_bindings" to buildJsonObject { put("type", "object"); put("description", "Optional updated map of ENV_VAR -> vault secret_name") },
            "max_steps" to buildJsonObject { put("type", "integer"); put("description", "Max tool steps per headless run (1..32)") },
            "max_runs_per_hour" to buildJsonObject { put("type", "integer"); put("description", "Max headless runs per hour") },
            "daily_token_budget" to buildJsonObject { put("type", "integer"); put("description", "Daily token budget cap") },
            "daily_cost_usd_cap" to buildJsonObject { put("type", "number"); put("description", "Daily USD spend cap") },
            "allowed_senders" to buildJsonObject {
                put("type", "array")
                put("description", "Optional sender allowlist")
                put("items", buildJsonObject { put("type", "string") })
            },
            "max_recursion_depth" to buildJsonObject { put("type", "integer"); put("description", "Max recursion depth") },
            "circuit_breaker_threshold" to buildJsonObject { put("type", "integer"); put("description", "Failures before circuit trips") },
            "circuit_breaker_cooldown_secs" to buildJsonObject { put("type", "integer"); put("description", "Base cooldown seconds when circuit trips") },
            "reset_circuit_breaker" to buildJsonObject { put("type", "boolean"); put("description", "When true, immediately clears tripped circuit breaker & cooldown") },
            "max_stored_runs" to buildJsonObject { put("type", "integer"); put("description", "Optional retention limit (1..1000)") },
            "noop_marker" to daemonStrProp("Optional custom plain-text no-op marker"),
            "one_shot_on_action" to buildJsonObject { put("type", "boolean"); put("description", "Auto-disable after first non-noop action") },
            "daemon_id" to daemonStrProp("Optional paired daemon node ID or label"),
        ),
        required = listOf("routine_id"),
    )

    override suspend fun invoke(ctx: ToolContext, args: JsonObject): ToolOutcome {
        if (!bridge.supported) return ToolOutcome.Error("daemon_unsupported", "Daemon bridge is not available.")
        val target = resolveTargetDaemon(store, args["daemon_id"]?.jsonPrimitive?.contentOrNull) ?: return noDaemonError()
        val routineId = args["routine_id"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
        if (routineId.isEmpty()) return ToolOutcome.Error("invalid_args", "routine_id is required")
        if (ctx.isTainted) {
            return ToolOutcome.ProposedEffect(
                request = EffectRequest(
                    spaceId = ctx.spaceId,
                    runId = ctx.runId,
                    kind = KIND_DAEMON_ROUTINE_UPDATE,
                    tool = name,
                    target = "${target.label}/$routineId",
                    args = buildJsonObject {
                        put("daemon_id", target.id)
                        put("rpc_params", args)
                    },
                    trustedTarget = false,
                    autoApproveTrusted = false,
                ),
                displaySummary = "Update daemon routine '$routineId' on ${target.label}",
            )
        }
        return when (val res = bridge.callRpc(target.id, "routines.update", args)) {
            is Outcome.Failure -> daemonRpcError("daemon_routine_update_failed", res.error)
            is Outcome.Success -> ToolOutcome.Result(
                data = res.value,
                displayText = "Updated daemon routine '$routineId' on ${target.label}.",
                tainted = false,
            )
        }
    }
}

class DaemonLogsReadTool(
    private val store: KiraStore,
    private val bridge: DaemonBridgePort,
) : KiraTool {
    override val name = "daemon_logs_read"
    override val description = "Read strictly redacted daemon runtime logs across daemon events, routine occurrences, turn_runner traces, or browser events."
    override val effectClass = EffectClass.READ
    override val scope = ToolScope.DAEMON
    override val untrustedByDefault = false
    override val inputSchema = daemonObjSchema(
        mapOf(
            "source" to daemonStrProp("Log source: 'daemon' | 'routine' | 'turn_runner' | 'browser' (default 'daemon')"),
            "routine_id" to daemonStrProp("Optional routine_id filter (when source='routine')"),
            "chat_id" to daemonStrProp("Optional chat_id filter"),
            "status" to daemonStrProp("Optional high-signal status filter: 'action' | 'noop' | 'error'"),
            "exclude_noop" to buildJsonObject { put("type", "boolean"); put("description", "When true, filter out noisy noop occurrences") },
            "since_ms" to buildJsonObject { put("type", "integer"); put("description", "Only return entries at or after this epoch millisecond timestamp") },
            "min_seq" to buildJsonObject { put("type", "integer"); put("description", "Only return daemon event entries with seq > min_seq") },
            "limit" to buildJsonObject { put("type", "integer"); put("description", "Max entries (1..200, default 50)") },
            "offset" to buildJsonObject { put("type", "integer"); put("description", "Pagination offset (default 0)") },
            "max_chars" to buildJsonObject { put("type", "integer"); put("description", "Max output characters (default 12000)") },
            "daemon_id" to daemonStrProp("Optional paired daemon node ID or label"),
        ),
    )

    override suspend fun invoke(ctx: ToolContext, args: JsonObject): ToolOutcome {
        if (!bridge.supported) return ToolOutcome.Error("daemon_unsupported", "Daemon bridge is not available.")
        val target = resolveTargetDaemon(store, args["daemon_id"]?.jsonPrimitive?.contentOrNull) ?: return noDaemonError()
        return when (val res = bridge.callRpc(target.id, "logs.read", args)) {
            is Outcome.Failure -> daemonRpcError("daemon_logs_read_failed", res.error)
            is Outcome.Success -> ToolOutcome.Result(
                data = res.value,
                displayText = "Read ${res.value["count"]} redacted daemon log entry(ies) from ${target.label}.",
                tainted = false,
            )
        }
    }
}

fun registerDaemonWorkspaceTools(
    registry: ToolRegistrar,
    store: KiraStore,
    bridge: DaemonBridgePort,
    clock: KiraClock = KiraClock.System,
    onLocalWakeScheduled: (suspend (routineId: String, title: String, triggerAtMs: Long) -> Unit)? = null,
) {
    registry.register(DaemonHostStatusTool(store, bridge))
    registry.register(DaemonScheduleCreateTool(store, bridge, clock, onLocalWakeScheduled))
    registry.register(DaemonRoutineUpdateTool(store, bridge))
    registry.register(DaemonScheduleListTool(store, bridge))
    registry.register(DaemonScheduleDeleteTool(store, bridge))
    registry.register(DaemonRoutineRunTool(store, bridge))
    registry.register(DaemonLogsReadTool(store, bridge))
    registry.register(DaemonFsListTool(store, bridge))
    registry.register(DaemonFsReadTool(store, bridge))
    registry.register(DaemonWorkspaceExecTool(store, bridge))
    registry.register(DaemonMcpListTool(store, bridge))
    registry.register(DaemonMcpCallTool(store, bridge))
    registerDaemonWorkflowKitTools(registry, store, bridge)
}

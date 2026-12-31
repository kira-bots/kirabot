package dev.kira.domain.orchestrator

import dev.kira.core.common.KiraClock
import dev.kira.core.database.KiraStore
import dev.kira.core.model.KiraError
import dev.kira.core.model.Outcome
import dev.kira.core.net.toKiraOutcome
import dev.kira.security.net.EgressBroker
import dev.kira.domain.memory.CredentialFilter
import dev.kira.domain.tools.daemon.DaemonBridgePort
import dev.kira.domain.tools.effects.DispatchResult
import dev.kira.domain.tools.effects.EffectExecutor
import dev.kira.domain.tools.effects.EffectRequest
import dev.kira.domain.tools.effects.TaintSource
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put

const val KIND_SCRIPT_RUN = "script.run"
const val KIND_SCRIPT_PATCH = "script.patch"
const val KIND_SCRIPT_SAVE = "script.save"
const val KIND_SCRIPT_DELETE = "script.delete"

@Serializable
data class SavedScriptTool(
    val id: String,
    val name: String,
    val description: String,
    /** `"local"` (HTTP/extract/assert), `"browser"` (local/daemon browser pipeline), or `"daemon"` (remote script on kira-daemon). */
    val target: String = "local",
    val inputSchemaJson: String = """{"type":"object","properties":{}}""",
    /** JSON array of deterministic steps for `local` / `browser` targets. */
    val stepsJson: String = "[]",
    /** Script source code for `target == "daemon"`. */
    val daemonSource: String? = null,
    /** Runtime for `target == "daemon"`: `sh` | `bash` | `python3` | `node`. */
    val daemonRuntime: String = "sh",
    val autoRunTrusted: Boolean = false,
    val runCount: Int = 0,
    val lastRunAt: Long? = null,
    val lastStatus: String? = null,
    val lastError: String? = null,
    val createdAt: Long = 0L,
    val updatedAt: Long = 0L,
)

data class ScriptExecutionReport(
    val ok: Boolean,
    val scriptId: String,
    val target: String,
    val output: String,
    val extracted: JsonObject = JsonObject(emptyMap()),
    val stepsExecuted: Int = 0,
    val durationMs: Long = 0L,
    val failedStep: Int? = null,
    val failedStepKind: String? = null,
    val error: String? = null,
    val snapshot: String? = null,
    val tainted: Boolean = false,
) {
    fun toJsonObject(): JsonObject = buildJsonObject {
        put("ok", ok)
        put("script_id", scriptId)
        put("target", target)
        put("output", output)
        if (extracted.isNotEmpty()) put("extracted", extracted)
        put("steps_executed", stepsExecuted)
        put("duration_ms", durationMs)
        if (failedStep != null) put("failed_step", failedStep)
        if (failedStepKind != null) put("failed_step_kind", failedStepKind)
        if (error != null) put("error", error)
        if (snapshot != null) put("snapshot", snapshot)
        if (!ok) {
            put("hint", "Inspect failed_step/error/snapshot and call kira_script_update to repair the script.")
        }
    }
}

/**
 * Reusable parameterized agent script tools (`kira_script_*`).
 *
 * Persists saved scripts in encrypted `store.settings` (`kira.saved_scripts.v1`), syncs daemon-targeted
 * scripts to the paired `kira-daemon` (`scripts.save` / `scripts.run` / `scripts.delete`), and executes
 * multi-step on-device `local` / `browser` pipelines deterministically in ONE tool invocation without
 * intermediate LLM calls.
 */
class ScriptToolService(
    private val store: KiraStore,
    private val broker: EgressBroker,
    private val daemonBridge: DaemonBridgePort? = null,
    private val toolLookup: (String) -> KiraTool? = { null },
    private val allToolsLookup: () -> List<KiraTool> = { emptyList() },
    private val fullAutonomyEnabled: () -> Boolean = { false },
    private val clock: KiraClock = KiraClock.System,
) {
    private val json = Json { ignoreUnknownKeys = true; explicitNulls = false }

    fun listScripts(): List<SavedScriptTool> {
        val raw = store.settings.get(SETTINGS_KEY)?.trim().orEmpty()
        if (raw.isEmpty()) return emptyList()
        return runCatching { json.decodeFromString<List<SavedScriptTool>>(raw) }
            .getOrDefault(emptyList())
            .sortedBy { it.id }
    }

    fun getScript(idOrName: String): SavedScriptTool? {
        val clean = idOrName.trim()
        if (clean.isEmpty()) return null
        val all = listScripts()
        return all.firstOrNull { it.id.equals(clean, ignoreCase = true) }
            ?: all.firstOrNull { it.name.equals(clean, ignoreCase = true) }
    }

    fun setAutoRunTrusted(id: String, trusted: Boolean): Boolean {
        val all = listScripts().toMutableList()
        val idx = all.indexOfFirst { it.id == id }
        if (idx < 0) return false
        all[idx] = all[idx].copy(autoRunTrusted = trusted, updatedAt = clock.nowMillis())
        persistScripts(all)
        return true
    }

    suspend fun saveScript(
        id: String,
        name: String,
        description: String,
        target: String,
        stepsJson: String = "[]",
        inputSchemaJson: String = """{"type":"object","properties":{}}""",
        daemonSource: String? = null,
        daemonRuntime: String = "sh",
        autoRunTrusted: Boolean? = null,
        daemonId: String? = null,
        secretEnvBindings: JsonObject? = null,
    ): Outcome<SavedScriptTool> {
        val cleanId = normalizeScriptId(id)
        if (!ID_REGEX.matches(cleanId)) {
            return Outcome.Failure(KiraError.InvalidRequest("script id must match ^[a-z0-9][a-z0-9_-]{1,47}$"))
        }
        val cleanTarget = target.trim().lowercase()
        if (cleanTarget !in setOf("local", "mcp", "browser", "daemon")) {
            return Outcome.Failure(KiraError.InvalidRequest("target must be one of: local, mcp, browser, daemon"))
        }
        val cleanName = name.trim().ifEmpty { cleanId }.take(80)
        val cleanDesc = description.trim().take(280)

        if (CredentialFilter.containsCredential(stepsJson) || (!daemonSource.isNullOrBlank() && CredentialFilter.containsCredential(daemonSource))) {
            return Outcome.Failure(
                KiraError.Policy("Refused to save script containing a raw credential/API key. Use browser_fill_secret or daemon vault instead."),
            )
        }

        if (cleanTarget == "daemon") {
            val src = daemonSource?.trim().orEmpty()
            if (src.isEmpty() || src.length > 64 * 1024) {
                return Outcome.Failure(KiraError.InvalidRequest("daemon target requires non-empty source (<= 64 KiB)"))
            }
            val rt = daemonRuntime.trim().lowercase()
            if (rt !in setOf("sh", "bash", "python3", "node")) {
                return Outcome.Failure(KiraError.InvalidRequest("daemon runtime must be sh, bash, python3, or node"))
            }
            val targetDaemon = resolvePairedDaemon(daemonId)
            if (daemonBridge != null && daemonBridge.supported && targetDaemon != null) {
                val rpc = daemonBridge.callRpc(
                    targetDaemon.id,
                    "scripts.save",
                    buildJsonObject {
                        put("script_id", cleanId)
                        put("name", cleanName)
                        put("description", cleanDesc)
                        put("runtime", rt)
                        put("source", src)
                        if (secretEnvBindings != null) {
                            put("secret_env_bindings", secretEnvBindings)
                        }
                    },
                )
                if (rpc is Outcome.Failure) {
                    return Outcome.Failure(KiraError.ProviderUnavailable("Failed to sync script to daemon: ${rpc.error.detail ?: rpc.error.messageKey}"))
                }
            }
        } else {
            val parsedSteps = runCatching { json.parseToJsonElement(stepsJson).jsonArray }.getOrNull()
                ?: return Outcome.Failure(KiraError.InvalidRequest("steps must be a valid JSON array"))
            if (parsedSteps.isEmpty() || parsedSteps.size > MAX_PIPELINE_STEPS) {
                return Outcome.Failure(KiraError.InvalidRequest("steps must contain 1..$MAX_PIPELINE_STEPS steps"))
            }
        }

        val now = clock.nowMillis()
        val all = listScripts().toMutableList()
        val existingIdx = all.indexOfFirst { it.id == cleanId }
        val existing = all.getOrNull(existingIdx)
        val defaultTrusted = when (cleanTarget) {
            "local", "mcp" -> !pipelineContainsMutatingTool(stepsJson)
            else -> false
        }
        val normalizedRuntime = daemonRuntime.trim().lowercase().ifEmpty { "sh" }
        val normalizedSource = if (cleanTarget == "daemon") daemonSource else null
        val codeOrTargetChanged = existing != null && (
            cleanTarget != existing.target.trim().lowercase() ||
                stepsJson != existing.stepsJson ||
                normalizedSource != existing.daemonSource ||
                normalizedRuntime != existing.daemonRuntime.trim().lowercase()
            )
        val effectiveAutoRunTrusted = autoRunTrusted ?: when {
            existing == null -> defaultTrusted
            codeOrTargetChanged -> false
            else -> existing.autoRunTrusted
        }
        val saved = SavedScriptTool(
            id = cleanId,
            name = cleanName,
            description = cleanDesc,
            target = cleanTarget,
            inputSchemaJson = inputSchemaJson.trim().ifEmpty { """{"type":"object","properties":{}}""" },
            stepsJson = stepsJson,
            daemonSource = normalizedSource,
            daemonRuntime = normalizedRuntime,
            autoRunTrusted = effectiveAutoRunTrusted,
            runCount = existing?.runCount ?: 0,
            lastRunAt = existing?.lastRunAt,
            lastStatus = existing?.lastStatus,
            lastError = existing?.lastError,
            createdAt = existing?.createdAt ?: now,
            updatedAt = now,
        )
        if (existingIdx >= 0) all[existingIdx] = saved else all.add(saved)
        persistScripts(all)
        return Outcome.Success(saved)
    }

    suspend fun patchScript(
        id: String,
        oldText: String = "",
        newText: String = "",
        replaceAll: Boolean = false,
        daemonId: String? = null,
        edits: JsonArray? = null,
        dryRun: Boolean = false,
        ifMatchSha256: String? = null,
        secretEnvBindings: JsonObject? = null,
    ): Outcome<JsonObject> {
        val cleanId = id.trim()
        val hasEdits = edits != null && edits.isNotEmpty()
        val hasBindings = secretEnvBindings != null
        if (cleanId.isEmpty() || (!hasEdits && oldText.isEmpty() && !hasBindings)) {
            return Outcome.Failure(dev.kira.core.model.KiraError.InvalidRequest("id and non-empty old_text, edits[], or secret_env_bindings are required"))
        }
        val all = listScripts().toMutableList()
        val idx = all.indexOfFirst { it.id == cleanId }
        val local = if (idx >= 0) all[idx] else null
        val bridge = daemonBridge
        val targetDaemon = if ((local == null || local.target == "daemon") && bridge != null && bridge.supported) {
            resolvePairedDaemon(daemonId)
        } else {
            null
        }
        if (local?.target == "daemon" && targetDaemon == null) {
            return Outcome.Failure(
                dev.kira.core.model.KiraError.ProviderUnavailable(
                    "Daemon script '$cleanId' cannot be patched because no paired daemon is currently reachable.",
                ),
            )
        }
        if (targetDaemon != null && (local == null || local.target == "daemon")) {
            val rpcRes = bridge!!.callRpc(
                targetDaemon.id,
                "scripts.patch",
                buildJsonObject {
                    put("script_id", cleanId)
                    if (hasEdits) {
                        put("edits", edits!!)
                    } else if (oldText.isNotEmpty()) {
                        put("old_text", oldText)
                        put("new_text", newText)
                        put("replace_all", replaceAll)
                    }
                    if (secretEnvBindings != null) {
                        put("secret_env_bindings", secretEnvBindings)
                    }
                    if (dryRun) put("dry_run", true)
                    if (!ifMatchSha256.isNullOrBlank()) put("if_match_sha256", ifMatchSha256.trim())
                },
            )
            if (rpcRes is Outcome.Success) {
                if (!dryRun && local != null && local.daemonSource != null && !hasEdits && oldText.isNotEmpty()) {
                    val patchedLocal = if (replaceAll) local.daemonSource.replace(oldText, newText) else local.daemonSource.replaceFirst(oldText, newText)
                    all[idx] = local.copy(daemonSource = patchedLocal, updatedAt = clock.nowMillis())
                    persistScripts(all)
                }
                return rpcRes
            }
            // P1-8: Never silently fall back to patching stale local metadata when daemon RPC failed.
            return rpcRes
        }
        val existing = local ?: return Outcome.Failure(dev.kira.core.model.KiraError.InvalidRequest("No saved script '$cleanId'"))
        var updatedSrc = existing.daemonSource ?: existing.stepsJson
        var totalReplacements = 0
        if (hasEdits) {
            for (el in edits!!) {
                val editObj = el as? JsonObject ?: continue
                val eOld = (editObj["old_text"] ?: editObj["oldText"])?.jsonPrimitive?.contentOrNull.orEmpty()
                val eNew = (editObj["new_text"] ?: editObj["newText"])?.jsonPrimitive?.contentOrNull
                    ?: return Outcome.Failure(dev.kira.core.model.KiraError.InvalidRequest("each edit must include new_text"))
                val eAll = (editObj["replace_all"] ?: editObj["replaceAll"])?.jsonPrimitive?.booleanOrNull ?: false
                if (eOld.isEmpty()) {
                    return Outcome.Failure(dev.kira.core.model.KiraError.InvalidRequest("each edit requires non-empty old_text"))
                }
                val cnt = Regex(Regex.escape(eOld)).findAll(updatedSrc).count()
                if (cnt == 0) {
                    return Outcome.Failure(dev.kira.core.model.KiraError.InvalidRequest("old_text not found in script '$cleanId'"))
                }
                if (cnt > 1 && !eAll) {
                    return Outcome.Failure(dev.kira.core.model.KiraError.InvalidRequest("old_text matched $cnt places; pass more context or replace_all=true"))
                }
                updatedSrc = if (eAll) updatedSrc.replace(eOld, eNew) else updatedSrc.replaceFirst(eOld, eNew)
                totalReplacements += if (eAll) cnt else 1
            }
        } else {
            val count = Regex(Regex.escape(oldText)).findAll(updatedSrc).count()
            if (count == 0) {
                return Outcome.Failure(dev.kira.core.model.KiraError.InvalidRequest("old_text not found in script '$cleanId'"))
            }
            if (count > 1 && !replaceAll) {
                return Outcome.Failure(dev.kira.core.model.KiraError.InvalidRequest("old_text matched $count places; pass more context or replace_all=true"))
            }
            updatedSrc = if (replaceAll) updatedSrc.replace(oldText, newText) else updatedSrc.replaceFirst(oldText, newText)
            totalReplacements = if (replaceAll) count else 1
        }
        if (!dryRun) {
            val updated = if (existing.daemonSource != null) {
                existing.copy(daemonSource = updatedSrc, updatedAt = clock.nowMillis())
            } else {
                existing.copy(stepsJson = updatedSrc, updatedAt = clock.nowMillis())
            }
            all[idx] = updated
            persistScripts(all)
        }
        return Outcome.Success(
            buildJsonObject {
                put("scriptId", existing.id)
                put("patched", !dryRun)
                put("dryRun", dryRun)
                put("replacements", totalReplacements)
                put("totalChars", updatedSrc.length)
            },
        )
    }

    suspend fun inspectDaemonScriptRemote(
        id: String,
        part: String,
        offset: Int,
        limit: Int?,
        maxChars: Int,
        daemonId: String? = null,
    ): Outcome<JsonObject>? {
        val bridge = daemonBridge ?: return null
        if (!bridge.supported) return null
        val targetDaemon = resolvePairedDaemon(daemonId) ?: return null
        return bridge.callRpc(
            targetDaemon.id,
            "scripts.inspect",
            buildJsonObject {
                put("script_id", id)
                put("part", part)
                put("offset", offset)
                if (limit != null) put("limit", limit)
                put("max_chars", maxChars)
            },
        )
    }

    suspend fun deleteScript(id: String, daemonId: String? = null): Boolean {
        val all = listScripts().toMutableList()
        val targetScript = all.firstOrNull { it.id == id } ?: return false
        all.removeAll { it.id == id }
        persistScripts(all)
        val bridge = daemonBridge
        if (targetScript.target == "daemon" && bridge != null && bridge.supported) {
            val targetDaemon = resolvePairedDaemon(daemonId)
            if (targetDaemon != null) {
                runCatching {
                    bridge.callRpc(targetDaemon.id, "scripts.delete", buildJsonObject { put("script_id", id) })
                }
            }
        }
        return true
    }

    fun requiresUserApproval(script: SavedScriptTool, ctx: ToolContext): Boolean {
        // Opus Item 7: tainted runs targeting host daemon shell MUST always ask even if browser full autonomy is on.
        if (ctx.isTainted && script.target == "daemon") return true
        if (fullAutonomyEnabled() && !ctx.isTainted) return false
        val mutates = pipelineContainsMutatingTool(script.stepsJson)
        if (script.autoRunTrusted && !ctx.isTainted) {
            if ((script.target == "local" || script.target == "mcp") && !mutates) return false
            if (script.target == "daemon" || script.target == "browser") return false
        }
        if ((script.target == "local" || script.target == "mcp") && !ctx.isTainted && !mutates) {
            return false
        }
        return script.target == "daemon" || script.target == "browser" || ctx.isTainted || mutates
    }

    private fun resolveScriptTool(requestedName: String): KiraTool? {
        val clean = requestedName.trim()
        if (clean.isEmpty() || clean.startsWith("kira_script_", ignoreCase = true)) return null
        toolLookup(clean)?.let { return it }
        val normalizedSuffix = clean.lowercase().replace(Regex("[^a-z0-9_-]"), "_")
        val all = allToolsLookup()
        all.firstOrNull { it.name.equals(clean, ignoreCase = true) }?.let { return it }
        return all.firstOrNull { tool ->
            tool.scope == ToolScope.MCP &&
                (tool.name.endsWith("_$normalizedSuffix", ignoreCase = true) ||
                    tool.name.endsWith("__$normalizedSuffix", ignoreCase = true))
        }
    }

    private fun pipelineContainsMutatingTool(stepsJson: String): Boolean {
        val steps = runCatching { json.parseToJsonElement(stepsJson).jsonArray }.getOrNull() ?: return false
        return steps.any { raw ->
            val obj = raw as? JsonObject ?: return@any false
            val kind = obj["kind"]?.jsonPrimitive?.contentOrNull?.trim()?.lowercase().orEmpty()
            val toolName = when (kind) {
                "tool", "mcp_call", "mcp", "call_tool" ->
                    (obj["tool"] ?: obj["tool_name"] ?: obj["name"])?.jsonPrimitive?.contentOrNull.orEmpty()
                "http_get", "extract", "assert", "format" -> ""
                else -> kind
            }
            if (toolName.isBlank()) false
            else {
                val resolved = resolveScriptTool(toolName)
                resolved == null ||
                    resolved.effectClass == EffectClass.EXTERNAL_WRITE ||
                    resolved.effectClass == EffectClass.LOCAL_WRITE
            }
        }
    }

    /** Executes [script] deterministically in ONE call (local/browser pipeline OR remote daemon RPC). */
    suspend fun executeScript(
        script: SavedScriptTool,
        ctx: ToolContext,
        args: JsonObject,
        daemonId: String? = null,
    ): ScriptExecutionReport {
        val started = clock.nowMillis()
        val report = if (script.target == "daemon") {
            executeDaemonScript(script, args, daemonId, started)
        } else {
            executeLocalOrBrowserPipeline(script, ctx, args, started)
        }
        recordRunStats(script.id, report)
        return report
    }

    private suspend fun executeDaemonScript(
        script: SavedScriptTool,
        args: JsonObject,
        daemonId: String?,
        startedMs: Long,
    ): ScriptExecutionReport {
        val bridge = daemonBridge
        if (bridge == null || !bridge.supported) {
            return ScriptExecutionReport(
                ok = false,
                scriptId = script.id,
                target = "daemon",
                output = "",
                durationMs = (clock.nowMillis() - startedMs).coerceAtLeast(0L),
                failedStep = 0,
                failedStepKind = "daemon",
                error = "Daemon bridge is not available",
            )
        }
        val targetDaemon = resolvePairedDaemon(daemonId)
            ?: return ScriptExecutionReport(
                ok = false,
                scriptId = script.id,
                target = "daemon",
                output = "",
                durationMs = (clock.nowMillis() - startedMs).coerceAtLeast(0L),
                failedStep = 0,
                failedStepKind = "daemon",
                error = "No enabled paired kira-daemon server found",
            )
        // Opus Item 21: only upload local source to daemon if daemon does NOT already have this script
        // (avoids clobbering newer daemon-side patches/edits on every run).
        if (!script.daemonSource.isNullOrBlank()) {
            val remoteCheck = bridge.callRpc(
                targetDaemon.id,
                "scripts.inspect",
                buildJsonObject {
                    put("script_id", script.id)
                    put("part", "meta")
                },
            )
            val daemonAlreadyHasScript = remoteCheck is Outcome.Success
            if (!daemonAlreadyHasScript) {
                bridge.callRpc(
                    targetDaemon.id,
                    "scripts.save",
                    buildJsonObject {
                        put("script_id", script.id)
                        put("name", script.name)
                        put("description", script.description)
                        put("runtime", script.daemonRuntime)
                        put("source", script.daemonSource)
                    },
                )
            }
        }
        return when (
            val res = bridge.callRpc(
                targetDaemon.id,
                "scripts.run",
                buildJsonObject {
                    put("script_id", script.id)
                    put("args", args)
                },
            )
        ) {
            is Outcome.Failure -> ScriptExecutionReport(
                ok = false,
                scriptId = script.id,
                target = "daemon",
                output = "",
                durationMs = (clock.nowMillis() - startedMs).coerceAtLeast(0L),
                failedStep = 0,
                failedStepKind = "daemon.scripts.run",
                error = res.error.detail ?: res.error.messageKey,
            )
            is Outcome.Success -> {
                val exitCode = res.value["exitCode"]?.jsonPrimitive?.intOrNull ?: -1
                val stdout = res.value["stdout"]?.jsonPrimitive?.contentOrNull.orEmpty().trim()
                val stderr = res.value["stderr"]?.jsonPrimitive?.contentOrNull.orEmpty().trim()
                val ok = exitCode == 0
                ScriptExecutionReport(
                    ok = ok,
                    scriptId = script.id,
                    target = "daemon",
                    output = if (stdout.isNotEmpty()) stdout else stderr,
                    extracted = res.value,
                    stepsExecuted = 1,
                    durationMs = (clock.nowMillis() - startedMs).coerceAtLeast(0L),
                    failedStep = if (ok) null else 0,
                    failedStepKind = if (ok) null else "daemon.scripts.run",
                    error = if (ok) null else "exitCode=$exitCode ${stderr.take(400)}".trim(),
                    tainted = true,
                )
            }
        }
    }

    private suspend fun executeLocalOrBrowserPipeline(
        script: SavedScriptTool,
        ctx: ToolContext,
        args: JsonObject,
        startedMs: Long,
    ): ScriptExecutionReport {
        val steps = runCatching { json.parseToJsonElement(script.stepsJson).jsonArray }.getOrNull()
            ?: return ScriptExecutionReport(
                ok = false,
                scriptId = script.id,
                target = script.target,
                output = "",
                durationMs = (clock.nowMillis() - startedMs).coerceAtLeast(0L),
                failedStep = 0,
                failedStepKind = "parse",
                error = "Corrupt script stepsJson",
            )

        val vars = linkedMapOf<String, String>()
        args.forEach { (k, v) ->
            vars[k] = (v as? JsonPrimitive)?.contentOrNull ?: v.toString()
        }
        var prev = ""
        var prevJson: JsonElement? = null
        var lastSnapshot: String? = null
        var tainted = ctx.isTainted
        var executedCount = 0

        for ((index, rawStep) in steps.withIndex()) {
            val step = rawStep as? JsonObject ?: continue
            val kind = step["kind"]?.jsonPrimitive?.contentOrNull?.trim()?.lowercase().orEmpty()

            // Optional conditional gate: `"if_var": "foo"` or `"if_contains": "needle"`
            val ifVar = step["if_var"]?.jsonPrimitive?.contentOrNull?.trim()
            if (!ifVar.isNullOrEmpty() && vars[ifVar].isNullOrBlank()) continue
            val ifContains = step["if_contains"]?.jsonPrimitive?.contentOrNull
            if (ifContains != null && !prev.contains(interpolate(ifContains, vars, prev), ignoreCase = true)) continue

            executedCount++
            when (kind) {
                "http_get" -> {
                    val rawUrl = interpolate(step["url"]?.jsonPrimitive?.contentOrNull.orEmpty(), vars, prev)
                    if (!rawUrl.startsWith("https://", ignoreCase = true) && !rawUrl.startsWith("http://127.0.0.1") && !rawUrl.startsWith("http://localhost")) {
                        return failReport(script, index, kind, "http_get only allows https:// URLs (got '$rawUrl')", startedMs, executedCount, lastSnapshot, tainted)
                    }
                    val reader = broker.urlReader(maxRedirects = 3, maxBodyBytes = 512L * 1024L)
                    when (val fetched = reader.read(rawUrl).toKiraOutcome()) {
                        is Outcome.Failure -> {
                            return failReport(script, index, kind, fetched.error.detail ?: fetched.error.messageKey, startedMs, executedCount, lastSnapshot, tainted)
                        }
                        is Outcome.Success -> {
                            tainted = true
                            prev = fetched.value.body.decodeToString().take(32_768)
                            prevJson = runCatching { json.parseToJsonElement(prev) }.getOrNull()
                        }
                    }
                }
                "browser_open", "browser_wait", "browser_interact", "browser_fill_secret", "browser_snapshot" -> {
                    val tool = toolLookup(kind)
                        ?: return failReport(script, index, kind, "Tool '$kind' is not available on this device", startedMs, executedCount, lastSnapshot, tainted)
                    val rawToolArgs = (step["args"] as? JsonObject)
                        ?: buildJsonObject {
                            step.forEach { (k, v) -> if (k !in META_STEP_KEYS) put(k, v) }
                        }
                    val resolvedArgs = interpolateJsonObject(rawToolArgs, vars, prev)
                    val stepCtx = if (tainted && !ctx.isTainted) ctx.copy(isTainted = true) else ctx
                    when (val out = tool.invoke(stepCtx, resolvedArgs)) {
                        is ToolOutcome.Result -> {
                            if (out.tainted) tainted = true
                            prevJson = out.data
                            prev = out.displayText.ifBlank { out.data.toString() }.take(16_384)
                            if (kind == "browser_snapshot") lastSnapshot = prev.take(4_000)
                        }
                        is ToolOutcome.Error -> {
                            return failReport(script, index, kind, "${out.code}: ${out.message}", startedMs, executedCount, lastSnapshot, tainted)
                        }
                        is ToolOutcome.ProposedEffect -> {
                            return failReport(script, index, kind, "Step requires interactive user approval: ${out.displaySummary}", startedMs, executedCount, lastSnapshot, tainted)
                        }
                    }
                }
                "tool", "mcp_call", "mcp", "call_tool" -> {
                    val requestedTool = (step["tool"] ?: step["tool_name"] ?: step["name"])?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
                    if (requestedTool.isEmpty()) {
                        return failReport(script, index, kind, "Step requires 'tool' (or 'tool_name') naming a registered native or MCP tool", startedMs, executedCount, lastSnapshot, tainted)
                    }
                    val tool = resolveScriptTool(requestedTool)
                        ?: return failReport(script, index, kind, "Tool '$requestedTool' is not registered (connect/enable its MCP server first)", startedMs, executedCount, lastSnapshot, tainted)
                    val rawToolArgs = (step["args"] as? JsonObject)
                        ?: (step["arguments"] as? JsonObject)
                        ?: buildJsonObject {
                            step.forEach { (k, v) -> if (k !in META_STEP_KEYS && k !in TOOL_STEP_META_KEYS) put(k, v) }
                        }
                    val resolvedArgs = interpolateJsonObject(rawToolArgs, vars, prev)
                    val stepCtx = if (tainted && !ctx.isTainted) ctx.copy(isTainted = true) else ctx
                    when (val out = tool.invoke(stepCtx, resolvedArgs)) {
                        is ToolOutcome.Result -> {
                            if (out.tainted) tainted = true
                            val rawText = out.displayText.ifBlank { out.data.toString() }.take(32_768)
                            prev = rawText
                            val textField = out.data["text"]?.jsonPrimitive?.contentOrNull
                            prevJson = textField?.let { runCatching { json.parseToJsonElement(it) }.getOrNull() }
                                ?: out.data
                        }
                        is ToolOutcome.Error -> {
                            return failReport(script, index, "$kind:$requestedTool", "${out.code}: ${out.message}", startedMs, executedCount, lastSnapshot, tainted)
                        }
                        is ToolOutcome.ProposedEffect -> {
                            return failReport(
                                script,
                                index,
                                "$kind:$requestedTool",
                                "Tool '$requestedTool' requires approval or Allow policy in this Space: ${out.displaySummary}",
                                startedMs,
                                executedCount,
                                lastSnapshot,
                                tainted,
                            )
                        }
                    }
                }
                "extract" -> {
                    val saveAs = step["save_as"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
                    val jsonPath = (step["path"] ?: step["json_path"])?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
                    val regexStr = step["regex"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
                    val extractedVal: String? = when {
                        jsonPath.isNotEmpty() -> {
                            val root = prevJson ?: runCatching { json.parseToJsonElement(prev) }.getOrNull()
                            val hit = root?.let { JsonProjection.selectPath(it, jsonPath) }
                            when (hit) {
                                null -> null
                                is JsonPrimitive -> hit.contentOrNull ?: hit.toString()
                                else -> hit.toString()
                            }
                        }
                        regexStr.isNotEmpty() -> {
                            val match = runCatching { Regex(regexStr).find(prev) }.getOrNull()
                            if (match != null) {
                                if (match.groupValues.size > 1) match.groupValues[1] else match.value
                            } else {
                                null
                            }
                        }
                        else -> prev
                    }
                    if (extractedVal == null) {
                        return failReport(script, index, kind, "Extraction matched nothing (path='$jsonPath' regex='$regexStr')", startedMs, executedCount, lastSnapshot, tainted)
                    }
                    if (saveAs.isNotEmpty()) vars[saveAs] = extractedVal
                    prev = extractedVal
                    prevJson = runCatching { json.parseToJsonElement(prev) }.getOrNull()
                }
                "assert" -> {
                    val contains = step["contains"]?.jsonPrimitive?.contentOrNull
                    val notEmpty = step["not_empty"]?.jsonPrimitive?.booleanOrNull == true
                    val equalsExpected = step["equals"]?.jsonPrimitive?.contentOrNull
                    if (notEmpty && prev.isBlank()) {
                        return failReport(script, index, kind, "Assertion failed: output was empty", startedMs, executedCount, lastSnapshot, tainted)
                    }
                    if (contains != null) {
                        val needle = interpolate(contains, vars, prev)
                        if (!prev.contains(needle, ignoreCase = true)) {
                            return failReport(script, index, kind, "Assertion failed: expected output to contain '$needle'", startedMs, executedCount, lastSnapshot, tainted)
                        }
                    }
                    if (equalsExpected != null) {
                        val expected = interpolate(equalsExpected, vars, prev)
                        if (prev.trim() != expected.trim()) {
                            return failReport(script, index, kind, "Assertion failed: expected '$expected', got '${prev.take(200)}'", startedMs, executedCount, lastSnapshot, tainted)
                        }
                    }
                }
                "format" -> {
                    val template = step["template"]?.jsonPrimitive?.contentOrNull.orEmpty()
                    prev = interpolate(template, vars, prev)
                    prevJson = runCatching { json.parseToJsonElement(prev) }.getOrNull()
                    step["save_as"]?.jsonPrimitive?.contentOrNull?.trim()?.takeIf { it.isNotEmpty() }?.let {
                        vars[it] = prev
                    }
                }
                else -> {
                    val directTool = resolveScriptTool(kind)
                    if (directTool != null) {
                        val rawToolArgs = (step["args"] as? JsonObject)
                            ?: (step["arguments"] as? JsonObject)
                            ?: buildJsonObject {
                                step.forEach { (k, v) -> if (k !in META_STEP_KEYS && k !in TOOL_STEP_META_KEYS) put(k, v) }
                            }
                        val resolvedArgs = interpolateJsonObject(rawToolArgs, vars, prev)
                        val stepCtx = if (tainted && !ctx.isTainted) ctx.copy(isTainted = true) else ctx
                        when (val out = directTool.invoke(stepCtx, resolvedArgs)) {
                            is ToolOutcome.Result -> {
                                if (out.tainted) tainted = true
                                prev = out.displayText.ifBlank { out.data.toString() }.take(32_768)
                                val textField = out.data["text"]?.jsonPrimitive?.contentOrNull
                                prevJson = textField?.let { runCatching { json.parseToJsonElement(it) }.getOrNull() } ?: out.data
                            }
                            is ToolOutcome.Error -> {
                                return failReport(script, index, kind, "${out.code}: ${out.message}", startedMs, executedCount, lastSnapshot, tainted)
                            }
                            is ToolOutcome.ProposedEffect -> {
                                return failReport(script, index, kind, "Tool '$kind' requires approval or Allow policy in this Space: ${out.displaySummary}", startedMs, executedCount, lastSnapshot, tainted)
                            }
                        }
                    } else {
                        return failReport(script, index, kind, "Unsupported script step kind '$kind'", startedMs, executedCount, lastSnapshot, tainted)
                    }
                }
            }
            step["save_as"]?.jsonPrimitive?.contentOrNull?.trim()?.takeIf { it.isNotEmpty() && kind != "extract" && kind != "format" }?.let {
                vars[it] = prev
            }
        }

        val extractedObj = buildJsonObject {
            vars.forEach { (k, v) -> put(k, v.take(2_000)) }
        }
        return ScriptExecutionReport(
            ok = true,
            scriptId = script.id,
            target = script.target,
            output = prev.take(8_000),
            extracted = extractedObj,
            stepsExecuted = executedCount,
            durationMs = (clock.nowMillis() - startedMs).coerceAtLeast(0L),
            tainted = tainted,
        )
    }

    private fun failReport(
        script: SavedScriptTool,
        stepIndex: Int,
        stepKind: String,
        error: String,
        startedMs: Long,
        executedCount: Int,
        snapshot: String?,
        tainted: Boolean,
    ): ScriptExecutionReport = ScriptExecutionReport(
        ok = false,
        scriptId = script.id,
        target = script.target,
        output = "",
        stepsExecuted = executedCount,
        durationMs = (clock.nowMillis() - startedMs).coerceAtLeast(0L),
        failedStep = stepIndex,
        failedStepKind = stepKind,
        error = error,
        snapshot = snapshot,
        tainted = tainted,
    )

    /**
     * Compact, prompt-cache-safe index of saved reusable scripts. Returns empty string when no scripts
     * exist so zero extra tokens are added on fresh installs.
     */
    fun buildSavedScriptsPromptBlock(): String {
        val scripts = listScripts()
        if (scripts.isEmpty()) return ""
        return buildString {
            appendLine("<saved_scripts>")
            appendLine("Reusable deterministic scripts already saved by the user/Kira. Prefer calling `kira_script_run` in 1 step instead of repeating multi-step browsing/fetching:")
            scripts.take(24).forEach { s ->
                append("- ")
                append(s.id)
                append(" [")
                append(s.target)
                append("]: ")
                appendLine(s.description.ifBlank { s.name })
            }
            append("</saved_scripts>")
        }.trim()
    }

    private fun recordRunStats(scriptId: String, report: ScriptExecutionReport) {
        val all = listScripts().toMutableList()
        val idx = all.indexOfFirst { it.id == scriptId }
        if (idx < 0) return
        val cur = all[idx]
        all[idx] = cur.copy(
            runCount = cur.runCount + 1,
            lastRunAt = clock.nowMillis(),
            lastStatus = if (report.ok) "ok" else "failed",
            lastError = report.error?.take(240),
        )
        persistScripts(all)
    }

    private fun persistScripts(scripts: List<SavedScriptTool>) {
        store.settings.put(SETTINGS_KEY, json.encodeToString(scripts.sortedBy { it.id }))
    }

    private fun resolvePairedDaemon(requestedId: String?) =
        store.daemons.list().filter { it.enabled != 0L }.let { enabled ->
            val trimmed = requestedId?.trim().orEmpty()
            if (trimmed.isNotEmpty()) {
                enabled.firstOrNull { it.id == trimmed || it.label.equals(trimmed, ignoreCase = true) }
            } else {
                enabled.firstOrNull { it.status.equals("online", ignoreCase = true) } ?: enabled.firstOrNull()
            }
        }

    private fun interpolate(template: String, vars: Map<String, String>, prev: String): String {
        var out = template.replace("{{prev}}", prev)
        vars.forEach { (k, v) ->
            out = out.replace("{{$k}}", v).replace("{{vars.$k}}", v)
        }
        return out
    }

    private fun interpolateJsonElement(el: JsonElement, vars: Map<String, String>, prev: String): JsonElement = when (el) {
        is JsonPrimitive -> if (el.isString) JsonPrimitive(interpolate(el.content, vars, prev)) else el
        is JsonArray -> JsonArray(el.map { interpolateJsonElement(it, vars, prev) })
        is JsonObject -> interpolateJsonObject(el, vars, prev)
    }

    private fun interpolateJsonObject(obj: JsonObject, vars: Map<String, String>, prev: String): JsonObject =
        JsonObject(obj.mapValues { (_, v) -> interpolateJsonElement(v, vars, prev) })

    companion object {
        const val SETTINGS_KEY = "kira.saved_scripts.v1"
        const val MAX_PIPELINE_STEPS = 20
        private val ID_REGEX = Regex("^[a-z0-9][a-z0-9_-]{1,47}$")
        private val META_STEP_KEYS = setOf("kind", "save_as", "if_var", "if_contains")
        private val TOOL_STEP_META_KEYS = setOf("tool", "tool_name", "name", "args", "arguments")

        fun normalizeScriptId(raw: String): String = raw.trim().lowercase()
            .replace(Regex("[^a-z0-9_-]+"), "_")
            .trim('_', '-')
            .take(48)
    }
}

private fun scriptStrProp(description: String): JsonObject = buildJsonObject {
    put("type", "string")
    put("description", description)
}

private fun scriptObjSchema(
    properties: Map<String, JsonObject>,
    required: List<String> = emptyList(),
): JsonObject = buildJsonObject {
    put("type", "object")
    put("properties", JsonObject(properties))
    if (required.isNotEmpty()) put("required", JsonArray(required.map(::JsonPrimitive)))
}

/**
 * Parse a JSON object parameter that may arrive either as a [JsonObject] or as a JSON-encoded
 * object string (e.g. `"{\"ENV_VAR\":\"secret_name\"}"` or `"{}"`), which occurs when provider
 * schema sanitizers convert empty-property `type: "object"` fields to `STRING`.
 *
 * - Missing, [JsonNull], or blank string -> `Outcome.Success(null)`
 * - `{}` or `"{}"` -> `Outcome.Success(JsonObject(emptyMap()))` (explicit clear)
 * - Malformed JSON string or non-object value -> `Outcome.Failure(InvalidRequest)` (never silently dropped)
 */
internal fun parseJsonObjectParam(el: JsonElement?, fieldName: String): Outcome<JsonObject?> {
    if (el == null || el is JsonNull) return Outcome.Success(null)
    return when (el) {
        is JsonObject -> Outcome.Success(el)
        is JsonPrimitive -> {
            if (!el.isString) {
                return Outcome.Failure(
                    KiraError.InvalidRequest("$fieldName must be a JSON object or JSON-encoded object string"),
                )
            }
            val trimmed = el.content.trim()
            if (trimmed.isEmpty()) return Outcome.Success(null)
            val parsed = runCatching { Json.parseToJsonElement(trimmed) }.getOrElse { e ->
                return Outcome.Failure(
                    KiraError.InvalidRequest("$fieldName must be a valid JSON object string: ${e.message}"),
                )
            }
            if (parsed is JsonObject) {
                Outcome.Success(parsed)
            } else {
                Outcome.Failure(
                    KiraError.InvalidRequest("$fieldName JSON string must decode to a JSON object"),
                )
            }
        }
        else -> Outcome.Failure(
            KiraError.InvalidRequest("$fieldName must be a JSON object or JSON-encoded object string"),
        )
    }
}

class KiraScriptSaveTool(private val service: ScriptToolService) : KiraTool {
    override val name = "kira_script_save"
    override val description = "Save a reusable parameterized deterministic script so future requests run in 1 fast tool call instead of repeating multi-step browsing/fetching/MCP reads. Supports target='local' (http_get/tool/mcp_call/extract/assert/format — can call any registered MCP or native tool like t3_thread_read), target='browser' (browser_open/wait/interact/fill_secret/snapshot/tool/extract/assert/format), or target='daemon' (sh/bash/python3/node script on paired kira-daemon)."
    override val effectClass = EffectClass.LOCAL_WRITE
    override val scope = ToolScope.BASE
    override val untrustedByDefault = false
    override val inputSchema = scriptObjSchema(
        mapOf(
            "id" to scriptStrProp("Stable slug ID, e.g. 'btc_spot_price' or 't3_latest_msg'"),
            "name" to scriptStrProp("Human-readable script title"),
            "description" to scriptStrProp("Short 1-line description of what this script does and its inputs"),
            "target" to scriptStrProp("Execution target: local | mcp | browser | daemon"),
            "steps" to buildJsonObject {
                put("type", "array")
                put("description", "For local/browser targets: ordered array of step objects ({kind, ...}). Supports {{arg}} and {{prev}} interpolation. Use {kind:'tool', tool:'t3_thread_read', args:{...}} to call any registered MCP or native tool.")
                put("items", buildJsonObject {
                    put("type", "object")
                    put("properties", buildJsonObject {
                        put("kind", buildJsonObject { put("type", "string"); put("description", "Step kind: http_get | tool | mcp_call | browser_open | browser_wait | browser_interact | browser_fill_secret | browser_snapshot | extract | assert | format") })
                        put("tool", buildJsonObject { put("type", "string"); put("description", "For kind='tool'/'mcp_call': exact or short name of any registered native or MCP tool (e.g. 't3_thread_read')") })
                        put("args", buildJsonObject { put("type", "object"); put("description", "Arguments passed to the tool step (supports {{arg}} and {{prev}} interpolation)") })
                    })
                })
            },
            "source" to scriptStrProp("For daemon target: script source code (receives KIRA_ARG_<NAME> env vars & KIRA_ARGS_JSON)"),
            "runtime" to scriptStrProp("For daemon target: sh | bash | python3 | node (default sh)"),
            "secret_env_bindings" to buildJsonObject {
                put("type", "object")
                put("description", "Optional map of ENV_VAR_NAME -> vault secret_name injected at script runtime and auto-redacted from stdout/stderr")
            },
            "input_schema" to buildJsonObject {
                put("type", "object")
                put("description", "Optional JSON schema describing script parameters")
            },
            "daemon_id" to scriptStrProp("Optional paired daemon ID when target='daemon'"),
        ),
        required = listOf("id", "name", "description", "target"),
    )

    override suspend fun invoke(ctx: ToolContext, args: JsonObject): ToolOutcome {
        val id = (args["id"] ?: args["script_id"])?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
        val title = args["name"]?.jsonPrimitive?.contentOrNull.orEmpty()
        val desc = args["description"]?.jsonPrimitive?.contentOrNull.orEmpty()
        val target = args["target"]?.jsonPrimitive?.contentOrNull.orEmpty()
        val stepsJson = (args["steps"] as? JsonArray)?.toString() ?: "[]"
        val inputSchemaJson = (parseJsonObjectParam(args["input_schema"], "input_schema") as? Outcome.Success)
            ?.value?.toString() ?: """{"type":"object","properties":{}}"""
        val source = args["source"]?.jsonPrimitive?.contentOrNull
        val runtime = args["runtime"]?.jsonPrimitive?.contentOrNull ?: "sh"
        val daemonId = args["daemon_id"]?.jsonPrimitive?.contentOrNull
        val secretEnvBindings = when (
            val parsed = parseJsonObjectParam(
                args["secret_env_bindings"] ?: args["secretEnvBindings"],
                "secret_env_bindings",
            )
        ) {
            is Outcome.Failure -> return ToolOutcome.Error("invalid_args", parsed.error.detail ?: parsed.error.messageKey)
            is Outcome.Success -> parsed.value
        }

        if (ctx.isTainted) {
            return ToolOutcome.ProposedEffect(
                request = EffectRequest(
                    spaceId = ctx.spaceId,
                    runId = ctx.runId,
                    kind = KIND_SCRIPT_SAVE,
                    tool = name,
                    target = "$target/$id",
                    args = buildJsonObject {
                        put("id", id)
                        put("name", title)
                        put("description", desc)
                        put("target", target)
                        put("steps_json", stepsJson)
                        put("input_schema_json", inputSchemaJson)
                        if (source != null) put("source", source)
                        put("runtime", runtime)
                        if (secretEnvBindings != null) put("secret_env_bindings", secretEnvBindings)
                        if (daemonId != null) put("daemon_id", daemonId)
                    },
                    trustedTarget = false,
                    autoApproveTrusted = false,
                ),
                displaySummary = "Save script '$id' ($target) after reading external content",
            )
        }

        return when (
            val res = service.saveScript(
                id = id,
                name = title,
                description = desc,
                target = target,
                stepsJson = stepsJson,
                inputSchemaJson = inputSchemaJson,
                daemonSource = source,
                daemonRuntime = runtime,
                daemonId = daemonId,
                secretEnvBindings = secretEnvBindings,
            )
        ) {
            is Outcome.Failure -> ToolOutcome.Error("script_save_failed", res.error.detail ?: res.error.messageKey)
            is Outcome.Success -> ToolOutcome.Result(
                data = buildJsonObject {
                    put("saved", true)
                    put("id", res.value.id)
                    put("name", res.value.name)
                    put("target", res.value.target)
                    put("auto_run_trusted", res.value.autoRunTrusted)
                },
                displayText = "Saved reusable script '${res.value.id}' (${res.value.target}).",
            )
        }
    }
}

class KiraScriptRunTool(private val service: ScriptToolService) : KiraTool {
    override val name = "kira_script_run"
    override val description = "Run a saved reusable script by id in 1 deterministic step. Returns structured output, extracted variables, and step diagnostics (so failed steps can be repaired via kira_script_update)."
    override val effectClass = EffectClass.EXTERNAL_READ
    override val scope = ToolScope.BASE
    override val untrustedByDefault = true
    override val inputSchema = scriptObjSchema(
        mapOf(
            "id" to scriptStrProp("Saved script ID (or name)"),
            "args" to buildJsonObject {
                put("type", "object")
                put("description", "Optional key-value arguments interpolated into {{key}} placeholders or KIRA_ARG_<KEY>")
            },
            "daemon_id" to scriptStrProp("Optional paired daemon ID when running a daemon script"),
        ),
        required = listOf("id"),
    )

    override suspend fun invoke(ctx: ToolContext, args: JsonObject): ToolOutcome {
        val id = (args["id"] ?: args["script_id"])?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
        val script = service.getScript(id)
            ?: return ToolOutcome.Error("script_not_found", "No saved script found with id '$id'. Call kira_script_list to inspect available scripts.")
        val scriptArgs = when (val rawArgs = args["args"]) {
            is JsonObject -> rawArgs
            is JsonPrimitive -> runCatching { Json.parseToJsonElement(rawArgs.content).jsonObject }.getOrElse { JsonObject(emptyMap()) }
            else -> JsonObject(emptyMap())
        }
        val daemonId = args["daemon_id"]?.jsonPrimitive?.contentOrNull

        if (service.requiresUserApproval(script, ctx)) {
            return ToolOutcome.ProposedEffect(
                request = EffectRequest(
                    spaceId = ctx.spaceId,
                    runId = ctx.runId,
                    kind = KIND_SCRIPT_RUN,
                    tool = name,
                    target = "${script.target}/${script.id}",
                    args = buildJsonObject {
                        put("id", script.id)
                        put("args", scriptArgs)
                        if (daemonId != null) put("daemon_id", daemonId)
                    },
                    trustedTarget = script.autoRunTrusted && !ctx.isTainted,
                    autoApproveTrusted = script.autoRunTrusted && !ctx.isTainted,
                ),
                displaySummary = "Run saved script '${script.name}' (${script.target})",
            )
        }

        val report = service.executeScript(script, ctx, scriptArgs, daemonId)
        return ToolOutcome.Result(
            data = report.toJsonObject(),
            displayText = if (report.ok) {
                "Script '${script.id}' succeeded (${report.stepsExecuted} steps, ${report.durationMs}ms)."
            } else {
                "Script '${script.id}' failed at step ${report.failedStep}: ${report.error}"
            },
            tainted = report.tainted,
            taintSource = if (report.tainted) TaintSource.URL_READ else null,
        )
    }
}

class KiraScriptListTool(private val service: ScriptToolService) : KiraTool {
    override val name = "kira_script_list"
    override val description = "List saved reusable Kira scripts with pagination (offset, limit, query), target, description, run count, and last status."
    override val effectClass = EffectClass.READ
    override val scope = ToolScope.BASE
    override val untrustedByDefault = false
    override val inputSchema = scriptObjSchema(
        mapOf(
            "query" to scriptStrProp("Optional search filter on id/name/description"),
            "offset" to buildJsonObject { put("type", "integer"); put("description", "Pagination offset (default 0)") },
            "limit" to buildJsonObject { put("type", "integer"); put("description", "Max scripts to return (1..100, default 30)") },
        ),
    )

    override suspend fun invoke(ctx: ToolContext, args: JsonObject): ToolOutcome {
        val query = args["query"]?.jsonPrimitive?.contentOrNull?.trim()?.lowercase()?.takeIf { it.isNotEmpty() }
        val offset = (args["offset"]?.jsonPrimitive?.intOrNull ?: 0).coerceAtLeast(0)
        val limit = (args["limit"]?.jsonPrimitive?.intOrNull ?: 30).coerceIn(1, 100)
        val filtered = service.listScripts().filter { s ->
            query == null ||
                s.id.lowercase().contains(query) ||
                s.name.lowercase().contains(query) ||
                s.description.lowercase().contains(query)
        }
        val page = filtered.drop(offset).take(limit)
        val hasMore = offset + page.size < filtered.size
        val arr = buildJsonArray {
            page.forEach { s ->
                add(buildJsonObject {
                    put("id", s.id)
                    put("name", s.name)
                    put("description", s.description)
                    put("target", s.target)
                    put("auto_run_trusted", s.autoRunTrusted)
                    put("run_count", s.runCount)
                    s.lastStatus?.let { put("last_status", it) }
                })
            }
        }
        return ToolOutcome.Result(
            data = buildJsonObject {
                put("scripts", arr)
                put("count", page.size)
                put("total", filtered.size)
                put("offset", offset)
                put("has_more", hasMore)
                if (hasMore) put("next_offset", offset + page.size)
            },
            displayText = "${page.size} of ${filtered.size} saved script(s).",
        )
    }
}

class KiraScriptInspectTool(private val service: ScriptToolService) : KiraTool {
    override val name = "kira_script_inspect"
    override val description = "Inspect a saved script with pagination/slicing (part='meta'|'source'|'all', offset, limit, max_chars) so large scripts are never silently truncated."
    override val effectClass = EffectClass.READ
    override val scope = ToolScope.BASE
    override val untrustedByDefault = false
    override val inputSchema = scriptObjSchema(
        mapOf(
            "id" to scriptStrProp("Saved script ID"),
            "part" to scriptStrProp("Optional slice mode: 'all' (default), 'meta', or 'source'"),
            "offset" to buildJsonObject { put("type", "integer"); put("description", "Start char or line offset (default 0)") },
            "limit" to buildJsonObject { put("type", "integer"); put("description", "Optional max lines to return") },
            "max_chars" to buildJsonObject { put("type", "integer"); put("description", "Max source chars per slice (default 8000, max 32000)") },
            "daemon_id" to scriptStrProp("Optional paired daemon ID"),
        ),
        required = listOf("id"),
    )

    override suspend fun invoke(ctx: ToolContext, args: JsonObject): ToolOutcome {
        val id = (args["id"] ?: args["script_id"])?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
        val part = args["part"]?.jsonPrimitive?.contentOrNull?.trim()?.lowercase() ?: "all"
        val offset = (args["offset"]?.jsonPrimitive?.intOrNull ?: 0).coerceAtLeast(0)
        val limit = args["limit"]?.jsonPrimitive?.intOrNull?.coerceIn(1, 2000)
        val maxChars = (args["max_chars"]?.jsonPrimitive?.intOrNull ?: 8_000).coerceIn(200, 32_000)
        val daemonId = args["daemon_id"]?.jsonPrimitive?.contentOrNull
        val s = service.getScript(id)
        if (s == null || s.target == "daemon") {
            val remote = service.inspectDaemonScriptRemote(id, part, offset, limit, maxChars, daemonId)
            if (remote is Outcome.Success) {
                return ToolOutcome.Result(
                    data = remote.value,
                    displayText = "Inspected daemon script '$id' (part=$part, offset=$offset).",
                )
            }
            if (s == null) {
                return ToolOutcome.Error("script_not_found", "No saved script '$id'")
            }
        }
        val fullSource = s.daemonSource ?: s.stepsJson
        val totalChars = fullSource.length
        val lines = fullSource.lines()
        val (slice, hasMore, nextOffset) = if (part == "meta") {
            Triple(null, false, null)
        } else if (limit != null) {
            val start = offset.coerceAtMost(lines.size)
            val end = (start + limit).coerceAtMost(lines.size)
            val joined = lines.subList(start, end).joinToString("\n").take(maxChars)
            val more = end < lines.size
            Triple(joined, more, if (more) end else null)
        } else {
            val start = offset.coerceAtMost(totalChars)
            val end = (start + maxChars).coerceAtMost(totalChars)
            val more = end < totalChars
            Triple(fullSource.substring(start, end), more, if (more) end else null)
        }
        return ToolOutcome.Result(
            data = buildJsonObject {
                put("id", s.id)
                put("name", s.name)
                put("description", s.description)
                put("target", s.target)
                put("runtime", s.daemonRuntime)
                put("total_chars", totalChars)
                put("total_lines", lines.size)
                put("offset", offset)
                put("has_more", hasMore)
                if (nextOffset != null) put("next_offset", nextOffset)
                if (part != "source") {
                    put("input_schema_json", s.inputSchemaJson)
                    put("auto_run_trusted", s.autoRunTrusted)
                    put("run_count", s.runCount)
                    s.lastStatus?.let { put("last_status", it) }
                    s.lastError?.let { put("last_error", it) }
                }
                if (slice != null) {
                    if (s.daemonSource != null) put("source", slice) else put("steps_json", slice)
                }
            },
            displayText = "Inspected script '${s.id}' ($totalChars chars, has_more=$hasMore).",
        )
    }
}

class KiraScriptPatchTool(private val service: ScriptToolService) : KiraTool {
    override val name = "kira_script_patch"
    override val description = "Apply a targeted search-and-replace patch (or multi-edit batch) to a saved script without rewriting the entire file. Supports dry_run and if_match_sha256."
    override val effectClass = EffectClass.LOCAL_WRITE
    override val scope = ToolScope.BASE
    override val untrustedByDefault = false
    override val inputSchema = scriptObjSchema(
        mapOf(
            "id" to scriptStrProp("Saved script ID to patch"),
            "old_text" to scriptStrProp("Exact existing text snippet to replace (omit when passing edits[])"),
            "new_text" to scriptStrProp("Replacement text (omit when passing edits[])"),
            "replace_all" to buildJsonObject { put("type", "boolean"); put("description", "Replace all occurrences instead of requiring a unique match (default false)") },
            "edits" to buildJsonObject {
                put("type", "array")
                put("description", "Optional ordered array of {old_text, new_text, replace_all?} edits applied atomically")
                put("items", buildJsonObject {
                    put("type", "object")
                    put("properties", buildJsonObject {
                        put("old_text", scriptStrProp("Exact existing text snippet"))
                        put("new_text", scriptStrProp("Replacement text"))
                        put("replace_all", buildJsonObject { put("type", "boolean"); put("description", "Replace all matches") })
                    })
                })
            },
            "dry_run" to buildJsonObject { put("type", "boolean"); put("description", "Validate patch without writing to disk/DB") },
            "if_match_sha256" to scriptStrProp("Optional expected SHA-256 of current source for optimistic concurrency"),
            "secret_env_bindings" to buildJsonObject {
                put("type", "object")
                put("description", "Optional updated map of ENV_VAR_NAME -> vault secret_name (pass {} to clear bindings)")
            },
            "daemon_id" to scriptStrProp("Optional paired daemon ID"),
        ),
        required = listOf("id"),
    )

    override suspend fun invoke(ctx: ToolContext, args: JsonObject): ToolOutcome {
        val id = (args["id"] ?: args["script_id"])?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
        val oldText = args["old_text"]?.jsonPrimitive?.contentOrNull.orEmpty()
        val newText = args["new_text"]?.jsonPrimitive?.contentOrNull
        val replaceAll = args["replace_all"]?.jsonPrimitive?.booleanOrNull ?: false
        val edits = args["edits"] as? JsonArray
        val dryRun = args["dry_run"]?.jsonPrimitive?.booleanOrNull ?: false
        val ifMatchSha256 = args["if_match_sha256"]?.jsonPrimitive?.contentOrNull
        val secretEnvBindings = when (
            val parsed = parseJsonObjectParam(
                args["secret_env_bindings"] ?: args["secretEnvBindings"],
                "secret_env_bindings",
            )
        ) {
            is Outcome.Failure -> return ToolOutcome.Error("invalid_args", parsed.error.detail ?: parsed.error.messageKey)
            is Outcome.Success -> parsed.value
        }
        val daemonId = args["daemon_id"]?.jsonPrimitive?.contentOrNull
        if ((edits == null || edits.isEmpty()) && (oldText.isEmpty() || newText == null) && secretEnvBindings == null) {
            return ToolOutcome.Error("invalid_args", "kira_script_patch requires old_text + new_text, edits[], or secret_env_bindings")
        }
        if (ctx.isTainted && !dryRun) {
            val preview = when {
                edits != null && edits.isNotEmpty() -> "${edits.size} edit(s) to '$id'"
                oldText.isNotEmpty() -> "- ${oldText.replace("\n", "\\n").take(140)}\n+ ${(newText ?: "").replace("\n", "\\n").take(140)}"
                else -> "Update secret_env_bindings on '$id'"
            }
            return ToolOutcome.ProposedEffect(
                request = EffectRequest(
                    spaceId = ctx.spaceId,
                    runId = ctx.runId,
                    kind = KIND_SCRIPT_PATCH,
                    tool = name,
                    target = "script/$id",
                    args = buildJsonObject {
                        put("id", id)
                        if (edits != null && edits.isNotEmpty()) {
                            put("edits", edits)
                        } else if (oldText.isNotEmpty()) {
                            put("old_text", oldText)
                            put("new_text", newText ?: "")
                            put("replace_all", replaceAll)
                        }
                        if (secretEnvBindings != null) put("secret_env_bindings", secretEnvBindings)
                        if (!ifMatchSha256.isNullOrBlank()) put("if_match_sha256", ifMatchSha256)
                        if (daemonId != null) put("daemon_id", daemonId)
                    },
                    trustedTarget = false,
                    autoApproveTrusted = false,
                ),
                displaySummary = "Approve patch to script '$id':\n$preview",
            )
        }
        return when (
            val res = service.patchScript(
                id = id,
                oldText = oldText,
                newText = newText ?: "",
                replaceAll = replaceAll,
                daemonId = daemonId,
                edits = edits,
                dryRun = dryRun,
                ifMatchSha256 = ifMatchSha256,
                secretEnvBindings = secretEnvBindings,
            )
        ) {
            is Outcome.Failure -> ToolOutcome.Error("script_patch_failed", res.error.detail ?: res.error.messageKey)
            is Outcome.Success -> ToolOutcome.Result(
                data = res.value,
                displayText = if (dryRun) "Dry-run patch validated for '$id'." else "Patched saved script '$id'.",
            )
        }
    }
}

class KiraScriptUpdateTool(private val service: ScriptToolService) : KiraTool {
    override val name = "kira_script_update"
    override val description = "Update or self-heal an existing saved script's steps, source, or description while preserving its id and run history."
    override val effectClass = EffectClass.LOCAL_WRITE
    override val scope = ToolScope.BASE
    override val untrustedByDefault = false
    override val inputSchema = scriptObjSchema(
        mapOf(
            "id" to scriptStrProp("Existing script ID to update"),
            "name" to scriptStrProp("Optional updated title"),
            "description" to scriptStrProp("Optional updated description"),
            "target" to scriptStrProp("Optional updated target: local | browser | daemon"),
            "steps" to buildJsonObject {
                put("type", "array")
                put("description", "Optional updated steps array for local/browser targets")
                put("items", buildJsonObject {
                    put("type", "object")
                    put("properties", buildJsonObject {
                        put("kind", buildJsonObject { put("type", "string"); put("description", "Step kind") })
                    })
                })
            },
            "source" to scriptStrProp("Optional updated script source for daemon target"),
            "runtime" to scriptStrProp("Optional updated runtime for daemon target"),
            "secret_env_bindings" to buildJsonObject {
                put("type", "object")
                put("description", "Optional updated map of ENV_VAR_NAME -> vault secret_name for daemon target (pass {} to clear)")
            },
            "daemon_id" to scriptStrProp("Optional paired daemon ID"),
        ),
        required = listOf("id"),
    )

    override suspend fun invoke(ctx: ToolContext, args: JsonObject): ToolOutcome {
        val id = (args["id"] ?: args["script_id"])?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
        val existing = service.getScript(id)
            ?: return ToolOutcome.Error("script_not_found", "No saved script '$id' to update")
        val nextTarget = (args["target"]?.jsonPrimitive?.contentOrNull ?: existing.target).trim().lowercase()
        val nextStepsJson = (args["steps"] as? JsonArray)?.toString() ?: existing.stepsJson
        val nextSource = args["source"]?.jsonPrimitive?.contentOrNull ?: existing.daemonSource
        val nextRuntime = (args["runtime"]?.jsonPrimitive?.contentOrNull ?: existing.daemonRuntime).trim().lowercase().ifEmpty { "sh" }
        val nextName = args["name"]?.jsonPrimitive?.contentOrNull ?: existing.name
        val nextDesc = args["description"]?.jsonPrimitive?.contentOrNull ?: existing.description
        val nextInputSchema = (parseJsonObjectParam(args["input_schema"], "input_schema") as? Outcome.Success)
            ?.value?.toString() ?: existing.inputSchemaJson
        val secretEnvBindings = when (
            val parsed = parseJsonObjectParam(
                args["secret_env_bindings"] ?: args["secretEnvBindings"],
                "secret_env_bindings",
            )
        ) {
            is Outcome.Failure -> return ToolOutcome.Error("invalid_args", parsed.error.detail ?: parsed.error.messageKey)
            is Outcome.Success -> parsed.value
        }
        val daemonId = args["daemon_id"]?.jsonPrimitive?.contentOrNull
        if (ctx.isTainted) {
            return ToolOutcome.ProposedEffect(
                request = EffectRequest(
                    spaceId = ctx.spaceId,
                    runId = ctx.runId,
                    kind = KIND_SCRIPT_SAVE,
                    tool = name,
                    target = "$nextTarget/${existing.id}",
                    args = buildJsonObject {
                        put("id", existing.id)
                        put("name", nextName)
                        put("description", nextDesc)
                        put("target", nextTarget)
                        put("steps_json", nextStepsJson)
                        put("input_schema_json", nextInputSchema)
                        if (nextSource != null) put("source", nextSource)
                        put("runtime", nextRuntime)
                        if (secretEnvBindings != null) put("secret_env_bindings", secretEnvBindings)
                        if (daemonId != null) put("daemon_id", daemonId)
                    },
                    trustedTarget = false,
                    autoApproveTrusted = false,
                ),
                displaySummary = "Approve updating script '${existing.id}' ($nextTarget) after reading external content",
            )
        }
        val codeOrTargetChanged =
            nextTarget != existing.target.trim().lowercase() ||
                nextStepsJson != existing.stepsJson ||
                nextSource != existing.daemonSource ||
                nextRuntime != existing.daemonRuntime.trim().lowercase()
        val res = service.saveScript(
            id = existing.id,
            name = nextName,
            description = nextDesc,
            target = nextTarget,
            stepsJson = nextStepsJson,
            inputSchemaJson = nextInputSchema,
            daemonSource = nextSource,
            daemonRuntime = nextRuntime,
            autoRunTrusted = if (codeOrTargetChanged) false else existing.autoRunTrusted,
            daemonId = daemonId,
            secretEnvBindings = secretEnvBindings,
        )
        return when (res) {
            is Outcome.Failure -> ToolOutcome.Error("script_update_failed", res.error.detail ?: res.error.messageKey)
            is Outcome.Success -> ToolOutcome.Result(
                data = buildJsonObject { put("updated", true); put("id", res.value.id) },
                displayText = "Updated saved script '${res.value.id}'.",
            )
        }
    }
}

class KiraScriptDeleteTool(private val service: ScriptToolService) : KiraTool {
    override val name = "kira_script_delete"
    override val description = "Delete a saved reusable script by id (also removes it from paired kira-daemon if daemon-targeted)."
    override val effectClass = EffectClass.LOCAL_WRITE
    override val scope = ToolScope.BASE
    override val untrustedByDefault = false
    override val inputSchema = scriptObjSchema(
        mapOf(
            "id" to scriptStrProp("Saved script ID to delete"),
            "daemon_id" to scriptStrProp("Optional paired daemon ID"),
        ),
        required = listOf("id"),
    )

    override suspend fun invoke(ctx: ToolContext, args: JsonObject): ToolOutcome {
        val id = (args["id"] ?: args["script_id"])?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
        if (ctx.isTainted) {
            return ToolOutcome.ProposedEffect(
                request = EffectRequest(
                    spaceId = ctx.spaceId,
                    runId = ctx.runId,
                    kind = KIND_SCRIPT_DELETE,
                    tool = name,
                    target = "script/$id",
                    args = buildJsonObject {
                        put("id", id)
                        args["daemon_id"]?.jsonPrimitive?.contentOrNull?.let { put("daemon_id", it) }
                    },
                    trustedTarget = false,
                    autoApproveTrusted = false,
                ),
                displaySummary = "Approve deleting script '$id' after reading external content",
            )
        }
        val deleted = service.deleteScript(id, args["daemon_id"]?.jsonPrimitive?.contentOrNull)
        return ToolOutcome.Result(
            data = buildJsonObject { put("deleted", deleted); put("id", id) },
            displayText = if (deleted) "Deleted script '$id'." else "Script '$id' was not found.",
        )
    }
}

private val scriptEffectJson = Json { ignoreUnknownKeys = true }

fun scriptPatchEffectExecutor(service: ScriptToolService): EffectExecutor = EffectExecutor { eff ->
    val root = runCatching { scriptEffectJson.parseToJsonElement(eff.ceoJson).jsonObject["args"]?.jsonObject }.getOrNull()
        ?: return@EffectExecutor DispatchResult.Failed("missing script.patch args")
    val id = (root["id"] ?: root["script_id"])?.jsonPrimitive?.contentOrNull.orEmpty()
    val oldText = root["old_text"]?.jsonPrimitive?.contentOrNull.orEmpty()
    val newText = root["new_text"]?.jsonPrimitive?.contentOrNull.orEmpty()
    val replaceAll = root["replace_all"]?.jsonPrimitive?.booleanOrNull ?: false
    val edits = root["edits"] as? JsonArray
    val ifMatchSha = root["if_match_sha256"]?.jsonPrimitive?.contentOrNull
    val secretEnvBindings = (parseJsonObjectParam(root["secret_env_bindings"] ?: root["secretEnvBindings"], "secret_env_bindings") as? Outcome.Success)?.value
    val daemonId = root["daemon_id"]?.jsonPrimitive?.contentOrNull
    when (val res = service.patchScript(id, oldText, newText, replaceAll, daemonId, edits, dryRun = false, ifMatchSha256 = ifMatchSha, secretEnvBindings = secretEnvBindings)) {
        is Outcome.Success -> DispatchResult.Succeeded(res.value.toString().take(3_500))
        is Outcome.Failure -> DispatchResult.Failed(res.error.detail ?: res.error.messageKey)
    }
}

fun scriptSaveEffectExecutor(service: ScriptToolService): EffectExecutor = EffectExecutor { eff ->
    val root = runCatching { scriptEffectJson.parseToJsonElement(eff.ceoJson).jsonObject["args"]?.jsonObject }.getOrNull()
        ?: return@EffectExecutor DispatchResult.Failed("missing script.save args")
    val id = (root["id"] ?: root["script_id"])?.jsonPrimitive?.contentOrNull.orEmpty()
    val res = service.saveScript(
        id = id,
        name = root["name"]?.jsonPrimitive?.contentOrNull.orEmpty(),
        description = root["description"]?.jsonPrimitive?.contentOrNull.orEmpty(),
        target = root["target"]?.jsonPrimitive?.contentOrNull.orEmpty(),
        stepsJson = root["steps_json"]?.jsonPrimitive?.contentOrNull ?: "[]",
        inputSchemaJson = root["input_schema_json"]?.jsonPrimitive?.contentOrNull ?: """{"type":"object","properties":{}}""",
        daemonSource = root["source"]?.jsonPrimitive?.contentOrNull,
        daemonRuntime = root["runtime"]?.jsonPrimitive?.contentOrNull ?: "sh",
        daemonId = root["daemon_id"]?.jsonPrimitive?.contentOrNull,
        secretEnvBindings = (parseJsonObjectParam(root["secret_env_bindings"] ?: root["secretEnvBindings"], "secret_env_bindings") as? Outcome.Success)?.value,
    )
    when (res) {
        is Outcome.Success -> DispatchResult.Succeeded("Saved script '${res.value.id}' (${res.value.target}).")
        is Outcome.Failure -> DispatchResult.Failed(res.error.detail ?: res.error.messageKey)
    }
}

fun scriptDeleteEffectExecutor(service: ScriptToolService): EffectExecutor = EffectExecutor { eff ->
    val root = runCatching { scriptEffectJson.parseToJsonElement(eff.ceoJson).jsonObject["args"]?.jsonObject }.getOrNull()
        ?: return@EffectExecutor DispatchResult.Failed("missing script.delete args")
    val id = (root["id"] ?: root["script_id"])?.jsonPrimitive?.contentOrNull.orEmpty()
    val deleted = service.deleteScript(id, root["daemon_id"]?.jsonPrimitive?.contentOrNull)
    DispatchResult.Succeeded(if (deleted) "Deleted script '$id'." else "Script '$id' was not found.")
}

fun scriptRunEffectExecutor(service: ScriptToolService): EffectExecutor = EffectExecutor { eff ->
    val root = runCatching { scriptEffectJson.parseToJsonElement(eff.ceoJson).jsonObject["args"]?.jsonObject }.getOrNull()
        ?: return@EffectExecutor DispatchResult.Failed("missing script.run args")
    val id = root["id"]?.jsonPrimitive?.contentOrNull.orEmpty()
    val script = service.getScript(id)
        ?: return@EffectExecutor DispatchResult.Failed("saved script '$id' not found")
    val scriptArgs = (root["args"] as? JsonObject) ?: JsonObject(emptyMap())
    val daemonId = root["daemon_id"]?.jsonPrimitive?.contentOrNull
    val ctx = ToolContext(
        spaceId = eff.spaceId,
        chatId = dev.kira.core.model.ChatId("script-effect"),
        runId = eff.runId ?: dev.kira.core.model.RunId("script_effect"),
        isTainted = false,
    )
    val report = service.executeScript(script, ctx, scriptArgs, daemonId)
    if (report.ok) {
        DispatchResult.Succeeded(report.toJsonObject().toString().take(3_500))
    } else {
        DispatchResult.Failed(report.error ?: "script failed")
    }
}

fun registerScriptTools(registry: ToolRegistrar, service: ScriptToolService) {
    registry.register(KiraScriptSaveTool(service))
    registry.register(KiraScriptRunTool(service))
    registry.register(KiraScriptListTool(service))
    registry.register(KiraScriptInspectTool(service))
    registry.register(KiraScriptUpdateTool(service))
    registry.register(KiraScriptPatchTool(service))
    registry.register(KiraScriptDeleteTool(service))
}

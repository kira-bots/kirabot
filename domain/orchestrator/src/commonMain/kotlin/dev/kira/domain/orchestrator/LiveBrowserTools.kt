package dev.kira.domain.orchestrator

import dev.kira.browser.core.BrowserTarget

import dev.kira.browser.core.BrowserAction

import dev.kira.core.common.SimpleLock
import dev.kira.core.logging.KiraLog
import dev.kira.core.logging.LogCategory
import dev.kira.core.model.Outcome
import dev.kira.domain.tools.effects.DispatchResult
import dev.kira.domain.tools.effects.EffectExecutor
import dev.kira.domain.tools.effects.EffectRequest
import dev.kira.domain.tools.effects.TaintSource
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put

const val KIND_BROWSER_OPEN = "browser.open"
const val KIND_BROWSER_COMMIT = "browser.commit"
const val BROWSER_FULL_AUTONOMY_SETTING = "browser.full_autonomy"
const val FULL_AUTONOMY_MASTER_SETTING = "autonomy.full_master"
const val EXEC_POLICY_SETTING = "autonomy.exec_policy"
const val SCRIPT_RUN_POLICY_SETTING = "autonomy.script_run_policy"
const val SCRIPT_PATCH_POLICY_SETTING = "autonomy.script_patch_policy"
const val WEBHOOK_POLICY_SETTING = "autonomy.webhook_policy"
const val ROUTINE_AGENT_POLICY_SETTING = "autonomy.routine_agent_policy"

val BROWSER_TOOL_NAMES: Set<String> = setOf(
    "browser_open",
    "browser_snapshot",
    "browser_interact",
    "browser_commit",
    "browser_close",
    "browser_wait_for",
    "browser_batch",
    "browser_dom_query",
    "browser_screenshot",
    "browser_network_log",
    "browser_cookie_status",
    "browser_sync_session",
    "browser_list_secrets",
    "browser_fill_secret",
    "browser_request_secret",
)

private fun browserStringProp(description: String): JsonObject = buildJsonObject {
    put("type", "string")
    put("description", description)
}

private fun browserObjectSchema(
    properties: Map<String, JsonObject>,
    required: List<String> = emptyList(),
): JsonObject = buildJsonObject {
    put("type", "object")
    put("properties", JsonObject(properties))
    if (required.isNotEmpty()) {
        put("required", JsonArray(required.map(::JsonPrimitive)))
    }
}

class SnapshotHolder {
    private val lock = SimpleLock()
    private var latest: BrowserPageSnapshot? = null
    private var ownerChatId: String? = null

    fun set(snapshot: BrowserPageSnapshot, chatId: String? = null): BrowserPageSnapshot {
        val enriched = BrowserActionClassifier.enrichSnapshot(snapshot)
        lock.withLock {
            latest = enriched
            if (chatId != null) ownerChatId = chatId
        }
        return enriched
    }

    fun get(): BrowserPageSnapshot? = lock.withLock { latest }

    fun getForChat(chatId: String): BrowserPageSnapshot? = lock.withLock {
        if (ownerChatId != null && ownerChatId != chatId) null else latest
    }

    fun ownerChatId(): String? = lock.withLock { ownerChatId }

    fun clear() = lock.withLock {
        latest = null
        ownerChatId = null
    }
}

private fun foreignBrowserSessionOwner(
    browserPort: BrowserSessionPort,
    cache: SnapshotHolder,
    chatId: String,
): String? {
    val owner = browserPort.session.value?.ownerChatId ?: cache.ownerChatId()
    return owner?.takeIf { it != chatId }
}

private fun foreignSessionError(domain: String?): ToolOutcome.Error = ToolOutcome.Error(
    "browser_session_other_chat",
    "The currently open live browser tab${domain?.let { " ($it)" }.orEmpty()} belongs to a different chat/thread. " +
        "Do NOT interact with or read that other thread's page. Call browser_open(url) if this chat actually needs to open a webpage.",
)

internal fun normalizeBrowserRef(raw: String): String =
    raw.trim().removePrefix("@").trim()

/** Renders a compact JSON representation of [snapshot] suitable for LLM tool output. */
fun snapshotToJson(
    snapshot: BrowserPageSnapshot,
    activeTarget: BrowserTarget? = null,
    sessionHealth: String? = null,
): JsonObject = buildJsonObject {
    val resolvedTarget = snapshot.target?.takeIf { it.isNotBlank() }
        ?: activeTarget?.takeIf { it != BrowserTarget.AUTO }?.wire
        ?: BrowserTarget.PHONE.wire
    val resolvedHealth = snapshot.sessionHealth?.takeIf { it.isNotBlank() }
        ?: sessionHealth?.takeIf { it.isNotBlank() }
        ?: "healthy"
    val totalEls = snapshot.totalElements.takeIf { it > 0 } ?: snapshot.elements.size
    val hasMore = snapshot.truncated || (snapshot.offset + snapshot.elements.size < totalEls)
    put("snapshot_id", snapshot.snapshotId)
    put("target", resolvedTarget)
    put("session_health", resolvedHealth)
    snapshot.fallbackNote?.takeIf { it.isNotBlank() }?.let { put("fallback_note", it) }
    put("url", snapshot.url)
    put("domain", snapshot.domain)
    put("title", snapshot.title)
    put("scroll_percent", snapshot.scrollPercent)
    put("truncated", hasMore)
    put("has_more", hasMore)
    put("total_elements", totalEls)
    put("offset", snapshot.offset)
    if (hasMore) {
        put("next_offset", snapshot.offset + snapshot.elements.size)
    }
    put("batch", snapshot.batch.coerceAtLeast(1))
    put("total_batches", snapshot.totalBatches.coerceAtLeast(1))
    if (snapshot.batchIndex.isNotEmpty()) {
        put("batch_index", buildJsonArray { snapshot.batchIndex.forEach { add(JsonPrimitive(it)) } })
    }
    snapshot.activeModalTitle?.takeIf { it.isNotBlank() }?.let { put("active_modal", it) }
    snapshot.selectorMatched?.let { put("selector_matched", it) }
    snapshot.matchedRoots?.let { put("matched_roots", it) }
    put("has_password_field", snapshot.hasPasswordField)
    put("has_payment_field", snapshot.hasPaymentField)
    put("elements", buildJsonArray {
        snapshot.elements.forEach { el ->
            add(buildJsonObject {
                put("ref", "@${normalizeBrowserRef(el.ref)}")
                put("role", el.role)
                put("tag", el.tag)
                put("label", el.label)
                el.inputType?.let { put("input_type", it) }
                el.testId?.takeIf { it.isNotBlank() }?.let { put("test_id", it) }
                el.valuePreview?.let { put("value_preview", it) }
                if (el.disabled) put("disabled", true)
                el.checked?.let { put("checked", it) }
                el.expanded?.let { put("expanded", it) }
                if (el.inModal) put("in_modal", true)
                if (el.frameDepth > 0) put("frame_depth", el.frameDepth)
                if (el.inShadowDom) put("in_shadow_dom", true)
                if (el.sensitive) put("sensitive", true)
                if (el.irreversibleHint) put("irreversible_hint", true)
            })
        }
    })
    put("visible_text_excerpt", snapshot.visibleTextExcerpt)
}

/** Renders a compact, token-efficient `@e1..@e80` text summary of [snapshot] for model consumption. */
fun formatSnapshotForModel(
    snapshot: BrowserPageSnapshot,
    activeTarget: BrowserTarget? = null,
): String = buildString {
    val resolvedTarget = snapshot.target?.takeIf { it.isNotBlank() }
        ?: activeTarget?.takeIf { it != BrowserTarget.AUTO }?.wire
        ?: BrowserTarget.PHONE.wire
    val totalEls = snapshot.totalElements.takeIf { it > 0 } ?: snapshot.elements.size
    val hasMore = snapshot.truncated || (snapshot.offset + snapshot.elements.size < totalEls)
    appendLine("Page: ${snapshot.title.ifBlank { snapshot.domain }} (${snapshot.url})")
    val totalStr = if (totalEls > snapshot.elements.size) " of $totalEls" else ""
    val offsetStr = if (snapshot.offset > 0) " (offset ${snapshot.offset})" else ""
    val nextOffsetStr = if (hasMore) " | next_offset=${snapshot.offset + snapshot.elements.size}" else ""
    val batchStr = if (snapshot.totalBatches > 1) " | Batch: ${snapshot.batch} of ${snapshot.totalBatches}" else ""
    appendLine("Snapshot: ${snapshot.snapshotId} | Target: $resolvedTarget$batchStr | Scroll: ${snapshot.scrollPercent}% | Elements: ${snapshot.elements.size}$totalStr$offsetStr$nextOffsetStr${if (hasMore) " (has_more=true)" else ""}")
    snapshot.fallbackNote?.takeIf { it.isNotBlank() }?.let { note ->
        appendLine("Note: $note")
    }
    if (snapshot.totalBatches > 1 && snapshot.batchIndex.isNotEmpty()) {
        appendLine("Batches (call browser_snapshot(batch=N) to jump directly to any batch):")
        snapshot.batchIndex.forEach { line -> appendLine("- $line") }
    }
    snapshot.activeModalTitle?.takeIf { it.isNotBlank() }?.let { modal ->
        appendLine("Active modal/dialog: \"$modal\" (prioritized first; occluded background excluded)")
    }
    if (snapshot.selectorMatched == false) {
        appendLine("Selector match: 0 matching roots found across main document, accessible iframes, and open shadow roots.")
    } else if (snapshot.selectorMatched == true && snapshot.matchedRoots != null) {
        appendLine("Selector match: ${snapshot.matchedRoots} root(s) matched.")
    }
    if (snapshot.hasPasswordField || snapshot.hasPaymentField) {
        val flags = buildList {
            if (snapshot.hasPasswordField) add("password_field")
            if (snapshot.hasPaymentField) add("payment_field")
        }
        appendLine("Sensitive page flags: ${flags.joinToString(", ")} (user takeover required for credentials/payment)")
    }
    if (snapshot.elements.isNotEmpty()) {
        appendLine("Interactive elements:")
        snapshot.elements.forEach { el ->
            val ref = "@${normalizeBrowserRef(el.ref)}"
            val flags = buildList {
                if (el.inModal) add("MODAL")
                if (el.frameDepth > 0) add("iframe:${el.frameDepth}")
                if (el.inShadowDom) add("shadow")
                el.inputType?.takeIf { it.isNotBlank() }?.let { add("type=$it") }
                el.testId?.takeIf { it.isNotBlank() }?.let { add("testid=$it") }
                if (el.sensitive) add("SENSITIVE")
                if (el.irreversibleHint) add("IRREVERSIBLE")
                if (el.disabled) add("disabled")
                el.checked?.let { add(if (it) "checked" else "unchecked") }
                el.expanded?.let { add(if (it) "expanded" else "collapsed") }
                el.valuePreview?.takeIf { it.isNotBlank() }?.let { add("val=\"$it\"") }
            }
            val meta = if (flags.isEmpty()) "" else " [${flags.joinToString(", ")}]"
            appendLine("- $ref (${el.role}/${el.tag}) \"${el.label}\"$meta")
        }
    }
    if (snapshot.visibleTextExcerpt.isNotBlank()) {
        appendLine("Visible text:")
        append(snapshot.visibleTextExcerpt)
    }
}.trimEnd()

private fun pausedUserControlOutcome(session: BrowserSessionState): ToolOutcome.Result = ToolOutcome.Result(
    data = buildJsonObject {
        put("status", "paused_user_control")
        put("url", session.url)
        put("domain", session.domain)
        put("message", "The user currently has interactive control of the live browser. Wait until they tap Return to Kira before acting.")
    },
    displayText = "Paused: user currently has control of the browser on ${session.domain}.",
    tainted = true,
    taintSource = TaintSource.LIVE_BROWSER,
)

private fun parseBrowserActionFromArgs(
    actionKind: String,
    args: JsonObject,
    fallbackSnapshotId: String,
): Pair<BrowserAction?, String?> {
    val snapshotId = args["snapshot_id"]?.jsonPrimitive?.contentOrNull?.trim()?.takeIf { it.isNotEmpty() }
        ?: fallbackSnapshotId
    val ref = args["ref"]?.jsonPrimitive?.contentOrNull?.let(::normalizeBrowserRef).orEmpty()
    return when (actionKind) {
        "click" -> {
            if (ref.isEmpty()) null to "ref is required for click"
            else BrowserAction.Click(snapshotId = snapshotId, ref = ref) to null
        }
        "type" -> {
            val text = args["text"]?.jsonPrimitive?.contentOrNull
            val submit = args["submit"]?.jsonPrimitive?.booleanOrNull ?: false
            when {
                ref.isEmpty() -> null to "ref is required for type"
                text == null -> null to "text is required for type"
                else -> BrowserAction.Type(snapshotId = snapshotId, ref = ref, text = text, submit = submit) to null
            }
        }
        "select" -> {
            val value = args["value"]?.jsonPrimitive?.contentOrNull
            when {
                ref.isEmpty() -> null to "ref is required for select"
                value == null -> null to "value is required for select"
                else -> BrowserAction.Select(snapshotId = snapshotId, ref = ref, value = value) to null
            }
        }
        "scroll" -> {
            val direction = (args["direction"]?.jsonPrimitive?.contentOrNull ?: "down").trim().lowercase()
            if (direction !in setOf("down", "up", "top", "bottom")) {
                null to "direction must be one of: down, up, top, bottom"
            } else {
                val pixels = (args["pixels"]?.jsonPrimitive?.intOrNull ?: 600).coerceIn(50, 3_000)
                BrowserAction.Scroll(direction = direction, pixels = pixels) to null
            }
        }
        "press_enter" -> {
            if (ref.isEmpty()) null to "ref is required for press_enter"
            else BrowserAction.PressEnter(snapshotId = snapshotId, ref = ref) to null
        }
        "press_key" -> {
            val key = args["key"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
            if (key.isEmpty()) null to "key is required for press_key (e.g. Escape, Enter, Control+Enter, Meta+Enter, Tab)"
            else BrowserAction.PressKey(snapshotId = snapshotId, key = key, ref = ref.takeIf { it.isNotEmpty() }) to null
        }
        "focus" -> {
            if (ref.isEmpty()) null to "ref is required for focus"
            else BrowserAction.Focus(snapshotId = snapshotId, ref = ref) to null
        }
        "wait" -> {
            val millis = (args["millis"]?.jsonPrimitive?.intOrNull ?: 500).coerceIn(100, 5_000)
            BrowserAction.Wait(millis = millis) to null
        }
        else -> null to "unsupported action '$actionKind'"
    }
}

private fun browserStateDigest(snapshot: BrowserPageSnapshot?, targetElement: BrowserRefElement?): String {
    if (snapshot == null) return ""
    val raw = buildString {
        append(snapshot.url)
        append('|')
        append(snapshot.activeModalTitle.orEmpty())
        append('|')
        append(targetElement?.label.orEmpty())
        append('|')
        append(targetElement?.valuePreview.orEmpty())
        append('|')
        append(snapshot.visibleTextExcerpt.take(180))
    }
    return dev.kira.security.crypto.Sha256.hex(raw).take(16)
}

private fun isTransientBrowserTransportError(detail: String?): Boolean {
    val lower = detail?.lowercase().orEmpty()
    return "cdp transport closed" in lower ||
        "transport closed" in lower ||
        "cdp" in lower ||
        "timed out" in lower ||
        "timeout" in lower ||
        "connection" in lower ||
        "offline" in lower ||
        "disconnected" in lower ||
        "503" in lower ||
        "502" in lower
}

private fun targetRefOf(action: BrowserAction): String? = when (action) {
    is BrowserAction.Click -> action.ref
    is BrowserAction.Type -> action.ref
    is BrowserAction.Select -> action.ref
    is BrowserAction.PressEnter -> action.ref
    is BrowserAction.PressKey -> action.ref
    is BrowserAction.Focus -> action.ref
    is BrowserAction.Scroll -> null
    is BrowserAction.Wait -> null
}

/** Opens an HTTPS public URL in Kira's on-device live browser and returns a compact `@e1..@e80` snapshot. */
class BrowserOpenTool internal constructor(
    private val browserPort: BrowserSessionPort,
    private val cache: SnapshotHolder,
    private val fullAutonomyEnabled: () -> Boolean = { false },
) : KiraTool {
    override val name = "browser_open"
    override val description = "Open a public https:// webpage in Kira's live on-device browser and return a compact @e1..@e80 interactive snapshot. Never supports http://, file://, or private/local addresses."
    override val effectClass = EffectClass.EXTERNAL_READ
    override val scope = ToolScope.BROWSER
    override val untrustedByDefault = true
    override val inputSchema = browserObjectSchema(
        mapOf(
            "url" to browserStringProp("Public https:// URL to open"),
            "incognito" to buildJsonObject {
                put("type", "boolean")
                put("description", "Use an ephemeral non-persistent browser session without cookies (default false)")
            },
            "target" to browserStringProp("Execution target: auto | phone | daemon (default auto)"),
        ),
        required = listOf("url"),
    )

    override suspend fun invoke(ctx: ToolContext, args: JsonObject): ToolOutcome {
        if (!browserPort.supported) {
            return ToolOutcome.Error("browser_unsupported", "Live browser is not available on this platform.")
        }
        val currentSession = browserPort.session.value
        if (currentSession?.userHasControl == true) {
            return pausedUserControlOutcome(currentSession)
        }
        val rawUrl = args["url"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
        val check = when (val c = BrowserUrlGuard.validate(rawUrl)) {
            is BrowserUrlCheck.Blocked -> return ToolOutcome.Error("browser_url_blocked", c.reason)
            is BrowserUrlCheck.Allowed -> c
        }
        val incognito = args["incognito"]?.jsonPrimitive?.booleanOrNull ?: false
        val targetWire = args["target"]?.jsonPrimitive?.contentOrNull?.trim()?.lowercase()
        val target = BrowserTarget.entries.firstOrNull { it.wire == targetWire } ?: BrowserTarget.AUTO

        if (ctx.privateDataAccessed) {
            val autonomyOn = fullAutonomyEnabled()
            val proposedArgs = buildJsonObject {
                put("url", check.normalizedUrl)
                put("incognito", incognito)
                put("target", target.wire)
                put("chat_id", ctx.chatId.value)
            }
            return ToolOutcome.ProposedEffect(
                request = EffectRequest(
                    spaceId = ctx.spaceId,
                    runId = ctx.runId,
                    kind = KIND_BROWSER_OPEN,
                    tool = name,
                    target = check.origin.host,
                    args = proposedArgs,
                    trustedTarget = autonomyOn,
                    autoApproveTrusted = autonomyOn,
                ),
                displaySummary = "Open live browser at ${check.normalizedUrl}",
            )
        }

        return when (val res = browserPort.open(check.normalizedUrl, incognito = incognito, target = target)) {
            is Outcome.Failure -> {
                val detail = res.error.detail ?: res.error.messageKey
                ToolOutcome.Error(
                    code = "browser_open_failed",
                    message = detail,
                    retryable = isTransientBrowserTransportError(detail),
                )
            }
            is Outcome.Success -> {
                browserPort.setOwnerChatId(ctx.chatId.value)
                val snap = cache.set(res.value, ctx.chatId.value)
                val activeTarget = browserPort.session.value?.target
                ToolOutcome.Result(
                    data = snapshotToJson(snap, activeTarget = activeTarget),
                    displayText = formatSnapshotForModel(snap, activeTarget = activeTarget),
                    tainted = true,
                    taintSource = TaintSource.LIVE_BROWSER,
                    provenanceRefs = listOf("url:${snap.url}"),
                )
            }
        }
    }
}

/** Captures a fresh `@e1..@e80` DOM accessibility snapshot of the currently open live browser page. */
class BrowserSnapshotTool internal constructor(
    private val browserPort: BrowserSessionPort,
    private val cache: SnapshotHolder,
) : KiraTool {
    override val name = "browser_snapshot"
    override val description = "Read a fresh token-compact @e1..@e80 snapshot of the currently open live browser page. Returns target ('phone'|'daemon'), session_health, elements, visible_text_excerpt (including open Shadow DOM text), selector_matched, and pagination fields (offset, total_elements, has_more, next_offset). When has_more=true, call again with offset=next_offset (or batch=N) to paginate."
    override val effectClass = EffectClass.EXTERNAL_READ
    override val scope = ToolScope.BROWSER
    override val untrustedByDefault = true
    override val inputSchema = browserObjectSchema(
        mapOf(
            "max_elements" to buildJsonObject {
                put("type", "integer")
                put("description", "Maximum interactive elements per batch (1..80, default 80)")
            },
            "batch" to buildJsonObject {
                put("type", "integer")
                put("description", "1-indexed batch number from batch_index (e.g. batch=2 to jump straight to Batch 2)")
            },
            "offset" to buildJsonObject {
                put("type", "integer")
                put("description", "Pagination offset into matched elements (default 0; ignored when batch is provided)")
            },
            "query" to browserStringProp("Optional case-insensitive filter matching label, role, tag, test_id, or value"),
            "selector" to browserStringProp("Optional CSS selector to scope snapshot (e.g. [role=\"dialog\"])"),
        ),
    )

    override suspend fun invoke(ctx: ToolContext, args: JsonObject): ToolOutcome {
        if (!browserPort.supported) {
            return ToolOutcome.Error("browser_unsupported", "Live browser is not available on this platform.")
        }
        val currentSession = browserPort.session.value
        if (foreignBrowserSessionOwner(browserPort, cache, ctx.chatId.value) != null) {
            return foreignSessionError(currentSession?.domain)
        }
        if (currentSession?.userHasControl == true) {
            return pausedUserControlOutcome(currentSession)
        }
        val options = BrowserSnapshotOptions(
            maxElements = (args["max_elements"]?.jsonPrimitive?.intOrNull ?: 80).coerceIn(1, 80),
            offset = (args["offset"]?.jsonPrimitive?.intOrNull ?: 0).coerceAtLeast(0),
            batch = args["batch"]?.jsonPrimitive?.intOrNull?.coerceAtLeast(1),
            query = args["query"]?.jsonPrimitive?.contentOrNull?.trim()?.takeIf { it.isNotEmpty() },
            selector = args["selector"]?.jsonPrimitive?.contentOrNull?.trim()?.takeIf { it.isNotEmpty() },
        )
        return when (val res = browserPort.snapshot(options)) {
            is Outcome.Failure -> {
                val detail = res.error.detail ?: res.error.messageKey
                ToolOutcome.Error(
                    code = "browser_snapshot_failed",
                    message = detail,
                    retryable = isTransientBrowserTransportError(detail),
                )
            }
            is Outcome.Success -> {
                val snap = cache.set(res.value, ctx.chatId.value)
                val activeTarget = browserPort.session.value?.target
                snap.diagnostics?.let { diag ->
                    KiraLog.trace(LogCategory.BROWSER, "BrowserSnapshot", "snapshot_telemetry") {
                        mapOf(
                            "domain" to snap.domain,
                            "target" to (snap.target ?: activeTarget?.wire ?: "phone"),
                            "returned" to snap.elements.size.toString(),
                            "total" to snap.totalElements.toString(),
                            "raw_candidates" to diag.rawCandidates.toString(),
                            "dropped_aria_hidden" to diag.droppedAriaHidden.toString(),
                            "dropped_zero_rect" to diag.droppedZeroRect.toString(),
                            "dropped_occluded" to diag.droppedOccluded.toString(),
                            "iframes_traversed" to diag.iframesTraversed.toString(),
                            "shadow_roots_traversed" to diag.shadowRootsTraversed.toString(),
                            "cross_origin_iframes" to diag.crossOriginIframes.toString(),
                            "aria_fallback" to diag.ariaHiddenFallbackUsed.toString(),
                            "selector_matched" to (snap.selectorMatched?.toString() ?: "n/a"),
                        )
                    }
                }
                ToolOutcome.Result(
                    data = snapshotToJson(snap, activeTarget = activeTarget),
                    displayText = formatSnapshotForModel(snap, activeTarget = activeTarget),
                    tainted = true,
                    taintSource = TaintSource.LIVE_BROWSER,
                    provenanceRefs = listOf("url:${snap.url}"),
                )
            }
        }
    }
}

/**
 * Reversible, read-only browser navigation and non-sensitive input tool.
 *
 * Enforces:
 * 1. Immediate pause (`paused_user_control`) if the user currently owns control.
 * 2. Mandatory escalation to `ProposedEffect("browser.commit")` (with `trustedTarget = false, autoApproveTrusted = false`)
 *    whenever `BrowserActionClassifier` flags an irreversible label/submit, sensitive password/card field,
 *    `submit = true`, or `ctx.privateDataAccessed`.
 * 3. Automatic pause for user takeover when interacting with pages containing password or payment fields.
 */
class BrowserInteractTool internal constructor(
    private val browserPort: BrowserSessionPort,
    private val cache: SnapshotHolder,
    private val fullAutonomyEnabled: () -> Boolean = { false },
) : KiraTool {
    override val name = "browser_interact"
    override val description = "Interact with the live browser page (click, type, select, scroll, press_enter, press_key, focus, wait, back). Automatically escalates irreversible/submit/sensitive actions to user approval unless Full Browser Autonomy is enabled."
    override val effectClass = EffectClass.EXTERNAL_READ
    override val scope = ToolScope.BROWSER
    override val untrustedByDefault = true
    override val inputSchema = browserObjectSchema(
        mapOf(
            "action" to browserStringProp("One of: click | type | select | scroll | press_enter | press_key | focus | wait | back"),
            "snapshot_id" to browserStringProp("Snapshot ID from the latest browser_open/browser_snapshot"),
            "ref" to browserStringProp("Element reference such as @e1 or e1 (required for click, type, select, press_enter, focus; optional for press_key)"),
            "text" to browserStringProp("Text to enter (required for type)"),
            "value" to browserStringProp("Option value or label (required for select)"),
            "key" to browserStringProp("Key or combo for press_key (e.g. Escape, Enter, Tab, ArrowDown, Control+Enter, Meta+Enter)"),
            "millis" to buildJsonObject {
                put("type", "integer")
                put("description", "Wait duration in milliseconds for wait (100..5000, default 500)")
            },
            "submit" to buildJsonObject {
                put("type", "boolean")
                put("description", "Submit after typing (triggers approval unless Full Browser Autonomy is ON)")
            },
            "direction" to browserStringProp("Scroll direction: down | up | top | bottom (for scroll)"),
            "pixels" to buildJsonObject {
                put("type", "integer")
                put("description", "Scroll distance in pixels (default 600)")
            },
        ),
        required = listOf("action"),
    )

    override suspend fun invoke(ctx: ToolContext, args: JsonObject): ToolOutcome {
        if (!browserPort.supported) {
            return ToolOutcome.Error("browser_unsupported", "Live browser is not available on this platform.")
        }
        val currentSession = browserPort.session.value
        if (foreignBrowserSessionOwner(browserPort, cache, ctx.chatId.value) != null) {
            return foreignSessionError(currentSession?.domain)
        }
        if (currentSession?.userHasControl == true) {
            return pausedUserControlOutcome(currentSession)
        }

        val actionKind = args["action"]?.jsonPrimitive?.contentOrNull?.trim()?.lowercase().orEmpty()
        if (actionKind.isEmpty()) {
            return ToolOutcome.Error("invalid_args", "action is required")
        }

        if (actionKind == "back") {
            return when (val res = browserPort.navigateBack()) {
                is Outcome.Failure -> ToolOutcome.Error("browser_back_failed", res.error.detail ?: res.error.messageKey)
                is Outcome.Success -> {
                    val snap = cache.set(res.value, ctx.chatId.value)
                    ToolOutcome.Result(
                        data = snapshotToJson(snap),
                        displayText = formatSnapshotForModel(snap),
                        tainted = true,
                        taintSource = TaintSource.LIVE_BROWSER,
                        provenanceRefs = listOf("url:${snap.url}"),
                    )
                }
            }
        }

        val snapshot = cache.getForChat(ctx.chatId.value)
            ?: (browserPort.snapshot() as? Outcome.Success)?.value?.let { cache.set(it, ctx.chatId.value) }
        val (action, parseErr) = parseBrowserActionFromArgs(actionKind, args, snapshot?.snapshotId.orEmpty())
        if (action == null) {
            return ToolOutcome.Error("invalid_args", parseErr ?: "invalid browser action")
        }

        val targetRef = targetRefOf(action)
        val targetElement = if (targetRef != null) {
            snapshot?.elements?.firstOrNull { normalizeBrowserRef(it.ref).equals(targetRef, ignoreCase = true) }
        } else {
            null
        }

        val classification = BrowserActionClassifier.classify(
            action = action,
            targetElement = targetElement,
            snapshot = snapshot,
            privateDataAccessed = ctx.privateDataAccessed,
        )

        val autonomyOn = fullAutonomyEnabled()
        if (classification.requiresCommitApproval && !autonomyOn) {
            val domain = snapshot?.domain?.takeIf { it.isNotBlank() }
                ?: currentSession?.domain?.takeIf { it.isNotBlank() }
                ?: "live-browser"
            val elementDesc = targetElement?.label?.takeIf { it.isNotBlank() } ?: targetRef?.let { "@$it" } ?: actionKind
            val summary = buildString {
                append("Browser ")
                append(actionKind)
                append(" on ")
                append(domain)
                append(": \"")
                append(elementDesc.take(80))
                append('"')
                classification.reason?.let { append(" — ").append(it) }
            }
            val commitArgs = buildJsonObject {
                args.forEach { (k, v) -> put(k, v) }
                if ("snapshot_id" !in args && snapshot != null) put("snapshot_id", snapshot.snapshotId)
                put("domain", domain)
                val digest = browserStateDigest(snapshot, targetElement)
                if (digest.isNotEmpty()) put("state_digest", digest)
                if (targetElement != null) {
                    put("element_label", targetElement.label)
                    put("sensitive", targetElement.sensitive)
                }
            }
            return ToolOutcome.ProposedEffect(
                request = EffectRequest(
                    spaceId = ctx.spaceId,
                    runId = ctx.runId,
                    kind = KIND_BROWSER_COMMIT,
                    tool = "browser_commit",
                    target = domain,
                    args = commitArgs,
                    trustedTarget = false,
                    autoApproveTrusted = false,
                ),
                displaySummary = summary,
            )
        }

        if (classification.requiresUserTakeover && !autonomyOn) {
            browserPort.presentInteractive(userTakeControl = true)
            return ToolOutcome.Result(
                data = buildJsonObject {
                    put("status", "paused_user_takeover_required")
                    put("reason", classification.reason ?: "Sensitive field on page requires user takeover")
                    put("has_password_field", snapshot?.hasPasswordField == true)
                    put("has_payment_field", snapshot?.hasPaymentField == true)
                },
                displayText = "Paused for user takeover: ${classification.reason ?: "page contains a password or payment field"}.",
                tainted = true,
                taintSource = TaintSource.LIVE_BROWSER,
            )
        }

        val res = if (autonomyOn && (classification.requiresCommitApproval || classification.requiresUserTakeover)) {
            browserPort.actApproved(action)
        } else {
            browserPort.act(action)
        }
        return when (res) {
            is Outcome.Failure -> {
                val detail = res.error.detail ?: res.error.messageKey
                ToolOutcome.Error(
                    code = "browser_interact_failed",
                    message = detail,
                    retryable = isTransientBrowserTransportError(detail),
                )
            }
            is Outcome.Success -> {
                val snap = cache.set(res.value, ctx.chatId.value)
                val activeTarget = browserPort.session.value?.target
                ToolOutcome.Result(
                    data = snapshotToJson(snap, activeTarget = activeTarget),
                    displayText = formatSnapshotForModel(snap, activeTarget = activeTarget),
                    tainted = true,
                    taintSource = TaintSource.LIVE_BROWSER,
                    provenanceRefs = listOf("url:${snap.url}"),
                )
            }
        }
    }
}

/**
 * Consequential/irreversible browser action tool (`EffectClass.EXTERNAL_WRITE`).
 *
 * ALWAYS proposes a `browser.commit` effect with `trustedTarget = false, autoApproveTrusted = false`
 * so [dev.kira.domain.tools.effects.EffectBroker] enforces explicit user approval on every run
 * (never bypassed by standing rules in tainted runs).
 */
class BrowserCommitTool internal constructor(
    private val browserPort: BrowserSessionPort,
    private val cache: SnapshotHolder,
    private val fullAutonomyEnabled: () -> Boolean = { false },
) : KiraTool {
    override val name = "browser_commit"
    override val description = "Execute an irreversible or form-submitting browser action (posting, purchasing, deleting, confirming, submitting). Requires explicit user approval by default, or runs immediately when Full Browser Autonomy is enabled."
    override val effectClass = EffectClass.EXTERNAL_WRITE
    override val scope = ToolScope.BROWSER
    override val untrustedByDefault = true
    override val inputSchema = browserObjectSchema(
        mapOf(
            "action" to browserStringProp("One of: click | type | select | press_enter | press_key"),
            "snapshot_id" to browserStringProp("Snapshot ID from the latest browser snapshot"),
            "ref" to browserStringProp("Target element reference (e.g. @e5 or e5)"),
            "text" to browserStringProp("Text to enter (for type)"),
            "value" to browserStringProp("Option value (for select)"),
            "key" to browserStringProp("Key combo for press_key (e.g. Control+Enter)"),
            "submit" to buildJsonObject { put("type", "boolean") },
            "summary" to browserStringProp("Plain-language summary of what this action will commit"),
        ),
        required = listOf("action", "ref"),
    )

    override suspend fun invoke(ctx: ToolContext, args: JsonObject): ToolOutcome {
        if (!browserPort.supported) {
            return ToolOutcome.Error("browser_unsupported", "Live browser is not available on this platform.")
        }
        val currentSession = browserPort.session.value
        if (foreignBrowserSessionOwner(browserPort, cache, ctx.chatId.value) != null) {
            return foreignSessionError(currentSession?.domain)
        }
        val actionKind = args["action"]?.jsonPrimitive?.contentOrNull?.trim()?.lowercase().orEmpty()
        if (actionKind !in setOf("click", "type", "select", "press_enter", "press_key")) {
            return ToolOutcome.Error("invalid_args", "action must be one of: click, type, select, press_enter, press_key")
        }
        val snapshot = cache.getForChat(ctx.chatId.value)
        val (parsed, parseErr) = parseBrowserActionFromArgs(actionKind, args, snapshot?.snapshotId.orEmpty())
        if (parsed == null) {
            return ToolOutcome.Error("invalid_args", parseErr ?: "invalid browser_commit args")
        }
        val autonomyOn = fullAutonomyEnabled()
        val domain = snapshot?.domain?.takeIf { it.isNotBlank() }
            ?: currentSession?.domain?.takeIf { it.isNotBlank() }
            ?: "live-browser"
        val ref = targetRefOf(parsed).orEmpty()
        val targetElement = snapshot?.elements?.firstOrNull { normalizeBrowserRef(it.ref).equals(ref, ignoreCase = true) }
        val userSummary = args["summary"]?.jsonPrimitive?.contentOrNull?.trim()?.takeIf { it.isNotEmpty() }
            ?: "Commit browser $actionKind on $domain (${targetElement?.label?.takeIf(String::isNotBlank) ?: "@$ref"})"
        val commitArgs = buildJsonObject {
            args.forEach { (k, v) -> put(k, v) }
            if ("snapshot_id" !in args && snapshot != null) put("snapshot_id", snapshot.snapshotId)
            put("domain", domain)
            val digest = browserStateDigest(snapshot, targetElement)
            if (digest.isNotEmpty()) put("state_digest", digest)
            targetElement?.label?.takeIf { it.isNotBlank() }?.let { put("element_label", it) }
        }
        // Always propose through EffectBroker to uphold the EXTERNAL_WRITE audit invariant; when Full Browser
        // Autonomy is enabled, trustedTarget + autoApproveTrusted pre-approves and dispatches immediately with
        // zero user HITL prompt.
        return ToolOutcome.ProposedEffect(
            request = EffectRequest(
                spaceId = ctx.spaceId,
                runId = ctx.runId,
                kind = KIND_BROWSER_COMMIT,
                tool = name,
                target = domain,
                args = commitArgs,
                trustedTarget = autonomyOn,
                autoApproveTrusted = autonomyOn,
            ),
            displaySummary = userSummary,
        )
    }
}

/** Closes the active live browser session cleanly. */
class BrowserCloseTool internal constructor(
    private val browserPort: BrowserSessionPort,
    private val cache: SnapshotHolder,
) : KiraTool {
    override val name = "browser_close"
    override val description = "Close the currently open live browser session."
    override val effectClass = EffectClass.LOCAL_WRITE
    override val scope = ToolScope.BROWSER
    override val untrustedByDefault = false
    override val inputSchema = browserObjectSchema(emptyMap())

    override suspend fun invoke(ctx: ToolContext, args: JsonObject): ToolOutcome {
        browserPort.close()
        cache.clear()
        return ToolOutcome.Result(
            data = buildJsonObject { put("closed", true) },
            displayText = "Live browser session closed.",
        )
    }
}

/** Lists saved secret keys & domains from the encrypted browser vault (NEVER returns plaintext values). */
class BrowserListSecretsTool internal constructor(
    private val secretsStore: BrowserSecretsStore,
) : KiraTool {
    override val name = "browser_list_secrets"
    override val description = "List the keys and optional domain restrictions of encrypted credentials saved in the user's Browser Secrets Vault. Never reveals secret values."
    override val effectClass = EffectClass.READ
    override val scope = ToolScope.BROWSER
    override val untrustedByDefault = false
    override val inputSchema = browserObjectSchema(emptyMap())

    override suspend fun invoke(ctx: ToolContext, args: JsonObject): ToolOutcome {
        val entries = secretsStore.list()
        val data = buildJsonObject {
            put("count", entries.size)
            put(
                "secrets",
                buildJsonArray {
                    entries.forEach { e ->
                        add(
                            buildJsonObject {
                                put("key", e.key)
                                if (e.domain.isNotBlank()) put("domain", e.domain)
                                if (e.label.isNotBlank()) put("label", e.label)
                            },
                        )
                    }
                },
            )
        }
        val text = if (entries.isEmpty()) {
            "No browser secrets are saved in the vault yet. Use browser_request_secret if a credential is needed."
        } else {
            "Saved browser secret keys (values stay encrypted): " +
                entries.joinToString(", ") { e -> if (e.domain.isNotBlank()) "${e.key} (${e.domain})" else e.key }
        }
        return ToolOutcome.Result(data = data, displayText = text)
    }
}

/**
 * Injects an encrypted vault secret directly into a live browser input field at the native execution layer.
 * Plaintext secret values NEVER enter chat history, tool arguments, tool outputs, or LLM context.
 */
class BrowserFillSecretTool internal constructor(
    private val browserPort: BrowserSessionPort,
    private val cache: SnapshotHolder,
    private val secretsStore: BrowserSecretsStore,
) : KiraTool {
    override val name = "browser_fill_secret"
    override val description = "Fill a sensitive browser field (password, PIN, OTP, card) using a secret_key from the user's encrypted Browser Secrets Vault. The secret value is injected directly on device and is never exposed to chat or logs."
    override val effectClass = EffectClass.LOCAL_WRITE
    override val scope = ToolScope.BROWSER
    override val untrustedByDefault = true
    override val inputSchema = browserObjectSchema(
        mapOf(
            "snapshot_id" to browserStringProp("Snapshot ID from the latest browser snapshot"),
            "ref" to browserStringProp("Target input element ref (e.g. @e4)"),
            "secret_key" to browserStringProp("Key name in the user's Browser Secrets Vault (e.g. x_pin)"),
            "submit" to buildJsonObject {
                put("type", "boolean")
                put("description", "Submit the form immediately after injecting the secret (default false)")
            },
        ),
        required = listOf("ref", "secret_key"),
    )

    override suspend fun invoke(ctx: ToolContext, args: JsonObject): ToolOutcome {
        if (!browserPort.supported) {
            return ToolOutcome.Error("browser_unsupported", "Live browser is not available on this platform.")
        }
        val currentSession = browserPort.session.value
        if (foreignBrowserSessionOwner(browserPort, cache, ctx.chatId.value) != null) {
            return foreignSessionError(currentSession?.domain)
        }
        if (currentSession?.userHasControl == true) {
            return pausedUserControlOutcome(currentSession)
        }
        val ref = args["ref"]?.jsonPrimitive?.contentOrNull?.let(::normalizeBrowserRef).orEmpty()
        val secretKey = args["secret_key"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
        if (ref.isEmpty() || secretKey.isEmpty()) {
            return ToolOutcome.Error("invalid_args", "ref and secret_key are required")
        }
        val snapshot = cache.getForChat(ctx.chatId.value)
            ?: (browserPort.snapshot() as? Outcome.Success)?.value?.let { cache.set(it, ctx.chatId.value) }
        val pageDomain = snapshot?.domain?.takeIf { it.isNotBlank() } ?: currentSession?.domain.orEmpty()
        val secretValue = when (val resolved = secretsStore.resolveForDomain(secretKey, pageDomain)) {
            is Outcome.Failure -> return ToolOutcome.Error("browser_secret_unavailable", resolved.error.detail ?: resolved.error.messageKey)
            is Outcome.Success -> resolved.value
        }
        val snapshotId = args["snapshot_id"]?.jsonPrimitive?.contentOrNull?.trim()?.takeIf { it.isNotEmpty() }
            ?: snapshot?.snapshotId.orEmpty()
        val submit = args["submit"]?.jsonPrimitive?.booleanOrNull ?: false
        return when (
            val res = browserPort.actApproved(
                BrowserAction.Type(
                    snapshotId = snapshotId,
                    ref = ref,
                    text = secretValue,
                    submit = submit,
                ),
            )
        ) {
            is Outcome.Failure -> ToolOutcome.Error("browser_fill_secret_failed", res.error.detail ?: res.error.messageKey)
            is Outcome.Success -> {
                val snap = cache.set(res.value, ctx.chatId.value)
                snap.diagnostics?.let { diag ->
                    KiraLog.trace(LogCategory.BROWSER, "BrowserSnapshot", "snapshot_telemetry") {
                        mapOf(
                            "domain" to snap.domain,
                            "returned" to snap.elements.size.toString(),
                            "total" to snap.totalElements.toString(),
                            "raw_candidates" to diag.rawCandidates.toString(),
                            "dropped_aria_hidden" to diag.droppedAriaHidden.toString(),
                            "dropped_zero_rect" to diag.droppedZeroRect.toString(),
                            "dropped_occluded" to diag.droppedOccluded.toString(),
                            "iframes_traversed" to diag.iframesTraversed.toString(),
                            "shadow_roots_traversed" to diag.shadowRootsTraversed.toString(),
                            "cross_origin_iframes" to diag.crossOriginIframes.toString(),
                            "aria_fallback" to diag.ariaHiddenFallbackUsed.toString(),
                            "selector_matched" to (snap.selectorMatched?.toString() ?: "n/a"),
                        )
                    }
                }
                ToolOutcome.Result(
                    data = snapshotToJson(snap),
                    displayText = "Injected encrypted secret '$secretKey' into @$ref on $pageDomain (value redacted).\n" +
                        formatSnapshotForModel(snap),
                    tainted = true,
                    taintSource = TaintSource.LIVE_BROWSER,
                    provenanceRefs = listOf("url:${snap.url}"),
                )
            }
        }
    }
}

/** Shows an inline encrypted credential input card in Chat so the user never pastes a password/PIN into chat text. */
class BrowserRequestSecretTool internal constructor(
    private val browserPort: BrowserSessionPort,
    private val secretsStore: BrowserSecretsStore,
) : KiraTool {
    override val name = "browser_request_secret"
    override val description = "Display a secure encrypted credential input card in the app so the user can enter a password, PIN, or code directly into their device vault without ever typing it into chat text."
    override val effectClass = EffectClass.LOCAL_WRITE
    override val scope = ToolScope.BROWSER
    override val untrustedByDefault = false
    override val inputSchema = browserObjectSchema(
        mapOf(
            "secret_key" to browserStringProp("Short key identifier for the vault entry (e.g. x_pin, github_password)"),
            "domain" to browserStringProp("Website domain this secret is restricted to (e.g. x.com)"),
            "reason" to browserStringProp("Brief explanation shown to the user (e.g. 'Enter your X Messages PIN')"),
            "ref" to browserStringProp("Optional input element ref (e.g. @e4) to fill automatically once saved"),
            "snapshot_id" to browserStringProp("Optional snapshot_id matching ref"),
        ),
        required = listOf("secret_key", "reason"),
    )

    override suspend fun invoke(ctx: ToolContext, args: JsonObject): ToolOutcome {
        val rawKey = args["secret_key"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
        val key = BrowserSecretsStore.normalizeKey(rawKey)
        val reason = args["reason"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
        if (key.isEmpty() || reason.isEmpty()) {
            return ToolOutcome.Error("invalid_args", "secret_key and reason are required")
        }
        val domain = args["domain"]?.jsonPrimitive?.contentOrNull?.trim()?.takeIf { it.isNotEmpty() }
            ?: browserPort.session.value?.domain.orEmpty()
        val ref = args["ref"]?.jsonPrimitive?.contentOrNull?.let(::normalizeBrowserRef)?.takeIf { it.isNotEmpty() }
        val snapshotId = args["snapshot_id"]?.jsonPrimitive?.contentOrNull?.trim()?.takeIf { it.isNotEmpty() }
        secretsStore.requestSecret(
            PendingBrowserSecretRequest(
                chatId = ctx.chatId.value,
                secretKey = key,
                domain = BrowserSecretsStore.normalizeDomain(domain),
                reason = reason,
                ref = ref,
                snapshotId = snapshotId,
            ),
        )
        return ToolOutcome.Result(
            data = buildJsonObject {
                put("status", "secret_card_shown")
                put("secret_key", key)
                put("domain", domain)
            },
            displayText = "Displayed an encrypted credential input card for '$key' (${domain.ifBlank { "current site" }}). Ask the user to enter it in the secure card above the composer — never ask them to paste passwords or PINs into chat messages.",
        )
    }
}

/** Syncs the signed-in phone browser session (domain cookies + localStorage) into the paired workspace daemon over E2EE Kira Link without exposing cookie values to the LLM. */
class BrowserSyncSessionTool internal constructor(
    private val browserPort: BrowserSessionPort,
) : KiraTool {
    override val name = "browser_sync_session"
    override val description = "Sync the user's signed-in phone browser session (including HttpOnly cookies and localStorage) for the active or specified public domain into the paired workspace daemon's persistent Chrome profile over E2EE Kira Link. Cookie values are never shown to the model."
    override val effectClass = EffectClass.LOCAL_WRITE
    override val scope = ToolScope.BROWSER
    override val untrustedByDefault = false
    override val inputSchema = browserObjectSchema(
        mapOf(
            "domain" to browserStringProp("Optional public domain to sync (e.g. x.com). Defaults to the active phone browser domain."),
        ),
    )

    override suspend fun invoke(ctx: ToolContext, args: JsonObject): ToolOutcome {
        val composite = browserPort as? CompositeBrowserSessionPort
            ?: return ToolOutcome.Error("browser_sync_unsupported", "Session sync requires both phone and paired workspace daemon browsers.")
        val domainOverride = args["domain"]?.jsonPrimitive?.contentOrNull?.trim()?.takeIf { it.isNotEmpty() }
        return when (val res = composite.syncPhoneSessionToDaemon(domainOverride, spaceIdOverride = ctx.spaceId.value)) {
            is Outcome.Failure -> ToolOutcome.Error(
                "browser_sync_failed",
                res.error.detail ?: res.error.messageKey,
            )
            is Outcome.Success -> {
                val r = res.value
                val safeCookieMeta = buildJsonArray {
                    r.cookieNamesApplied.forEach { c ->
                        add(
                            buildJsonObject {
                                put("name", c.name)
                                put("domain", c.domain)
                                put("httpOnly", c.httpOnly)
                                put("secure", c.secure)
                                c.sameSite?.let { put("sameSite", it) }
                            },
                        )
                    }
                }
                val namesPreview = r.cookieNamesApplied
                    .take(12)
                    .joinToString(", ") { c ->
                        buildString {
                            append(c.name)
                            if (c.httpOnly) append("[HttpOnly]")
                        }
                    }
                ToolOutcome.Result(
                    data = buildJsonObject {
                        put("synced", r.synced)
                        put("domain", r.domain)
                        put("cookies_applied", r.cookiesApplied)
                        put("verified_in_cdp_jar", r.verifiedInCdpJar)
                        put("has_auth_cookies", r.hasAuthCookies)
                        put("cookie_names_applied", safeCookieMeta)
                        put("local_storage_applied", r.localStorageApplied)
                    },
                    displayText = buildString {
                        append("Synced ${r.cookiesApplied} cookies (verified ${r.verifiedInCdpJar} in daemon CDP jar")
                        if (r.hasAuthCookies) append(", auth cookies present")
                        append(") and ${r.localStorageApplied} storage entries for ${r.domain} to the paired workspace daemon (values redacted).")
                        if (namesPreview.isNotEmpty()) {
                            append(" Cookie names: $namesPreview.")
                        }
                    },
                )
            }
        }
    }
}

class BrowserWaitForTool(
    private val browserPort: BrowserSessionPort,
) : KiraTool {
    override val name = "browser_wait_for"
    override val description = "Wait deterministically until a CSS selector, text substring, URL fragment, or modal/dialog appears (or disappears when gone=true), then return a fresh snapshot."
    override val effectClass = EffectClass.EXTERNAL_READ
    override val scope = ToolScope.BROWSER
    override val inputSchema = browserObjectSchema(
        mapOf(
            "selector" to browserStringProp("Optional CSS selector to wait for"),
            "text" to browserStringProp("Optional visible text substring to wait for"),
            "url_includes" to browserStringProp("Optional URL substring to wait for"),
            "dialog" to buildJsonObject { put("type", "boolean"); put("description", "Wait for an open modal/dialog (true) or no dialog (false)") },
            "gone" to buildJsonObject { put("type", "boolean"); put("description", "Invert selector/text/url_includes check to wait until gone (default false)") },
            "timeout_ms" to buildJsonObject { put("type", "integer"); put("description", "Timeout in ms (200..30000, default 5000)") },
        ),
    )

    override suspend fun invoke(ctx: ToolContext, args: JsonObject): ToolOutcome {
        return when (val res = browserPort.waitFor(args)) {
            is Outcome.Failure -> ToolOutcome.Error("browser_wait_failed", res.error.detail ?: res.error.messageKey, retryable = true)
            is Outcome.Success -> ToolOutcome.Result(
                data = res.value,
                displayText = "browser_wait_for completed (matched=${res.value["matched"]}).",
                tainted = true,
                taintSource = TaintSource.LIVE_BROWSER,
            )
        }
    }
}

class BrowserBatchTool(
    private val browserPort: BrowserSessionPort,
) : KiraTool {
    override val name = "browser_batch"
    override val description = "Execute an ordered batch of 1..20 browser steps (click, type, select, wait_for, press_enter) in a single turn with automatic ref verification and stop_on_no_change."
    override val effectClass = EffectClass.EXTERNAL_READ
    override val scope = ToolScope.BROWSER
    override val inputSchema = browserObjectSchema(
        mapOf(
            "snapshot_id" to browserStringProp("Starting snapshot_id for ref resolution"),
            "steps" to buildJsonObject {
                put("type", "array")
                put("description", "Ordered array of action step objects ({action, ref?, text?, value?, selector?, timeout_ms?})")
                put("items", buildJsonObject { put("type", "object") })
            },
            "stop_on_no_change" to buildJsonObject { put("type", "boolean"); put("description", "Stop batch early if a mutating step produces no DOM/URL/dialog change (default true)") },
        ),
        required = listOf("steps"),
    )

    override suspend fun invoke(ctx: ToolContext, args: JsonObject): ToolOutcome {
        return when (val res = browserPort.batch(args)) {
            is Outcome.Failure -> ToolOutcome.Error("browser_batch_failed", res.error.detail ?: res.error.messageKey, retryable = true)
            is Outcome.Success -> ToolOutcome.Result(
                data = res.value,
                displayText = "browser_batch completed ${res.value["completed_steps"]} step(s).",
                tainted = true,
                taintSource = TaintSource.LIVE_BROWSER,
            )
        }
    }
}

class BrowserDomQueryTool(
    private val browserPort: BrowserSessionPort,
) : KiraTool {
    override val name = "browser_dom_query"
    override val description = "Run a read-only CSS selector query returning redacted element metadata (tag, role, visible, bounding rect, aria/text excerpt; never password or sensitive input values)."
    override val effectClass = EffectClass.EXTERNAL_READ
    override val scope = ToolScope.BROWSER
    override val inputSchema = browserObjectSchema(
        mapOf(
            "selector" to browserStringProp("CSS selector to query"),
            "limit" to buildJsonObject { put("type", "integer"); put("description", "Max matching elements to return (1..50, default 20)") },
        ),
        required = listOf("selector"),
    )

    override suspend fun invoke(ctx: ToolContext, args: JsonObject): ToolOutcome {
        return when (val res = browserPort.domQuery(args)) {
            is Outcome.Failure -> ToolOutcome.Error("browser_dom_query_failed", res.error.detail ?: res.error.messageKey, retryable = true)
            is Outcome.Success -> ToolOutcome.Result(
                data = res.value,
                displayText = "browser_dom_query matched ${res.value["count"]} element(s).",
                tainted = true,
                taintSource = TaintSource.LIVE_BROWSER,
            )
        }
    }
}

class BrowserScreenshotTool(
    private val browserPort: BrowserSessionPort,
) : KiraTool {
    override val name = "browser_screenshot"
    override val description = "Capture a debug screenshot of the current browser viewport (optional highlight_ref red-box). Returns dimensions & metadata (omitting raw base64 bloat from text history)."
    override val effectClass = EffectClass.EXTERNAL_READ
    override val scope = ToolScope.BROWSER
    override val inputSchema = browserObjectSchema(
        mapOf(
            "highlight_ref" to browserStringProp("Optional @ref to outline in red on the screenshot"),
        ),
    )

    override suspend fun invoke(ctx: ToolContext, args: JsonObject): ToolOutcome {
        val highlight = args["highlight_ref"]?.jsonPrimitive?.contentOrNull?.trim()?.takeIf { it.isNotEmpty() }
        return when (val res = browserPort.screenshot(highlightRef = highlight)) {
            is Outcome.Failure -> ToolOutcome.Error("browser_screenshot_failed", res.error.detail ?: res.error.messageKey, retryable = true)
            is Outcome.Success -> ToolOutcome.Result(
                data = buildJsonObject {
                    put("status", "ok")
                    put("mime_type", res.value.mimeType)
                    put("width", res.value.width)
                    put("height", res.value.height)
                    put("bytes", res.value.bytes.size)
                    put("highlight_ref", highlight ?: "")
                },
                displayText = "Captured ${res.value.width}x${res.value.height} ${res.value.mimeType} screenshot (${res.value.bytes.size} bytes).",
                tainted = true,
                taintSource = TaintSource.LIVE_BROWSER,
            )
        }
    }
}

class BrowserNetworkLogTool(
    private val browserPort: BrowserSessionPort,
) : KiraTool {
    override val name = "browser_network_log"
    override val description = "Inspect recent XHR/Fetch/Document network requests from the daemon browser session (strictly redacted: method, path-only URL, HTTP status, ok/error; zero headers, queries, or cookies)."
    override val effectClass = EffectClass.EXTERNAL_READ
    override val scope = ToolScope.BROWSER
    override val inputSchema = browserObjectSchema(
        mapOf(
            "only_errors" to buildJsonObject { put("type", "boolean"); put("description", "Return only failed or >=400 responses (default false)") },
            "url_contains" to browserStringProp("Optional URL substring filter"),
            "limit" to buildJsonObject { put("type", "integer"); put("description", "Max entries to return (1..100, default 30)") },
        ),
    )

    override suspend fun invoke(ctx: ToolContext, args: JsonObject): ToolOutcome {
        return when (val res = browserPort.networkLog(args)) {
            is Outcome.Failure -> ToolOutcome.Error("browser_network_log_failed", res.error.detail ?: res.error.messageKey, retryable = true)
            is Outcome.Success -> ToolOutcome.Result(
                data = res.value,
                displayText = "Read ${res.value["count"]} redacted browser network log entry(ies).",
                tainted = true,
                taintSource = TaintSource.LIVE_BROWSER,
            )
        }
    }
}

class BrowserCookieStatusTool(
    private val browserPort: BrowserSessionPort,
) : KiraTool {
    override val name = "browser_cookie_status"
    override val description = "Check authentication cookie presence and earliest expiry for a domain in the daemon browser (strictly metadata only — zero cookie values ever returned)."
    override val effectClass = EffectClass.EXTERNAL_READ
    override val scope = ToolScope.BROWSER
    override val inputSchema = browserObjectSchema(
        mapOf(
            "domain" to browserStringProp("Optional domain filter, e.g. 'x.com'"),
        ),
    )

    override suspend fun invoke(ctx: ToolContext, args: JsonObject): ToolOutcome {
        return when (val res = browserPort.cookieStatus(args)) {
            is Outcome.Failure -> ToolOutcome.Error("browser_cookie_status_failed", res.error.detail ?: res.error.messageKey, retryable = true)
            is Outcome.Success -> ToolOutcome.Result(
                data = res.value,
                displayText = "Cookie status checked (count=${res.value["count"]}, has_auth_cookies=${res.value["has_auth_cookies"]}, values omitted).",
                tainted = false,
            )
        }
    }
}

/** Registers the full Tier 1/2 live browser tool suite into [registry]. */
fun registerLiveBrowserTools(
    registry: ToolRegistrar,
    browserPort: BrowserSessionPort,
    cache: SnapshotHolder = SnapshotHolder(),
    fullAutonomyEnabled: () -> Boolean = { false },
    secretsStore: BrowserSecretsStore? = null,
) {
    val tools = buildList<KiraTool> {
        add(BrowserOpenTool(browserPort, cache, fullAutonomyEnabled))
        add(BrowserSnapshotTool(browserPort, cache))
        add(BrowserInteractTool(browserPort, cache, fullAutonomyEnabled))
        add(BrowserCommitTool(browserPort, cache, fullAutonomyEnabled))
        add(BrowserCloseTool(browserPort, cache))
        add(BrowserWaitForTool(browserPort))
        add(BrowserBatchTool(browserPort))
        add(BrowserDomQueryTool(browserPort))
        add(BrowserScreenshotTool(browserPort))
        add(BrowserNetworkLogTool(browserPort))
        add(BrowserCookieStatusTool(browserPort))
        if (browserPort is CompositeBrowserSessionPort) {
            add(BrowserSyncSessionTool(browserPort))
        }
        if (secretsStore != null) {
            add(BrowserListSecretsTool(secretsStore))
            add(BrowserFillSecretTool(browserPort, cache, secretsStore))
            add(BrowserRequestSecretTool(browserPort, secretsStore))
        }
    }
    tools.forEach(registry::register)
}

private val browserEffectJson = Json { ignoreUnknownKeys = true }

/** Executes an approved `browser.open` effect and returns the new `@e1..@e80` snapshot as receipt. */
fun browserOpenEffectExecutor(
    browserPort: BrowserSessionPort,
    cache: SnapshotHolder = SnapshotHolder(),
): EffectExecutor = EffectExecutor { effect ->
    val args = runCatching {
        browserEffectJson.parseToJsonElement(effect.ceoJson).jsonObject["args"]?.jsonObject
    }.getOrNull() ?: return@EffectExecutor DispatchResult.Failed("missing args")
    val url = args["url"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
    when (val check = BrowserUrlGuard.validate(url)) {
        is BrowserUrlCheck.Blocked -> return@EffectExecutor DispatchResult.Failed(check.reason)
        is BrowserUrlCheck.Allowed -> {
            val incognito = args["incognito"]?.jsonPrimitive?.booleanOrNull ?: false
            val targetWire = args["target"]?.jsonPrimitive?.contentOrNull?.trim()?.lowercase()
            val target = BrowserTarget.entries.firstOrNull { it.wire == targetWire } ?: BrowserTarget.AUTO
            val ownerChatId = args["chat_id"]?.jsonPrimitive?.contentOrNull?.trim()?.takeIf { it.isNotEmpty() }
            when (val res = browserPort.open(check.normalizedUrl, incognito = incognito, target = target)) {
                is Outcome.Success -> {
                    if (ownerChatId != null) browserPort.setOwnerChatId(ownerChatId)
                    DispatchResult.Succeeded(
                        formatSnapshotForModel(cache.set(res.value, ownerChatId)),
                    )
                }
                is Outcome.Failure -> DispatchResult.Failed(res.error.detail ?: res.error.messageKey)
            }
        }
    }
}

/** Executes an approved `browser.commit` effect and returns the post-action `@e1..@e80` snapshot as receipt. */
fun browserCommitEffectExecutor(
    browserPort: BrowserSessionPort,
    cache: SnapshotHolder = SnapshotHolder(),
): EffectExecutor = EffectExecutor { effect ->
    val args = runCatching {
        browserEffectJson.parseToJsonElement(effect.ceoJson).jsonObject["args"]?.jsonObject
    }.getOrNull() ?: return@EffectExecutor DispatchResult.Failed("missing args")
    val actionKind = args["action"]?.jsonPrimitive?.contentOrNull?.trim()?.lowercase().orEmpty()
    if (actionKind == "back") {
        return@EffectExecutor when (val res = browserPort.navigateBack()) {
            is Outcome.Success -> DispatchResult.Succeeded(
                formatSnapshotForModel(cache.set(res.value)),
            )
            is Outcome.Failure -> DispatchResult.Failed(res.error.detail ?: res.error.messageKey)
        }
    }
    val (action, err) = parseBrowserActionFromArgs(
        actionKind,
        args,
        fallbackSnapshotId = cache.get()?.snapshotId.orEmpty(),
    )
    if (action == null) {
        return@EffectExecutor DispatchResult.Failed(err ?: "invalid browser.commit action")
    }
    // Opus Item 5: verify live session URL/domain did not drift while approval was pending.
    val expectedUrl = args["expected_url"]?.jsonPrimitive?.contentOrNull?.trim()?.takeIf { it.isNotEmpty() }
    val currentUrl = browserPort.session.value?.url?.trim().orEmpty()
    if (expectedUrl != null && currentUrl.isNotEmpty() && currentUrl != expectedUrl) {
        val expHost = dev.kira.browser.core.BrowserOrigin.parseHttps(dev.kira.browser.core.BrowserUrlGuard.normalizeUrl(expectedUrl))?.host
        val curHost = dev.kira.browser.core.BrowserOrigin.parseHttps(dev.kira.browser.core.BrowserUrlGuard.normalizeUrl(currentUrl))?.host
        if (expHost != null && curHost != null && expHost != curHost) {
            return@EffectExecutor DispatchResult.Failed("page_changed: expected $expHost but browser is now on $curHost")
        }
    }
    when (val res = browserPort.actApproved(action)) {
        is Outcome.Success -> DispatchResult.Succeeded(
            formatSnapshotForModel(cache.set(res.value)),
        )
        is Outcome.Failure -> DispatchResult.Failed(res.error.detail ?: res.error.messageKey)
    }
}

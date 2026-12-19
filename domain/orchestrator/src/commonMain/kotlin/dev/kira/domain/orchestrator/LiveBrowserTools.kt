package dev.kira.domain.orchestrator

import dev.kira.core.common.SimpleLock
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

val BROWSER_TOOL_NAMES: Set<String> = setOf(
    "browser_open",
    "browser_snapshot",
    "browser_interact",
    "browser_commit",
    "browser_close",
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

    fun set(snapshot: BrowserPageSnapshot): BrowserPageSnapshot {
        val enriched = BrowserActionClassifier.enrichSnapshot(snapshot)
        lock.withLock { latest = enriched }
        return enriched
    }

    fun get(): BrowserPageSnapshot? = lock.withLock { latest }

    fun clear() = lock.withLock { latest = null }
}

internal fun normalizeBrowserRef(raw: String): String =
    raw.trim().removePrefix("@").trim()

/** Renders a compact JSON representation of [snapshot] suitable for LLM tool output. */
fun snapshotToJson(snapshot: BrowserPageSnapshot): JsonObject = buildJsonObject {
    put("snapshot_id", snapshot.snapshotId)
    put("url", snapshot.url)
    put("domain", snapshot.domain)
    put("title", snapshot.title)
    put("scroll_percent", snapshot.scrollPercent)
    put("truncated", snapshot.truncated)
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
                el.valuePreview?.let { put("value_preview", it) }
                if (el.disabled) put("disabled", true)
                el.checked?.let { put("checked", it) }
                if (el.sensitive) put("sensitive", true)
                if (el.irreversibleHint) put("irreversible_hint", true)
            })
        }
    })
    put("visible_text_excerpt", snapshot.visibleTextExcerpt)
}

/** Renders a compact, token-efficient `@e1..@e80` text summary of [snapshot] for model consumption. */
fun formatSnapshotForModel(snapshot: BrowserPageSnapshot): String = buildString {
    appendLine("Page: ${snapshot.title.ifBlank { snapshot.domain }} (${snapshot.url})")
    appendLine("Snapshot: ${snapshot.snapshotId} | Scroll: ${snapshot.scrollPercent}% | Elements: ${snapshot.elements.size}${if (snapshot.truncated) " (truncated)" else ""}")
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
                el.inputType?.takeIf { it.isNotBlank() }?.let { add("type=$it") }
                if (el.sensitive) add("SENSITIVE")
                if (el.irreversibleHint) add("IRREVERSIBLE")
                if (el.disabled) add("disabled")
                el.checked?.let { add(if (it) "checked" else "unchecked") }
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
        else -> null to "unsupported action '$actionKind'"
    }
}

private fun targetRefOf(action: BrowserAction): String? = when (action) {
    is BrowserAction.Click -> action.ref
    is BrowserAction.Type -> action.ref
    is BrowserAction.Select -> action.ref
    is BrowserAction.PressEnter -> action.ref
    is BrowserAction.Scroll -> null
}

/** Opens an HTTPS public URL in Kira's on-device live browser and returns a compact `@e1..@e80` snapshot. */
class BrowserOpenTool internal constructor(
    private val browserPort: BrowserSessionPort,
    private val cache: SnapshotHolder,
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
            val proposedArgs = buildJsonObject {
                put("url", check.normalizedUrl)
                put("incognito", incognito)
                put("target", target.wire)
            }
            return ToolOutcome.ProposedEffect(
                request = EffectRequest(
                    spaceId = ctx.spaceId,
                    runId = ctx.runId,
                    kind = KIND_BROWSER_OPEN,
                    tool = name,
                    target = check.origin.host,
                    args = proposedArgs,
                    trustedTarget = false,
                    autoApproveTrusted = false,
                ),
                displaySummary = "Open live browser at ${check.normalizedUrl}",
            )
        }

        return when (val res = browserPort.open(check.normalizedUrl, incognito = incognito, target = target)) {
            is Outcome.Failure -> ToolOutcome.Error("browser_open_failed", res.error.detail ?: res.error.messageKey)
            is Outcome.Success -> {
                val snap = cache.set(res.value)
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
}

/** Captures a fresh `@e1..@e80` DOM accessibility snapshot of the currently open live browser page. */
class BrowserSnapshotTool internal constructor(
    private val browserPort: BrowserSessionPort,
    private val cache: SnapshotHolder,
) : KiraTool {
    override val name = "browser_snapshot"
    override val description = "Read a fresh token-compact @e1..@e80 snapshot of the currently open live browser page."
    override val effectClass = EffectClass.EXTERNAL_READ
    override val scope = ToolScope.BROWSER
    override val untrustedByDefault = true
    override val inputSchema = browserObjectSchema(
        mapOf(
            "max_elements" to buildJsonObject {
                put("type", "integer")
                put("description", "Maximum interactive elements to capture (1..80, default 80)")
            },
        ),
    )

    override suspend fun invoke(ctx: ToolContext, args: JsonObject): ToolOutcome {
        if (!browserPort.supported) {
            return ToolOutcome.Error("browser_unsupported", "Live browser is not available on this platform.")
        }
        val currentSession = browserPort.session.value
        if (currentSession?.userHasControl == true) {
            return pausedUserControlOutcome(currentSession)
        }
        val maxElements = (args["max_elements"]?.jsonPrimitive?.intOrNull ?: 80).coerceIn(1, 80)
        return when (val res = browserPort.snapshot(maxElements)) {
            is Outcome.Failure -> ToolOutcome.Error("browser_snapshot_failed", res.error.detail ?: res.error.messageKey)
            is Outcome.Success -> {
                val snap = cache.set(res.value)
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
) : KiraTool {
    override val name = "browser_interact"
    override val description = "Perform reversible, non-sensitive interactions on the live browser page (scroll, back, non-submit link click, non-sensitive typing, select). Automatically escalates irreversible/submit/sensitive actions to user approval."
    override val effectClass = EffectClass.EXTERNAL_READ
    override val scope = ToolScope.BROWSER
    override val untrustedByDefault = true
    override val inputSchema = browserObjectSchema(
        mapOf(
            "action" to browserStringProp("One of: click | type | select | scroll | press_enter | back"),
            "snapshot_id" to browserStringProp("Snapshot ID from the latest browser_open/browser_snapshot"),
            "ref" to browserStringProp("Element reference such as @e1 or e1 (required for click, type, select, press_enter)"),
            "text" to browserStringProp("Text to enter (required for type)"),
            "value" to browserStringProp("Option value or label (required for select)"),
            "submit" to buildJsonObject {
                put("type", "boolean")
                put("description", "Submit after typing (triggers approval)")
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
                    val snap = cache.set(res.value)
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

        val snapshot = cache.get() ?: (browserPort.snapshot() as? Outcome.Success)?.value?.let(cache::set)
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

        if (classification.requiresCommitApproval) {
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

        if (classification.requiresUserTakeover) {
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

        return when (val res = browserPort.act(action)) {
            is Outcome.Failure -> ToolOutcome.Error("browser_interact_failed", res.error.detail ?: res.error.messageKey)
            is Outcome.Success -> {
                val snap = cache.set(res.value)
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
) : KiraTool {
    override val name = "browser_commit"
    override val description = "Propose an irreversible or form-submitting browser action (posting, purchasing, deleting, confirming, submitting). ALWAYS requires explicit user approval before executing."
    override val effectClass = EffectClass.EXTERNAL_WRITE
    override val scope = ToolScope.BROWSER
    override val untrustedByDefault = true
    override val inputSchema = browserObjectSchema(
        mapOf(
            "action" to browserStringProp("One of: click | type | select | press_enter"),
            "snapshot_id" to browserStringProp("Snapshot ID from the latest browser snapshot"),
            "ref" to browserStringProp("Target element reference (e.g. @e5 or e5)"),
            "text" to browserStringProp("Text to enter (for type)"),
            "value" to browserStringProp("Option value (for select)"),
            "submit" to buildJsonObject { put("type", "boolean") },
            "summary" to browserStringProp("Plain-language summary of what this action will commit"),
        ),
        required = listOf("action", "ref"),
    )

    override suspend fun invoke(ctx: ToolContext, args: JsonObject): ToolOutcome {
        if (!browserPort.supported) {
            return ToolOutcome.Error("browser_unsupported", "Live browser is not available on this platform.")
        }
        val actionKind = args["action"]?.jsonPrimitive?.contentOrNull?.trim()?.lowercase().orEmpty()
        if (actionKind !in setOf("click", "type", "select", "press_enter")) {
            return ToolOutcome.Error("invalid_args", "action must be one of: click, type, select, press_enter")
        }
        val snapshot = cache.get()
        val (parsed, parseErr) = parseBrowserActionFromArgs(actionKind, args, snapshot?.snapshotId.orEmpty())
        if (parsed == null) {
            return ToolOutcome.Error("invalid_args", parseErr ?: "invalid browser_commit args")
        }
        val domain = snapshot?.domain?.takeIf { it.isNotBlank() }
            ?: browserPort.session.value?.domain?.takeIf { it.isNotBlank() }
            ?: "live-browser"
        val ref = targetRefOf(parsed).orEmpty()
        val targetElement = snapshot?.elements?.firstOrNull { normalizeBrowserRef(it.ref).equals(ref, ignoreCase = true) }
        val userSummary = args["summary"]?.jsonPrimitive?.contentOrNull?.trim()?.takeIf { it.isNotEmpty() }
            ?: "Commit browser $actionKind on $domain (${targetElement?.label?.takeIf(String::isNotBlank) ?: "@$ref"})"
        val commitArgs = buildJsonObject {
            args.forEach { (k, v) -> put(k, v) }
            if ("snapshot_id" !in args && snapshot != null) put("snapshot_id", snapshot.snapshotId)
            put("domain", domain)
            targetElement?.label?.takeIf { it.isNotBlank() }?.let { put("element_label", it) }
        }
        return ToolOutcome.ProposedEffect(
            request = EffectRequest(
                spaceId = ctx.spaceId,
                runId = ctx.runId,
                kind = KIND_BROWSER_COMMIT,
                tool = name,
                target = domain,
                args = commitArgs,
                trustedTarget = false,
                autoApproveTrusted = false,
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

/** Registers the full Tier 1/2 live browser tool suite into [registry]. */
fun registerLiveBrowserTools(
    registry: ToolRegistrar,
    browserPort: BrowserSessionPort,
    cache: SnapshotHolder = SnapshotHolder(),
) {
    listOf(
        BrowserOpenTool(browserPort, cache),
        BrowserSnapshotTool(browserPort, cache),
        BrowserInteractTool(browserPort, cache),
        BrowserCommitTool(browserPort, cache),
        BrowserCloseTool(browserPort, cache),
    ).forEach(registry::register)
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
            when (val res = browserPort.open(check.normalizedUrl, incognito = incognito, target = target)) {
                is Outcome.Success -> DispatchResult.Succeeded(
                    formatSnapshotForModel(cache.set(res.value)),
                )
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
    when (val res = browserPort.actApproved(action)) {
        is Outcome.Success -> DispatchResult.Succeeded(
            formatSnapshotForModel(cache.set(res.value)),
        )
        is Outcome.Failure -> DispatchResult.Failed(res.error.detail ?: res.error.messageKey)
    }
}

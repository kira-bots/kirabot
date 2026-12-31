package dev.kira.domain.orchestrator

import dev.kira.core.common.SimpleLock
import dev.kira.core.model.ChatId
import dev.kira.core.model.RunId
import dev.kira.core.model.SpaceId
import dev.kira.domain.providers.ToolDefinition
import dev.kira.domain.tools.effects.EffectRequest
import dev.kira.domain.tools.effects.TaintSource
import kotlinx.serialization.json.JsonObject

/** Side-effect classification governing parallelism, approval and taint (architecture §6.3). */
enum class EffectClass {
    PURE,
    READ,
    LOCAL_WRITE,
    EXTERNAL_READ,
    EXTERNAL_WRITE,
}

/** Tool group used by [ToolSubsetter] to keep prompt tool schemas compact and prefix-cacheable. */
enum class ToolScope {
    BASE,
    MEMORY,
    WEB,
    BROWSER,
    CALENDAR,
    T3,
    MCP,
    DAEMON,
    /** Extended daemon admin/workflow tools (triggers, connectors, hosted MCP admin, secrets, KV, fs write/patch, bg exec). */
    DAEMON_ADMIN,
    VOICE,
    /** Debug-only self-diagnostics & bug-report tools. Strictly omitted in Release builds. */
    DEBUG_DIAGNOSTICS,
}

data class ToolContext(
    val spaceId: SpaceId,
    val chatId: ChatId,
    val runId: RunId,
    val isTainted: Boolean,
    val privateDataAccessed: Boolean = false,
    /**
     * Exact normalized `http(s)` URLs returned by `web_search` in this run or written directly by the user.
     * Lets `url_read` follow search results during a web research turn without approval spam while keeping
     * arbitrary or injected URLs blocked when tainted (Issue #17).
     */
    val allowedWebUrls: Set<String> = emptySet(),
    /**
     * The user message that started this run, and its text. Tools that record something the user said (memory_save)
     * cite it as the source, so nothing is stored without provenance (ADR-015, AT-AMEM-02). Null when the run has
     * no stored user message, such as a live voice session.
     */
    val userMessageId: String? = null,
    val userMessageText: String = "",
    /** The currently streaming assistant message id so media-generating tools can attach inline artifacts. */
    val assistantMessageId: String? = null,
)

/**
 * Normalizes a URL for exact-match allowlist comparison without collapsing query strings or fragments
 * (so an injected `?leak=...` parameter can never match a clean allowlisted URL).
 */
internal fun normalizeAllowedWebUrl(raw: String): String {
    val trimmed = raw.trim()
    if (!trimmed.startsWith("http://", ignoreCase = true) && !trimmed.startsWith("https://", ignoreCase = true)) {
        return ""
    }
    if ('?' in trimmed || '#' in trimmed) return trimmed
    return trimmed.trimEnd('/')
}

private val USER_URL_REGEX = Regex("""https?://[^\s<>"'`]+""")

/** Extracts explicit `http(s)` URLs written directly by the user, stripping common trailing punctuation. */
internal fun extractUserWebUrls(text: String): Set<String> =
    USER_URL_REGEX.findAll(text)
        .map { match -> match.value.trimEnd('.', ',', ';', ':', '!', '?', ')', ']', '}') }
        .map(::normalizeAllowedWebUrl)
        .filterTo(mutableSetOf()) { it.isNotEmpty() }

sealed interface ToolOutcome {
    data class Result(
        val data: JsonObject,
        val displayText: String,
        val tainted: Boolean = false,
        val taintSource: TaintSource? = null,
        val provenanceRefs: List<String> = emptyList(),
    ) : ToolOutcome

    /** Returned by `EXTERNAL_WRITE` tools: handed to [dev.kira.domain.tools.effects.EffectGateway], never executed directly. */
    data class ProposedEffect(
        val request: EffectRequest,
        val displaySummary: String,
    ) : ToolOutcome

    data class Error(
        val code: String,
        val message: String,
        val retryable: Boolean = false,
    ) : ToolOutcome
}

/**
 * Unified contract for native local tools, MCP tools and T3 tools (architecture §6.3, T-R1-ORCH-01).
 */
interface KiraTool {
    val name: String
    val description: String
    val inputSchema: JsonObject
    val effectClass: EffectClass
    val scope: ToolScope
    /**
     * When true (default), external reads from MCP/T3/Web/Calendar taint the run.
     * User-trusted MCP servers and `FULL_ACCESS` paired T3 machines may override to false.
     */
    val untrustedByDefault: Boolean get() = true

    suspend fun invoke(ctx: ToolContext, args: JsonObject): ToolOutcome
}

/** Registers tools into the orchestrator without exposing the concrete registry. */
interface ToolRegistrar {
    fun register(tool: KiraTool)

    fun unregister(name: String)
}

/** Looks up tools and sorted provider tool definitions for allowed scopes. */
interface ToolLookup {
    fun get(name: String): KiraTool?

    fun definitionsFor(allowedScopes: Set<ToolScope>): List<ToolDefinition>
}

/** Combined tool registration and lookup SPI. */
interface ToolDirectory : ToolRegistrar, ToolLookup

/** Thread-safe tool registry with deterministic sorted schema output for provider prefix caching. */
class ToolRegistry(initial: Collection<KiraTool> = emptyList()) : ToolDirectory {
    private val lock = SimpleLock()
    private val tools = linkedMapOf<String, KiraTool>()

    init {
        initial.forEach { register(it) }
    }

    override fun register(tool: KiraTool) {
        require(tool.name.matches(NAME_REGEX)) { "tool name must match ^[a-z][a-z0-9_-]{1,63}$: ${tool.name}" }
        lock.withLock { tools[tool.name] = tool }
    }

    override fun unregister(name: String) {
        lock.withLock { tools.remove(name) }
    }

    override fun get(name: String): KiraTool? = lock.withLock { tools[name] }

    /** Returns definitions for [allowedScopes], sorted stably by tool name so prompt caches stay warm. */
    override fun definitionsFor(allowedScopes: Set<ToolScope>): List<ToolDefinition> = lock.withLock {
        tools.values
            .filter { it.scope in allowedScopes }
            .sortedBy { it.name }
            .map { ToolDefinition(name = it.name, description = it.description, inputSchema = it.inputSchema) }
    }

    fun allNames(): List<String> = lock.withLock { tools.keys.sorted() }

    fun allTools(): List<KiraTool> = lock.withLock { tools.values.sortedBy { it.name } }

    companion object {
        // Matches OpenAI & Anthropic tool name constraints (no dots, max 64 chars, Issue #27).
        private val NAME_REGEX = Regex("^[a-z][a-z0-9_-]{1,63}$")
    }
}

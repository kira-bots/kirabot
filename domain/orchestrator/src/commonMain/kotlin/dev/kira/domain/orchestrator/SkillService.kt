package dev.kira.domain.orchestrator

import dev.kira.agent.tools.UntrustedDataSanitizer
import dev.kira.agent.tools.UntrustedDataWrapper

import dev.kira.security.crypto.Sha256
import dev.kira.core.database.KiraStore
import dev.kira.core.database.db.Skill
import dev.kira.core.model.KiraError
import dev.kira.core.model.Outcome
import dev.kira.core.model.SpaceId
import dev.kira.domain.tools.effects.TaintSource
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put

enum class SkillActivation(val wire: String) {
    ALWAYS("always"),
    ON_DEMAND("on_demand"),
    ;

    companion object {
        fun fromWire(raw: String?): SkillActivation =
            entries.firstOrNull { it.wire == raw?.trim()?.lowercase() } ?: ON_DEMAND
    }
}

enum class SkillTrust(val wire: String) {
    USER_AUTHORED("user_authored"),
    IMPORTED("imported"),
    ;

    companion object {
        fun fromWire(raw: String?): SkillTrust =
            entries.firstOrNull { it.wire == raw?.trim()?.lowercase() } ?: IMPORTED
    }
}

data class SpaceSkill(
    val id: String,
    val spaceId: SpaceId?,
    val slug: String,
    val name: String,
    val description: String,
    val activation: SkillActivation,
    val allowedTools: List<String>,
    val trust: SkillTrust,
    val sha256: String,
    val bodyMd: String,
    val createdAt: Long,
    val updatedAt: Long,
) {
    /** True only when user-authored AND the stored SHA-256 matches the canonical Markdown body. */
    val isVerifiedTrusted: Boolean
        get() = trust == SkillTrust.USER_AUTHORED && sha256.equals(SkillService.computeSha256(bodyMd), ignoreCase = true)
}

data class ParsedSkillMarkdown(
    val slug: String?,
    val name: String?,
    val description: String?,
    val activation: SkillActivation?,
    val allowedTools: List<String>?,
    val bodyMd: String,
)

data class SlashSkillMatch(
    val skill: SpaceSkill,
    val args: String,
    val isTrusted: Boolean,
)

/**
 * Space-scoped Markdown Skills & Playbooks service (Track B):
 *
 * - CRUD + YAML-like frontmatter/Markdown validation + deterministic SHA-256 hashing.
 * - Trust promotion (`imported` -> `user_authored` pinning `sha256`); any body edit on an untrusted
 *   import (or re-import changing the body hash) re-demotes/keeps trust at `imported`.
 * - Two-tier prompt-cache-safe builder ([buildCachedSystemSkillBlock]):
 *   1. Verified-trusted `always` skills sorted stably by `(slug, id)` within a strict 2,000-token cap.
 *   2. Compact 1-line index of `on_demand` (and unreviewed imported) skills (`- /slug: description`)
 *      loaded on demand via `skill_load` with zero system-prompt mutation.
 */
class SkillService(private val store: KiraStore) {
    private val json = Json { ignoreUnknownKeys = true }

    fun listForSpace(spaceId: SpaceId): List<SpaceSkill> {
        val rows = store.skills.listForSpace(spaceId.value)
        // Prefer space-specific skill over global when the same slug exists, then sort stably by slug, id.
        val deduped = linkedMapOf<String, Skill>()
        for (row in rows) {
            val existing = deduped[row.slug]
            if (existing == null || (existing.space_id == null && row.space_id != null)) {
                deduped[row.slug] = row
            }
        }
        return deduped.values
            .sortedWith(compareBy<Skill>({ it.slug }, { it.id }))
            .map(::toDomain)
    }

    fun get(id: String): SpaceSkill? = store.skills.get(id)?.takeIf { it.deleted_at == null }?.let(::toDomain)

    fun getBySlug(spaceId: SpaceId, slug: String): SpaceSkill? {
        val clean = normalizeSlug(slug)
        if (clean.isEmpty()) return null
        return store.skills.getBySlug(spaceId.value, clean)?.let(::toDomain)
    }

    fun hasSkills(spaceId: SpaceId): Boolean = listForSpace(spaceId).isNotEmpty()

    fun create(
        spaceId: SpaceId?,
        slug: String,
        name: String,
        description: String = "",
        activation: SkillActivation = SkillActivation.ON_DEMAND,
        allowedTools: List<String> = emptyList(),
        trust: SkillTrust = SkillTrust.USER_AUTHORED,
        bodyMd: String,
    ): Outcome<SpaceSkill> {
        val cleanSlug = normalizeSlug(slug)
        if (!SLUG_REGEX.matches(cleanSlug)) {
            return Outcome.Failure(KiraError.InvalidRequest("skill slug must match ^[a-z0-9][a-z0-9_-]{0,47}$"))
        }
        val cleanName = name.trim()
        if (cleanName.isEmpty() || cleanName.length > MAX_NAME_CHARS) {
            return Outcome.Failure(KiraError.InvalidRequest("skill name must be 1..$MAX_NAME_CHARS chars"))
        }
        val cleanDesc = description.trim().take(MAX_DESCRIPTION_CHARS)
        val canonicalBody = canonicalizeBody(bodyMd)
        if (canonicalBody.isEmpty() || canonicalBody.length > MAX_BODY_CHARS) {
            return Outcome.Failure(KiraError.InvalidRequest("skill body must be 1..$MAX_BODY_CHARS chars"))
        }
        val cleanTools = validateAllowedTools(allowedTools)
            ?: return Outcome.Failure(KiraError.InvalidRequest("allowed_tools contains an invalid tool name"))
        val digest = computeSha256(canonicalBody)
        return runCatching {
            store.skills.create(
                spaceId = spaceId?.value,
                slug = cleanSlug,
                name = cleanName,
                description = cleanDesc,
                activation = activation.wire,
                allowedToolsJson = encodeTools(cleanTools),
                trust = trust.wire,
                sha256 = digest,
                bodyMd = canonicalBody,
            )
        }.fold(
            onSuccess = { Outcome.Success(toDomain(it)) },
            onFailure = { Outcome.Failure(KiraError.InvalidRequest(it.message ?: "skill with slug '$cleanSlug' already exists")) },
        )
    }

    /**
     * Imports a Markdown playbook (with optional YAML frontmatter) strictly as [SkillTrust.IMPORTED].
     * If a skill with the same slug already exists in the same space scope, updates it and re-demotes
     * to [SkillTrust.IMPORTED] whenever the body digest changes.
     */
    fun importMarkdown(
        spaceId: SpaceId?,
        rawMarkdown: String,
        fallbackSlug: String? = null,
        fallbackName: String? = null,
    ): Outcome<SpaceSkill> {
        val parsed = parseMarkdown(rawMarkdown)
        val slug = normalizeSlug(parsed.slug ?: fallbackSlug ?: deriveSlugFromName(parsed.name ?: fallbackName.orEmpty()))
        if (!SLUG_REGEX.matches(slug)) {
            return Outcome.Failure(KiraError.InvalidRequest("imported skill requires a valid slug"))
        }
        val name = (parsed.name ?: fallbackName ?: slug.replace('-', ' ').replaceFirstChar { it.uppercase() }).trim()
        val description = parsed.description.orEmpty()
        val activation = parsed.activation ?: SkillActivation.ON_DEMAND
        val tools = parsed.allowedTools.orEmpty()
        val canonicalBody = canonicalizeBody(parsed.bodyMd)
        if (canonicalBody.isEmpty() || canonicalBody.length > MAX_BODY_CHARS) {
            return Outcome.Failure(KiraError.InvalidRequest("imported skill body must be 1..$MAX_BODY_CHARS chars"))
        }

        val existingInExactScope = store.skills.listForSpace(spaceId?.value.orEmpty())
            .firstOrNull { it.slug == slug && it.space_id == spaceId?.value }
        return if (existingInExactScope != null) {
            update(
                id = existingInExactScope.id,
                name = name,
                description = description,
                activation = activation,
                allowedTools = tools,
                bodyMd = canonicalBody,
                fromUntrustedImport = true,
            )
        } else {
            create(
                spaceId = spaceId,
                slug = slug,
                name = name,
                description = description,
                activation = activation,
                allowedTools = tools,
                trust = SkillTrust.IMPORTED,
                bodyMd = canonicalBody,
            )
        }
    }

    /**
     * Updates an existing skill.
     *
     * Security invariant:
     * - An `imported` skill stays `imported` across edits until explicitly promoted via [promoteToTrusted].
     * - Any body change arriving from an untrusted import (`fromUntrustedImport == true`), or any body change
     *   whose digest differs from a previously imported/pinned body when `demoteOnBodyChange == true`,
     *   re-demotes the skill to [SkillTrust.IMPORTED].
     */
    fun update(
        id: String,
        name: String? = null,
        description: String? = null,
        activation: SkillActivation? = null,
        allowedTools: List<String>? = null,
        bodyMd: String? = null,
        fromUntrustedImport: Boolean = false,
        demoteOnBodyChange: Boolean = false,
    ): Outcome<SpaceSkill> {
        val existing = store.skills.get(id)?.takeIf { it.deleted_at == null }
            ?: return Outcome.Failure(KiraError.InvalidRequest("skill $id not found"))
        val nextName = (name ?: existing.name).trim()
        if (nextName.isEmpty() || nextName.length > MAX_NAME_CHARS) {
            return Outcome.Failure(KiraError.InvalidRequest("skill name must be 1..$MAX_NAME_CHARS chars"))
        }
        val nextDesc = (description ?: existing.description).trim().take(MAX_DESCRIPTION_CHARS)
        val nextActivation = activation ?: SkillActivation.fromWire(existing.activation)
        val nextTools = if (allowedTools != null) {
            validateAllowedTools(allowedTools)
                ?: return Outcome.Failure(KiraError.InvalidRequest("allowed_tools contains an invalid tool name"))
        } else {
            decodeTools(existing.allowed_tools_json)
        }
        val nextBody = if (bodyMd != null) canonicalizeBody(bodyMd) else existing.body_md
        if (nextBody.isEmpty() || nextBody.length > MAX_BODY_CHARS) {
            return Outcome.Failure(KiraError.InvalidRequest("skill body must be 1..$MAX_BODY_CHARS chars"))
        }
        val nextSha = computeSha256(nextBody)
        val bodyChanged = !nextSha.equals(existing.sha256, ignoreCase = true)
        val currentTrust = SkillTrust.fromWire(existing.trust)
        val nextTrust = when {
            currentTrust == SkillTrust.IMPORTED -> SkillTrust.IMPORTED
            fromUntrustedImport && bodyChanged -> SkillTrust.IMPORTED
            demoteOnBodyChange && bodyChanged -> SkillTrust.IMPORTED
            else -> currentTrust
        }
        val updated = store.skills.update(
            id = id,
            name = nextName,
            description = nextDesc,
            activation = nextActivation.wire,
            allowedToolsJson = encodeTools(nextTools),
            trust = nextTrust.wire,
            sha256 = nextSha,
            bodyMd = nextBody,
        ) ?: return Outcome.Failure(KiraError.InvalidRequest("skill $id not found"))
        return Outcome.Success(toDomain(updated))
    }

    /** Promotes an `imported` skill to `user_authored`, pinning the current body's SHA-256 digest. */
    fun promoteToTrusted(id: String): Outcome<SpaceSkill> {
        val existing = store.skills.get(id)?.takeIf { it.deleted_at == null }
            ?: return Outcome.Failure(KiraError.InvalidRequest("skill $id not found"))
        val pinnedSha = computeSha256(existing.body_md)
        val updated = store.skills.update(
            id = existing.id,
            name = existing.name,
            description = existing.description,
            activation = existing.activation,
            allowedToolsJson = existing.allowed_tools_json,
            trust = SkillTrust.USER_AUTHORED.wire,
            sha256 = pinnedSha,
            bodyMd = existing.body_md,
        ) ?: return Outcome.Failure(KiraError.InvalidRequest("skill $id not found"))
        return Outcome.Success(toDomain(updated))
    }

    /** Reverse state for trust promotion: marks a skill back as `imported` (untrusted). */
    fun demoteToImported(id: String): Outcome<SpaceSkill> {
        val existing = store.skills.get(id)?.takeIf { it.deleted_at == null }
            ?: return Outcome.Failure(KiraError.InvalidRequest("skill $id not found"))
        val updated = store.skills.update(
            id = existing.id,
            name = existing.name,
            description = existing.description,
            activation = existing.activation,
            allowedToolsJson = existing.allowed_tools_json,
            trust = SkillTrust.IMPORTED.wire,
            sha256 = computeSha256(existing.body_md),
            bodyMd = existing.body_md,
        ) ?: return Outcome.Failure(KiraError.InvalidRequest("skill $id not found"))
        return Outcome.Success(toDomain(updated))
    }

    fun delete(id: String): Boolean = store.skills.softDelete(id)

    fun restore(id: String): Boolean = store.skills.restore(id)

    fun deletePermanently(id: String): Boolean = store.skills.deletePermanently(id)

    /**
     * Two-tier prompt-cache-safe system block injected into Layer 3 (`## Space Instructions`)
     * BEFORE `CacheBreakpoint.SYSTEM`:
     *
     * 1. Verified-trusted (`user_authored` + valid SHA-256) `always` skills sorted stably by `(slug, id)`,
     *    strictly capped at [maxAlwaysTokens] tokens (~4 chars/token). Any overflow moves to the index.
     * 2. Compact 1-line index of `on_demand` (and unreviewed `imported`) skills (`- /slug: description`)
     *    so the model can call `skill_load(slug)` without mutating the cached system prompt.
     */
    fun buildCachedSystemSkillBlock(
        spaceId: SpaceId,
        maxAlwaysTokens: Int = MAX_ALWAYS_SKILL_TOKENS,
    ): String? {
        val skills = listForSpace(spaceId)
        if (skills.isEmpty()) return null

        val maxAlwaysChars = (maxAlwaysTokens.coerceAtLeast(1)) * CHARS_PER_TOKEN
        val alwaysEntries = mutableListOf<String>()
        val indexEntries = mutableListOf<SpaceSkill>()
        var usedAlwaysChars = 0

        for (skill in skills) {
            if (skill.activation == SkillActivation.ALWAYS && skill.isVerifiedTrusted) {
                val entry = "### /${skill.slug} — ${skill.name}\n${skill.bodyMd}"
                val separator = if (alwaysEntries.isEmpty()) 0 else 2
                if (usedAlwaysChars + separator + entry.length <= maxAlwaysChars) {
                    alwaysEntries += entry
                    usedAlwaysChars += separator + entry.length
                } else if (alwaysEntries.isEmpty() && maxAlwaysChars > 64) {
                    val header = "### /${skill.slug} — ${skill.name}\n"
                    val remaining = (maxAlwaysChars - header.length - 16).coerceAtLeast(32)
                    alwaysEntries += header + skill.bodyMd.take(remaining).trimEnd() + "\n...[truncated]"
                    usedAlwaysChars = maxAlwaysChars
                } else {
                    // Overflow always-skills remain reachable via skill_load without blowing the cap.
                    indexEntries += skill
                }
            } else {
                indexEntries += skill
            }
        }

        if (alwaysEntries.isEmpty() && indexEntries.isEmpty()) return null
        return buildString {
            if (alwaysEntries.isNotEmpty()) {
                appendLine("### Space Playbooks (Always Active)")
                appendLine(alwaysEntries.joinToString("\n\n"))
            }
            if (indexEntries.isNotEmpty()) {
                if (isNotEmpty()) appendLine()
                appendLine("### Available On-Demand Skills (call skill_load(slug) when relevant)")
                indexEntries.forEach { skill ->
                    val desc = skill.description.ifBlank { skill.name }
                    val tag = if (!skill.isVerifiedTrusted) " [imported]" else ""
                    appendLine("- /${skill.slug}: $desc$tag")
                }
            }
        }.trimEnd()
    }

    /** Detects a leading `/slug` quick-invocation matching an active skill in [spaceId]. */
    fun matchSlashInvocation(spaceId: SpaceId, rawMessage: String): SlashSkillMatch? {
        val trimmed = rawMessage.trim()
        if (!trimmed.startsWith("/")) return null
        val spaceIdx = trimmed.indexOfFirst { it.isWhitespace() }
        val rawCmd = if (spaceIdx == -1) trimmed.substring(1) else trimmed.substring(1, spaceIdx)
        val slug = normalizeSlug(rawCmd)
        if (slug.isEmpty()) return null
        val skill = getBySlug(spaceId, slug) ?: return null
        val args = if (spaceIdx == -1) "" else trimmed.substring(spaceIdx + 1).trim()
        return SlashSkillMatch(skill = skill, args = args, isTrusted = skill.isVerifiedTrusted)
    }

    private fun toDomain(row: Skill): SpaceSkill = SpaceSkill(
        id = row.id,
        spaceId = row.space_id?.let(::SpaceId),
        slug = row.slug,
        name = row.name,
        description = row.description,
        activation = SkillActivation.fromWire(row.activation),
        allowedTools = decodeTools(row.allowed_tools_json),
        trust = SkillTrust.fromWire(row.trust),
        sha256 = row.sha256,
        bodyMd = row.body_md,
        createdAt = row.created_at,
        updatedAt = row.updated_at,
    )

    private fun encodeTools(tools: List<String>): String =
        buildJsonArray { tools.forEach { add(JsonPrimitive(it)) } }.toString()

    private fun decodeTools(raw: String): List<String> = runCatching {
        json.parseToJsonElement(raw).jsonArray.mapNotNull { it.jsonPrimitive.contentOrNull?.trim()?.takeIf(String::isNotEmpty) }
    }.getOrDefault(emptyList())

    private fun validateAllowedTools(tools: List<String>): List<String>? {
        val normalized = tools.map { it.trim() }.filter { it.isNotEmpty() }.distinct().sorted()
        return if (normalized.all { TOOL_NAME_REGEX.matches(it) }) normalized else null
    }

    companion object {
        const val MAX_ALWAYS_SKILL_TOKENS: Int = 2_000
        const val CHARS_PER_TOKEN: Int = 4
        const val MAX_NAME_CHARS: Int = 120
        const val MAX_DESCRIPTION_CHARS: Int = 240
        const val MAX_BODY_CHARS: Int = 32_000

        private val SLUG_REGEX = Regex("""^[a-z0-9][a-z0-9_-]{0,47}$""")
        private val TOOL_NAME_REGEX = Regex("""^[a-z][a-z0-9_-]{1,63}$""")

        fun normalizeSlug(raw: String): String =
            raw.trim().removePrefix("/").lowercase()

        fun deriveSlugFromName(name: String): String =
            name.trim().lowercase()
                .replace(Regex("""[^a-z0-9_-]+"""), "-")
                .trim('-', '_')
                .take(48)

        fun canonicalizeBody(raw: String): String =
            raw.replace("\r\n", "\n").replace('\r', '\n').trim()

        fun computeSha256(bodyMd: String): String =
            Sha256.hex(canonicalizeBody(bodyMd))

        /**
         * Parses optional YAML-like frontmatter (`---\nkey: value\n---\nbody`) from a Markdown skill file.
         */
        fun parseMarkdown(rawMarkdown: String): ParsedSkillMarkdown {
            val normalized = rawMarkdown.replace("\r\n", "\n").replace('\r', '\n').trimStart('\uFEFF')
            if (!normalized.startsWith("---\n") && normalized != "---") {
                return ParsedSkillMarkdown(null, null, null, null, null, canonicalizeBody(normalized))
            }
            val lines = normalized.lines()
            var endIdx = -1
            for (i in 1 until lines.size) {
                if (lines[i].trim() == "---") {
                    endIdx = i
                    break
                }
            }
            if (endIdx < 0) {
                return ParsedSkillMarkdown(null, null, null, null, null, canonicalizeBody(normalized))
            }
            val meta = mutableMapOf<String, String>()
            val listAccum = mutableListOf<String>()
            var activeListKey: String? = null
            for (i in 1 until endIdx) {
                val line = lines[i]
                val trimmed = line.trim()
                if (trimmed.isEmpty() || trimmed.startsWith("#")) continue
                if (trimmed.startsWith("- ") && activeListKey != null) {
                    listAccum += trimmed.removePrefix("- ").trim().trim('"', '\'')
                    continue
                }
                if (activeListKey != null && listAccum.isNotEmpty()) {
                    meta[activeListKey] = listAccum.joinToString(",")
                    listAccum.clear()
                    activeListKey = null
                }
                val colon = trimmed.indexOf(':')
                if (colon <= 0) continue
                val key = trimmed.substring(0, colon).trim().lowercase()
                val rawVal = trimmed.substring(colon + 1).trim()
                if (rawVal.isEmpty()) {
                    activeListKey = key
                } else {
                    meta[key] = rawVal.trim('"', '\'')
                }
            }
            if (activeListKey != null && listAccum.isNotEmpty()) {
                meta[activeListKey] = listAccum.joinToString(",")
            }
            val body = lines.drop(endIdx + 1).joinToString("\n")
            val toolsRaw = meta["allowed_tools"] ?: meta["allowed-tools"] ?: meta["tools"]
            val tools = toolsRaw?.removePrefix("[")?.removeSuffix("]")
                ?.split(',')
                ?.map { it.trim().trim('"', '\'') }
                ?.filter { it.isNotEmpty() }
            return ParsedSkillMarkdown(
                slug = meta["slug"],
                name = meta["name"] ?: meta["title"],
                description = meta["description"],
                activation = meta["activation"]?.let { SkillActivation.fromWire(it) },
                allowedTools = tools,
                bodyMd = canonicalizeBody(body),
            )
        }
    }
}

/**
 * Loads an on-demand space skill by slug as a tool result (zero system-prompt mutation).
 *
 * If the skill's trust is `imported` (or its SHA-256 digest does not match its body), returns
 * `tainted = true, taintSource = TaintSource.IMPORTED_SKILL` so the orchestrator automatically
 * wraps it in [UntrustedDataWrapper] and enforces HITL + [ToolGuardrail].
 */
class SkillLoadTool(private val skillService: SkillService) : KiraTool {
    override val name = TOOL_NAME
    override val description = "Load a space-scoped Markdown skill/playbook by slug on demand."
    override val effectClass = EffectClass.READ
    override val scope = ToolScope.BASE
    override val untrustedByDefault = false
    override val inputSchema: JsonObject = buildJsonObject {
        put("type", "object")
        put("properties", buildJsonObject {
            put("slug", buildJsonObject {
                put("type", "string")
                put("description", "Skill slug (e.g. code-review or /code-review)")
            })
        })
        put("required", JsonArray(listOf(JsonPrimitive("slug"))))
    }

    override suspend fun invoke(ctx: ToolContext, args: JsonObject): ToolOutcome {
        val rawSlug = args["slug"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
        if (rawSlug.isEmpty()) return ToolOutcome.Error("invalid_args", "slug is required")
        val skill = skillService.getBySlug(ctx.spaceId, rawSlug)
            ?: return ToolOutcome.Error("skill_not_found", "No active skill with slug '$rawSlug' in this space.")
        val trusted = skill.isVerifiedTrusted
        return ToolOutcome.Result(
            data = buildJsonObject {
                put("slug", skill.slug)
                put("name", skill.name)
                put("description", skill.description)
                put("activation", skill.activation.wire)
                put("trust", if (trusted) SkillTrust.USER_AUTHORED.wire else SkillTrust.IMPORTED.wire)
                put("sha256", skill.sha256)
                put("allowed_tools", buildJsonArray { skill.allowedTools.forEach { add(JsonPrimitive(it)) } })
                put("body_md", skill.bodyMd)
            },
            displayText = "# /${skill.slug} — ${skill.name}\n\n${skill.bodyMd}",
            tainted = !trusted,
            taintSource = if (!trusted) TaintSource.IMPORTED_SKILL else null,
            provenanceRefs = listOf("skill:${skill.slug}:${skill.sha256.take(12)}"),
        )
    }

    companion object {
        const val TOOL_NAME = "skill_load"
    }
}

fun registerSkillTools(registry: ToolRegistrar, skillService: SkillService) {
    registry.register(SkillLoadTool(skillService))
}

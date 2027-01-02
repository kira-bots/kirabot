package dev.kira.domain.backup

import dev.kira.core.common.KiraClock
import dev.kira.core.common.SecureRandomSource
import dev.kira.security.crypto.Ed25519
import dev.kira.security.crypto.SymmetricCrypto
import dev.kira.core.database.KiraStore
import dev.kira.core.database.RestoredChecklistItem
import dev.kira.core.database.RestoredMemoryHistory
import dev.kira.core.database.RestoredMemorySource
import dev.kira.core.database.RestoredMessagePart
import dev.kira.core.logging.KiraLog
import dev.kira.core.logging.LogRedactor
import dev.kira.core.logging.LogRingBuffer
import dev.kira.core.model.KiraError
import dev.kira.core.model.Outcome
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlin.io.encoding.Base64
import kotlin.io.encoding.ExperimentalEncodingApi

@Serializable
data class BackupPayload(
    val schema: String = SCHEMA_ID,
    val payloadVersion: Int = CURRENT_PAYLOAD_VERSION,
    val createdAt: Long,
    val spaces: List<BackupSpace>,
    val chats: List<BackupChat>,
    val messages: List<BackupMessage>,
    val memories: List<BackupMemory>,
    val notes: List<BackupNote>,
    val attachments: List<BackupAttachment> = emptyList(),
    val reminders: List<BackupReminder> = emptyList(),
    val inboxItems: List<BackupInboxItem> = emptyList(),
    val providerAccounts: List<BackupProviderAccount> = emptyList(),
    val routes: List<BackupRoute> = emptyList(),
    val usageRecords: List<BackupUsageRecord> = emptyList(),
    val budgets: List<BackupBudget> = emptyList(),
    val standingRules: List<BackupStandingRule> = emptyList(),
    val settings: Map<String, String>,
    val mcpServers: List<BackupMcpServer>,
    val t3Machines: List<BackupT3Machine>,
) {
    companion object {
        const val SCHEMA_ID: String = "kira-backup-v1"
        const val CURRENT_PAYLOAD_VERSION: Int = 2
    }
}

@Serializable
data class BackupSpace(
    val id: String,
    val name: String,
    val memoryScope: String,
    val color: String? = null,
    val instructions: String? = null,
    val archived: Boolean = false,
)

@Serializable
data class BackupChat(
    val id: String,
    val spaceId: String,
    val title: String,
    val state: String,
    val titleSource: String = "user",
    val pinned: Boolean = false,
    val t3MachineId: String? = null,
    val t3ProjectId: String? = null,
    val incognito: Boolean = false,
    val isHome: Boolean = false,
    val parentChatId: String? = null,
    val spawnSourceMessageId: String? = null,
    val threadStatus: String = "idle",
    val summaryReceipt: String? = null,
)

@Serializable
data class BackupMessagePart(val idx: Long, val kind: String, val body: String, val ref: String? = null)

@Serializable
data class BackupMessage(
    val id: String,
    val spaceId: String = "",
    val chatId: String,
    val parentId: String? = null,
    val branchRootId: String? = null,
    val versionOf: String? = null,
    val role: String,
    val state: String = "complete",
    val routeId: String? = null,
    val text: String = "",
    val clientMsgId: String,
    val errorCode: String? = null,
    val parts: List<BackupMessagePart> = emptyList(),
)

@Serializable
data class BackupMemorySource(
    val messageId: String,
    val quoteSpanStart: Long = 0L,
    val quoteSpanEnd: Long = 0L,
    val quoteText: String = "",
    val role: String = "user",
    val extractedByRoute: String? = null,
    val createdAt: Long = 0L,
)

@Serializable
data class BackupMemoryHistory(
    val id: String,
    val change: String,
    val beforeJson: String? = null,
    val afterJson: String? = null,
    val reason: String? = null,
    val at: Long = 0L,
    val byActor: String = "auto",
)

@Serializable
data class BackupMemory(
    val id: String,
    val spaceId: String,
    val scope: String,
    val type: String,
    val subject: String,
    val predicate: String,
    val valueText: String,
    val valueJson: String? = null,
    val displayText: String,
    val language: String = "en",
    val confidence: Double = 1.0,
    val sensitivity: String = "normal",
    val status: String,
    val validFrom: Long? = null,
    val validTo: Long? = null,
    val supersededBy: String? = null,
    val origin: String = "auto",
    val pinned: Boolean = false,
    val sources: List<BackupMemorySource> = emptyList(),
    val history: List<BackupMemoryHistory> = emptyList(),
)

@Serializable
data class BackupChecklistItem(val id: String, val text: String, val done: Boolean, val position: Long)

@Serializable
data class BackupNote(
    val id: String,
    val spaceId: String,
    val title: String,
    val body: String,
    val pinned: Boolean = false,
    val checklistItems: List<BackupChecklistItem> = emptyList(),
)

@Serializable
data class BackupAttachment(
    val spaceId: String,
    val sha256: String,
    val mime: String,
    val bytes: Long,
    val encPath: String,
    val width: Long? = null,
    val height: Long? = null,
    val pages: Long? = null,
    val extractedTextRef: String? = null,
)

@Serializable
data class BackupReminder(
    val id: String,
    val spaceId: String,
    val title: String,
    val notes: String = "",
    val dueAt: Long,
    val timezone: String,
    val localIso: String,
    val state: String,
    val sourceMemoryId: String? = null,
)

@Serializable
data class BackupInboxItem(
    val id: String,
    val spaceId: String,
    val kind: String,
    val title: String,
    val body: String = "",
    val deepLink: String = "kira://inbox",
    val dedupeKey: String,
    val priority: String = "normal",
)

@Serializable
data class BackupProviderAccount(
    val id: String,
    val label: String,
    val dialect: String,
    val authKind: String,
    val baseUrl: String,
    val allowCleartext: Boolean = false,
    val extraHeadersJson: String = "{}",
    val enabled: Boolean = true,
)

@Serializable
data class BackupRoute(
    val id: String,
    val accountId: String,
    val modelId: String,
    val displayName: String,
    val role: String? = null,
    val priority: Long = 0L,
    val enabled: Boolean = true,
    val capabilitiesJson: String = "{}",
    val optionsJson: String = "{}",
)

@Serializable
data class BackupUsageRecord(
    val id: String,
    val spaceId: String,
    val chatId: String? = null,
    val runId: String? = null,
    val accountId: String,
    val routeId: String,
    val modelId: String,
    val tokensIn: Long = 0L,
    val tokensCached: Long = 0L,
    val tokensCacheWrite: Long = 0L,
    val tokensOut: Long = 0L,
    val audioInSeconds: Double = 0.0,
    val audioOutSeconds: Double = 0.0,
    val costMicros: Long = 0L,
    val estimated: Boolean = false,
    val priceVersion: String = "",
    val createdAt: Long = 0L,
)

@Serializable
data class BackupBudget(
    val id: String,
    val accountId: String? = null,
    val periodKind: String = "monthly",
    val limitMicros: Long,
    val warnPercent: Long = 80L,
    val blockOnExceed: Boolean = false,
)

@Serializable
data class BackupStandingRule(
    val id: String,
    val spaceId: String,
    val tool: String,
    val targetSelector: String,
    val expiresAt: Long? = null,
)

@Serializable data class BackupMcpServer(val id: String, val label: String, val transport: String, val endpoint: String, val authKind: String)
@Serializable data class BackupT3Machine(val id: String, val label: String, val endpointUrl: String, val environmentId: String, val oauthClientId: String, val modeLimit: String)

/**
 * Encrypted backup archive envelope (Issue #13).
 * Does NOT expose an unencrypted plaintext hash (`payloadSha256` removed) — XChaCha20-Poly1305 AEAD
 * authenticates both ciphertext and header AAD directly.
 */
@Serializable
data class EncryptedBackupEnvelope(
    val format: String = BackupPayload.SCHEMA_ID,
    val kdf: String = "argon2id13",
    val profile: String,
    val saltBase64: String,
    val ciphertextBase64: String,
)

data class RestoreReport(
    val spacesRestored: Int,
    val chatsRestored: Int,
    val messagesRestored: Int = 0,
    val memoriesRestored: Int,
    val notesRestored: Int,
    val mcpServersQuarantined: Int,
    val t3MachinesQuarantined: Int,
)

/**
 * Encrypted backup & atomic idempotent restore (`kira-backup-v1`, payload v2; T-R1-DATA-04, AT-DATA-03, Issue #13):
 * - Argon2id key derivation + XChaCha20-Poly1305 AEAD with CSPRNG salt and header AAD (no plaintext hash leak).
 * - Exports active & archived chats, user & assistant messages with all parts, active/pending/superseded
 *   memories with provenance, sensitivity, language & history, notes + checklists, attachment metadata,
 *   reminders, inbox items, non-secret provider accounts & routes, usage records, budgets, standing rules,
 *   and non-device-bound settings.
 * - Restores ATOMICALLY inside one SQLite transaction, idempotently by original ID (re-importing is a no-op
 *   for existing records), and ALWAYS quarantines restored MCP servers and T3 machines.
 */
@OptIn(ExperimentalEncodingApi::class)
class BackupService(
    private val clock: KiraClock = KiraClock.System,
) {
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }

    data class EncryptedExport(val bytes: ByteArray, val chats: Int, val memories: Int, val notes: Int)

    suspend fun exportEncrypted(
        store: KiraStore,
        passphrase: String,
        profile: SymmetricCrypto.Argon2Profile = SymmetricCrypto.Argon2Profile.MODERATE,
    ): Outcome<ByteArray> = when (val result = exportEncryptedWithSummary(store, passphrase, profile)) {
        is Outcome.Success -> Outcome.Success(result.value.bytes)
        is Outcome.Failure -> result
    }

    suspend fun exportEncryptedWithSummary(
        store: KiraStore,
        passphrase: String,
        profile: SymmetricCrypto.Argon2Profile = SymmetricCrypto.Argon2Profile.MODERATE,
    ): Outcome<EncryptedExport> {
        if (passphrase.length < 8) {
            return Outcome.Failure(KiraError.InvalidRequest("backup passphrase must be at least 8 characters"))
        }
        val snap = store.backups.captureSnapshot()
        val partsByMsg = snap.messageParts.groupBy { it.message_id }
        val sourcesByMem = snap.memorySources.groupBy { it.memory_id }
        val historyByMem = snap.memoryHistory.groupBy { it.memory_id }
        val checklistByNote = snap.checklistItems.groupBy { it.note_id }

        val portableSettings = snap.settings.filterKeys { !isDeviceBoundSetting(it) }

        val payload = BackupPayload(
            createdAt = clock.nowMillis(),
            spaces = snap.spaces.map {
                BackupSpace(it.id, it.name, it.memory_scope, it.color, it.instructions, it.archived != 0L)
            },
            chats = snap.chats.map {
                BackupChat(
                    id = it.id,
                    spaceId = it.space_id,
                    title = it.title.orEmpty(),
                    state = it.state,
                    titleSource = it.title_source,
                    pinned = it.pinned != 0L,
                    t3MachineId = it.t3_machine_id,
                    t3ProjectId = it.t3_project_id,
                    incognito = it.incognito != 0L,
                    isHome = it.is_home != 0L,
                    parentChatId = it.parent_chat_id,
                    spawnSourceMessageId = it.spawn_source_message_id,
                    threadStatus = it.thread_status,
                    summaryReceipt = it.summary_receipt,
                )
            },
            messages = snap.messages.map { m ->
                val msgParts = partsByMsg[m.id].orEmpty().map { p ->
                    BackupMessagePart(p.idx, p.kind, p.body, p.ref)
                }
                val text = msgParts.filter { it.kind == "text" }.joinToString("\n") { it.body }
                BackupMessage(
                    id = m.id,
                    spaceId = m.space_id,
                    chatId = m.chat_id,
                    parentId = m.parent_id,
                    branchRootId = m.branch_root_id,
                    versionOf = m.version_of,
                    role = m.role,
                    state = m.state,
                    routeId = m.route_id,
                    text = text,
                    clientMsgId = m.client_msg_id,
                    errorCode = m.error_code,
                    parts = msgParts,
                )
            },
            memories = snap.memories.map { mem ->
                BackupMemory(
                    id = mem.id,
                    spaceId = mem.space_id,
                    scope = mem.scope,
                    type = mem.type,
                    subject = mem.subject,
                    predicate = mem.predicate,
                    valueText = mem.value_text,
                    valueJson = mem.value_json,
                    displayText = mem.display_text,
                    language = mem.language,
                    confidence = mem.confidence,
                    sensitivity = mem.sensitivity,
                    status = mem.status,
                    validFrom = mem.valid_from,
                    validTo = mem.valid_to,
                    supersededBy = mem.superseded_by,
                    origin = mem.origin,
                    pinned = mem.pinned != 0L,
                    sources = sourcesByMem[mem.id].orEmpty().map { s ->
                        BackupMemorySource(s.message_id, s.quote_span_start, s.quote_span_end, s.quote_text, s.role, s.extracted_by_route, s.created_at)
                    },
                    history = historyByMem[mem.id].orEmpty().map { h ->
                        BackupMemoryHistory(h.id, h.change, h.before_json, h.after_json, h.reason, h.at, h.by_actor)
                    },
                )
            },
            notes = snap.notes.map { n ->
                BackupNote(
                    id = n.id,
                    spaceId = n.space_id,
                    title = n.title,
                    body = n.body,
                    pinned = n.pinned != 0L,
                    checklistItems = checklistByNote[n.id].orEmpty().map { c ->
                        BackupChecklistItem(c.id, c.text, c.done != 0L, c.position)
                    },
                )
            },
            attachments = snap.attachments.map { a ->
                BackupAttachment(a.space_id, a.sha256, a.mime, a.bytes, a.enc_path, a.width, a.height, a.pages, a.extracted_text_ref)
            },
            reminders = snap.reminders.map { r ->
                BackupReminder(r.id, r.space_id, r.title, r.notes, r.due_at, r.timezone, r.local_iso, r.state, r.source_memory_id)
            },
            inboxItems = snap.inboxItems.map { i ->
                BackupInboxItem(i.id, i.space_id, i.kind, i.title, i.body, i.deep_link, i.dedupe_key, i.priority)
            },
            providerAccounts = snap.providerAccounts.map { a ->
                BackupProviderAccount(a.id, a.label, a.dialect, a.auth_kind, a.base_url, a.allow_cleartext != 0L, a.extra_headers_json, a.enabled != 0L)
            },
            routes = snap.routes.map { r ->
                BackupRoute(r.id, r.account_id, r.model_id, r.display_name, r.role, r.priority, r.enabled != 0L, r.capabilities_json, r.options_json)
            },
            usageRecords = snap.usageRecords.map { u ->
                BackupUsageRecord(u.id, u.space_id, u.chat_id, u.run_id, u.account_id, u.route_id, u.model_id, u.tokens_in, u.tokens_cached, u.tokens_cache_write, u.tokens_out, u.audio_in_seconds, u.audio_out_seconds, u.cost_micros, u.estimated != 0L, u.price_version, u.created_at)
            },
            budgets = snap.budgets.map { b ->
                BackupBudget(b.id, b.account_id, b.period_kind, b.limit_micros, b.warn_percent, b.block_on_exceed != 0L)
            },
            standingRules = snap.standingRules.map { sr ->
                BackupStandingRule(sr.id, sr.space_id, sr.tool, sr.target_selector, sr.expires_at)
            },
            settings = portableSettings,
            mcpServers = snap.mcpServers.map {
                BackupMcpServer(it.id, it.label, it.transport, it.endpoint, it.auth_kind)
            },
            t3Machines = snap.t3Machines.map {
                BackupT3Machine(it.id, it.label, it.endpoint_url, it.environment_id, it.oauth_client_id, it.mode_limit)
            },
        )
        val plainBytes = json.encodeToString(payload).encodeToByteArray()
        val salt = SecureRandomSource.random.nextBytes(SymmetricCrypto.SALT_BYTES)
        val saltB64 = Base64.encode(salt)
        val key = SymmetricCrypto.derivePasswordKey(passphrase, salt, profile)
        val sealed = try {
            val aad = headerAad(BackupPayload.SCHEMA_ID, profile.name, saltB64)
            SymmetricCrypto.encrypt(plainBytes, key, associatedData = aad)
        } finally {
            key.fill(0)
            plainBytes.fill(0)
        }
        val envelope = EncryptedBackupEnvelope(
            profile = profile.name,
            saltBase64 = saltB64,
            ciphertextBase64 = Base64.encode(sealed),
        )
        return Outcome.Success(
            EncryptedExport(
                json.encodeToString(envelope).encodeToByteArray(),
                snap.chats.size,
                snap.memories.size,
                snap.notes.size,
            ),
        )
    }

    /**
     * Checks that [archiveBytes] opens with [passphrase] and holds a readable backup, without any store (#128). Used
     * before a lost-key recovery sets anything aside: a wrong passphrase or damaged archive changes nothing.
     */
    suspend fun verifyEncrypted(archiveBytes: ByteArray, passphrase: String): Outcome<Unit> =
        when (val decoded = decryptPayload(archiveBytes, passphrase)) {
            is Outcome.Success -> Outcome.Success(Unit)
            is Outcome.Failure -> decoded
        }

    private suspend fun decryptPayload(archiveBytes: ByteArray, passphrase: String): Outcome<BackupPayload> {
        val envelope = runCatching { json.decodeFromString<EncryptedBackupEnvelope>(archiveBytes.decodeToString()) }
            .getOrElse { return Outcome.Failure(KiraError.InvalidRequest("corrupt backup archive header")) }
        if (envelope.format != BackupPayload.SCHEMA_ID) {
            return Outcome.Failure(KiraError.InvalidRequest("unsupported backup format: ${envelope.format}"))
        }
        val profile = SymmetricCrypto.Argon2Profile.entries.firstOrNull { it.name == envelope.profile }
            ?: return Outcome.Failure(KiraError.InvalidRequest("invalid backup key profile"))
        val salt = runCatching { Base64.decode(envelope.saltBase64) }.getOrNull()
            ?: return Outcome.Failure(KiraError.InvalidRequest("invalid salt"))
        if (salt.size != SymmetricCrypto.SALT_BYTES) return Outcome.Failure(KiraError.InvalidRequest("invalid salt length"))
        val sealed = runCatching { Base64.decode(envelope.ciphertextBase64) }.getOrNull()
            ?: return Outcome.Failure(KiraError.InvalidRequest("invalid ciphertext"))

        val key = SymmetricCrypto.derivePasswordKey(passphrase, salt, profile)
        val aad = headerAad(envelope.format, envelope.profile, envelope.saltBase64)
        val plainBytes = try {
            SymmetricCrypto.decrypt(sealed, key, associatedData = aad)
        } finally {
            key.fill(0)
        }
            ?: return Outcome.Failure(KiraError.Auth("wrong passphrase or tampered backup archive"))
        val payload = runCatching { json.decodeFromString<BackupPayload>(plainBytes.decodeToString()) }
            .getOrElse { return Outcome.Failure(KiraError.Storage("invalid decrypted backup JSON")) }
        return Outcome.Success(payload)
    }

    /**
     * Decrypts, authenticates, and atomically restores into [targetStore] inside a single SQLite
     * transaction, preserving original IDs (idempotent on repeat restore) and quarantining MCP & T3.
     */
    suspend fun restoreEncrypted(
        targetStore: KiraStore,
        archiveBytes: ByteArray,
        passphrase: String,
    ): Outcome<RestoreReport> {
        val payload = when (val decoded = decryptPayload(archiveBytes, passphrase)) {
            is Outcome.Success -> decoded.value
            is Outcome.Failure -> return decoded
        }

        return try {
            val report = targetStore.backups.restoreAtomic {
                val spaceIdMap = mutableMapOf<String, String>()
                val defaultSpaceId = targetStore.spaces.list().firstOrNull()?.id
                var spacesRestored = 0
                for (sp in payload.spaces) {
                    val mapped = restoreSpace(sp.id, sp.name, sp.memoryScope, sp.color, sp.instructions, sp.archived)
                    spaceIdMap[sp.id] = mapped
                    spacesRestored++
                }
                fun mapSpace(oldId: String): String? = spaceIdMap[oldId] ?: defaultSpaceId

                var chatsRestored = 0
                for (ch in payload.chats) {
                    val sid = mapSpace(ch.spaceId) ?: continue
                    if (restoreChat(
                            id = ch.id,
                            spaceId = sid,
                            title = ch.title.ifEmpty { null },
                            titleSource = ch.titleSource,
                            pinned = ch.pinned,
                            state = ch.state,
                            t3MachineId = ch.t3MachineId,
                            t3ProjectId = ch.t3ProjectId,
                            incognito = ch.incognito,
                            isHome = ch.isHome,
                            parentChatId = ch.parentChatId,
                            spawnSourceMessageId = ch.spawnSourceMessageId,
                            threadStatus = ch.threadStatus,
                            summaryReceipt = ch.summaryReceipt,
                        )
                    ) {
                        chatsRestored++
                    }
                }

                var messagesRestored = 0
                val chatSpaceById = payload.chats.associate { it.id to (mapSpace(it.spaceId) ?: defaultSpaceId) }
                for (m in payload.messages) {
                    val sid = m.spaceId.takeIf { it.isNotEmpty() }?.let(::mapSpace) ?: chatSpaceById[m.chatId] ?: continue
                    val parts = if (m.parts.isNotEmpty()) {
                        m.parts.map { RestoredMessagePart(it.idx, it.kind, it.body, it.ref) }
                    } else if (m.text.isNotEmpty()) {
                        listOf(RestoredMessagePart(0L, "text", m.text, null))
                    } else {
                        emptyList()
                    }
                    if (restoreMessage(m.id, sid, m.chatId, m.parentId, m.branchRootId, m.versionOf, m.role, m.state, m.routeId, m.clientMsgId, m.errorCode, parts)) {
                        messagesRestored++
                    }
                }

                var memoriesRestored = 0
                for (mem in payload.memories) {
                    val sid = mapSpace(mem.spaceId) ?: continue
                    val inserted = restoreMemory(
                        id = mem.id,
                        spaceId = sid,
                        scopeKind = mem.scope,
                        type = mem.type,
                        subject = mem.subject,
                        predicate = mem.predicate,
                        valueText = mem.valueText,
                        valueJson = mem.valueJson,
                        displayText = mem.displayText,
                        language = mem.language,
                        confidence = mem.confidence,
                        sensitivity = mem.sensitivity,
                        status = mem.status,
                        validFrom = mem.validFrom,
                        validTo = mem.validTo,
                        supersededBy = mem.supersededBy,
                        origin = mem.origin,
                        pinned = mem.pinned,
                        sources = mem.sources.map { s ->
                            RestoredMemorySource(s.messageId, s.quoteSpanStart, s.quoteSpanEnd, s.quoteText, s.role, s.extractedByRoute, s.createdAt)
                        },
                        history = mem.history.map { h ->
                            RestoredMemoryHistory(h.id, h.change, h.beforeJson, h.afterJson, h.reason, h.at, h.byActor)
                        },
                    )
                    if (inserted) memoriesRestored++
                }

                var notesRestored = 0
                for (note in payload.notes) {
                    val sid = mapSpace(note.spaceId) ?: continue
                    val inserted = restoreNote(
                        id = note.id,
                        spaceId = sid,
                        title = note.title,
                        body = note.body,
                        pinned = note.pinned,
                        checklist = note.checklistItems.map { RestoredChecklistItem(it.id, it.text, it.done, it.position) },
                    )
                    if (inserted) notesRestored++
                }

                for (att in payload.attachments) {
                    val sid = mapSpace(att.spaceId) ?: continue
                    restoreAttachmentMetadata(sid, att.sha256, att.mime, att.bytes, att.encPath, att.width, att.height, att.pages, att.extractedTextRef)
                }

                for (rem in payload.reminders) {
                    val sid = mapSpace(rem.spaceId) ?: continue
                    restoreReminder(rem.id, sid, rem.title, rem.notes, rem.dueAt, rem.timezone, rem.localIso, rem.state, rem.sourceMemoryId)
                }

                for (item in payload.inboxItems) {
                    val sid = mapSpace(item.spaceId) ?: continue
                    restoreInboxItem(item.id, sid, item.kind, item.title, item.body, item.deepLink, item.dedupeKey, item.priority)
                }

                for (acc in payload.providerAccounts) {
                    restoreProviderAccount(acc.id, acc.label, acc.dialect, acc.authKind, acc.baseUrl, acc.allowCleartext, acc.extraHeadersJson, acc.enabled)
                }
                for (rt in payload.routes) {
                    restoreRoute(rt.id, rt.accountId, rt.modelId, rt.displayName, rt.role, rt.priority, rt.enabled, rt.capabilitiesJson, rt.optionsJson)
                }
                for (u in payload.usageRecords) {
                    val sid = mapSpace(u.spaceId) ?: continue
                    restoreUsageRecord(u.id, sid, u.chatId, u.runId, u.accountId, u.routeId, u.modelId, u.tokensIn, u.tokensCached, u.tokensCacheWrite, u.tokensOut, u.audioInSeconds, u.audioOutSeconds, u.costMicros, u.estimated, u.priceVersion, u.createdAt)
                }
                for (b in payload.budgets) {
                    restoreBudget(b.id, b.accountId, b.periodKind, b.limitMicros, b.warnPercent, b.blockOnExceed)
                }
                // Standing approvals are never restored (#104). A backup can be older than the user's latest decision, so
                // restoring one could bring back a permission they have since withdrawn; like restored MCP servers and T3
                // machines, any standing approval must be given again on this device. Archives still carry them so
                // older and newer releases read the same format.

                payload.settings.forEach { (k, v) ->
                    if (!isDeviceBoundSetting(k)) restoreSetting(k, v)
                }

                // Restored MCP servers and T3 machines are ALWAYS quarantined until re-approved (AT-DATA-03)
                var mcpQuarantined = 0
                for (srv in payload.mcpServers) {
                    if (restoreQuarantinedMcpServer(srv.id, srv.label, srv.transport, srv.endpoint, srv.authKind)) {
                        mcpQuarantined++
                    }
                }
                var t3Quarantined = 0
                for (mach in payload.t3Machines) {
                    if (restoreQuarantinedT3Machine(mach.id, mach.label, mach.endpointUrl, mach.environmentId, mach.oauthClientId, mach.modeLimit)) {
                        t3Quarantined++
                    }
                }

                RestoreReport(
                    spacesRestored = spacesRestored,
                    chatsRestored = chatsRestored,
                    messagesRestored = messagesRestored,
                    memoriesRestored = memoriesRestored,
                    notesRestored = notesRestored,
                    mcpServersQuarantined = mcpQuarantined,
                    t3MachinesQuarantined = t3Quarantined,
                )
            }
            Outcome.Success(report)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Outcome.Failure(KiraError.Storage("atomic backup restore failed: ${e::class.simpleName}"))
        }
    }

    private fun headerAad(format: String, profile: String, saltB64: String): ByteArray =
        "$format:$profile:$saltB64".encodeToByteArray()

    companion object {
        private val DEVICE_BOUND_PREFIXES = listOf(
            "app_lock",
            "biometric",
            "device.",
            "local.",
            "pin.",
            "keystore.",
            "mcp.trusted.",
            "browser.full_autonomy",
        )

        fun isDeviceBoundSetting(key: String): Boolean {
            val lower = key.lowercase()
            return DEVICE_BOUND_PREFIXES.any { lower.startsWith(it) }
        }
    }
}

@Serializable
data class DiagnosticsManifest(
    val appVersion: String,
    val schemaVersion: Long,
    val integrityStatus: String,
    val ftsIntegrityOk: Boolean,
    val spaceCount: Int,
    val egressLogCount: Long,
    val generatedAt: Long,
)

data class RedactedDiagnosticsBundle(
    val manifestJson: String,
    val redactedLogs: String,
    val recentEgressCsv: String,
) {
    /** Size of the whole report. The log part is often empty: Kira only logs warnings and failures. */
    val characters: Int get() = manifestJson.length + redactedLogs.length + recentEgressCsv.length
}

data class DiagnosticsSummary(
    val totalBytes: Long,
    val totalLines: Long,
    val previewText: String,
    val previewTruncated: Boolean,
    val manifestJson: String,
)

/**
 * Diagnostics health checks & redacted support bundle exporter (T-R1-CORE-06, AT-DIAG-02).
 * Runs a mandatory post-redaction secret scan before returning bundle contents.
 */
class DiagnosticsService(
    private val store: KiraStore,
    private val logs: LogRingBuffer,
    private val appVersion: String,
    private val clock: KiraClock = KiraClock.System,
    private val streamDiskLogs: suspend (suspend (String) -> Unit) -> Unit = { onChunk ->
        KiraLog.exportDiskLogsChunkedSuspending(onChunk = onChunk)
    },
    private val flushLogger: suspend () -> Unit = { KiraLog.flush() },
) {
    private val json = Json { prettyPrint = true; encodeDefaults = true }

    fun exportRedactedBundle(): Outcome<RedactedDiagnosticsBundle> {
        val manifestJson = buildManifestJson()
        val logText = LogRedactor.redact(logs.exportText())
        val egressCsv = buildEgressCsv()
        // Fail closed if any sensitive token pattern survives redaction (AT-DIAG-02)
        if (LogRedactor.containsSensitivePattern(logText) || LogRedactor.containsSensitivePattern(egressCsv)) {
            return Outcome.Failure(KiraError.Policy("diagnostics bundle failed redaction verification"))
        }
        return Outcome.Success(RedactedDiagnosticsBundle(manifestJson, logText, egressCsv))
    }

    /**
     * Flushes [KiraLog], then streams the diagnostics manifest, recent egress CSV, and the full
     * rotated JSONL disk ring (`.1` then `.0`) in bounded chunks through [writeChunk] with per-line
     * redaction and fail-closed verification. Returns a bounded [DiagnosticsSummary] so UI state
     * never retains a 10 MB log buffer in memory.
     */
    suspend fun exportFullDebugLogs(
        maxPreviewChars: Int = DEFAULT_PREVIEW_CHARS,
        daemonForensicLines: List<String> = emptyList(),
        writeChunk: suspend (String) -> Unit,
    ): Outcome<DiagnosticsSummary> {
        val previewCap = maxPreviewChars.coerceAtLeast(0)
        runCatching { flushLogger() }.onFailure { if (it is CancellationException) throw it }

        val manifestJson = buildManifestJson()
        val egressCsv = LogRedactor.redact(buildEgressCsv())
        if (LogRedactor.containsSensitivePattern(manifestJson) || LogRedactor.containsSensitivePattern(egressCsv)) {
            return Outcome.Failure(KiraError.Policy("diagnostics bundle failed redaction verification"))
        }

        var totalBytes = 0L
        var totalLines = 0L
        var droppedRedactionLines = 0L
        val preview = StringBuilder(minOf(previewCap, 8_192))
        var previewTruncated = false

        suspend fun emitChunk(text: String) {
            if (text.isEmpty()) return
            writeChunk(text)
            totalBytes += text.encodeToByteArray().size.toLong()
            if (previewCap > 0) {
                val remaining = previewCap - preview.length
                if (remaining > 0) {
                    if (text.length <= remaining) {
                        preview.append(text)
                    } else {
                        preview.append(text, 0, remaining)
                        previewTruncated = true
                    }
                } else {
                    previewTruncated = true
                }
            } else {
                previewTruncated = true
            }
        }

        val lineBatch = StringBuilder(EXPORT_CHUNK_CHARS)

        suspend fun flushBatch() {
            if (lineBatch.isEmpty()) return
            val chunk = lineBatch.toString()
            lineBatch.setLength(0)
            emitChunk(chunk)
        }

        suspend fun emitJsonlLine(rawLine: String) {
            val clean = rawLine.trimEnd('\r').trim()
            if (clean.isEmpty()) return
            val redacted = LogRedactor.redact(clean)
            if (LogRedactor.containsSensitivePattern(redacted)) {
                droppedRedactionLines++
                return
            }
            lineBatch.append(redacted)
            lineBatch.append('\n')
            totalLines++
            if (lineBatch.length >= EXPORT_CHUNK_CHARS) {
                flushBatch()
            }
        }

        // Line 1: Unified JSONL forensic manifest
        val nowMs = clock.nowMillis()
        emitJsonlLine(
            buildJsonObject {
                put("v", 1)
                put("ts", nowMs)
                put("src", "phone")
                put("kind", "manifest")
                put("attrs", runCatching { Json.parseToJsonElement(manifestJson) }.getOrElse { JsonPrimitive(manifestJson) })
            }.toString(),
        )

        // Section 2A: Local SQLCipher HITL approval lifecycle + recent runs/tool calls
        val hitlStates = listOf("awaiting_approval", "approved", "dispatching", "succeeded", "reconciled_succeeded", "failed", "denied", "outcome_unknown")
        val seenEffects = mutableSetOf<String>()
        for (st in hitlStates) {
            val rows = runCatching { store.effects.inState(st) }.getOrDefault(emptyList())
            for (eff in rows.takeLast(40)) {
                if (!seenEffects.add(eff.id)) continue
                emitJsonlLine(
                    buildJsonObject {
                        put("v", 1)
                        put("ts", eff.updated_at)
                        put("src", "phone")
                        put("kind", "hitl.effect")
                        put("effect_id", eff.id)
                        eff.run_id?.let { put("trace_id", it) }
                        put("status", eff.state)
                        eff.last_error?.takeIf { it.isNotBlank() }?.let { err ->
                            put("err", buildJsonObject { put("msg", LogRedactor.redact(err).take(400)) })
                        }
                        put("attrs", buildJsonObject {
                            put("effect_kind", eff.kind)
                            put("attempt", eff.attempt)
                            put("target", LogRedactor.redact(eff.target))
                            put("created_at", eff.created_at)
                        })
                    }.toString(),
                )
            }
        }

        // Local recent chats -> runs -> tool calls (capped to keep export fast and bounded)
        val recentChats = runCatching {
            store.spaces.list().flatMap { sp -> store.chats.list(sp.id) }.sortedByDescending { it.updated_at }.take(12)
        }.getOrDefault(emptyList())
        for (chat in recentChats) {
            val runs = runCatching { store.runs.forChat(chat.id) }.getOrDefault(emptyList()).takeLast(10)
            for (run in runs) {
                emitJsonlLine(
                    buildJsonObject {
                        put("v", 1)
                        put("ts", run.created_at)
                        put("src", "phone")
                        put("kind", "turn.lifecycle")
                        put("trace_id", run.id)
                        put("chat_id", run.chat_id)
                        put("dur_ms", (run.updated_at - run.created_at).coerceAtLeast(0L))
                        put("status", run.state)
                        put("attrs", buildJsonObject {
                            put("steps", run.steps)
                            put("tokens_in", run.tokens_in)
                            put("tokens_cached", run.tokens_cached)
                            put("tokens_out", run.tokens_out)
                            put("cost_micros", run.cost_micros)
                            put("route_ids", run.route_ids)
                        })
                    }.toString(),
                )
            }
            val toolCalls = runCatching { store.runs.toolCallsForChat(chat.id) }.getOrDefault(emptyList()).takeLast(60)
            for (tc in toolCalls) {
                emitJsonlLine(
                    buildJsonObject {
                        put("v", 1)
                        put("ts", tc.created_at)
                        put("src", "phone")
                        put("kind", "tool.call")
                        put("trace_id", tc.run_id)
                        put("chat_id", chat.id)
                        put("dur_ms", tc.duration_ms ?: 0L)
                        put("status", tc.status)
                        tc.result_part_ref?.let { put("result_ref", it) }
                        put("attrs", buildJsonObject {
                            put("tool", tc.tool)
                            put("tainted", tc.tainted != 0L)
                            put("args_preview", LogRedactor.redact(tc.args_json).take(200))
                        })
                    }.toString(),
                )
            }
        }

        // Section 2B: Recent egress rows as JSONL
        val egressLines = egressCsv.lineSequence().drop(1).filter { it.isNotBlank() }.toList()
        for (row in egressLines.takeLast(120)) {
            emitJsonlLine(
                buildJsonObject {
                    put("v", 1)
                    put("ts", nowMs)
                    put("src", "phone")
                    put("kind", "egress")
                    put("attrs", buildJsonObject { put("row", row) })
                }.toString(),
            )
        }

        // Section 2C: Paired kira-daemon forensic records (turns, tools, routine ticks w/ matched rule & push decision, HITL)
        for (daemonLine in daemonForensicLines) {
            emitJsonlLine(daemonLine)
        }

        // Section 2D: Full rotated mobile debug log ring (.1 then .0)
        var carry = ""
        streamDiskLogs { chunk ->
            val combined = if (carry.isEmpty()) chunk else carry + chunk
            var start = 0
            while (start < combined.length) {
                val nl = combined.indexOf('\n', start)
                if (nl < 0) break
                val line = combined.substring(start, nl)
                start = nl + 1
                emitJsonlLine(line)
            }
            carry = if (start < combined.length) combined.substring(start) else ""
        }
        if (carry.isNotEmpty()) {
            emitJsonlLine(carry)
        }

        // Fall back to in-memory ring buffer if disk ring was empty.
        val memText = logs.exportText()
        if (memText.isNotEmpty() && totalLines <= 1L + daemonForensicLines.size) {
            for (rawLine in memText.lineSequence()) {
                emitJsonlLine(rawLine)
            }
        }

        if (droppedRedactionLines > 0L) {
            emitJsonlLine(
                buildJsonObject {
                    put("v", 1)
                    put("ts", clock.nowMillis())
                    put("src", "phone")
                    put("kind", "redaction.audit")
                    put("attrs", buildJsonObject { put("dropped_lines", droppedRedactionLines) })
                }.toString(),
            )
        }
        flushBatch()

        return Outcome.Success(
            DiagnosticsSummary(
                totalBytes = totalBytes,
                totalLines = totalLines,
                previewText = preview.toString(),
                previewTruncated = previewTruncated,
                manifestJson = manifestJson,
            ),
        )
    }

    private fun buildManifestJson(): String {
        val manifest = DiagnosticsManifest(
            appVersion = appVersion,
            schemaVersion = KiraStore.SCHEMA_VERSION,
            integrityStatus = store.integrityCheck(),
            ftsIntegrityOk = store.search.integrityOk(),
            spaceCount = store.spaces.list().size,
            egressLogCount = store.egressLog.count(),
            generatedAt = clock.nowMillis(),
        )
        return json.encodeToString(manifest)
    }

    private fun buildEgressCsv(): String = buildString {
        appendLine("at,purpose,origin,method,result,status,req_bytes,resp_bytes,denial")
        store.egressLog.listRecent(500).forEach { e ->
            appendLine("${e.at},${e.purpose},${e.origin},${e.method},${e.result},${e.status ?: ""},${e.request_bytes ?: ""},${e.response_bytes ?: ""},${e.denial_reason ?: ""}")
        }
    }

    companion object {
        const val DEFAULT_PREVIEW_CHARS: Int = 65_536
        private const val EXPORT_CHUNK_CHARS: Int = 64 * 1024
    }
}

@Serializable
data class ReleaseManifest(
    val version: String,
    val buildNumber: Long,
    val publishedAt: String,
    val minSupportedSchema: Long,
    val artifacts: Map<String, String>, // platform -> sha256
    val downloadUrl: String,
)

/** Ed25519 signature verifier for `release-manifest.json` (T-R1-CI-04, AT-REL-01/04). */
@OptIn(ExperimentalEncodingApi::class)
object ReleaseManifestVerifier {
    private val json = Json { ignoreUnknownKeys = true }

    suspend fun verify(
        manifestJsonBytes: ByteArray,
        signatureBase64: String,
        pinnedPublicKeyBase64: String,
    ): Outcome<ReleaseManifest> {
        val sig = runCatching { Base64.decode(signatureBase64) }.getOrNull()
            ?: return Outcome.Failure(KiraError.InvalidRequest("invalid signature base64"))
        val pub = runCatching { Base64.decode(pinnedPublicKeyBase64) }.getOrNull()
            ?: return Outcome.Failure(KiraError.InvalidRequest("invalid public key base64"))
        if (!Ed25519.verify(sig, manifestJsonBytes, pub)) {
            return Outcome.Failure(KiraError.Policy("release manifest Ed25519 signature verification failed"))
        }
        val parsed = runCatching { json.decodeFromString<ReleaseManifest>(manifestJsonBytes.decodeToString()) }
            .getOrElse { return Outcome.Failure(KiraError.InvalidRequest("invalid release manifest JSON")) }
        return Outcome.Success(parsed)
    }
}

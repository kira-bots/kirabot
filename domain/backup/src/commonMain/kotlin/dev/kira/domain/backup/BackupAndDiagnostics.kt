package dev.kira.domain.backup

import dev.kira.core.common.KiraClock
import dev.kira.core.common.SecureRandomSource
import dev.kira.core.crypto.Ed25519
import dev.kira.core.crypto.Sha256
import dev.kira.core.crypto.Sha256.toHex
import dev.kira.core.crypto.SymmetricCrypto
import dev.kira.core.database.KiraStore
import dev.kira.core.logging.LogRedactor
import dev.kira.core.logging.LogRingBuffer
import dev.kira.core.model.KiraError
import dev.kira.core.model.Outcome
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlin.io.encoding.Base64
import kotlin.io.encoding.ExperimentalEncodingApi

@Serializable
data class BackupPayload(
    val schema: String = SCHEMA_ID,
    val createdAt: Long,
    val spaces: List<BackupSpace>,
    val chats: List<BackupChat>,
    val messages: List<BackupMessage>,
    val memories: List<BackupMemory>,
    val notes: List<BackupNote>,
    val settings: Map<String, String>,
    val mcpServers: List<BackupMcpServer>,
    val t3Machines: List<BackupT3Machine>,
) {
    companion object {
        const val SCHEMA_ID: String = "kira-backup-v1"
    }
}

@Serializable data class BackupSpace(val id: String, val name: String, val memoryScope: String)
@Serializable data class BackupChat(val id: String, val spaceId: String, val title: String, val state: String)
@Serializable data class BackupMessage(val id: String, val chatId: String, val role: String, val text: String, val clientMsgId: String)
@Serializable data class BackupMemory(val id: String, val spaceId: String, val scope: String, val type: String, val subject: String, val predicate: String, val valueText: String, val displayText: String, val status: String)
@Serializable data class BackupNote(val id: String, val spaceId: String, val title: String, val body: String)
@Serializable data class BackupMcpServer(val id: String, val label: String, val transport: String, val endpoint: String, val authKind: String)
@Serializable data class BackupT3Machine(val id: String, val label: String, val endpointUrl: String, val environmentId: String, val oauthClientId: String, val modeLimit: String)

@Serializable
data class EncryptedBackupEnvelope(
    val format: String = BackupPayload.SCHEMA_ID,
    val kdf: String = "argon2id13",
    val profile: String,
    val saltBase64: String,
    val payloadSha256: String,
    val ciphertextBase64: String,
)

data class RestoreReport(
    val spacesRestored: Int,
    val chatsRestored: Int,
    val memoriesRestored: Int,
    val notesRestored: Int,
    val mcpServersQuarantined: Int,
    val t3MachinesQuarantined: Int,
)

/**
 * Encrypted backup & restore (`kira-backup-v1`): Argon2id key derivation + XChaCha20-Poly1305 AEAD,
 * SHA-256 payload integrity, zero raw secrets exported, and mandatory quarantine of restored MCP servers
 * and T3 machines until the user re-approves them (T-R1-DATA-04, AT-DATA-03).
 */
@OptIn(ExperimentalEncodingApi::class)
class BackupService(
    private val clock: KiraClock = KiraClock.System,
) {
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }

    suspend fun exportEncrypted(
        store: KiraStore,
        passphrase: String,
        profile: SymmetricCrypto.Argon2Profile = SymmetricCrypto.Argon2Profile.MODERATE,
    ): Outcome<ByteArray> {
        if (passphrase.length < 8) {
            return Outcome.Failure(KiraError.InvalidRequest("backup passphrase must be at least 8 characters"))
        }
        val spaces = store.spaces.list()
        val chats = spaces.flatMap { store.chats.list(it.id, state = "active", limit = 10_000) }
        val messages = chats.flatMap { chat ->
            store.messages.list(chat.id).map { m ->
                val text = store.messages.parts(m.id).filter { it.kind == "text" }.joinToString("\n") { it.body }
                BackupMessage(m.id, m.chat_id, m.role, text, m.client_msg_id)
            }
        }
        val memories = spaces.flatMap { sp ->
            store.memories.listVisible(sp.id, isolatedSpace = true, status = "active").map {
                BackupMemory(it.id, it.space_id, it.scope, it.type, it.subject, it.predicate, it.value_text, it.display_text, it.status)
            }
        }.distinctBy { it.id }
        val notes = spaces.flatMap { sp ->
            store.notes.listNotes(sp.id, limit = 10_000).map { BackupNote(it.id, it.space_id, it.title, it.body) }
        }
        val settings = store.settings.listAll().associate { it.key to it.value_ }
        val mcpServers = store.mcp.listServers().map {
            BackupMcpServer(it.id, it.label, it.transport, it.endpoint, it.auth_kind)
        }
        val t3Machines = store.t3.listMachines().map {
            BackupT3Machine(it.id, it.label, it.endpoint_url, it.environment_id, it.oauth_client_id, it.mode_limit)
        }

        val payload = BackupPayload(
            createdAt = clock.nowMillis(),
            spaces = spaces.map { BackupSpace(it.id, it.name, it.memory_scope) },
            chats = chats.map { BackupChat(it.id, it.space_id, it.title.orEmpty(), it.state) },
            messages = messages,
            memories = memories,
            notes = notes,
            settings = settings,
            mcpServers = mcpServers,
            t3Machines = t3Machines,
        )
        val plainBytes = json.encodeToString(payload).encodeToByteArray()
        val payloadHash = Sha256.digest(plainBytes).toHex()
        val salt = SecureRandomSource.random.nextBytes(SymmetricCrypto.SALT_BYTES)
        val key = SymmetricCrypto.derivePasswordKey(passphrase, salt, profile)
        val aad = "${BackupPayload.SCHEMA_ID}:$payloadHash".encodeToByteArray()
        val sealed = SymmetricCrypto.encrypt(plainBytes, key, associatedData = aad)
        val envelope = EncryptedBackupEnvelope(
            profile = profile.name,
            saltBase64 = Base64.encode(salt),
            payloadSha256 = payloadHash,
            ciphertextBase64 = Base64.encode(sealed),
        )
        return Outcome.Success(json.encodeToString(envelope).encodeToByteArray())
    }

    /** Decrypts, authenticates, verifies SHA-256, and restores into [targetStore] with MCP & T3 quarantine. */
    suspend fun restoreEncrypted(
        targetStore: KiraStore,
        archiveBytes: ByteArray,
        passphrase: String,
    ): Outcome<RestoreReport> {
        val envelope = runCatching { json.decodeFromString<EncryptedBackupEnvelope>(archiveBytes.decodeToString()) }
            .getOrElse { return Outcome.Failure(KiraError.InvalidRequest("corrupt backup archive header")) }
        if (envelope.format != BackupPayload.SCHEMA_ID) {
            return Outcome.Failure(KiraError.InvalidRequest("unsupported backup format: ${envelope.format}"))
        }
        val profile = SymmetricCrypto.Argon2Profile.entries.firstOrNull { it.name == envelope.profile }
            ?: SymmetricCrypto.Argon2Profile.MODERATE
        val salt = runCatching { Base64.decode(envelope.saltBase64) }.getOrNull()
            ?: return Outcome.Failure(KiraError.InvalidRequest("invalid salt"))
        val sealed = runCatching { Base64.decode(envelope.ciphertextBase64) }.getOrNull()
            ?: return Outcome.Failure(KiraError.InvalidRequest("invalid ciphertext"))

        val key = SymmetricCrypto.derivePasswordKey(passphrase, salt, profile)
        val aad = "${BackupPayload.SCHEMA_ID}:${envelope.payloadSha256}".encodeToByteArray()
        val plainBytes = SymmetricCrypto.decrypt(sealed, key, associatedData = aad)
            ?: return Outcome.Failure(KiraError.Auth("wrong passphrase or tampered backup archive"))
        if (Sha256.digest(plainBytes).toHex() != envelope.payloadSha256) {
            return Outcome.Failure(KiraError.Storage("backup payload checksum mismatch"))
        }
        val payload = runCatching { json.decodeFromString<BackupPayload>(plainBytes.decodeToString()) }
            .getOrElse { return Outcome.Failure(KiraError.Storage("invalid decrypted backup JSON")) }

        val spaceIdMap = mutableMapOf<String, String>()
        val defaultSpace = targetStore.spaces.list().firstOrNull()
        for (sp in payload.spaces) {
            val mapped = if (defaultSpace != null && sp.name == defaultSpace.name) {
                defaultSpace.id
            } else {
                targetStore.spaces.create(sp.name, sp.memoryScope).id
            }
            spaceIdMap[sp.id] = mapped
        }
        val chatIdMap = mutableMapOf<String, String>()
        for (ch in payload.chats) {
            val sid = spaceIdMap[ch.spaceId] ?: defaultSpace?.id ?: continue
            val created = targetStore.chats.create(sid, ch.title)
            chatIdMap[ch.id] = created.id
        }
        for (m in payload.messages) {
            val cid = chatIdMap[m.chatId] ?: continue
            if (m.role == "user") {
                targetStore.messages.insertUserMessage(cid, "restore:${m.clientMsgId}", m.text)
            }
        }
        for (mem in payload.memories) {
            val sid = spaceIdMap[mem.spaceId] ?: defaultSpace?.id ?: continue
            targetStore.memories.create(
                spaceId = sid,
                scope = mem.scope,
                type = mem.type,
                subject = mem.subject,
                predicate = mem.predicate,
                valueText = mem.valueText,
                displayText = mem.displayText,
                status = mem.status,
            )
        }
        for (note in payload.notes) {
            val sid = spaceIdMap[note.spaceId] ?: defaultSpace?.id ?: continue
            targetStore.notes.createNote(sid, note.title, note.body)
        }
        payload.settings.forEach { (k, v) -> targetStore.settings.put(k, v) }

        // Restored MCP servers and T3 machines are ALWAYS quarantined until the user re-approves them (AT-DATA-03)
        for (srv in payload.mcpServers) {
            targetStore.mcp.addServer(
                id = targetStore.newId(),
                label = srv.label,
                transport = srv.transport,
                endpoint = srv.endpoint,
                authKind = srv.authKind,
                secretRef = null,
                enabled = false,
                quarantined = true,
            )
        }
        for (mach in payload.t3Machines) {
            targetStore.t3.addMachine(
                id = targetStore.newId(),
                label = mach.label,
                endpointUrl = mach.endpointUrl,
                environmentId = mach.environmentId,
                oauthClientId = mach.oauthClientId,
                modeLimit = mach.modeLimit,
                secretRef = "t3/quarantined-${targetStore.newId()}",
                status = "signed_out",
                quarantined = true,
            )
        }
        return Outcome.Success(
            RestoreReport(
                spacesRestored = payload.spaces.size,
                chatsRestored = payload.chats.size,
                memoriesRestored = payload.memories.size,
                notesRestored = payload.notes.size,
                mcpServersQuarantined = payload.mcpServers.size,
                t3MachinesQuarantined = payload.t3Machines.size,
            ),
        )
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
) {
    private val json = Json { prettyPrint = true; encodeDefaults = true }

    fun exportRedactedBundle(): Outcome<RedactedDiagnosticsBundle> {
        val manifest = DiagnosticsManifest(
            appVersion = appVersion,
            schemaVersion = KiraStore.SCHEMA_VERSION,
            integrityStatus = store.integrityCheck(),
            ftsIntegrityOk = store.search.integrityOk(),
            spaceCount = store.spaces.list().size,
            egressLogCount = store.egressLog.count(),
            generatedAt = clock.nowMillis(),
        )
        val manifestJson = json.encodeToString(manifest)
        val logText = LogRedactor.redact(logs.exportText())
        val egressCsv = buildString {
            appendLine("at,purpose,origin,method,result,status,req_bytes,resp_bytes,denial")
            store.egressLog.listRecent(500).forEach { e ->
                appendLine("${e.at},${e.purpose},${e.origin},${e.method},${e.result},${e.status ?: ""},${e.request_bytes ?: ""},${e.response_bytes ?: ""},${e.denial_reason ?: ""}")
            }
        }
        // Fail closed if any sensitive token pattern survives redaction (AT-DIAG-02)
        if (LogRedactor.containsSensitivePattern(logText) || LogRedactor.containsSensitivePattern(egressCsv)) {
            return Outcome.Failure(KiraError.Policy("diagnostics bundle failed redaction verification"))
        }
        return Outcome.Success(RedactedDiagnosticsBundle(manifestJson, logText, egressCsv))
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

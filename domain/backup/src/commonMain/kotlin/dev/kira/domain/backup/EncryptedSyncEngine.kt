package dev.kira.domain.backup

import dev.kira.core.common.KiraClock
import dev.kira.security.crypto.CanonicalJson
import dev.kira.security.crypto.Ed25519
import dev.kira.security.crypto.Sha256
import dev.kira.security.crypto.Sha256.toHex
import dev.kira.security.crypto.SymmetricCrypto
import dev.kira.core.database.KiraStore
import dev.kira.core.database.RestoredChecklistItem
import dev.kira.core.database.RestoredMemoryHistory
import dev.kira.core.database.RestoredMemorySource
import dev.kira.core.database.RestoredMessagePart
import dev.kira.core.model.KiraError
import dev.kira.core.model.Outcome
import dev.kira.security.net.EgressBroker
import dev.kira.security.net.EgressPurpose
import dev.kira.security.net.Origin
import dev.kira.domain.tools.daemon.DaemonBridgePort
import io.ktor.client.request.header
import io.ktor.client.request.request
import io.ktor.client.request.setBody
import io.ktor.client.statement.bodyAsBytes
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpMethod
import io.ktor.http.content.ByteArrayContent
import io.ktor.http.isSuccess
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.encodeToJsonElement
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import kotlin.io.encoding.Base64
import kotlin.io.encoding.ExperimentalEncodingApi

/**
 * Hybrid Logical Clock `(wallMs, counter, deviceId)` with fixed-width lexicographically sortable wire format.
 * Provides deterministic total-order LWW conflict resolution for mutable entities across devices.
 */
data class Hlc(
    val wallMs: Long,
    val counter: Int,
    val deviceId: String,
) : Comparable<Hlc> {
    init {
        require(wallMs >= 0L) { "wallMs must be non-negative" }
        require(counter in 0..MAX_COUNTER) { "counter out of range: $counter" }
        require(deviceId.isNotBlank() && '-' !in deviceId) { "deviceId must be non-blank without '-'" }
    }

    override fun compareTo(other: Hlc): Int {
        val w = wallMs.compareTo(other.wallMs)
        if (w != 0) return w
        val c = counter.compareTo(other.counter)
        if (c != 0) return c
        return deviceId.compareTo(other.deviceId)
    }

    fun toWireString(): String =
        "${wallMs.toString().padStart(16, '0')}-${counter.toString().padStart(6, '0')}-$deviceId"

    companion object {
        const val MAX_COUNTER: Int = 999_999

        fun parse(raw: String): Hlc? {
            val parts = raw.split('-', limit = 3)
            if (parts.size != 3) return null
            val wall = parts[0].toLongOrNull() ?: return null
            val ctr = parts[1].toIntOrNull() ?: return null
            val dev = parts[2].takeIf { it.isNotBlank() && '-' !in it } ?: return null
            if (wall < 0L || ctr !in 0..MAX_COUNTER) return null
            return Hlc(wall, ctr, dev)
        }
    }
}

class HlcClock(
    private val deviceId: String,
    initial: Hlc? = null,
    private val clock: KiraClock = KiraClock.System,
) {
    private var last: Hlc = initial ?: Hlc(0L, 0, deviceId)

    fun current(): Hlc = last

    fun tick(): Hlc {
        val physical = clock.nowMillis().coerceAtLeast(0L)
        last = if (physical > last.wallMs) {
            Hlc(physical, 0, deviceId)
        } else {
            Hlc(last.wallMs, (last.counter + 1).coerceAtMost(Hlc.MAX_COUNTER), deviceId)
        }
        return last
    }

    fun observe(remote: Hlc): Hlc {
        val physical = clock.nowMillis().coerceAtLeast(0L)
        val maxWall = maxOf(physical, last.wallMs, remote.wallMs)
        val nextCounter = when {
            maxWall == last.wallMs && maxWall == remote.wallMs -> maxOf(last.counter, remote.counter) + 1
            maxWall == last.wallMs -> last.counter + 1
            maxWall == remote.wallMs -> remote.counter + 1
            else -> 0
        }
        last = Hlc(maxWall, nextCounter.coerceAtMost(Hlc.MAX_COUNTER), deviceId)
        return last
    }
}

@Serializable
data class BackupSkill(
    val id: String,
    val spaceId: String? = null,
    val slug: String,
    val name: String,
    val description: String = "",
    val activation: String = "on_demand",
    val allowedToolsJson: String = "[]",
    val trust: String = "user_authored",
    val sha256: String,
    val bodyMd: String,
    val deletedAt: Long? = null,
)

@Serializable
data class BackupLifeItem(
    val id: String,
    val spaceId: String,
    val archetype: String,
    val status: String,
    val title: String,
    val category: String = "",
    val entityName: String? = null,
    val entityKind: String? = null,
    val contextTag: String = "",
    val attributesJson: String = "{}",
    val staleAfterDays: Long? = null,
    val sourceTurnId: String? = null,
    val deletedAt: Long? = null,
)

@Serializable
data class SyncSetting(
    val key: String,
    val value: String,
)

@Serializable
sealed interface SyncRecord {
    val entityKind: String
    val entityId: String
    val hlc: String

    @Serializable
    @SerialName("upsert")
    data class Upsert(
        override val entityKind: String,
        override val entityId: String,
        override val hlc: String,
        val space: BackupSpace? = null,
        val chat: BackupChat? = null,
        val message: BackupMessage? = null,
        val memory: BackupMemory? = null,
        val memoryDeletedAt: Long? = null,
        val note: BackupNote? = null,
        val noteDeletedAt: Long? = null,
        val reminder: BackupReminder? = null,
        val reminderDeletedAt: Long? = null,
        val lifeItem: BackupLifeItem? = null,
        val skill: BackupSkill? = null,
        val setting: SyncSetting? = null,
        val mcpServer: BackupMcpServer? = null,
        val mcpDaemonId: String? = null,
        val t3Machine: BackupT3Machine? = null,
    ) : SyncRecord

    @Serializable
    @SerialName("tombstone")
    data class Tombstone(
        override val entityKind: String,
        override val entityId: String,
        override val hlc: String,
        val deletedAt: Long,
    ) : SyncRecord
}

@Serializable
data class SyncBatch(
    val schema: String = SCHEMA_ID,
    val hubId: String,
    val deviceId: String,
    val batchId: String,
    val hlc: String,
    val maxLocalSeq: Long,
    val records: List<SyncRecord>,
) {
    companion object {
        const val SCHEMA_ID: String = "kira-sync-batch-v1"
    }
}

@Serializable
data class SyncBatchHeader(
    val schema: String = ENVELOPE_SCHEMA_ID,
    val hubId: String,
    val deviceId: String,
    val batchId: String,
    val hlc: String,
    val signerPubKeyBase64: String,
    val ciphertextSha256: String,
) {
    companion object {
        const val ENVELOPE_SCHEMA_ID: String = "kira-sync-v1"
    }
}

@Serializable
data class SignedSyncEnvelope(
    val header: SyncBatchHeader,
    val signatureBase64: String,
    val ciphertextBase64: String,
)

@Serializable
internal data class SyncCursorDocument(
    val peerLastBatch: Map<String, String> = emptyMap(),
    val entityHlcs: Map<String, String> = emptyMap(),
)

/** Key material for E2EE multi-device sync. Raw key bytes stay in memory / SecretStore and never touch SQLite. */
class SyncKeyMaterial(
    val syncRootKey: ByteArray,
    val deviceSigningKeyPair: Ed25519.KeyPair,
    /** Explicit peer allowlist (`deviceId -> 32-byte Ed25519 public key`) paired out-of-band. */
    val trustedPeerPublicKeys: Map<String, ByteArray> = emptyMap(),
) {
    init {
        require(syncRootKey.size == SymmetricCrypto.KEY_BYTES) {
            "syncRootKey must be ${SymmetricCrypto.KEY_BYTES} bytes"
        }
        require(deviceSigningKeyPair.publicKey.size == Ed25519.PUBLIC_KEY_BYTES) {
            "invalid device Ed25519 public key"
        }
    }
}

data class SyncPushReport(
    val pushedBatchId: String?,
    val recordsPushed: Int,
    val coalescedEvents: Int,
    val newLastPushedSeq: Long,
)

data class SyncPullReport(
    val batchesProcessed: Int,
    val upsertsApplied: Int,
    val tombstonesApplied: Int,
    val staleOrBlockedIgnored: Int,
)

data class SyncCycleReport(
    val push: SyncPushReport,
    val pull: SyncPullReport,
)

data class RemoteBatchDescriptor(
    val deviceDir: String,
    val fileName: String,
)

/**
 * Pluggable blind-storage SPI for E2EE sync batches.
 * Transports see only signed/encrypted `.ksync` envelopes and blind paths — never plaintext or keys.
 */
interface SyncTransport {
    val hubKind: String
    val endpointUrl: String

    suspend fun listPeerDeviceDirs(hubId: String): Outcome<List<String>>
    suspend fun listBatches(hubId: String, deviceDir: String, afterFileName: String? = null): Outcome<List<RemoteBatchDescriptor>>
    suspend fun uploadBatch(hubId: String, deviceDir: String, fileName: String, envelopeBytes: ByteArray): Outcome<Unit>
    suspend fun downloadBatch(hubId: String, deviceDir: String, fileName: String): Outcome<ByteArray>
}

/**
 * Key derivation & blind object naming helpers for E2EE sync (`K_sync_batch`, `K_sync_blob_name`).
 */
object SyncCrypto {
    suspend fun deriveBatchKey(syncRootKey: ByteArray, hubId: String): ByteArray =
        SymmetricCrypto.deriveSubkey(syncRootKey, "kira-sync-batch-v1:$hubId".encodeToByteArray())

    suspend fun deriveBlobNameKey(syncRootKey: ByteArray, hubId: String): ByteArray =
        SymmetricCrypto.deriveSubkey(syncRootKey, "kira-sync-blob-name-v1:$hubId".encodeToByteArray())

    /** Derives a blind, deterministic per-device directory identifier using `K_sync_blob_name`. */
    suspend fun blindDeviceDir(blobNameKey: ByteArray, deviceId: String): String =
        SymmetricCrypto.deriveSubkey(blobNameKey, "device:$deviceId".encodeToByteArray())
            .copyOfRange(0, 16)
            .toHex()

    /** Derives a blind blob file name for an attachment or external blob hash using `K_sync_blob_name`. */
    suspend fun blindBlobName(blobNameKey: ByteArray, contentSha256: String): String =
        SymmetricCrypto.deriveSubkey(blobNameKey, "blob:$contentSha256".encodeToByteArray()).toHex()

    fun batchAad(hubId: String, deviceId: String, batchId: String): ByteArray =
        "$hubId||$deviceId||$batchId".encodeToByteArray()

    fun batchFileName(hlcWire: String, batchId: String): String =
        "batch-${hlcWire.replace(Regex("[^A-Za-z0-9_-]"), "_")}-$batchId.ksync"
}

/**
 * E2EE incremental multi-device sync engine.
 *
 * - Reads `store.events` (`event_log`, which stays IDs/states only per Issue #29) after `sync_state.last_pushed_seq`.
 * - Coalesces repeated edits by `(entity, entity_id)` and hydrates current rows reusing [BackupPayload] DTOs.
 * - Enforces Tombstone-Wins Forever (`deletion_log` dominates stale upserts forever), HLC `(wallMs, counter, deviceId)`
 *   LWW for mutable entities, and ULID union for append-only messages.
 * - Encrypts batches with XChaCha20-Poly1305 (`AAD = hubId || deviceId || batchId`), derives `K_sync_batch` and
 *   `K_sync_blob_name` from `SyncRootKey`, and signs headers with device Ed25519 keys.
 * - Strictly excludes raw secrets, `standing_rule`, `approval`, `incognito` chats, and device-bound settings, and
 *   always quarantines newly synced `mcp_server` (`quarantined = 1, enabled = 0`) and `t3_machine` entries.
 */
@OptIn(ExperimentalEncodingApi::class)
class EncryptedSyncEngine(
    private val store: KiraStore,
    private val hubId: String,
    private val deviceId: String,
    private val keys: SyncKeyMaterial,
    private val transport: SyncTransport,
    private val clock: KiraClock = KiraClock.System,
) {
    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
        classDiscriminator = "recordType"
    }

    init {
        require(hubId.isNotBlank()) { "hubId cannot be blank" }
        require(deviceId.isNotBlank() && '-' !in deviceId) { "deviceId must be non-blank without '-'" }
    }

    /** Pushes all dirty entities since `sync_state.last_pushed_seq`, then pulls and merges peer batches. */
    suspend fun syncOnce(maxEventsPerPush: Long = 500L): Outcome<SyncCycleReport> {
        val push = when (val res = pushPending(maxEventsPerPush)) {
            is Outcome.Failure -> return res
            is Outcome.Success -> res.value
        }
        val pull = when (val res = pullRemote()) {
            is Outcome.Failure -> return res
            is Outcome.Success -> res.value
        }
        return Outcome.Success(SyncCycleReport(push = push, pull = pull))
    }

    suspend fun pushPending(maxEvents: Long = 500L): Outcome<SyncPushReport> {
        val state = ensureSyncState()
        val cursorDoc = parseCursor(state.remote_cursors_json)
        val hlcClock = HlcClock(deviceId, Hlc.parse(state.hlc_last), clock)
        val rawEvents = store.events.since(afterSeq = state.last_pushed_seq, limit = maxEvents)
        if (rawEvents.isEmpty()) {
            return Outcome.Success(SyncPushReport(null, 0, 0, state.last_pushed_seq))
        }

        val maxSeq = rawEvents.last().seq

        // Coalesce repeated edits by canonical (entityKind, entityId), preserving latest operation.
        val dirty = linkedMapOf<Pair<String, String>, String>()
        for (ev in rawEvents) {
            val normalized = normalizeEventTarget(ev.entity, ev.entity_id) ?: continue
            if (normalized.first in NEVER_SYNCED_ENTITIES) continue
            dirty[normalized] = ev.op
        }

        val updatedEntityHlcs = cursorDoc.entityHlcs.toMutableMap()
        val records = mutableListOf<SyncRecord>()

        // Order deterministically so parents (space -> chat -> message -> rest) apply before children.
        val orderedDirty = dirty.entries.sortedBy { entityApplyOrder(it.key.first) }
        for ((key, latestOp) in orderedDirty) {
            val (kind, entityId) = key
            val record = hydrateDirtyRecord(kind, entityId, latestOp, hlcClock) ?: continue
            records += record
            updatedEntityHlcs["$kind:$entityId"] = record.hlc
        }

        if (records.isEmpty()) {
            persistState(
                lastPushedSeq = maxSeq,
                cursorDoc = cursorDoc.copy(entityHlcs = updatedEntityHlcs),
                hlcLast = hlcClock.current().toWireString(),
                lastSyncedAt = clock.nowMillis(),
                lastError = null,
            )
            return Outcome.Success(SyncPushReport(null, 0, rawEvents.size, maxSeq))
        }

        val batchId = store.newId()
        val batchHlc = hlcClock.tick().toWireString()
        val batch = SyncBatch(
            hubId = hubId,
            deviceId = deviceId,
            batchId = batchId,
            hlc = batchHlc,
            maxLocalSeq = maxSeq,
            records = records,
        )

        val kBatch = SyncCrypto.deriveBatchKey(keys.syncRootKey, hubId)
        val kBlobName = SyncCrypto.deriveBlobNameKey(keys.syncRootKey, hubId)
        val envelopeBytes = sealAndSignBatch(batch, kBatch)
        val deviceDir = SyncCrypto.blindDeviceDir(kBlobName, deviceId)
        val fileName = SyncCrypto.batchFileName(batchHlc, batchId)

        return when (val uploaded = transport.uploadBatch(hubId, deviceDir, fileName, envelopeBytes)) {
            is Outcome.Failure -> {
                persistState(
                    lastPushedSeq = state.last_pushed_seq,
                    cursorDoc = cursorDoc,
                    hlcLast = state.hlc_last,
                    lastSyncedAt = state.last_synced_at,
                    lastError = uploaded.error.detail ?: "sync upload failed",
                )
                uploaded
            }
            is Outcome.Success -> {
                persistState(
                    lastPushedSeq = maxSeq,
                    cursorDoc = cursorDoc.copy(entityHlcs = updatedEntityHlcs),
                    hlcLast = batchHlc,
                    lastSyncedAt = clock.nowMillis(),
                    lastError = null,
                )
                Outcome.Success(SyncPushReport(batchId, records.size, rawEvents.size, maxSeq))
            }
        }
    }

    suspend fun pullRemote(): Outcome<SyncPullReport> {
        val state = ensureSyncState()
        val cursorDoc = parseCursor(state.remote_cursors_json)
        val hlcClock = HlcClock(deviceId, Hlc.parse(state.hlc_last), clock)
        val kBatch = SyncCrypto.deriveBatchKey(keys.syncRootKey, hubId)
        val kBlobName = SyncCrypto.deriveBlobNameKey(keys.syncRootKey, hubId)
        val ownDeviceDir = SyncCrypto.blindDeviceDir(kBlobName, deviceId)

        val peerDirs = when (val res = transport.listPeerDeviceDirs(hubId)) {
            is Outcome.Failure -> return res
            is Outcome.Success -> res.value.filter { it != ownDeviceDir }.sorted()
        }

        val updatedPeerCursors = cursorDoc.peerLastBatch.toMutableMap()
        val updatedEntityHlcs = cursorDoc.entityHlcs.toMutableMap()
        var batchesProcessed = 0
        var upsertsApplied = 0
        var tombstonesApplied = 0
        var ignored = 0
        var firstFailure: Outcome.Failure? = null

        for (peerDir in peerDirs) {
            val afterFile = updatedPeerCursors[peerDir]
            val descriptors = when (val listed = transport.listBatches(hubId, peerDir, afterFile)) {
                is Outcome.Failure -> {
                    if (firstFailure == null) firstFailure = listed
                    continue
                }
                is Outcome.Success -> listed.value.sortedBy { it.fileName }
            }
            for (desc in descriptors) {
                if (afterFile != null && desc.fileName <= afterFile) continue
                val bytes = when (val dl = transport.downloadBatch(hubId, peerDir, desc.fileName)) {
                    is Outcome.Failure -> {
                        if (firstFailure == null) firstFailure = dl
                        break
                    }
                    is Outcome.Success -> dl.value
                }
                val batch = when (val opened = verifyAndDecryptBatch(bytes, kBatch)) {
                    is Outcome.Failure -> {
                        if (firstFailure == null) firstFailure = opened
                        break
                    }
                    is Outcome.Success -> opened.value
                }
                if (batch.deviceId == deviceId) {
                    updatedPeerCursors[peerDir] = desc.fileName
                    continue
                }
                Hlc.parse(batch.hlc)?.let { hlcClock.observe(it) }

                val applyCounts = applyRemoteBatch(batch, updatedEntityHlcs, hlcClock)
                upsertsApplied += applyCounts.upserts
                tombstonesApplied += applyCounts.tombstones
                ignored += applyCounts.ignored
                batchesProcessed++
                updatedPeerCursors[peerDir] = desc.fileName
            }
        }

        // Persist all verified peer cursors & entity HLCs even if another peer failed verification/download,
        // preventing one corrupt peer from starving healthy peers or losing applied progress.
        persistState(
            lastPushedSeq = state.last_pushed_seq,
            cursorDoc = SyncCursorDocument(peerLastBatch = updatedPeerCursors, entityHlcs = updatedEntityHlcs),
            hlcLast = hlcClock.current().toWireString(),
            lastSyncedAt = if (firstFailure == null) clock.nowMillis() else state.last_synced_at,
            lastError = firstFailure?.error?.detail ?: firstFailure?.error?.messageKey,
        )
        if (firstFailure != null) return firstFailure
        return Outcome.Success(
            SyncPullReport(
                batchesProcessed = batchesProcessed,
                upsertsApplied = upsertsApplied,
                tombstonesApplied = tombstonesApplied,
                staleOrBlockedIgnored = ignored,
            ),
        )
    }

    internal suspend fun sealAndSignBatch(batch: SyncBatch, batchKey: ByteArray): ByteArray {
        val plainBytes = json.encodeToString(batch).encodeToByteArray()
        val aad = SyncCrypto.batchAad(batch.hubId, batch.deviceId, batch.batchId)
        val sealed = SymmetricCrypto.encrypt(plainBytes, batchKey, associatedData = aad)
        val header = SyncBatchHeader(
            hubId = batch.hubId,
            deviceId = batch.deviceId,
            batchId = batch.batchId,
            hlc = batch.hlc,
            signerPubKeyBase64 = Base64.encode(keys.deviceSigningKeyPair.publicKey),
            ciphertextSha256 = Sha256.digest(sealed).toHex(),
        )
        val canonicalHeader = CanonicalJson.canonicalize(json.encodeToJsonElement(header)).encodeToByteArray()
        val sig = Ed25519.sign(canonicalHeader, keys.deviceSigningKeyPair.secretKey)
        val envelope = SignedSyncEnvelope(
            header = header,
            signatureBase64 = Base64.encode(sig),
            ciphertextBase64 = Base64.encode(sealed),
        )
        return json.encodeToString(envelope).encodeToByteArray()
    }

    internal suspend fun verifyAndDecryptBatch(envelopeBytes: ByteArray, batchKey: ByteArray): Outcome<SyncBatch> {
        val envelope = runCatching { json.decodeFromString<SignedSyncEnvelope>(envelopeBytes.decodeToString()) }
            .getOrElse { return Outcome.Failure(KiraError.InvalidRequest("corrupt sync envelope")) }
        val header = envelope.header
        if (header.schema != SyncBatchHeader.ENVELOPE_SCHEMA_ID || header.hubId != hubId) {
            return Outcome.Failure(KiraError.Policy("sync envelope schema or hubId mismatch"))
        }
        val expectedPubKey = keys.trustedPeerPublicKeys[header.deviceId]
            ?: if (header.deviceId == deviceId) keys.deviceSigningKeyPair.publicKey else null
            ?: return Outcome.Failure(KiraError.Auth("untrusted sync peer device: ${header.deviceId}"))

        val headerPubKey = runCatching { Base64.decode(header.signerPubKeyBase64) }.getOrNull()
            ?: return Outcome.Failure(KiraError.InvalidRequest("invalid signer public key encoding"))
        if (!headerPubKey.contentEquals(expectedPubKey)) {
            return Outcome.Failure(KiraError.Auth("sync header public key does not match trusted peer ${header.deviceId}"))
        }
        val sig = runCatching { Base64.decode(envelope.signatureBase64) }.getOrNull()
            ?: return Outcome.Failure(KiraError.InvalidRequest("invalid sync signature encoding"))
        val canonicalHeader = CanonicalJson.canonicalize(json.encodeToJsonElement(header)).encodeToByteArray()
        if (!Ed25519.verify(sig, canonicalHeader, expectedPubKey)) {
            return Outcome.Failure(KiraError.Auth("sync batch Ed25519 signature verification failed"))
        }
        val sealed = runCatching { Base64.decode(envelope.ciphertextBase64) }.getOrNull()
            ?: return Outcome.Failure(KiraError.InvalidRequest("invalid sync ciphertext encoding"))
        if (Sha256.digest(sealed).toHex() != header.ciphertextSha256) {
            return Outcome.Failure(KiraError.Auth("sync ciphertext digest mismatch"))
        }
        val aad = SyncCrypto.batchAad(header.hubId, header.deviceId, header.batchId)
        val plain = SymmetricCrypto.decrypt(sealed, batchKey, associatedData = aad)
            ?: return Outcome.Failure(KiraError.Auth("sync batch AEAD decryption failed"))
        val batch = runCatching { json.decodeFromString<SyncBatch>(plain.decodeToString()) }
            .getOrElse { return Outcome.Failure(KiraError.Storage("invalid decrypted sync batch JSON")) }
        if (batch.hubId != header.hubId || batch.deviceId != header.deviceId || batch.batchId != header.batchId) {
            return Outcome.Failure(KiraError.Auth("sync batch inner metadata mismatch"))
        }
        return Outcome.Success(batch)
    }

    private fun normalizeEventTarget(entity: String, entityId: String): Pair<String, String>? = when (entity) {
        "space" -> "space" to entityId
        "chat" -> "chat" to entityId
        "message" -> "message" to entityId
        "memory_item", "memory" -> "memory" to entityId
        "note" -> "note" to entityId
        "checklist_item" -> {
            val parentNoteId = store.syncOps.noteIdForChecklistItem(entityId) ?: return null
            "note" to parentNoteId
        }
        "reminder" -> "reminder" to entityId
        "life_item" -> "life_item" to entityId
        "skill" -> "skill" to entityId
        "setting" -> "setting" to entityId
        "mcp_server" -> "mcp_server" to entityId
        "t3_machine" -> "t3_machine" to entityId
        else -> null
    }

    private fun hydrateDirtyRecord(
        kind: String,
        entityId: String,
        latestOp: String,
        hlcClock: HlcClock,
    ): SyncRecord? {
        if (kind in NEVER_SYNCED_ENTITIES) return null

        // Hard-delete tombstones always win if recorded in deletion_log.
        if (store.memories.hasDeletion(kind, entityId)) {
            val delAt = store.memories.listAllDeletions()
                .lastOrNull { it.owner_kind == kind && it.owner_id == entityId }?.at ?: clock.nowMillis()
            return SyncRecord.Tombstone(
                entityKind = kind,
                entityId = entityId,
                hlc = hlcClock.tick().toWireString(),
                deletedAt = delAt,
            )
        }

        return when (kind) {
            "space" -> {
                val sp = store.spaces.get(entityId) ?: return null
                SyncRecord.Upsert(
                    entityKind = kind,
                    entityId = entityId,
                    hlc = hlcClock.tick().toWireString(),
                    space = BackupSpace(sp.id, sp.name, sp.memory_scope, sp.color, sp.instructions, sp.archived != 0L),
                )
            }
            "chat" -> {
                val ch = store.chats.get(entityId) ?: return null
                if (ch.incognito != 0L) return null // NEVER sync incognito chats!
                SyncRecord.Upsert(
                    entityKind = kind,
                    entityId = entityId,
                    hlc = hlcClock.tick().toWireString(),
                    chat = BackupChat(
                        id = ch.id,
                        spaceId = ch.space_id,
                        title = ch.title.orEmpty(),
                        state = ch.state,
                        titleSource = ch.title_source,
                        pinned = ch.pinned != 0L,
                        t3MachineId = ch.t3_machine_id,
                        t3ProjectId = ch.t3_project_id,
                        incognito = false,
                        isHome = ch.is_home != 0L,
                        parentChatId = ch.parent_chat_id,
                        spawnSourceMessageId = ch.spawn_source_message_id,
                        threadStatus = ch.thread_status,
                        summaryReceipt = ch.summary_receipt,
                    ),
                )
            }
            "message" -> {
                val m = store.messages.get(entityId) ?: return null
                if (m.state == "streaming") return null // wait until terminal completion to sync assistant messages
                val chat = store.chats.get(m.chat_id) ?: return null
                if (chat.incognito != 0L) return null // NEVER sync messages from incognito chats!
                val parts = store.messages.parts(m.id).map { p ->
                    BackupMessagePart(p.idx, p.kind, p.body, p.ref)
                }
                val text = parts.filter { it.kind == "text" }.joinToString("\n") { it.body }
                SyncRecord.Upsert(
                    entityKind = kind,
                    entityId = entityId,
                    hlc = hlcClock.tick().toWireString(),
                    message = BackupMessage(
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
                        parts = parts,
                    ),
                )
            }
            "memory" -> {
                val mem = store.memories.get(entityId) ?: return null
                val sources = store.memories.sources(entityId).map { s ->
                    BackupMemorySource(s.message_id, s.quote_span_start, s.quote_span_end, s.quote_text, s.role, s.extracted_by_route, s.created_at)
                }
                val history = store.memories.history(entityId).map { h ->
                    BackupMemoryHistory(h.id, h.change, h.before_json, h.after_json, h.reason, h.at, h.by_actor)
                }
                SyncRecord.Upsert(
                    entityKind = kind,
                    entityId = entityId,
                    hlc = hlcClock.tick().toWireString(),
                    memory = BackupMemory(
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
                        sources = sources,
                        history = history,
                    ),
                    memoryDeletedAt = mem.deleted_at,
                )
            }
            "note" -> {
                val n = store.notes.getNoteIncludingTrashed(entityId) ?: return null
                val checklist = store.notes.listChecklist(entityId).map { c ->
                    BackupChecklistItem(c.id, c.text, c.done != 0L, c.position)
                }
                SyncRecord.Upsert(
                    entityKind = kind,
                    entityId = entityId,
                    hlc = hlcClock.tick().toWireString(),
                    note = BackupNote(n.id, n.space_id, n.title, n.body, n.pinned != 0L, checklist),
                    noteDeletedAt = n.deleted_at,
                )
            }
            "reminder" -> {
                val r = store.notifications.getReminderIncludingTrashed(entityId) ?: return null
                SyncRecord.Upsert(
                    entityKind = kind,
                    entityId = entityId,
                    hlc = hlcClock.tick().toWireString(),
                    reminder = BackupReminder(r.id, r.space_id, r.title, r.notes, r.due_at, r.timezone, r.local_iso, r.state, r.source_memory_id),
                    reminderDeletedAt = r.deleted_at,
                )
            }
            "life_item" -> {
                val pair = store.syncOps.getLifeItemIncludingTrashed(entityId) ?: return null
                val (row, ent) = pair
                SyncRecord.Upsert(
                    entityKind = kind,
                    entityId = entityId,
                    hlc = hlcClock.tick().toWireString(),
                    lifeItem = BackupLifeItem(
                        id = row.id,
                        spaceId = row.space_id,
                        archetype = row.archetype,
                        status = row.status,
                        title = row.title,
                        category = row.category,
                        entityName = ent?.name,
                        entityKind = ent?.kind,
                        contextTag = row.context_tag,
                        attributesJson = row.attributes_json,
                        staleAfterDays = row.stale_after_days,
                        sourceTurnId = row.source_turn_id,
                        deletedAt = row.deleted_at,
                    ),
                )
            }
            "skill" -> {
                val s = store.skills.get(entityId) ?: return null
                SyncRecord.Upsert(
                    entityKind = kind,
                    entityId = entityId,
                    hlc = hlcClock.tick().toWireString(),
                    skill = BackupSkill(
                        id = s.id,
                        spaceId = s.space_id,
                        slug = s.slug,
                        name = s.name,
                        description = s.description,
                        activation = s.activation,
                        allowedToolsJson = s.allowed_tools_json,
                        trust = s.trust,
                        sha256 = s.sha256,
                        bodyMd = s.body_md,
                        deletedAt = s.deleted_at,
                    ),
                )
            }
            "setting" -> {
                if (!isSyncableSetting(entityId)) return null
                val value = store.settings.get(entityId)
                if (value == null) {
                    if (latestOp == "delete") {
                        SyncRecord.Tombstone(kind, entityId, hlcClock.tick().toWireString(), clock.nowMillis())
                    } else {
                        null
                    }
                } else {
                    SyncRecord.Upsert(
                        entityKind = kind,
                        entityId = entityId,
                        hlc = hlcClock.tick().toWireString(),
                        setting = SyncSetting(entityId, value),
                    )
                }
            }
            "mcp_server" -> {
                val srv = store.mcp.getServer(entityId) ?: return null
                // NEVER export secret_ref; peers always receive quarantined = 1, enabled = 0.
                SyncRecord.Upsert(
                    entityKind = kind,
                    entityId = entityId,
                    hlc = hlcClock.tick().toWireString(),
                    mcpServer = BackupMcpServer(srv.id, srv.label, srv.transport, srv.endpoint, srv.auth_kind),
                    mcpDaemonId = srv.daemon_id,
                )
            }
            "t3_machine" -> {
                val m = store.t3.getMachine(entityId) ?: return null
                // NEVER export secret_ref; peers always receive quarantined = 1, status = signed_out.
                SyncRecord.Upsert(
                    entityKind = kind,
                    entityId = entityId,
                    hlc = hlcClock.tick().toWireString(),
                    t3Machine = BackupT3Machine(m.id, m.label, m.endpoint_url, m.environment_id, m.oauth_client_id, m.mode_limit),
                )
            }
            else -> null
        }
    }

    private data class ApplyCounts(val upserts: Int, val tombstones: Int, val ignored: Int)

    private fun applyRemoteBatch(
        batch: SyncBatch,
        entityHlcs: MutableMap<String, String>,
        hlcClock: HlcClock,
    ): ApplyCounts {
        var upserts = 0
        var tombstones = 0
        var ignored = 0

        store.syncOps.applyAtomic {
            val ordered = batch.records.sortedBy { entityApplyOrder(it.entityKind) }
            for (record in ordered) {
                val kind = record.entityKind
                if (kind in NEVER_SYNCED_ENTITIES) {
                    ignored++
                    continue
                }
                val incomingHlc = Hlc.parse(record.hlc)
                if (incomingHlc == null) {
                    ignored++
                    continue
                }
                hlcClock.observe(incomingHlc)
                val entityKey = "$kind:${record.entityId}"

                when (record) {
                    is SyncRecord.Tombstone -> {
                        // Tombstone-Wins Forever: unconditionally dominates all prior or future upserts.
                        applyTombstone(kind, record.entityId, record.deletedAt)
                        entityHlcs[entityKey] = record.hlc
                        tombstones++
                    }
                    is SyncRecord.Upsert -> {
                        if (isTombstoned(kind, record.entityId)) {
                            ignored++
                            continue
                        }
                        // Append-only ULID union for messages; HLC LWW for all mutable entities.
                        if (kind != "message") {
                            val existingHlc = entityHlcs[entityKey]?.let(Hlc::parse)
                            if (existingHlc != null && incomingHlc <= existingHlc) {
                                ignored++
                                continue
                            }
                        }
                        val applied = applyUpsertRecord(record)
                        if (applied) {
                            entityHlcs[entityKey] = record.hlc
                            upserts++
                        } else {
                            ignored++
                        }
                    }
                }
            }
        }
        return ApplyCounts(upserts, tombstones, ignored)
    }

    private fun dev.kira.core.database.SyncApplyScope.applyUpsertRecord(record: SyncRecord.Upsert): Boolean =
        when (record.entityKind) {
            "space" -> {
                val sp = record.space ?: return false
                upsertSpace(sp.id, sp.name, sp.memoryScope, sp.color, sp.instructions, sp.archived)
            }
            "chat" -> {
                val ch = record.chat ?: return false
                if (ch.incognito) return false
                upsertChat(
                    id = ch.id,
                    spaceId = ch.spaceId,
                    title = ch.title.ifEmpty { null },
                    titleSource = ch.titleSource,
                    pinned = ch.pinned,
                    state = ch.state,
                    t3MachineId = ch.t3MachineId,
                    t3ProjectId = ch.t3ProjectId,
                    incognito = false,
                    isHome = ch.isHome,
                    parentChatId = ch.parentChatId,
                    spawnSourceMessageId = ch.spawnSourceMessageId,
                    threadStatus = ch.threadStatus,
                    summaryReceipt = ch.summaryReceipt,
                )
            }
            "message" -> {
                val m = record.message ?: return false
                val parts = if (m.parts.isNotEmpty()) {
                    m.parts.map { RestoredMessagePart(it.idx, it.kind, it.body, it.ref) }
                } else if (m.text.isNotEmpty()) {
                    listOf(RestoredMessagePart(0L, "text", m.text, null))
                } else {
                    emptyList()
                }
                insertMessageUnion(
                    id = m.id,
                    spaceId = m.spaceId,
                    chatId = m.chatId,
                    parentId = m.parentId,
                    branchRootId = m.branchRootId,
                    versionOf = m.versionOf,
                    role = m.role,
                    state = m.state,
                    routeId = m.routeId,
                    clientMsgId = m.clientMsgId,
                    errorCode = m.errorCode,
                    parts = parts,
                )
            }
            "memory" -> {
                val mem = record.memory ?: return false
                upsertMemory(
                    id = mem.id,
                    spaceId = mem.spaceId,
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
                    deletedAt = record.memoryDeletedAt,
                    sources = mem.sources.map { s ->
                        RestoredMemorySource(s.messageId, s.quoteSpanStart, s.quoteSpanEnd, s.quoteText, s.role, s.extractedByRoute, s.createdAt)
                    },
                    history = mem.history.map { h ->
                        RestoredMemoryHistory(h.id, h.change, h.beforeJson, h.afterJson, h.reason, h.at, h.byActor)
                    },
                )
            }
            "note" -> {
                val n = record.note ?: return false
                upsertNote(
                    id = n.id,
                    spaceId = n.spaceId,
                    title = n.title,
                    body = n.body,
                    pinned = n.pinned,
                    deletedAt = record.noteDeletedAt,
                    checklist = n.checklistItems.map { RestoredChecklistItem(it.id, it.text, it.done, it.position) },
                )
            }
            "reminder" -> {
                val r = record.reminder ?: return false
                upsertReminder(
                    id = r.id,
                    spaceId = r.spaceId,
                    title = r.title,
                    notes = r.notes,
                    dueAt = r.dueAt,
                    timezone = r.timezone,
                    localIso = r.localIso,
                    state = r.state,
                    sourceMemoryId = r.sourceMemoryId,
                    deletedAt = record.reminderDeletedAt,
                )
            }
            "life_item" -> {
                val item = record.lifeItem ?: return false
                upsertLifeItem(
                    id = item.id,
                    spaceId = item.spaceId,
                    archetype = item.archetype,
                    status = item.status,
                    title = item.title,
                    category = item.category,
                    entityName = item.entityName,
                    entityKind = item.entityKind,
                    contextTag = item.contextTag,
                    attributesJson = item.attributesJson,
                    staleAfterDays = item.staleAfterDays,
                    sourceTurnId = item.sourceTurnId,
                    deletedAt = item.deletedAt,
                )
            }
            "skill" -> {
                val s = record.skill ?: return false
                upsertSkill(
                    id = s.id,
                    spaceId = s.spaceId,
                    slug = s.slug,
                    name = s.name,
                    description = s.description,
                    activation = s.activation,
                    allowedToolsJson = s.allowedToolsJson,
                    trust = s.trust,
                    sha256 = s.sha256,
                    bodyMd = s.bodyMd,
                    deletedAt = s.deletedAt,
                )
            }
            "setting" -> {
                val s = record.setting ?: return false
                if (!isSyncableSetting(s.key)) return false
                upsertPortableSetting(s.key, s.value)
            }
            "mcp_server" -> {
                val srv = record.mcpServer ?: return false
                upsertQuarantinedMcpServer(srv.id, srv.label, srv.transport, srv.endpoint, srv.authKind, record.mcpDaemonId)
            }
            "t3_machine" -> {
                val m = record.t3Machine ?: return false
                upsertQuarantinedT3Machine(m.id, m.label, m.endpointUrl, m.environmentId, m.oauthClientId, m.modeLimit)
            }
            else -> false
        }

    private fun ensureSyncState() = store.syncState.get(hubId) ?: store.syncState.upsert(
        hubId = hubId,
        hubKind = transport.hubKind,
        endpointUrl = transport.endpointUrl,
        deviceId = deviceId,
    )

    private fun persistState(
        lastPushedSeq: Long,
        cursorDoc: SyncCursorDocument,
        hlcLast: String,
        lastSyncedAt: Long?,
        lastError: String?,
    ) {
        store.syncState.upsert(
            hubId = hubId,
            hubKind = transport.hubKind,
            endpointUrl = transport.endpointUrl,
            deviceId = deviceId,
            lastPushedSeq = lastPushedSeq,
            remoteCursorsJson = json.encodeToString(cursorDoc),
            hlcLast = hlcLast,
            enabled = true,
            lastSyncedAt = lastSyncedAt,
            lastError = lastError,
        )
    }

    private fun parseCursor(raw: String): SyncCursorDocument =
        runCatching { json.decodeFromString<SyncCursorDocument>(raw) }.getOrDefault(SyncCursorDocument())

    companion object {
        val NEVER_SYNCED_ENTITIES: Set<String> = setOf(
            "standing_rule",
            "approval",
            "effect",
            "run",
            "tool_call",
            "kira_daemon",
            "sync_state",
            "secret",
            "secret_store",
        )

        private val SENSITIVE_SETTING_FRAGMENTS = listOf(
            "secret", "token", "api_key", "apikey", "password", "passphrase", "private_key",
            "sync_root", "push_handle", "notif.reminders.armed",
        )

        fun isSyncableSetting(key: String): Boolean {
            if (key.isBlank()) return false
            if (BackupService.isDeviceBoundSetting(key)) return false
            val lower = key.lowercase()
            return SENSITIVE_SETTING_FRAGMENTS.none { lower.contains(it) }
        }

        private fun entityApplyOrder(kind: String): Int = when (kind) {
            "space" -> 0
            "chat" -> 1
            "message" -> 2
            "memory" -> 3
            "note" -> 4
            "reminder" -> 5
            "life_item" -> 6
            "skill" -> 7
            "setting" -> 8
            "mcp_server" -> 9
            "t3_machine" -> 10
            else -> 99
        }
    }
}

/**
 * WebDAV blind append-only [SyncTransport] routed strictly through [EgressBroker] under [EgressPurpose.SYNC].
 * Stores batches at `<baseUrl>/devices/<blindDeviceId>/batch-<hlc>-<ulid>.ksync`.
 */
class WebDavSyncTransport(
    private val egress: EgressBroker,
    private val baseUrl: String,
    private val authorizationHeader: (() -> String?)? = null,
) : SyncTransport {
    override val hubKind: String = "webdav"
    override val endpointUrl: String = baseUrl.trimEnd('/')

    private val origin: Origin = requireNotNull(Origin.parse(endpointUrl)) { "invalid WebDAV URL: $baseUrl" }

    override suspend fun listPeerDeviceDirs(hubId: String): Outcome<List<String>> = try {
        val client = egress.client(EgressPurpose.SYNC, origin)
        val url = "$endpointUrl/devices/"
        val resp = client.request(url) {
            method = PROPFIND
            header("Depth", "1")
            authorizationHeader?.invoke()?.let { header(HttpHeaders.Authorization, it) }
        }
        if (resp.status.value == 404) return Outcome.Success(emptyList())
        if (!resp.status.isSuccess() && resp.status.value != 207) {
            return Outcome.Failure(KiraError.Network("WebDAV PROPFIND devices failed: HTTP ${resp.status.value}"))
        }
        val xml = resp.bodyAsText()
        val dirs = parseHrefs(xml)
            .map { it.trimEnd('/').substringAfterLast('/') }
            .filter { it.isNotBlank() && it != "devices" && !it.endsWith(".ksync") }
            .distinct()
            .sorted()
        Outcome.Success(dirs)
    } catch (e: CancellationException) {
        throw e
    } catch (t: Throwable) {
        Outcome.Failure(KiraError.Network("WebDAV listPeerDeviceDirs failed: ${t.message}"))
    }

    override suspend fun listBatches(
        hubId: String,
        deviceDir: String,
        afterFileName: String?,
    ): Outcome<List<RemoteBatchDescriptor>> = try {
        val safeDir = sanitizeSegment(deviceDir)
        val client = egress.client(EgressPurpose.SYNC, origin)
        val url = "$endpointUrl/devices/$safeDir/"
        val resp = client.request(url) {
            method = PROPFIND
            header("Depth", "1")
            authorizationHeader?.invoke()?.let { header(HttpHeaders.Authorization, it) }
        }
        if (resp.status.value == 404) return Outcome.Success(emptyList())
        if (!resp.status.isSuccess() && resp.status.value != 207) {
            return Outcome.Failure(KiraError.Network("WebDAV PROPFIND batches failed: HTTP ${resp.status.value}"))
        }
        val files = parseHrefs(resp.bodyAsText())
            .map { it.trimEnd('/').substringAfterLast('/') }
            .filter { it.startsWith("batch-") && it.endsWith(".ksync") }
            .distinct()
            .sorted()
            .filter { afterFileName == null || it > afterFileName }
            .map { RemoteBatchDescriptor(deviceDir = safeDir, fileName = it) }
        Outcome.Success(files)
    } catch (e: CancellationException) {
        throw e
    } catch (t: Throwable) {
        Outcome.Failure(KiraError.Network("WebDAV listBatches failed: ${t.message}"))
    }

    override suspend fun uploadBatch(
        hubId: String,
        deviceDir: String,
        fileName: String,
        envelopeBytes: ByteArray,
    ): Outcome<Unit> = try {
        val safeDir = sanitizeSegment(deviceDir)
        val safeFile = sanitizeSegment(fileName)
        val client = egress.client(EgressPurpose.SYNC, origin)
        ensureCollection(client, "$endpointUrl/devices/")
        ensureCollection(client, "$endpointUrl/devices/$safeDir/")
        val resp = client.request("$endpointUrl/devices/$safeDir/$safeFile") {
            method = HttpMethod.Put
            authorizationHeader?.invoke()?.let { header(HttpHeaders.Authorization, it) }
            setBody(ByteArrayContent(envelopeBytes, ContentType.Application.OctetStream))
        }
        if (!resp.status.isSuccess()) {
            return Outcome.Failure(KiraError.Network("WebDAV PUT batch failed: HTTP ${resp.status.value}"))
        }
        Outcome.Success(Unit)
    } catch (e: CancellationException) {
        throw e
    } catch (t: Throwable) {
        Outcome.Failure(KiraError.Network("WebDAV uploadBatch failed: ${t.message}"))
    }

    override suspend fun downloadBatch(
        hubId: String,
        deviceDir: String,
        fileName: String,
    ): Outcome<ByteArray> = try {
        val safeDir = sanitizeSegment(deviceDir)
        val safeFile = sanitizeSegment(fileName)
        val client = egress.client(EgressPurpose.SYNC, origin)
        val resp = client.request("$endpointUrl/devices/$safeDir/$safeFile") {
            method = HttpMethod.Get
            authorizationHeader?.invoke()?.let { header(HttpHeaders.Authorization, it) }
        }
        if (!resp.status.isSuccess()) {
            return Outcome.Failure(KiraError.Network("WebDAV GET batch failed: HTTP ${resp.status.value}"))
        }
        Outcome.Success(resp.bodyAsBytes())
    } catch (e: CancellationException) {
        throw e
    } catch (t: Throwable) {
        Outcome.Failure(KiraError.Network("WebDAV downloadBatch failed: ${t.message}"))
    }

    private suspend fun ensureCollection(client: io.ktor.client.HttpClient, url: String) {
        client.request(url) {
            method = MKCOL
            authorizationHeader?.invoke()?.let { header(HttpHeaders.Authorization, it) }
        }
    }

    private fun sanitizeSegment(seg: String): String {
        require(seg.isNotBlank() && '/' !in seg && ".." !in seg) { "invalid path segment: $seg" }
        return seg
    }

    companion object {
        private val PROPFIND = HttpMethod("PROPFIND")
        private val MKCOL = HttpMethod("MKCOL")
        private val HREF_REGEX = Regex("""<(?:[A-Za-z0-9_-]+:)?href>([^<]+)</(?:[A-Za-z0-9_-]+:)?href>""", RegexOption.IGNORE_CASE)

        internal fun parseHrefs(xml: String): List<String> =
            HREF_REGEX.findAll(xml).map { it.groupValues[1].trim() }.toList()
    }
}

/**
 * Self-hosted `kira-daemon` [SyncTransport] delegating to [DaemonBridgePort.callRpc] under `sync.*` methods.
 */
@OptIn(ExperimentalEncodingApi::class)
class DaemonSyncTransport(
    private val daemonBridge: DaemonBridgePort,
    private val daemonId: String,
    override val endpointUrl: String = "daemon://$daemonId",
) : SyncTransport {
    override val hubKind: String = "daemon"

    override suspend fun listPeerDeviceDirs(hubId: String): Outcome<List<String>> {
        val res = daemonBridge.callRpc(
            daemonId = daemonId,
            method = "sync.list_peers",
            params = buildJsonObject { put("hub_id", hubId) },
        )
        return when (res) {
            is Outcome.Failure -> res
            is Outcome.Success -> {
                val peers = (res.value["devices"] as? JsonArray)
                    ?.mapNotNull { it.jsonPrimitive.contentOrNull }
                    .orEmpty()
                Outcome.Success(peers)
            }
        }
    }

    override suspend fun listBatches(
        hubId: String,
        deviceDir: String,
        afterFileName: String?,
    ): Outcome<List<RemoteBatchDescriptor>> {
        val res = daemonBridge.callRpc(
            daemonId = daemonId,
            method = "sync.list_batches",
            params = buildJsonObject {
                put("hub_id", hubId)
                put("device_dir", deviceDir)
                afterFileName?.let { put("after_file", it) }
            },
        )
        return when (res) {
            is Outcome.Failure -> res
            is Outcome.Success -> {
                val files = (res.value["batches"] as? JsonArray)
                    ?.mapNotNull { el ->
                        val name = (el as? JsonObject)?.get("file_name")?.jsonPrimitive?.contentOrNull
                            ?: el.jsonPrimitive.contentOrNull
                        name?.let { RemoteBatchDescriptor(deviceDir = deviceDir, fileName = it) }
                    }
                    .orEmpty()
                Outcome.Success(files)
            }
        }
    }

    override suspend fun uploadBatch(
        hubId: String,
        deviceDir: String,
        fileName: String,
        envelopeBytes: ByteArray,
    ): Outcome<Unit> {
        val res = daemonBridge.callRpc(
            daemonId = daemonId,
            method = "sync.push_batch",
            params = buildJsonObject {
                put("hub_id", hubId)
                put("device_dir", deviceDir)
                put("file_name", fileName)
                put("envelope_b64", Base64.encode(envelopeBytes))
            },
        )
        return when (res) {
            is Outcome.Failure -> res
            is Outcome.Success -> Outcome.Success(Unit)
        }
    }

    override suspend fun downloadBatch(
        hubId: String,
        deviceDir: String,
        fileName: String,
    ): Outcome<ByteArray> {
        val res = daemonBridge.callRpc(
            daemonId = daemonId,
            method = "sync.pull_batch",
            params = buildJsonObject {
                put("hub_id", hubId)
                put("device_dir", deviceDir)
                put("file_name", fileName)
            },
        )
        return when (res) {
            is Outcome.Failure -> res
            is Outcome.Success -> {
                val b64 = res.value["envelope_b64"]?.jsonPrimitive?.contentOrNull
                    ?: return Outcome.Failure(KiraError.Storage("daemon sync.pull_batch missing envelope_b64"))
                val bytes = runCatching { Base64.decode(b64) }.getOrNull()
                    ?: return Outcome.Failure(KiraError.Storage("daemon sync.pull_batch returned invalid base64"))
                Outcome.Success(bytes)
            }
        }
    }
}

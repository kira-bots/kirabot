package dev.kira.domain.voice

import dev.kira.core.common.KiraClock
import dev.kira.core.common.SimpleLock
import dev.kira.security.crypto.Sha256
import dev.kira.security.crypto.Sha256.toHex
import dev.kira.core.database.KiraStore
import dev.kira.core.model.KiraError
import dev.kira.core.model.Outcome
import dev.kira.security.net.EgressBroker
import dev.kira.security.net.EgressPurpose
import dev.kira.security.net.Origin
import io.ktor.client.request.prepareGet
import io.ktor.client.statement.bodyAsChannel
import io.ktor.http.isSuccess
import io.ktor.utils.io.readAvailable
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.serialization.Serializable

/** On-device offline inference capability provided by an optional downloadable model pack. */
enum class OfflinePackCapability {
    /** Voice Activity Detection (e.g. Silero VAD ONNX). */
    VAD,

    /** Multilingual Speech-to-Text (e.g. Whisper base-int8 ONNX EN+AR). */
    STT,

    /** On-device semantic embeddings (e.g. EmbeddingGemma-300M 512d INT8/Q4 ONNX). */
    EMBEDDINGS,
}

@Serializable
data class OfflinePackDescriptor(
    val id: String,
    val displayName: String,
    val capability: OfflinePackCapability,
    val version: String,
    val license: String,
    val approxBytes: Long,
    /** Lowercase SHA-256 hex digest verified before the staged pack is activated. */
    val sha256: String,
    val downloadUrl: String,
    val languages: List<String>,
    val dimensions: Int? = null,
    /** Must stay false on mobile builds (explicitly zero GPL `espeak-ng` runtime dependencies). */
    val requiresGplComponents: Boolean = false,
    /** False for placeholder catalog entries until a signed release manifest pins a real artifact & SHA-256. */
    val published: Boolean = true,
) {
    init {
        require(!requiresGplComponents) { "GPL runtime components (e.g. espeak-ng) are forbidden in mobile offline packs" }
        require(sha256.length == 64 && sha256.all { it in '0'..'9' || it in 'a'..'f' }) {
            "pack $id must pin a valid lowercase 64-char SHA-256 checksum"
        }
    }
}

enum class OfflinePackState {
    NOT_INSTALLED,
    DOWNLOADING,
    VERIFYING,
    INSTALLED,
    ACTIVE,
    FAILED,
}

data class OfflinePackStatus(
    val descriptor: OfflinePackDescriptor,
    val state: OfflinePackState,
    val enabled: Boolean,
    val installedPath: String? = null,
    val verifiedSha256: String? = null,
    val loadedInMemory: Boolean = false,
    val errorMessage: String? = null,
)

/**
 * Curated zero-bloat catalog of optional on-device offline packs.
 *
 * Explicitly excludes GPL `espeak-ng` / Piper-espeak phonemizers on mobile to keep App Store & Play Store
 * licensing clean and base binary size minimal. Packs are downloaded on demand and SHA-256 verified before activation.
 */
object OfflinePackCatalog {
    const val SILERO_VAD_ID: String = "silero-vad-v5"
    const val WHISPER_BASE_INT8_ID: String = "whisper-base-int8"
    const val EMBEDDING_GEMMA_300M_ID: String = "embeddinggemma-300m-512d-q4"

    /** Default curated descriptors. Production release manifests override `downloadUrl` / `sha256` via signed catalog. */
    val defaultPacks: List<OfflinePackDescriptor> = listOf(
        OfflinePackDescriptor(
            id = SILERO_VAD_ID,
            displayName = "Silero VAD v5",
            capability = OfflinePackCapability.VAD,
            version = "5.1.2",
            license = "MIT",
            approxBytes = 2_300_000L,
            sha256 = "0000000000000000000000000000000000000000000000000000000000000001",
            downloadUrl = "https://models.kira.dev/packs/silero-vad-v5.1.2.onnx",
            languages = listOf("en", "ar", "multilingual"),
            requiresGplComponents = false,
            published = false,
        ),
        OfflinePackDescriptor(
            id = WHISPER_BASE_INT8_ID,
            displayName = "Whisper base-int8 (EN+AR)",
            capability = OfflinePackCapability.STT,
            version = "1.0.0",
            license = "MIT",
            approxBytes = 78_000_000L,
            sha256 = "0000000000000000000000000000000000000000000000000000000000000002",
            downloadUrl = "https://models.kira.dev/packs/whisper-base-int8-en-ar.onnx.tar",
            languages = listOf("en", "ar"),
            requiresGplComponents = false,
            published = false,
        ),
        OfflinePackDescriptor(
            id = EMBEDDING_GEMMA_300M_ID,
            displayName = "EmbeddingGemma-300M 512d Q4",
            capability = OfflinePackCapability.EMBEDDINGS,
            version = "1.0.0",
            license = "Gemma Terms (non-GPL ONNX)",
            approxBytes = 195_000_000L,
            sha256 = "0000000000000000000000000000000000000000000000000000000000000003",
            downloadUrl = "https://models.kira.dev/packs/embeddinggemma-300m-512d-q4.onnx",
            languages = listOf("en", "ar", "multilingual"),
            dimensions = 512,
            requiresGplComponents = false,
            published = false,
        ),
    )

    fun byId(id: String, catalog: List<OfflinePackDescriptor> = defaultPacks): OfflinePackDescriptor? =
        catalog.firstOrNull { it.id == id }
}

/** Platform filesystem staging & atomic activation SPI for downloaded offline packs. */
interface OfflinePackStoragePort {
    suspend fun stageBytes(packId: String, version: String, bytes: ByteArray): Outcome<String>

    /**
     * Streams downloaded chunks directly to disk while computing incremental SHA-256, avoiding
     * buffering large model packs in memory. Returns `(stagingPath, lowercaseSha256Hex)`.
     */
    suspend fun stageStream(
        packId: String,
        version: String,
        feed: suspend (onChunk: suspend (ByteArray, Int) -> Unit) -> Outcome<Long>,
    ): Outcome<Pair<String, String>> {
        val hasher = Sha256.Streaming()
        val chunks = ArrayList<ByteArray>()
        var total = 0
        when (val res = feed { buf, len ->
            hasher.update(buf, 0, len)
            chunks.add(buf.copyOf(len))
            total += len
        }) {
            is Outcome.Failure -> return res
            is Outcome.Success -> Unit
        }
        val bytes = ByteArray(total)
        var pos = 0
        for (c in chunks) {
            c.copyInto(bytes, destinationOffset = pos)
            pos += c.size
        }
        chunks.clear()
        return when (val staged = stageBytes(packId, version, bytes)) {
            is Outcome.Failure -> staged
            is Outcome.Success -> Outcome.Success(staged.value to hasher.finish().toHex())
        }
    }

    suspend fun activateStaged(packId: String, version: String, stagingPath: String): Outcome<String>
    suspend fun discardStaged(stagingPath: String)
    suspend fun deleteActivated(packId: String, version: String): Outcome<Unit>
    fun activatedPathOrNull(packId: String, version: String): String?

    object Unsupported : OfflinePackStoragePort {
        override suspend fun stageBytes(packId: String, version: String, bytes: ByteArray): Outcome<String> =
            Outcome.Failure(KiraError.Policy("Offline pack storage is not configured"))

        override suspend fun activateStaged(packId: String, version: String, stagingPath: String): Outcome<String> =
            Outcome.Failure(KiraError.Policy("Offline pack storage is not configured"))

        override suspend fun discardStaged(stagingPath: String) = Unit

        override suspend fun deleteActivated(packId: String, version: String): Outcome<Unit> = Outcome.Success(Unit)

        override fun activatedPathOrNull(packId: String, version: String): String? = null
    }
}

/**
 * Transient on-device inference runtime lifecycle hook (e.g. ONNX Runtime / CoreML / NNAPI).
 *
 * Packs are loaded lazily ONLY while an offline VAD/STT/embedding call runs and unloaded cleanly
 * afterwards or under memory pressure so mobile RAM stays lean.
 */
interface OfflineInferencePort {
    val supported: Boolean
    val loadedPackIds: Set<String>

    suspend fun loadPack(descriptor: OfflinePackDescriptor, localPath: String): Outcome<Unit>
    suspend fun unloadPack(packId: String): Outcome<Unit>
    suspend fun unloadAll(): Outcome<Unit>

    suspend fun runVad(packId: String, pcm16: ByteArray, sampleRateHz: Int): Outcome<Float>
    suspend fun transcribe(packId: String, pcm16: ByteArray, sampleRateHz: Int, languageHint: String? = null): Outcome<String>
    suspend fun embed(packId: String, texts: List<String>, dimensions: Int = 512): Outcome<List<FloatArray>>

    object Unsupported : OfflineInferencePort {
        override val supported: Boolean = false
        override val loadedPackIds: Set<String> = emptySet()

        override suspend fun loadPack(descriptor: OfflinePackDescriptor, localPath: String): Outcome<Unit> =
            Outcome.Failure(KiraError.Policy("Offline inference runtime not available on this build"))

        override suspend fun unloadPack(packId: String): Outcome<Unit> = Outcome.Success(Unit)
        override suspend fun unloadAll(): Outcome<Unit> = Outcome.Success(Unit)

        override suspend fun runVad(packId: String, pcm16: ByteArray, sampleRateHz: Int): Outcome<Float> =
            Outcome.Failure(KiraError.Policy("Offline VAD runtime not available"))

        override suspend fun transcribe(packId: String, pcm16: ByteArray, sampleRateHz: Int, languageHint: String?): Outcome<String> =
            Outcome.Failure(KiraError.Policy("Offline STT runtime not available"))

        override suspend fun embed(packId: String, texts: List<String>, dimensions: Int): Outcome<List<FloatArray>> =
            Outcome.Failure(KiraError.Policy("Offline embeddings runtime not available"))
    }
}

/** Download transport for offline packs; defaults to [EgressBroker] under [EgressPurpose.KIRA_DOMAIN]. */
fun interface OfflinePackDownloader {
    suspend fun download(url: String): Outcome<ByteArray>

    /** Streams downloaded chunks directly into [onChunk] with bounded memory; defaults to [download]. */
    suspend fun downloadStreaming(
        url: String,
        maxBytes: Long = MAX_OFFLINE_PACK_BYTES,
        onChunk: suspend (chunk: ByteArray, length: Int) -> Unit,
    ): Outcome<Long> = when (val res = download(url)) {
        is Outcome.Failure -> res
        is Outcome.Success -> {
            if (res.value.size.toLong() > maxBytes) {
                Outcome.Failure(KiraError.Policy("offline pack exceeds maximum allowed size"))
            } else {
                onChunk(res.value, res.value.size)
                Outcome.Success(res.value.size.toLong())
            }
        }
    }

    companion object {
        const val MAX_OFFLINE_PACK_BYTES: Long = 260L * 1024L * 1024L
    }
}

class EgressOfflinePackDownloader(
    private val egress: EgressBroker,
) : OfflinePackDownloader {
    override suspend fun download(url: String): Outcome<ByteArray> {
        val chunks = ArrayList<ByteArray>()
        var total = 0
        return when (val streamed = downloadStreaming(url) { buf, len ->
            chunks.add(buf.copyOf(len))
            total += len
        }) {
            is Outcome.Failure -> streamed
            is Outcome.Success -> {
                val out = ByteArray(total)
                var pos = 0
                for (c in chunks) {
                    c.copyInto(out, destinationOffset = pos)
                    pos += c.size
                }
                Outcome.Success(out)
            }
        }
    }

    override suspend fun downloadStreaming(
        url: String,
        maxBytes: Long,
        onChunk: suspend (chunk: ByteArray, length: Int) -> Unit,
    ): Outcome<Long> {
        val origin = Origin.parse(url)
            ?: return Outcome.Failure(KiraError.InvalidRequest("invalid offline pack download URL"))
        return try {
            val client = egress.client(EgressPurpose.KIRA_DOMAIN, origin)
            client.prepareGet(url).execute { resp ->
                if (!resp.status.isSuccess()) {
                    return@execute Outcome.Failure(KiraError.Network("offline pack download failed: HTTP ${resp.status.value}"))
                }
                val channel = resp.bodyAsChannel()
                val buf = ByteArray(64 * 1024)
                var total = 0L
                while (true) {
                    val n = channel.readAvailable(buf, 0, buf.size)
                    if (n <= 0) break
                    total += n
                    if (total > maxBytes) {
                        return@execute Outcome.Failure(KiraError.Policy("offline pack download exceeded ${maxBytes / (1024 * 1024)} MiB cap"))
                    }
                    onChunk(buf, n)
                }
                Outcome.Success(total)
            }
        } catch (e: CancellationException) {
            throw e
        } catch (t: Throwable) {
            Outcome.Failure(KiraError.Network("offline pack download failed: ${t.message}"))
        }
    }
}

/**
 * Registry, SHA-256-verified downloader, and transient load/unload coordinator for optional offline packs.
 *
 * Device-local installation & toggle state is stored in `store.settings` under `local.offline_pack.<id>.*`
 * (automatically excluded from multi-device E2EE sync and backups).
 */
class OfflinePackManager(
    private val store: KiraStore,
    private val storage: OfflinePackStoragePort,
    private val downloader: OfflinePackDownloader,
    private val inference: OfflineInferencePort = OfflineInferencePort.Unsupported,
    private val catalog: List<OfflinePackDescriptor> = OfflinePackCatalog.defaultPacks,
    private val clock: KiraClock = KiraClock.System,
) {
    private val lock = SimpleLock()
    private val transientStates = mutableMapOf<String, Pair<OfflinePackState, String?>>()

    fun listStatuses(): List<OfflinePackStatus> = catalog.map { descriptor -> statusOf(descriptor) }

    fun statusOf(packId: String): OfflinePackStatus? =
        OfflinePackCatalog.byId(packId, catalog)?.let(::statusOf)

    private fun statusOf(descriptor: OfflinePackDescriptor): OfflinePackStatus {
        val transient = lock.withLock { transientStates[descriptor.id] }
        val installedPath = storage.activatedPathOrNull(descriptor.id, descriptor.version)
        val storedSha = store.settings.get(shaKey(descriptor.id))
        val enabled = store.settings.get(enabledKey(descriptor.id))?.toBooleanStrictOrNull() ?: false
        val loaded = descriptor.id in inference.loadedPackIds
        val state = when {
            transient != null -> transient.first
            installedPath != null && storedSha == descriptor.sha256 -> {
                if (enabled) OfflinePackState.ACTIVE else OfflinePackState.INSTALLED
            }
            else -> OfflinePackState.NOT_INSTALLED
        }
        return OfflinePackStatus(
            descriptor = descriptor,
            state = state,
            enabled = enabled && installedPath != null && storedSha == descriptor.sha256,
            installedPath = installedPath,
            verifiedSha256 = storedSha,
            loadedInMemory = loaded,
            errorMessage = transient?.second,
        )
    }

    /**
     * Downloads [packId], computes SHA-256 over the staged payload, and activates ONLY when the digest
     * matches [OfflinePackDescriptor.sha256] exactly. Corrupted or tampered downloads are discarded immediately.
     */
    suspend fun downloadAndVerify(packId: String, autoEnable: Boolean = true): Outcome<OfflinePackStatus> {
        val descriptor = OfflinePackCatalog.byId(packId, catalog)
            ?: return Outcome.Failure(KiraError.InvalidRequest("unknown offline pack: $packId"))
        if (descriptor.requiresGplComponents) {
            return Outcome.Failure(KiraError.Policy("GPL offline packs are not permitted"))
        }
        if (!descriptor.published) {
            val msg = "Offline pack ${descriptor.displayName} is coming soon (signed release catalog not yet published)"
            setTransient(packId, OfflinePackState.FAILED, msg)
            return Outcome.Failure(KiraError.Policy(msg))
        }

        setTransient(packId, OfflinePackState.DOWNLOADING, null)
        val (stagingPath, actualSha) = when (
            val staged = storage.stageStream(descriptor.id, descriptor.version) { onChunk ->
                downloader.downloadStreaming(descriptor.downloadUrl, onChunk = onChunk)
            }
        ) {
            is Outcome.Failure -> {
                setTransient(packId, OfflinePackState.FAILED, staged.error.detail ?: "download failed")
                return staged
            }
            is Outcome.Success -> staged.value
        }

        setTransient(packId, OfflinePackState.VERIFYING, null)
        if (!actualSha.equals(descriptor.sha256, ignoreCase = true)) {
            storage.discardStaged(stagingPath)
            val msg = "SHA-256 verification failed for ${descriptor.id}: expected ${descriptor.sha256.take(12)}, got ${actualSha.take(12)}"
            setTransient(packId, OfflinePackState.FAILED, msg)
            return Outcome.Failure(KiraError.Policy(msg))
        }

        return when (val activated = storage.activateStaged(descriptor.id, descriptor.version, stagingPath)) {
            is Outcome.Failure -> {
                storage.discardStaged(stagingPath)
                setTransient(packId, OfflinePackState.FAILED, activated.error.detail ?: "activation failed")
                activated
            }
            is Outcome.Success -> {
                store.settings.put(shaKey(descriptor.id), actualSha.lowercase())
                store.settings.put(installedAtKey(descriptor.id), clock.nowMillis().toString())
                store.settings.put(enabledKey(descriptor.id), autoEnable.toString())
                clearTransient(packId)
                Outcome.Success(statusOf(descriptor))
            }
        }
    }

    /** Enables or disables an already verified & installed pack, unloading it from RAM when disabled. */
    suspend fun setEnabled(packId: String, enabled: Boolean): Outcome<OfflinePackStatus> {
        val descriptor = OfflinePackCatalog.byId(packId, catalog)
            ?: return Outcome.Failure(KiraError.InvalidRequest("unknown offline pack: $packId"))
        val current = statusOf(descriptor)
        if (enabled && (current.installedPath == null || current.verifiedSha256 != descriptor.sha256)) {
            return Outcome.Failure(KiraError.Policy("pack $packId must be downloaded and SHA-256 verified before enabling"))
        }
        store.settings.put(enabledKey(descriptor.id), enabled.toString())
        if (!enabled) {
            inference.unloadPack(packId)
        }
        clearTransient(packId)
        return Outcome.Success(statusOf(descriptor))
    }

    /** Unloads from RAM and deletes all local files and settings for [packId]. */
    suspend fun removePack(packId: String): Outcome<OfflinePackStatus> {
        val descriptor = OfflinePackCatalog.byId(packId, catalog)
            ?: return Outcome.Failure(KiraError.InvalidRequest("unknown offline pack: $packId"))
        inference.unloadPack(packId)
        val deleted = storage.deleteActivated(descriptor.id, descriptor.version)
        if (deleted is Outcome.Failure) return deleted
        store.settings.delete(shaKey(descriptor.id))
        store.settings.delete(enabledKey(descriptor.id))
        store.settings.delete(installedAtKey(descriptor.id))
        clearTransient(packId)
        return Outcome.Success(statusOf(descriptor))
    }

    /**
     * Transient load/unload lifecycle helper: loads [packId] into [OfflineInferencePort], runs [block],
     * and unloads [packId] in `finally` when [unloadAfterUse] is true so mobile RAM is reclaimed immediately.
     */
    suspend fun <T> withLoadedPack(
        packId: String,
        unloadAfterUse: Boolean = true,
        block: suspend (OfflineInferencePort) -> Outcome<T>,
    ): Outcome<T> {
        val descriptor = OfflinePackCatalog.byId(packId, catalog)
            ?: return Outcome.Failure(KiraError.InvalidRequest("unknown offline pack: $packId"))
        val status = statusOf(descriptor)
        if (!status.enabled || status.installedPath == null || status.verifiedSha256 != descriptor.sha256) {
            return Outcome.Failure(KiraError.Policy("offline pack $packId is not verified and enabled"))
        }
        if (!inference.supported) {
            return Outcome.Failure(KiraError.Policy("offline inference runtime is unavailable"))
        }
        val alreadyLoaded = packId in inference.loadedPackIds
        if (!alreadyLoaded) {
            val loaded = inference.loadPack(descriptor, status.installedPath)
            if (loaded is Outcome.Failure) return loaded
        }
        return try {
            block(inference)
        } finally {
            if (unloadAfterUse) {
                inference.unloadPack(packId)
            }
        }
    }

    suspend fun unloadAllPacks(): Outcome<Unit> = inference.unloadAll()

    private fun setTransient(packId: String, state: OfflinePackState, error: String?) = lock.withLock {
        transientStates[packId] = state to error
    }

    private fun clearTransient(packId: String) = lock.withLock {
        transientStates.remove(packId)
    }

    companion object {
        private const val PREFIX = "local.offline_pack"
        fun enabledKey(packId: String): String = "$PREFIX.$packId.enabled"
        fun shaKey(packId: String): String = "$PREFIX.$packId.sha256"
        fun installedAtKey(packId: String): String = "$PREFIX.$packId.installed_at"
    }
}

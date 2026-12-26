package dev.kira.domain.providers

import dev.kira.core.common.KiraClock
import dev.kira.security.crypto.Ed25519
import dev.kira.security.crypto.Sha256.toHex
import dev.kira.core.model.KiraError
import dev.kira.core.model.Outcome
import dev.kira.security.net.EgressBroker
import dev.kira.security.net.EgressPurpose
import dev.kira.security.net.Origin
import dev.kira.core.net.toKiraError
import io.ktor.client.request.prepareGet
import io.ktor.client.statement.bodyAsChannel
import io.ktor.utils.io.readAvailable
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.io.Buffer
import kotlinx.io.readByteArray
import kotlinx.serialization.json.Json
import kotlin.coroutines.cancellation.CancellationException

enum class CatalogSource { BUNDLED, FETCHED }

data class CatalogState(
    val catalog: ModelCatalog,
    val source: CatalogSource,
    val isPriceStale: Boolean,
)

/**
 * Signed model catalog manager (T-R1-PROV-01, architecture §7.3, ADR-006).
 *
 * Always starts from [BundledCatalog.default]. Remote updates are fetched through [EgressBroker] under
 * [EgressPurpose.KIRA_DOMAIN] and accepted only when [pinnedPublicKey] is configured (never a published
 * RFC 8032 test vector) and the detached Ed25519 signature verifies. When [pinnedPublicKey] is null,
 * remote verification fails closed and the bundled catalog stays active.
 */
/** Optional persistence hook so verified remote catalogs survive app restarts (Issue #31). */
interface CatalogPersistence {
    fun load(): Pair<ByteArray, ByteArray>?
    fun save(payloadBytes: ByteArray, signatureBytes: ByteArray)
}

/** Read-only model pricing and capability lookup for cross-domain consumers. */
interface ModelCatalogLookup {
    val current: ModelCatalog

    fun isPriceStale(nowMillis: Long): Boolean

    fun lookup(dialect: Dialect, modelId: String): CatalogModel?
}

class CatalogService(
    private val pinnedPublicKey: ByteArray?,
    private val clock: KiraClock = KiraClock.System,
    bundled: ModelCatalog = BundledCatalog.default,
    private val persistence: CatalogPersistence? = null,
) : ModelCatalogLookup {
    init {
        if (pinnedPublicKey != null) {
            require(pinnedPublicKey.size == Ed25519.PUBLIC_KEY_BYTES) {
                "catalog pinned public key must be ${Ed25519.PUBLIC_KEY_BYTES} bytes"
            }
            require(!isForbiddenTestVectorKey(pinnedPublicKey)) {
                "RFC 8032 test-vector public key is forbidden for catalog verification"
            }
        }
    }

    private val json = Json { ignoreUnknownKeys = true }
    private val _state = MutableStateFlow(makeState(bundled, CatalogSource.BUNDLED))
    val state: StateFlow<CatalogState> = _state.asStateFlow()

    override val current: ModelCatalog get() = _state.value.catalog

    /** True when the active catalog's prices are older than 45 days at the current clock time (architecture §7.3). */
    fun isPriceStale(): Boolean = isPriceStale(clock.nowMillis())

    /** True when the active catalog's prices are older than 45 days (architecture §7.3). */
    override fun isPriceStale(nowMillis: Long): Boolean =
        nowMillis - _state.value.catalog.generatedAtEpochMillis > ModelCatalog.STALE_AFTER_MILLIS

    /** Looks up a model entry by [dialect] and [modelId]. */
    override fun lookup(dialect: Dialect, modelId: String): CatalogModel? =
        _state.value.catalog.models.firstOrNull { it.dialect == dialect.wire && it.id == modelId }

    /**
     * Verifies [signature] (either raw 64 bytes or 128-char hex UTF-8) over exact [payloadBytes] using
     * [pinnedPublicKey]. On success, parses and activates the catalog. On failure, keeps the active catalog.
     */
    suspend fun verifyAndLoad(payloadBytes: ByteArray, signature: ByteArray): Outcome<ModelCatalog> {
        val key = pinnedPublicKey
            ?: return Outcome.Failure(KiraError.Policy("catalog verification key is not configured"))
        if (isForbiddenTestVectorKey(key)) {
            return Outcome.Failure(KiraError.Policy("catalog verification key is a forbidden test vector"))
        }
        val rawSig = decodeSignature(signature)
            ?: return Outcome.Failure(KiraError.Policy("malformed catalog signature"))
        val valid = Ed25519.verify(rawSig, payloadBytes, key)
        if (!valid) {
            return Outcome.Failure(KiraError.Policy("catalog Ed25519 signature verification failed"))
        }
        val parsed = try {
            json.decodeFromString<ModelCatalog>(payloadBytes.decodeToString())
        } catch (e: Exception) {
            return Outcome.Failure(KiraError.InvalidRequest("invalid catalog JSON: ${e::class.simpleName}"))
        }
        if (parsed.schemaVersion != ModelCatalog.CURRENT_SCHEMA_VERSION) {
            return Outcome.Failure(KiraError.InvalidRequest("unsupported catalog schemaVersion ${parsed.schemaVersion}"))
        }
        if (parsed.models.isEmpty()) {
            return Outcome.Failure(KiraError.InvalidRequest("catalog contains no models"))
        }
        val active = _state.value.catalog
        if (parsed.generatedAtEpochMillis < active.generatedAtEpochMillis) {
            return Outcome.Failure(
                KiraError.Policy("catalog rollback rejected: candidate timestamp ${parsed.generatedAtEpochMillis} < active ${active.generatedAtEpochMillis}"),
            )
        }
        _state.value = makeState(parsed, CatalogSource.FETCHED)
        runCatching { persistence?.save(payloadBytes, rawSig) }
        return Outcome.Success(parsed)
    }

    /** Verifies and loads any previously persisted remote catalog on startup (Issue #31). */
    suspend fun restorePersisted(): Outcome<ModelCatalog>? {
        val saved = persistence?.load() ?: return null
        return verifyAndLoad(saved.first, saved.second)
    }

    /**
     * Fetches `catalog.json` and its detached signature from the static Kira domain through [broker].
     * Falls back silently (returning the error as [Outcome.Failure]) while keeping the active catalog.
     */
    suspend fun refresh(
        broker: EgressBroker,
        catalogUrl: String,
        signatureUrl: String = "$catalogUrl.sig",
    ): Outcome<ModelCatalog> {
        val catalogOrigin = Origin.parse(catalogUrl)
            ?: return Outcome.Failure(KiraError.InvalidRequest("invalid catalog URL"))
        val sigOrigin = Origin.parse(signatureUrl)
            ?: return Outcome.Failure(KiraError.InvalidRequest("invalid signature URL"))
        if (catalogOrigin != sigOrigin) {
            return Outcome.Failure(KiraError.Policy("catalog and signature must share one origin"))
        }
        val client = broker.client(EgressPurpose.KIRA_DOMAIN, catalogOrigin)
        val payload = fetchBounded(client, catalogUrl, MAX_CATALOG_BYTES)
        val payloadBytes = when (payload) {
            is Outcome.Failure -> return payload
            is Outcome.Success -> payload.value
        }
        val sig = fetchBounded(client, signatureUrl, MAX_SIG_BYTES)
        val sigBytes = when (sig) {
            is Outcome.Failure -> return sig
            is Outcome.Success -> sig.value
        }
        return verifyAndLoad(payloadBytes, sigBytes)
    }

    private suspend fun fetchBounded(
        client: io.ktor.client.HttpClient,
        url: String,
        maxBytes: Long,
    ): Outcome<ByteArray> = try {
        client.prepareGet(url).execute { response ->
            val status = response.status.value
            if (status !in 200..299) {
                return@execute Outcome.Failure(KiraError.ProviderUnavailable("catalog fetch HTTP $status"))
            }
            val channel = response.bodyAsChannel()
            val buf = ByteArray(8 * 1024)
            val out = Buffer()
            while (true) {
                val n = channel.readAvailable(buf, 0, buf.size)
                if (n == -1) break
                if (out.size + n > maxBytes) {
                    return@execute Outcome.Failure(KiraError.Policy("catalog response exceeded limit"))
                }
                out.write(buf, 0, n)
            }
            Outcome.Success(out.readByteArray())
        }
    } catch (e: CancellationException) {
        throw e
    } catch (t: Throwable) {
        Outcome.Failure(t.toKiraError())
    }

    private fun makeState(catalog: ModelCatalog, source: CatalogSource): CatalogState = CatalogState(
        catalog = catalog,
        source = source,
        isPriceStale = clock.nowMillis() - catalog.generatedAtEpochMillis > ModelCatalog.STALE_AFTER_MILLIS,
    )

    companion object {
        private const val MAX_CATALOG_BYTES: Long = 2L * 1024 * 1024
        private const val MAX_SIG_BYTES: Long = 512L

        /** Published RFC 8032 §7.1 Ed25519 test vector public keys whose private seeds are public. */
        private val FORBIDDEN_TEST_VECTOR_PUBLIC_KEYS: Set<String> = setOf(
            "d75a980182b10ab7d54bfed3c964073a0ee172f3daa62325af021a68f707511a",
            "3d4017c3e843895a92b70aa74d1b7ebc9c982ccf2ec4968cc0cd55f12af4660c",
            "fc51cd8e6218a1a38da47ed00230f0580816ed13ba3303ac5deb911548908025",
            "278117fc144c72340f67d0f2316e8386ceffbf2b2428c9c51fef7c597f1d426e",
            "ec172b93ad5e563bf4932c70e1245034c35467ef2efd4d64ebf819683467e2bf",
        )

        fun isForbiddenTestVectorKey(publicKey: ByteArray): Boolean =
            publicKey.toHex().lowercase() in FORBIDDEN_TEST_VECTOR_PUBLIC_KEYS

        internal fun decodeSignature(input: ByteArray): ByteArray? {
            if (input.size == Ed25519.SIGNATURE_BYTES) return input
            val trimmed = input.decodeToString().trim()
            if (trimmed.length == Ed25519.SIGNATURE_BYTES * 2) {
                return hexToBytes(trimmed)
            }
            return null
        }

        internal fun hexToBytes(hex: String): ByteArray? {
            if (hex.length % 2 != 0) return null
            val out = ByteArray(hex.length / 2)
            for (i in out.indices) {
                val hi = hex[i * 2].digitToIntOrNull(16) ?: return null
                val lo = hex[i * 2 + 1].digitToIntOrNull(16) ?: return null
                out[i] = ((hi shl 4) or lo).toByte()
            }
            return out
        }
    }
}

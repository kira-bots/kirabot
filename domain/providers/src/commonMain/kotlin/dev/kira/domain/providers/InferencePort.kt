package dev.kira.domain.providers

import dev.kira.core.model.KiraError
import dev.kira.core.model.Outcome
import dev.kira.security.secrets.SecretStore
import dev.kira.security.secrets.SecretStoreException
import kotlinx.coroutines.flow.Flow
import kotlin.coroutines.cancellation.CancellationException

/**
 * Provider-neutral inference SPI (T-R1-PROV-01, architecture §7.1 & §15).
 * Each dialect adapter (`providers/openai`, `providers/anthropic`, `providers/gemini`,
 * `providers/openai-compatible`, and in R4 `LocalEngine`) implements this contract.
 */
interface InferencePort {
    val dialect: Dialect

    /** Provider-specific decision profile used by the orchestrator (T1 planning, query rewrite, extraction). */
    val decisionProfile: DecisionProfile get() = DecisionProfiles.defaultFor(dialect)

    suspend fun listModels(account: ProviderAccount): Outcome<List<RemoteModel>>

    /** Cold stream; cancelling collection closes the underlying HTTP stream immediately. */
    fun stream(request: InferenceRequest): Flow<InferenceEvent>

    suspend fun embed(request: EmbedRequest): Outcome<EmbedResult>

    /** Single-pass dedicated Decisions API (`gemini-decision-2`, `jev-1.16`, etc.); unsupported dialects return failure. */
    suspend fun decide(request: DecisionRequest): Outcome<DecisionResult> =
        Outcome.Failure(KiraError.InvalidRequest("decisions api is not supported for ${dialect.wire}"))
}

/** Resolves the registered [InferencePort] for a [Dialect]. */
interface DialectPortResolver {
    fun port(dialect: Dialect): InferencePort?

    fun requirePort(dialect: Dialect): Outcome<InferencePort>

    val registeredDialects: Set<Dialect>
}

/** Plugs dialect adapters in through Koin and resolves the matching [InferencePort]. */
class DialectRegistry(ports: Collection<InferencePort>) : DialectPortResolver {
    private val byDialect: Map<Dialect, InferencePort> = ports.associateBy { it.dialect }

    init {
        require(byDialect.size == ports.size) { "duplicate InferencePort for a dialect" }
    }

    override fun port(dialect: Dialect): InferencePort? = byDialect[dialect]

    override fun requirePort(dialect: Dialect): Outcome<InferencePort> =
        byDialect[dialect]?.let { Outcome.Success(it) }
            ?: Outcome.Failure(KiraError.InvalidRequest("no adapter registered for ${dialect.wire}"))

    override val registeredDialects: Set<Dialect> get() = byDialect.keys
}

/**
 * Reads an account's credential from [SecretStore] on demand for a single request and zeroes the raw byte buffer
 * immediately after decoding (architecture §13: keys are never held in the database or cached in plaintext).
 */
class CredentialResolver(internal val secrets: SecretStore) {
    /**
     * Resolves the bearer/API key for [account], returning `Outcome.Success(null)` for [AuthKind.LOCAL_NONE]
     * accounts that require no key.
     */
    suspend fun resolveApiKey(account: ProviderAccount): Outcome<String?> {
        val ref = account.secretRef
        if (ref == null) {
            return if (account.authKind == AuthKind.LOCAL_NONE) {
                Outcome.Success(null)
            } else {
                Outcome.Failure(KiraError.Auth("missing secret reference for account ${account.id}"))
            }
        }
        return try {
            val raw = secrets.get(ref)
                ?: return Outcome.Failure(KiraError.Auth("credential missing in keystore for ${account.id}"))
            try {
                val decoded = raw.decodeToString().trim()
                if (decoded.isEmpty()) {
                    Outcome.Failure(KiraError.Auth("credential is empty for ${account.id}"))
                } else {
                    Outcome.Success(decoded)
                }
            } finally {
                raw.fill(0)
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: SecretStoreException) {
            Outcome.Failure(KiraError.Auth("keystore error (${e.kind}) for ${account.id}"))
        }
    }
}

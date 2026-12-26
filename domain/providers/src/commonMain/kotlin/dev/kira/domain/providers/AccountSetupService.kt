package dev.kira.domain.providers

import dev.kira.core.common.KiraClock
import dev.kira.core.common.SecureRandomSource
import dev.kira.security.crypto.Sha256
import dev.kira.core.model.KiraError
import dev.kira.core.model.Outcome
import dev.kira.core.model.ProviderAccountId
import dev.kira.security.net.AllowedDestination
import dev.kira.security.net.DestinationPolicy
import dev.kira.security.net.EgressBroker
import dev.kira.security.net.EgressPurpose
import dev.kira.security.net.Origin
import dev.kira.core.net.toKiraError
import io.ktor.client.request.post
import io.ktor.client.request.setBody
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.contentType
import io.ktor.http.encodeURLParameter
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import kotlin.coroutines.cancellation.CancellationException
import kotlin.random.Random

/** In-memory PKCE S256 session. Never persisted to disk (T-R1-PROV-06 security requirement). */
data class PkceSession(
    val verifier: String,
    val challenge: String,
    val state: String,
    val callbackUrl: String,
) {
    val authUrl: String
        get() = "https://openrouter.ai/auth" +
            "?callback_url=${callbackUrl.encodeURLParameter()}" +
            "&code_challenge=${challenge.encodeURLParameter()}" +
            "&code_challenge_method=S256" +
            "&state=${state.encodeURLParameter()}"
}

/**
 * OpenRouter official PKCE S256 sign-in client (T-R1-PROV-06, architecture §7.2, ADR-019).
 * Also provides reusable PKCE S256 verifier/challenge helpers shared with MCP OAuth (T-R1-MCP-01).
 */
object OpenRouterAuth {
    private const val URL_SAFE_ALPHABET = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789-_"
    const val DEFAULT_EXCHANGE_URL: String = "https://openrouter.ai/api/v1/auth/keys"

    private val json = Json { ignoreUnknownKeys = true }

    fun createPkceSession(callbackUrl: String, random: Random = SecureRandomSource.random): PkceSession {
        val verifier = randomUrlSafe(64, random)
        val challenge = base64UrlNoPad(Sha256.digest(verifier.encodeToByteArray()))
        val state = randomUrlSafe(32, random)
        return PkceSession(verifier = verifier, challenge = challenge, state = state, callbackUrl = callbackUrl)
    }

    /** Exchanges the authorization [code] and strictly verifies [returnedState] against [session]. */
    suspend fun exchangeCode(
        broker: EgressBroker,
        session: PkceSession,
        code: String,
        returnedState: String?,
        exchangeUrl: String = DEFAULT_EXCHANGE_URL,
    ): Outcome<String> {
        if (returnedState.isNullOrBlank() || returnedState != session.state) {
            return Outcome.Failure(KiraError.Auth("OAuth state missing or mismatch"))
        }
        if (code.isBlank()) {
            return Outcome.Failure(KiraError.Auth("missing OAuth authorization code"))
        }
        val origin = Origin.parse(exchangeUrl)
            ?: return Outcome.Failure(KiraError.InvalidRequest("invalid OpenRouter exchange URL"))
        val client = broker.client(EgressPurpose.OAUTH, origin)
        val body = buildJsonObject {
            put("code", code.trim())
            put("code_verifier", session.verifier)
            put("code_challenge_method", "S256")
        }
        return try {
            val response = client.post(exchangeUrl) {
                contentType(ContentType.Application.Json)
                setBody(body.toString())
            }
            val text = response.bodyAsText()
            if (response.status.value !in 200..299) {
                return Outcome.Failure(ProviderHttp.mapHttpError(response.status.value, text, response.headers))
            }
            val key = json.parseToJsonElement(text).jsonObject["key"]?.jsonPrimitive?.contentOrNull
                ?: return Outcome.Failure(KiraError.Auth("OpenRouter response missing API key"))
            if (key.isBlank()) Outcome.Failure(KiraError.Auth("OpenRouter returned empty key"))
            else Outcome.Success(key)
        } catch (e: CancellationException) {
            throw e
        } catch (t: Throwable) {
            Outcome.Failure(t.toKiraError())
        }
    }

    fun randomUrlSafe(length: Int, random: Random = SecureRandomSource.random): String =
        CharArray(length) { URL_SAFE_ALPHABET[random.nextInt(URL_SAFE_ALPHABET.length)] }.concatToString()

    fun base64UrlNoPad(bytes: ByteArray): String {
        val out = StringBuilder((bytes.size * 4 + 2) / 3)
        var i = 0
        while (i < bytes.size) {
            val b0 = bytes[i].toInt() and 0xFF
            val has1 = i + 1 < bytes.size
            val has2 = i + 2 < bytes.size
            val b1 = if (has1) bytes[i + 1].toInt() and 0xFF else 0
            val b2 = if (has2) bytes[i + 2].toInt() and 0xFF else 0
            out.append(URL_SAFE_ALPHABET[(b0 shr 2) and 0x3F])
            out.append(URL_SAFE_ALPHABET[((b0 and 0x03) shl 4) or ((b1 shr 4) and 0x0F)])
            if (has1) out.append(URL_SAFE_ALPHABET[((b1 and 0x0F) shl 2) or ((b2 shr 6) and 0x03)])
            if (has2) out.append(URL_SAFE_ALPHABET[b2 and 0x3F])
            i += 3
        }
        return out.toString()
    }
}

/**
 * Conditional Sign in with ChatGPT slot (T-R1-PROV-06, ADR-019).
 * Stays disabled by default until OpenAI approves Kira's OAuth registration.
 */
class SiwcAuth(val enabled: Boolean = false) {
    fun begin(): Outcome<Nothing> = Outcome.Failure(
        KiraError.Policy(
            if (enabled) "SIWC interactive flow requires platform browser session"
            else "Sign in with ChatGPT is disabled pending OpenAI client approval (ADR-019)",
        ),
    )
}

/** Explicit provider authentication policy notice shown in account setup (T-R1-PROV-06, AT-PROV-04). */
object ProviderAuthPolicy {
    const val POLICY_VERIFIED_DATE: String = "2026-11-28"
    const val UNSUPPORTED_SUBSCRIPTIONS_NOTICE: String =
        "Consumer subscriptions (ChatGPT Plus/Pro, Claude Pro/Max, Gemini Advanced) cannot be bridged directly " +
            "under provider terms. Connect with your own API key, OpenRouter PKCE sign-in, or a local OpenAI-compatible server."
}

data class ValidatedAccountResult(
    val account: ProviderAccount,
    val discoveredModels: List<RemoteModel>,
)

/**
 * Validates credentials via `listModels` before committing an account so abandoned or failed setups
 * leave no half-created accounts or orphaned keystore entries (T-R1-PROV-06, AT-PROV-01/02/04).
 */
class AccountSetupService(
    private val accounts: AccountRepository,
    private val policy: DestinationPolicy,
    private val dialects: DialectRegistry,
    private val clock: KiraClock = KiraClock.System,
) {
    suspend fun addAndValidate(
        label: String,
        dialect: Dialect,
        authKind: AuthKind,
        baseUrl: String,
        apiKey: String? = null,
        allowCleartext: Boolean = false,
        extraHeaders: Map<String, String> = emptyMap(),
        extraAllowedDestinations: Collection<AllowedDestination> = emptyList(),
    ): Outcome<ValidatedAccountResult> {
        val port = when (val p = dialects.requirePort(dialect)) {
            is Outcome.Failure -> return p
            is Outcome.Success -> p.value
        }
        val created = when (
            val c = accounts.addAccount(
                label = label,
                dialect = dialect,
                authKind = authKind,
                baseUrl = baseUrl,
                apiKey = apiKey,
                allowCleartext = allowCleartext,
                extraHeaders = extraHeaders,
            )
        ) {
            is Outcome.Failure -> return c
            is Outcome.Success -> c.value
        }
        syncProviderDestinations(policy, accounts, extraAllowedDestinations)
        val modelsOutcome = port.listModels(created)
        return when (modelsOutcome) {
            is Outcome.Failure -> {
                // Roll back so failed validation never leaves a half-account or orphaned secret.
                accounts.removeAccount(created.id)
                syncProviderDestinations(policy, accounts, extraAllowedDestinations)
                modelsOutcome
            }
            is Outcome.Success -> {
                val now = clock.nowMillis()
                accounts.markValidated(created.id, now)
                val validated = accounts.getCached(created.id) ?: created.copy(validatedAt = now)
                Outcome.Success(ValidatedAccountResult(validated, modelsOutcome.value))
            }
        }
    }

    /**
     * Validates that [modelId] is available on [accountId] via `listModels` before saving a route (Issue #34).
     * Returns an actionable `model_not_found` error when the account's key does not have access to [modelId].
     */
    suspend fun validateRouteModel(
        accountId: ProviderAccountId,
        modelId: String,
    ): Outcome<RemoteModel> {
        val account = accounts.getCached(accountId)
            ?: return Outcome.Failure(KiraError.InvalidRequest("unknown provider account $accountId"))
        val port = when (val p = dialects.requirePort(account.dialect)) {
            is Outcome.Failure -> return p
            is Outcome.Success -> p.value
        }
        val models = when (val m = port.listModels(account)) {
            is Outcome.Failure -> return m
            is Outcome.Success -> m.value
        }
        val match = models.firstOrNull { it.id == modelId }
            ?: return Outcome.Failure(
                KiraError.InvalidRequest("model_not_found: model '$modelId' is not available for this account"),
            )
        return Outcome.Success(match)
    }

    suspend fun remove(
        id: ProviderAccountId,
        extraAllowedDestinations: Collection<AllowedDestination> = emptyList(),
    ): Outcome<Boolean> {
        val res = accounts.removeAccount(id)
        syncProviderDestinations(policy, accounts, extraAllowedDestinations)
        return res
    }
}

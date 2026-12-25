package dev.kira.domain.orchestrator

import dev.kira.core.common.KiraClock
import dev.kira.core.common.SimpleLock
import dev.kira.core.database.KiraStore
import dev.kira.core.model.KiraError
import dev.kira.core.model.Outcome
import dev.kira.core.secrets.SecretRef
import dev.kira.core.secrets.SecretStore
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

@Serializable
data class BrowserSecretEntry(
    val key: String,
    val domain: String = "",
    val label: String = "",
    val createdAt: Long = 0L,
)

data class PendingBrowserSecretRequest(
    val chatId: String,
    val secretKey: String,
    val domain: String,
    val reason: String,
    val ref: String? = null,
    val snapshotId: String? = null,
)

/**
 * Hardware-backed encrypted credentials vault for the live browser.
 *
 * - Metadata (`key`, optional `domain`, `label`, `createdAt`) is stored in `store.settings` (zero secret values).
 * - Secret values live exclusively inside platform [SecretStore] (iOS Keychain / Android Keystore / Desktop vault)
 *   under `browser/<key>` and are injected directly at the browser execution layer by `browser_fill_secret`,
 *   never entering chat text, LLM context, or logs.
 */
class BrowserSecretsStore(
    private val store: KiraStore,
    private val secrets: SecretStore,
    private val clock: KiraClock = KiraClock.System,
) {
    private val lock = SimpleLock()
    private val json = Json { ignoreUnknownKeys = true }

    private val _pendingRequest = MutableStateFlow<PendingBrowserSecretRequest?>(null)
    val pendingRequest: StateFlow<PendingBrowserSecretRequest?> = _pendingRequest.asStateFlow()

    fun list(): List<BrowserSecretEntry> = lock.withLock { readIndex() }

    suspend fun save(
        rawKey: String,
        secretValue: String,
        domain: String = "",
        label: String = "",
    ): Outcome<BrowserSecretEntry> {
        val key = normalizeKey(rawKey)
        if (key.isEmpty()) {
            return Outcome.Failure(KiraError.InvalidRequest("Secret key must contain letters, digits, _ or -"))
        }
        if (secretValue.isEmpty()) {
            return Outcome.Failure(KiraError.InvalidRequest("Secret value cannot be empty"))
        }
        val cleanDomain = normalizeDomain(domain)
        val entry = BrowserSecretEntry(
            key = key,
            domain = cleanDomain,
            label = label.trim().ifBlank { key },
            createdAt = clock.nowMillis(),
        )
        return try {
            secrets.put(secretRef(key), secretValue.encodeToByteArray())
            lock.withLock {
                val updated = readIndex().filterNot { it.key.equals(key, ignoreCase = true) } + entry
                store.settings.put(INDEX_SETTING_KEY, json.encodeToString(updated))
            }
            Outcome.Success(entry)
        } catch (e: CancellationException) {
            throw e
        } catch (err: Throwable) {
            Outcome.Failure(KiraError.Storage(err.message ?: "Failed to store browser secret"))
        }
    }

    fun getEntry(rawKey: String): BrowserSecretEntry? {
        val key = normalizeKey(rawKey)
        if (key.isEmpty()) return null
        return lock.withLock { readIndex().firstOrNull { it.key.equals(key, ignoreCase = true) } }
    }

    /**
     * Resolves the plaintext secret strictly for native browser injection.
     * If the entry is scoped to a [BrowserSecretEntry.domain], verifies [currentPageDomain] matches that domain
     * or a subdomain so an unrelated page can never receive another site's credential.
     */
    suspend fun resolveForDomain(rawKey: String, currentPageDomain: String): Outcome<String> {
        val key = normalizeKey(rawKey)
        if (key.isEmpty()) {
            return Outcome.Failure(KiraError.InvalidRequest("Invalid secret key"))
        }
        val entry = getEntry(key)
            ?: return Outcome.Failure(KiraError.InvalidRequest("Browser secret '$key' is not saved in the vault"))
        if (entry.domain.isNotBlank() && !domainMatches(currentPageDomain, entry.domain)) {
            return Outcome.Failure(
                KiraError.Policy(
                    "Secret '${entry.key}' is restricted to '${entry.domain}' and cannot be injected on '$currentPageDomain'",
                ),
            )
        }
        return try {
            val bytes = secrets.get(secretRef(entry.key))
                ?: return Outcome.Failure(KiraError.Storage("Secret '${entry.key}' missing from device vault"))
            val decoded = try {
                bytes.decodeToString()
            } finally {
                bytes.fill(0)
            }
            Outcome.Success(decoded)
        } catch (e: CancellationException) {
            throw e
        } catch (err: Throwable) {
            Outcome.Failure(KiraError.Storage(err.message ?: "Failed to read browser secret"))
        }
    }

    suspend fun delete(rawKey: String) {
        val key = normalizeKey(rawKey)
        if (key.isEmpty()) return
        try {
            secrets.delete(secretRef(key))
        } catch (e: CancellationException) {
            throw e
        } catch (_: Throwable) {
            // Proceed to remove index entry even if platform keystore already lacked the key.
        }
        lock.withLock {
            val updated = readIndex().filterNot { it.key.equals(key, ignoreCase = true) }
            store.settings.put(INDEX_SETTING_KEY, json.encodeToString(updated))
        }
    }

    fun requestSecret(request: PendingBrowserSecretRequest) {
        _pendingRequest.value = request
    }

    fun clearPendingRequest(secretKey: String? = null) {
        val cur = _pendingRequest.value ?: return
        if (secretKey == null || cur.secretKey.equals(normalizeKey(secretKey), ignoreCase = true)) {
            _pendingRequest.value = null
        }
    }

    private fun readIndex(): List<BrowserSecretEntry> {
        val raw = store.settings.get(INDEX_SETTING_KEY) ?: return emptyList()
        return runCatching { json.decodeFromString<List<BrowserSecretEntry>>(raw) }.getOrDefault(emptyList())
    }

    companion object {
        const val INDEX_SETTING_KEY: String = "browser.secrets.index"

        fun normalizeKey(raw: String): String =
            raw.trim().lowercase().replace(Regex("[^a-z0-9._-]"), "_").trim('_').take(64)

        fun normalizeDomain(raw: String): String =
            raw.trim()
                .lowercase()
                .removePrefix("https://")
                .removePrefix("http://")
                .substringBefore('/')
                .substringBefore(':')
                .removePrefix("www.")
                .trim('.')

        fun domainMatches(pageDomain: String, allowedDomain: String): Boolean {
            val page = normalizeDomain(pageDomain)
            val allowed = normalizeDomain(allowedDomain)
            if (allowed.isEmpty()) return true
            if (page.isEmpty()) return false
            return page == allowed || page.endsWith(".$allowed")
        }

        private fun secretRef(normalizedKey: String): SecretRef = SecretRef("browser/$normalizedKey")
    }
}

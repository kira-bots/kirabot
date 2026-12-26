package dev.kira.domain.orchestrator

import dev.kira.browser.core.BrowserMetadataStore
import dev.kira.browser.core.BrowserSecretVault
import dev.kira.core.common.KiraClock
import dev.kira.core.database.KiraStore
import dev.kira.core.model.Outcome
import dev.kira.security.secrets.SecretRef
import dev.kira.security.secrets.SecretStore
import kotlinx.coroutines.flow.StateFlow

typealias BrowserSecretEntry = dev.kira.browser.core.BrowserSecretEntry
typealias PendingBrowserSecretRequest = dev.kira.browser.core.PendingBrowserSecretRequest

/**
 * Kira's adapter over `kira-browser-kit`'s [dev.kira.browser.core.BrowserSecretsStore], wiring
 * [KiraStore.settings] for metadata and platform [SecretStore] for hardware-backed secret storage.
 */
class BrowserSecretsStore(
    store: KiraStore,
    secrets: SecretStore,
    clock: KiraClock = KiraClock.System,
) {
    private val delegate = dev.kira.browser.core.BrowserSecretsStore(
        metadataStore = object : BrowserMetadataStore {
            override fun get(key: String): String? = store.settings.get(key)
            override fun put(key: String, value: String) = store.settings.put(key, value)
        },
        vault = object : BrowserSecretVault {
            override suspend fun put(key: String, secret: ByteArray) = secrets.put(SecretRef(key), secret)
            override suspend fun get(key: String): ByteArray? = secrets.get(SecretRef(key))
            override suspend fun delete(key: String) = secrets.delete(SecretRef(key))
        },
        nowMillis = { clock.nowMillis() },
    )

    val pendingRequest: StateFlow<PendingBrowserSecretRequest?> get() = delegate.pendingRequest

    fun list(): List<BrowserSecretEntry> = delegate.list()

    suspend fun save(
        rawKey: String,
        secretValue: String,
        domain: String = "",
        label: String = "",
    ): Outcome<BrowserSecretEntry> = delegate.save(rawKey, secretValue, domain, label).toOutcome()

    fun getEntry(rawKey: String): BrowserSecretEntry? = delegate.getEntry(rawKey)

    suspend fun resolveForDomain(rawKey: String, currentPageDomain: String): Outcome<String> =
        delegate.resolveForDomain(rawKey, currentPageDomain).toOutcome()

    suspend fun delete(rawKey: String) = delegate.delete(rawKey)

    fun requestSecret(request: PendingBrowserSecretRequest) = delegate.requestSecret(request)

    fun clearPendingRequest(secretKey: String? = null) = delegate.clearPendingRequest(secretKey)

    companion object {
        const val INDEX_SETTING_KEY: String = dev.kira.browser.core.BrowserSecretsStore.INDEX_SETTING_KEY

        fun normalizeKey(raw: String): String = dev.kira.browser.core.BrowserSecretsStore.normalizeKey(raw)

        fun normalizeDomain(raw: String): String = dev.kira.browser.core.BrowserSecretsStore.normalizeDomain(raw)

        fun domainMatches(pageDomain: String, allowedDomain: String): Boolean =
            dev.kira.browser.core.BrowserSecretsStore.domainMatches(pageDomain, allowedDomain)
    }
}

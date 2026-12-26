package dev.kira.domain.providers

import dev.kira.core.database.JvmEncryptedDriverFactory
import dev.kira.core.database.KiraStore
import dev.kira.core.database.KiraStoreOpener
import dev.kira.core.database.StoreKeyProvider
import dev.kira.core.database.StoreOpenResult
import dev.kira.core.model.KiraError
import dev.kira.core.model.Outcome
import dev.kira.security.net.DestinationPolicy
import dev.kira.security.net.EgressDecision
import dev.kira.security.net.EgressPurpose
import dev.kira.security.net.Origin
import dev.kira.security.secrets.SecretRef
import dev.kira.security.secrets.SecretStore
import dev.kira.security.secrets.SecretStoreException
import dev.kira.core.testing.InMemorySecretStore
import kotlinx.coroutines.test.runTest
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Account custody, allowlist sync, credential resolution and capability routing (T-R1-PROV-01, AT-ROUTE-01). */
class ProviderCoreTest {
    private suspend fun withStore(block: suspend (KiraStore, InMemorySecretStore) -> Unit) {
        val dir = Files.createTempDirectory("kira-prov-test").toFile()
        val secrets = InMemorySecretStore()
        val opener = KiraStoreOpener(JvmEncryptedDriverFactory(dir), StoreKeyProvider(secrets), "0.1.0-test")
        val opened = opener.open() as StoreOpenResult.Opened
        try {
            block(opened.store, secrets)
        } finally {
            opened.store.close()
            dir.deleteRecursively()
        }
    }

    @Test fun accountSecretsStayInKeystoreAndSyncDestinationPolicy() = runTest {
        withStore { store, secrets ->
            val accounts = AccountRepository(store, secrets)
            val resolver = CredentialResolver(secrets)
            val policy = DestinationPolicy()

            // Cleartext remote URL rejected unless allowCleartext = true AND host is local/LAN (Issue #22)
            val denied = accounts.addAccount(
                label = "Local",
                dialect = Dialect.OPENAI_CHAT_COMPAT,
                authKind = AuthKind.LOCAL_NONE,
                baseUrl = "http://192.168.1.20:11434",
                allowCleartext = false,
            )
            assertIs<Outcome.Failure>(denied)
            assertIs<KiraError.Policy>(denied.error)

            // Public remote host rejected even when allowCleartext = true (Issue #22)
            val publicCleartext = accounts.addAccount(
                label = "Public HTTP",
                dialect = Dialect.OPENAI_CHAT_COMPAT,
                authKind = AuthKind.API_KEY,
                baseUrl = "http://api.openai.com/v1",
                apiKey = "sk-test-secret-12345",
                allowCleartext = true,
            )
            assertIs<Outcome.Failure>(publicCleartext)
            assertIs<KiraError.Policy>(publicCleartext.error)

            // Cloud metadata IP rejected for cleartext too
            val metadataCleartext = accounts.addAccount(
                label = "Metadata",
                dialect = Dialect.OPENAI_CHAT_COMPAT,
                authKind = AuthKind.LOCAL_NONE,
                baseUrl = "http://169.254.169.254/v1",
                allowCleartext = true,
            )
            assertIs<Outcome.Failure>(metadataCleartext)
            assertIs<KiraError.Policy>(metadataCleartext.error)

            // Private LAN and .local mDNS hosts allowed when allowCleartext = true
            val lanOk = accounts.addAccount(
                label = "LAN Ollama",
                dialect = Dialect.OPENAI_CHAT_COMPAT,
                authKind = AuthKind.LOCAL_NONE,
                baseUrl = "http://192.168.1.20:11434",
                allowCleartext = true,
            )
            assertIs<Outcome.Success<ProviderAccount>>(lanOk)
            assertIs<Outcome.Success<Boolean>>(accounts.removeAccount(lanOk.value.id))

            val mdnsOk = accounts.addAccount(
                label = "mDNS LM Studio",
                dialect = Dialect.OPENAI_CHAT_COMPAT,
                authKind = AuthKind.LOCAL_NONE,
                baseUrl = "http://macmini.local:1234",
                allowCleartext = true,
            )
            assertIs<Outcome.Success<ProviderAccount>>(mdnsOk)
            assertIs<Outcome.Success<Boolean>>(accounts.removeAccount(mdnsOk.value.id))

            val added = accounts.addAccount(
                label = "OpenAI personal",
                dialect = Dialect.OPENAI_RESPONSES,
                authKind = AuthKind.API_KEY,
                baseUrl = "https://api.openai.com/v1",
                apiKey = "sk-test-secret-12345",
            )
            assertIs<Outcome.Success<ProviderAccount>>(added)
            val account = added.value
            assertNotNull(account.secretRef)
            assertEquals("provider/${account.id.value}", account.secretRef!!.value)

            // Raw key resolves from keystore, never stored in database fields
            val keyOutcome = resolver.resolveApiKey(account)
            assertIs<Outcome.Success<String?>>(keyOutcome)
            assertEquals("sk-test-secret-12345", keyOutcome.value)

            // Allowlist reflects enabled account
            syncProviderDestinations(policy, accounts)
            val origin = Origin("https", "api.openai.com", 443)
            assertEquals(EgressDecision.Allowed, policy.decide(EgressPurpose.PROVIDER, origin))
            assertEquals(EgressDecision.Allowed, policy.decide(EgressPurpose.VOICE, origin))

            // Removing account deletes secret and revokes egress
            assertIs<Outcome.Success<Boolean>>(accounts.removeAccount(account.id))
            assertNull(secrets.get(account.secretRef!!))
            syncProviderDestinations(policy, accounts)
            assertIs<EgressDecision.Denied>(policy.decide(EgressPurpose.PROVIDER, origin))
        }
    }

    /**
     * Issue #113: removal deleted the account row first and ignored a failed secret delete, so the key stayed in the
     * secret store with nothing left pointing at it. Now a failed delete is reported, the account stays (disabled,
     * out of the allowlist) and a retry after a restart removes the key and the account.
     */
    @Test fun aFailedKeyDeleteKeepsTheAccountUntilARetryRemovesTheKey() = runTest {
        val dir = Files.createTempDirectory("kira-prov-remove").toFile()
        val secrets = InMemorySecretStore()
        var failDeletes = 1
        val flaky = object : SecretStore by secrets {
            override suspend fun delete(ref: SecretRef) {
                if (failDeletes-- > 0) throw SecretStoreException(SecretStoreException.Kind.UNAVAILABLE, "keystore busy")
                secrets.delete(ref)
            }
        }
        suspend fun open() = (KiraStoreOpener(JvmEncryptedDriverFactory(dir), StoreKeyProvider(secrets), "0.1.0-test").open() as StoreOpenResult.Opened).store
        try {
            val first = open()
            val account = try {
                val accounts = AccountRepository(first, flaky)
                val added = assertIs<Outcome.Success<ProviderAccount>>(
                    accounts.addAccount("Remote", Dialect.OPENAI_RESPONSES, AuthKind.API_KEY, "https://api.openai.com/v1", apiKey = "sk-synthetic-113"),
                ).value
                val ref = assertNotNull(added.secretRef)

                assertIs<Outcome.Failure>(accounts.removeAccount(added.id), "a failed key delete is not a completed removal")
                assertEquals("sk-synthetic-113", secrets.get(ref)?.decodeToString(), "the key is still held")
                val kept = assertNotNull(accounts.getCached(added.id), "the account still records where its key is")
                assertTrue(!kept.enabled, "the account is not used while its key is being removed")
                val policy = DestinationPolicy()
                syncProviderDestinations(policy, accounts)
                assertIs<EgressDecision.Denied>(policy.decide(EgressPurpose.PROVIDER, Origin("https", "api.openai.com", 443)))
                added
            } finally {
                first.close()
            }

            // After a restart the secret store works again: the start's retry removes the key, then the account.
            val second = open()
            try {
                val accounts = AccountRepository(second, flaky)
                assertEquals(1, accounts.finishPendingRemovals(), "the next start finishes the removal")
                assertNull(secrets.get(account.secretRef!!), "the key is gone")
                assertNull(accounts.getCached(account.id))
                assertEquals(false, assertIs<Outcome.Success<Boolean>>(accounts.removeAccount(account.id)).value, "removing again changes nothing")
            } finally {
                second.close()
            }
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test fun routeSelectorFiltersCapabilitiesAndRanksByPrecedence() = runTest {
        withStore { store, secrets ->
            val accounts = AccountRepository(store, secrets)
            val routes = RouteRepository(store)
            val catalog = CatalogService(pinnedPublicKey = null)
            val selector = RouteSelector(accounts, routes, catalog)

            val openai = (accounts.addAccount("OpenAI", Dialect.OPENAI_RESPONSES, AuthKind.API_KEY, "https://api.openai.com", "k1") as Outcome.Success).value
            val gemini = (accounts.addAccount("Gemini", Dialect.GEMINI, AuthKind.API_KEY, "https://generativelanguage.googleapis.com", "k2") as Outcome.Success).value
            val local = (accounts.addAccount("Ollama", Dialect.OPENAI_CHAT_COMPAT, AuthKind.LOCAL_NONE, "http://127.0.0.1:11434", allowCleartext = true) as Outcome.Success).value

            val rMain = (routes.addRoute(openai.id, "gpt-4.1", "GPT-4.1", ModelRole.MAIN, priority = 0) as Outcome.Success).value
            val rFast = (routes.addRoute(gemini.id, "gemini-3.8-flash", "Gemini Flash", ModelRole.FAST, priority = 1) as Outcome.Success).value
            val rLocal = (routes.addRoute(
                local.id, "qwen-local", "Qwen Local", ModelRole.MAIN, priority = 2,
                capabilityOverrides = CapabilityOverrides(tools = false, vision = false, contextWindow = 16_384),
            ) as Outcome.Success).value

            // 1. Explicit choice wins if it satisfies requirements
            val explicit = selector.select(ModelRole.MAIN, CapabilityRequirements(tools = true), explicitRouteId = rFast.id)
            assertIs<Outcome.Success<ResolvedRoute>>(explicit)
            assertEquals(rFast.id, explicit.value.route.id)

            // 2. An explicit choice that lacks required capabilities is never silently replaced (local has tools=false)
            val noSilentReroute = selector.select(ModelRole.MAIN, CapabilityRequirements(tools = true), explicitRouteId = rLocal.id)
            assertIs<Outcome.Failure>(noSilentReroute)
            assertTrue(RouteSelector.isSelectedRouteUnavailable(noSilentReroute.error))
            // Without the explicit choice, routing still picks the main route.
            assertEquals(rMain.id, (selector.select(ModelRole.MAIN, CapabilityRequirements(tools = true)) as Outcome.Success).value.route.id)

            // 3. Audio-in requirement filters out gpt-4.1 (audioIn=false) and picks gemini-3.8-flash (audioIn=true)
            val audioRoute = selector.select(ModelRole.MAIN, CapabilityRequirements(audioIn = true))
            assertIs<Outcome.Success<ResolvedRoute>>(audioRoute)
            assertEquals(rFast.id, audioRoute.value.route.id)

            // 4. Auto-cheapest picks gemini-3.8-flash over gpt-4.1 when role has no exact match
            val cheapest = selector.select(ModelRole.TRANSCRIPTION, CapabilityRequirements(tools = true), autoCheapest = true)
            assertIs<Outcome.Success<ResolvedRoute>>(cheapest)
            assertEquals(rFast.id, cheapest.value.route.id)

            // 5. Unsatisfiable requirement returns Policy error
            val none = selector.select(ModelRole.EMBEDDINGS, CapabilityRequirements(embeddings = true))
            assertIs<Outcome.Failure>(none)
            assertIs<KiraError.Policy>(none.error)

            // 6. Cached lookup speed sanity (1000 lookups well under 100ms total -> << 1ms each)
            val start = System.nanoTime()
            repeat(1_000) { selector.resolveAll() }
            val elapsedMs = (System.nanoTime() - start) / 1_000_000.0
            assertTrue(elapsedMs < 250.0, "1000 cached route resolutions took ${elapsedMs}ms")
        }
    }

    /**
     * Memory search adds an embedding route (T-R1-MEM-04). With no FAST route, a FAST request used to fall back to the
     * lowest-priority route of any role, and Auto (cheapest) to the cheapest: the embedding model. Chat turns and the
     * planner would then have been sent to a model that cannot chat.
     */
    @Test fun chatRequestsNeverFallBackToEmbeddingTranscriptionOrLiveVoiceRoutes() = runTest {
        withStore { store, secrets ->
            val accounts = AccountRepository(store, secrets)
            val routes = RouteRepository(store)
            val selector = RouteSelector(accounts, routes, CatalogService(pinnedPublicKey = null))
            val openai = (accounts.addAccount("OpenAI", Dialect.OPENAI_RESPONSES, AuthKind.API_KEY, "https://api.openai.com", "k1") as Outcome.Success).value

            val embed = (routes.addRoute(openai.id, "text-embedding-3-small", role = ModelRole.EMBEDDINGS, priority = 0) as Outcome.Success).value
            val transcribe = (routes.addRoute(openai.id, "gpt-4o-mini-transcribe", role = ModelRole.TRANSCRIPTION, priority = 0) as Outcome.Success).value
            val live = (routes.addRoute(openai.id, "gpt-realtime-mini", role = ModelRole.VOICE_LIVE, priority = 0) as Outcome.Success).value
            val main = (routes.addRoute(openai.id, "gpt-4o-mini", role = ModelRole.MAIN, priority = 5) as Outcome.Success).value
            val special = setOf(embed.id, transcribe.id, live.id)

            for (role in listOf(ModelRole.MAIN, ModelRole.FAST)) {
                for (cheapest in listOf(false, true)) {
                    val chosen = (selector.select(role, autoCheapest = cheapest) as Outcome.Success).value.route.id
                    assertEquals(main.id, chosen, "$role (cheapest $cheapest) chose a specialised route")
                }
            }
            // The specialised roles still find their own routes.
            assertEquals(embed.id, (selector.select(ModelRole.EMBEDDINGS, CapabilityRequirements(embeddings = true)) as Outcome.Success).value.route.id)
            assertEquals(live.id, (selector.select(ModelRole.VOICE_LIVE) as Outcome.Success).value.route.id)
            assertTrue(special.none { it == (selector.select(ModelRole.FAST) as Outcome.Success).value.route.id })
        }
    }
}

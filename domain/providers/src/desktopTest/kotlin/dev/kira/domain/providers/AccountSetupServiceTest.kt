package dev.kira.domain.providers

import dev.kira.core.database.JvmEncryptedDriverFactory
import dev.kira.core.database.KiraStoreOpener
import dev.kira.core.database.StoreKeyProvider
import dev.kira.core.database.StoreOpenResult
import dev.kira.core.model.KiraError
import dev.kira.core.model.Outcome
import dev.kira.security.net.AllowedDestination
import dev.kira.security.net.DestinationPolicy
import dev.kira.security.net.EgressBroker
import dev.kira.security.net.EgressPurpose
import dev.kira.security.net.EngineFactory
import dev.kira.security.net.InMemoryEgressLog
import dev.kira.security.net.Origin
import dev.kira.core.testing.InMemorySecretStore
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.http.HttpStatusCode
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.test.runTest
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue

/** Account setup validation, rollback on failed auth, OpenRouter PKCE S256 & SIWC policy (T-R1-PROV-06, AT-PROV-02/04). */
class AccountSetupServiceTest {
    private class StubPort(
        override val dialect: Dialect,
        private val result: Outcome<List<RemoteModel>>,
    ) : InferencePort {
        override suspend fun listModels(account: ProviderAccount) = result
        override fun stream(request: InferenceRequest): Flow<InferenceEvent> = emptyFlow()
        override suspend fun embed(request: EmbedRequest) = Outcome.Failure(KiraError.Policy("unused"))
    }

    @Test fun openRouterPkceCreatesChallengeVerifiesStateAndExchangesCode() = runTest {
        val session = OpenRouterAuth.createPkceSession("http://127.0.0.1:49152/callback")
        assertTrue(session.authUrl.startsWith("https://openrouter.ai/auth?"))
        assertTrue("code_challenge_method=S256" in session.authUrl)
        assertTrue(session.verifier.length == 64)

        val engine = MockEngine { respond("""{"key":"sk-or-v1-exchanged"}""", HttpStatusCode.OK) }
        val policy = DestinationPolicy(
            listOf(AllowedDestination(Origin("https", "openrouter.ai", 443), setOf(EgressPurpose.OAUTH), label = "OpenRouter OAuth")),
        )
        val broker = EgressBroker(policy, InMemoryEgressLog(), engines = EngineFactory { engine })

        // Missing or blank state rejected (Issue #2)
        val nullState = OpenRouterAuth.exchangeCode(broker, session, "code-123", returnedState = null)
        assertIs<Outcome.Failure>(nullState)
        assertIs<KiraError.Auth>(nullState.error)

        val blankState = OpenRouterAuth.exchangeCode(broker, session, "code-123", returnedState = "   ")
        assertIs<Outcome.Failure>(blankState)
        assertIs<KiraError.Auth>(blankState.error)

        // State mismatch rejected
        val badState = OpenRouterAuth.exchangeCode(broker, session, "code-123", returnedState = "wrong")
        assertIs<Outcome.Failure>(badState)
        assertIs<KiraError.Auth>(badState.error)

        // Matching state succeeds
        val ok = OpenRouterAuth.exchangeCode(broker, session, "code-123", returnedState = session.state)
        assertIs<Outcome.Success<String>>(ok)
        assertEquals("sk-or-v1-exchanged", ok.value)
        broker.close()
    }

    @Test fun failedValidationRollsBackAccountAndKeystoreEntry() = runTest {
        val dir = Files.createTempDirectory("kira-setup-test").toFile()
        val secrets = InMemorySecretStore()
        val opener = KiraStoreOpener(JvmEncryptedDriverFactory(dir), StoreKeyProvider(secrets), "0.1.0-test")
        val store = (opener.open() as StoreOpenResult.Opened).store
        try {
            val accounts = AccountRepository(store, secrets)
            val policy = DestinationPolicy()
            val failingDialects = DialectRegistry(listOf(StubPort(Dialect.OPENAI_RESPONSES, Outcome.Failure(KiraError.Auth("HTTP 401")))))
            val setup = AccountSetupService(accounts, policy, failingDialects)

            val failed = setup.addAndValidate("Bad Key", Dialect.OPENAI_RESPONSES, AuthKind.API_KEY, "https://api.openai.com/v1", "sk-bad")
            assertIs<Outcome.Failure>(failed)
            assertIs<KiraError.Auth>(failed.error)
            assertTrue(accounts.listCached().isEmpty(), "failed validation must leave no half-account")
            assertTrue(secrets.list("provider/").isEmpty(), "failed validation must remove keystore entry")
            assertTrue(policy.destinations.value.isEmpty(), "failed validation must revoke egress allowlist")

            val okDialects = DialectRegistry(listOf(StubPort(Dialect.OPENAI_RESPONSES, Outcome.Success(listOf(RemoteModel("gpt-4.1"))))))
            val okSetup = AccountSetupService(accounts, policy, okDialects)
            val ok = okSetup.addAndValidate("Good Key", Dialect.OPENAI_RESPONSES, AuthKind.API_KEY, "https://api.openai.com/v1", "sk-good")
            assertIs<Outcome.Success<ValidatedAccountResult>>(ok)
            assertEquals(1, ok.value.discoveredModels.size)
            assertTrue(ok.value.account.validatedAt != null)

            // SIWC disabled by default
            assertIs<Outcome.Failure>(SiwcAuth().begin())
        } finally {
            store.close()
            dir.deleteRecursively()
        }
    }
}

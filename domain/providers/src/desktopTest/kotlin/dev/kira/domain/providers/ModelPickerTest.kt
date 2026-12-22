package dev.kira.domain.providers

import dev.kira.core.database.JvmEncryptedDriverFactory
import dev.kira.core.database.KiraStore
import dev.kira.core.database.KiraStoreOpener
import dev.kira.core.database.StoreKeyProvider
import dev.kira.core.database.StoreOpenResult
import dev.kira.core.model.KiraError
import dev.kira.core.model.Outcome
import dev.kira.core.model.ProviderAccountId
import dev.kira.core.model.RouteId
import dev.kira.core.testing.InMemorySecretStore
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.test.runTest
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** The in-chat model picker: provider sections, availability, discovery, persistence and strict manual choice. */
class ModelPickerTest {
    private class FakePort(override val dialect: Dialect, var result: Outcome<List<RemoteModel>>) : InferencePort {
        var calls = 0
        val accountResults = mutableMapOf<ProviderAccountId, Outcome<List<RemoteModel>>>()
        override suspend fun listModels(account: ProviderAccount): Outcome<List<RemoteModel>> {
            calls++
            return accountResults[account.id] ?: result
        }
        override fun stream(request: InferenceRequest): Flow<InferenceEvent> = emptyFlow()
        override suspend fun embed(request: EmbedRequest): Outcome<EmbedResult> = Outcome.Failure(KiraError.InvalidRequest("unused"))
    }

    private class Fixture(val store: KiraStore, val secrets: InMemorySecretStore) {
        val accounts = AccountRepository(store, secrets)
        val routes = RouteRepository(store)
        val catalog = CatalogService(pinnedPublicKey = null)
        val selector = RouteSelector(accounts, routes, catalog)
        val compatPort = FakePort(Dialect.OPENAI_CHAT_COMPAT, Outcome.Success(emptyList()))
        val blocked = mutableSetOf<ProviderAccountId>()
        val picker = ModelPickerService(accounts, routes, catalog, selector, DialectRegistry(listOf(compatPort))) { it in blocked }
        val selections = ModelSelectionStore(store)
    }

    private suspend fun withFixture(block: suspend Fixture.() -> Unit) {
        val dir = Files.createTempDirectory("kira-picker-test").toFile()
        val secrets = InMemorySecretStore()
        val opened = KiraStoreOpener(JvmEncryptedDriverFactory(dir), StoreKeyProvider(secrets), "0.1.0-test").open() as StoreOpenResult.Opened
        try {
            Fixture(opened.store, secrets).block()
        } finally {
            opened.store.close()
            dir.deleteRecursively()
        }
    }

    private fun <T> Outcome<T>.ok(): T = (this as Outcome.Success).value

    @Test fun everyProviderFamilyHasItsOwnSectionAndUnconfiguredOnesOfferCatalogModels() = runTest {
        withFixture {
            val sections = picker.sections()
            assertEquals(ProviderFamily.entries.toList(), sections.map { it.family })
            assertTrue(sections.none { it.configured })
            val anthropic = sections.single { it.family == ProviderFamily.ANTHROPIC }
            assertTrue(anthropic.models.isNotEmpty(), "catalog models are listed before the provider is set up")
            assertTrue(anthropic.models.all { it.availability == ModelAvailability.PROVIDER_NOT_CONFIGURED && it.source == ModelSource.CATALOG })
            // The catalog drives the list: every catalog chat model for the dialect appears, none is invented.
            val catalogIds = catalog.current.models.filter { it.dialect == Dialect.ANTHROPIC_MESSAGES.wire && !it.capabilities.embeddings }.map { it.id }.toSet()
            assertEquals(catalogIds, anthropic.models.map { it.modelId }.toSet())
            // Embedding and transcription models are not offered as chat models.
            val openai = sections.single { it.family == ProviderFamily.OPENAI }
            assertTrue(openai.models.none { "embedding" in it.modelId || "transcribe" in it.modelId || "realtime" in it.modelId })
            // Compatible servers have no catalog: their section stays empty until an account lists models.
            assertTrue(sections.single { it.family == ProviderFamily.COMPATIBLE }.models.isEmpty())
        }
    }

    @Test fun accountsLandInTheirFamilyAndAvailabilityExplainsWhyAModelCantAnswer() = runTest {
        withFixture {
            val openai = accounts.addAccount("OpenAI", Dialect.OPENAI_RESPONSES, AuthKind.API_KEY, "https://api.openai.com/v1", "k").ok()
            val router = accounts.addAccount("OpenRouter", Dialect.OPENAI_CHAT_COMPAT, AuthKind.API_KEY, "https://openrouter.ai/api/v1", "k").ok()
            val local = accounts.addAccount("Ollama", Dialect.OPENAI_CHAT_COMPAT, AuthKind.LOCAL_NONE, "http://127.0.0.1:11434", allowCleartext = true).ok()
            assertEquals(ProviderFamily.OPENAI, ProviderFamily.of(openai))
            assertEquals(ProviderFamily.OPENROUTER, ProviderFamily.of(router))
            assertEquals(ProviderFamily.COMPATIBLE, ProviderFamily.of(local))

            val main = routes.addRoute(openai.id, "gpt-4.1", "GPT-4.1", ModelRole.MAIN).ok()
            val mini = routes.addRoute(openai.id, "gpt-4.1-mini", "GPT-4.1 mini", ModelRole.FAST).ok()
            routes.addRoute(local.id, "qwen3", "Qwen 3", ModelRole.MAIN, priority = 5).ok()

            fun model(routeId: RouteId) = assertNotNull(picker.modelForRoute(routeId))
            assertEquals(ModelAvailability.READY, model(main.id).availability)
            assertEquals(PriceTier.MEDIUM, model(main.id).priceTier)
            assertEquals(PriceTier.LOW, model(mini.id).priceTier)
            assertTrue(model(main.id).capabilities!!.tools)

            routes.setEnabled(mini.id, false)
            assertEquals(ModelAvailability.ROUTE_DISABLED, model(mini.id).availability)
            blocked += openai.id
            assertEquals(ModelAvailability.BUDGET_BLOCKED, model(main.id).availability)
            blocked.clear()
            accounts.setEnabled(openai.id, false)
            assertEquals(ModelAvailability.ACCOUNT_DISABLED, model(main.id).availability)

            val openaiSection = picker.sections().single { it.family == ProviderFamily.OPENAI }
            assertTrue(openaiSection.configured)
            assertEquals(listOf("OpenAI"), openaiSection.accountLabels)
            // Configured routes come first, and a model already routed isn't listed twice from the catalog.
            assertEquals(ModelSource.ROUTE, openaiSection.models.first().source)
            assertEquals(1, openaiSection.models.count { it.modelId == "gpt-4.1" })
        }
    }

    @Test fun searchAndFiltersNarrowEverySection() = runTest {
        withFixture {
            val openai = accounts.addAccount("OpenAI", Dialect.OPENAI_RESPONSES, AuthKind.API_KEY, "https://api.openai.com/v1", "k").ok()
            routes.addRoute(openai.id, "gpt-4.1", "GPT-4.1", ModelRole.MAIN).ok()
            val byName = picker.sections(query = "sonnet").flatMap { it.models }
            assertTrue(byName.isNotEmpty() && byName.all { "sonnet" in it.modelId.lowercase() || "sonnet" in it.displayName.lowercase() })
            val byFamily = picker.sections(query = "gemini").flatMap { it.models }
            assertTrue(byFamily.isNotEmpty() && byFamily.all { it.family == ProviderFamily.GEMINI })
            val available = picker.sections(filters = setOf(ModelFilter.AVAILABLE)).flatMap { it.models }
            assertEquals(listOf("gpt-4.1"), available.map { it.modelId })
            val vision = picker.sections(filters = setOf(ModelFilter.VISION)).flatMap { it.models }
            assertTrue(vision.isNotEmpty() && vision.all { it.capabilities?.vision == true })
            assertTrue(picker.sections(query = "no-such-model").isEmpty())
            // Every family is offered without a search; a search keeps only sections that match.
            assertEquals(ProviderFamily.entries.toSet(), picker.sections().map { it.family }.toSet())
            assertEquals(setOf(ProviderFamily.ANTHROPIC), picker.sections(query = "sonnet").map { it.family }.toSet())
            // A provider name still finds its section, even unconfigured with no models, so it can be set up.
            val compatible = picker.sections(query = "compatible").single()
            assertEquals(ProviderFamily.COMPATIBLE, compatible.family)
            assertFalse(compatible.configured)
        }
    }

    @Test fun discoveryAddsLiveModelsAndReportsFailuresWithoutChangingRoutes() = runTest {
        withFixture {
            val local = accounts.addAccount("LM Studio", Dialect.OPENAI_CHAT_COMPAT, AuthKind.LOCAL_NONE, "http://127.0.0.1:1234/v1", allowCleartext = true).ok()
            compatPort.result = Outcome.Success(listOf(RemoteModel("qwen3-8b"), RemoteModel("text-embedding-nomic"), RemoteModel("llama-3.3-70b")))
            val refreshed = picker.refreshDiscovery(ProviderFamily.COMPATIBLE)
            assertEquals(2, refreshed.getValue(local.id).ok())
            val section = picker.sections().single { it.family == ProviderFamily.COMPATIBLE }
            assertEquals(setOf("qwen3-8b", "llama-3.3-70b"), section.models.map { it.modelId }.toSet())
            assertTrue(section.models.all { it.source == ModelSource.DISCOVERED && it.availability == ModelAvailability.NOT_ADDED })
            assertTrue(routes.listCached().isEmpty(), "listing models never adds routes")

            compatPort.result = Outcome.Failure(KiraError.Network("refused"))
            picker.refreshDiscovery(ProviderFamily.COMPATIBLE)
            val failed = picker.sections().single { it.family == ProviderFamily.COMPATIBLE }
            assertIs<KiraError.Network>(failed.discoveryError)
            assertEquals(2, failed.models.size, "the last good list stays visible")
        }
    }

    @Test fun discoveryFailureBelongsToTheFailingAccountAndClearsWhenItRecovers() = runTest {
        withFixture {
            val first = accounts.addAccount("Studio", Dialect.OPENAI_CHAT_COMPAT, AuthKind.LOCAL_NONE,
                "http://127.0.0.1:1234/v1", allowCleartext = true).ok()
            val second = accounts.addAccount("Lab", Dialect.OPENAI_CHAT_COMPAT, AuthKind.LOCAL_NONE,
                "http://127.0.0.1:8080/v1", allowCleartext = true).ok()
            val refused = KiraError.Network("connection refused")
            compatPort.accountResults[first.id] = Outcome.Success(listOf(RemoteModel("studio-model")))
            compatPort.accountResults[second.id] = Outcome.Failure(refused)

            picker.refreshDiscovery(ProviderFamily.COMPATIBLE)
            val partial = picker.sections().single { it.family == ProviderFamily.COMPATIBLE }
            assertEquals(listOf(AccountDiscoveryError("Lab", refused)), partial.accountErrors)
            assertEquals(first.id, partial.models.single { it.modelId == "studio-model" }.accountId)

            compatPort.accountResults[second.id] = Outcome.Success(listOf(RemoteModel("lab-model")))
            picker.refreshDiscovery(ProviderFamily.COMPATIBLE)
            val recovered = picker.sections().single { it.family == ProviderFamily.COMPATIBLE }
            assertTrue(recovered.accountErrors.isEmpty())
            assertNull(recovered.discoveryError)
            assertEquals(mapOf("studio-model" to first.id, "lab-model" to second.id),
                recovered.models.associate { it.modelId to it.accountId })
        }
    }

    /** #125: identical default labels in one family are disambiguated by sanitized host/port so errors identify the failing account. */
    @Test fun duplicateAccountLabelsAreDisambiguatedBySanitizedHostInErrorsAndModels() = runTest {
        withFixture {
            val working = accounts.addAccount(
                "OpenAI-compatible", Dialect.OPENAI_CHAT_COMPAT, AuthKind.API_KEY,
                "https://good.example.test/v1/chat?secret=drop", "k1",
            ).ok()
            val broken = accounts.addAccount(
                "OpenAI-compatible", Dialect.OPENAI_CHAT_COMPAT, AuthKind.API_KEY,
                "https://broken.example.test/v1", "k2",
            ).ok()
            val refused = KiraError.Network("connection refused")
            compatPort.accountResults[working.id] = Outcome.Success(listOf(RemoteModel("beta")))
            compatPort.accountResults[broken.id] = Outcome.Failure(refused)

            picker.refreshDiscovery(ProviderFamily.COMPATIBLE)
            val section = picker.sections().single { it.family == ProviderFamily.COMPATIBLE }
            assertEquals(
                listOf("OpenAI-compatible (good.example.test)", "OpenAI-compatible (broken.example.test)"),
                section.accountLabels,
            )
            assertEquals(
                listOf(AccountDiscoveryError("OpenAI-compatible (broken.example.test)", refused)),
                section.accountErrors,
            )
            val beta = section.models.single { it.modelId == "beta" }
            assertEquals("OpenAI-compatible (good.example.test)", beta.accountLabel)
            assertTrue(beta.availability.selectable, "healthy account's discovered model stays selectable")
            assertFalse(section.accountLabels.any { "secret" in it || "/v1" in it }, "no query or path leaks into account labels")

            // Two accounts on the same host with different ports include :port; identical endpoints get #1/#2.
            val localA = accounts.addAccount("Local", Dialect.OPENAI_CHAT_COMPAT, AuthKind.LOCAL_NONE, "http://127.0.0.1:18080/v1", allowCleartext = true).ok()
            val localB = accounts.addAccount("Local", Dialect.OPENAI_CHAT_COMPAT, AuthKind.LOCAL_NONE, "http://127.0.0.1:18081/v1", allowCleartext = true).ok()
            val dupA = accounts.addAccount("Mirror", Dialect.OPENAI_CHAT_COMPAT, AuthKind.API_KEY, "https://mirror.example.test/v1", "k3").ok()
            val dupB = accounts.addAccount("Mirror", Dialect.OPENAI_CHAT_COMPAT, AuthKind.API_KEY, "https://mirror.example.test/v1", "k4").ok()
            val labels = ModelPickerService.distinctAccountLabels(listOf(localA, localB, dupA, dupB))
            assertEquals("Local (127.0.0.1:18080)", labels[localA.id])
            assertEquals("Local (127.0.0.1:18081)", labels[localB.id])
            assertEquals("Mirror (mirror.example.test) #1", labels[dupA.id])
            assertEquals("Mirror (mirror.example.test) #2", labels[dupB.id])
        }
    }

    @Test fun pickingAListedModelAddsARouteThatNeverChangesAuto() = runTest {
        withFixture {
            val openai = accounts.addAccount("OpenAI", Dialect.OPENAI_RESPONSES, AuthKind.API_KEY, "https://api.openai.com/v1", "k").ok()
            accounts.addAccount("Anthropic", Dialect.ANTHROPIC_MESSAGES, AuthKind.API_KEY, "https://api.anthropic.com/v1", "k").ok()
            val main = routes.addRoute(openai.id, "gpt-4.1", "GPT-4.1", ModelRole.MAIN).ok()
            val candidate = picker.sections().single { it.family == ProviderFamily.ANTHROPIC }.models
                .first { it.source == ModelSource.CATALOG }
            assertEquals(ModelAvailability.NOT_ADDED, candidate.availability)
            val routeId = picker.ensureRoute(candidate).ok()
            assertEquals(routeId, picker.ensureRoute(candidate.copy(routeId = null)).ok(), "picking twice reuses the route")
            val added = assertNotNull(routes.getCached(routeId))
            assertNull(added.role)
            assertEquals(main.id, assertNotNull(picker.autoPick(null)).route.route.id)
            assertEquals(AutoReason.ROLE_DEFAULT, picker.autoPick(null)!!.reason)
            assertEquals(AutoReason.SPACE_DEFAULT, picker.autoPick(routeId)!!.reason)

            val unconfigured = picker.sections().single { it.family == ProviderFamily.GEMINI }.models.first()
            assertEquals(ModelAvailability.PROVIDER_NOT_CONFIGURED, unconfigured.availability)
            assertIs<Outcome.Failure>(picker.ensureRoute(unconfigured))
        }
    }

    @Test fun manualChoiceIsPersistedPerChatAndNewChatsStartFromTheLastChoice() = runTest {
        withFixture {
            assertEquals(ModelSelection.Auto, selections.forChat("chat-a"))
            selections.set("chat-a", ModelSelection.Manual(RouteId("r1")))
            assertEquals(ModelSelection.Manual(RouteId("r1")), selections.forChat("chat-a"))
            assertEquals(ModelSelection.Manual(RouteId("r1")), selections.forChat("chat-new"), "new chats inherit the last pick")
            selections.set("chat-b", ModelSelection.Auto)
            assertEquals(ModelSelection.Manual(RouteId("r1")), selections.forChat("chat-a"), "other chats keep their choice")
            assertEquals(ModelSelection.Auto, selections.forChat("chat-b"))
            selections.clearChat("chat-a")
            assertEquals(ModelSelection.Auto, selections.forChat("chat-a"))
            assertNull(ModelSelection.parse("route:"))
            assertNull(ModelSelection.parse("garbage"))
        }
    }

    @Test fun anUnusableManualChoiceFailsLoudlyInsteadOfRerouting() = runTest {
        withFixture {
            val openai = accounts.addAccount("OpenAI", Dialect.OPENAI_RESPONSES, AuthKind.API_KEY, "https://api.openai.com/v1", "k").ok()
            val anthropic = accounts.addAccount("Anthropic", Dialect.ANTHROPIC_MESSAGES, AuthKind.API_KEY, "https://api.anthropic.com/v1", "k").ok()
            routes.addRoute(openai.id, "gpt-4.1", "GPT-4.1", ModelRole.MAIN).ok()
            val claude = routes.addRoute(anthropic.id, "claude-sonnet-4-5", "Claude Sonnet", role = null, priority = 9).ok()

            assertEquals(claude.id, (selector.select(ModelRole.MAIN, explicitRouteId = claude.id) as Outcome.Success).value.route.id)
            accounts.setEnabled(anthropic.id, false)
            val failed = selector.select(ModelRole.MAIN, explicitRouteId = claude.id)
            assertIs<Outcome.Failure>(failed)
            assertTrue(RouteSelector.isSelectedRouteUnavailable(failed.error))
            assertTrue(failed.error.detail!!.endsWith("account disabled"))
            val effective = assertIs<EffectiveModel.Manual>(picker.effective(ModelSelection.Manual(claude.id), null))
            assertFalse(effective.usable)
            assertEquals(ModelAvailability.ACCOUNT_DISABLED, effective.model?.availability)

            routes.removeRoute(claude.id)
            val removed = selector.select(ModelRole.MAIN, explicitRouteId = claude.id)
            assertIs<Outcome.Failure>(removed)
            assertTrue(removed.error.detail!!.endsWith("route removed"))
            // Auto still works and says what it picked.
            assertIs<EffectiveModel.Auto>(picker.effective(ModelSelection.Auto, null)).also { assertNotNull(it.pick) }
        }
    }

    @Test fun imageGenerationModelsAreExcludedFromChatPickerButExposedForImageSettings() = runTest {
        withFixture {
            val geminiPort = FakePort(
                Dialect.GEMINI,
                Outcome.Success(
                    listOf(
                        RemoteModel("gemini-4-helium", "Gemini 4 Helium", kind = RemoteModelKind.CHAT),
                        RemoteModel("gemini-nano-banana-3", "Nano Banana 3", kind = RemoteModelKind.CHAT),
                        RemoteModel("imagen-3.0-generate-002", "Imagen 3", kind = RemoteModelKind.OTHER),
                    ),
                ),
            )
            val geminiPicker = ModelPickerService(accounts, routes, catalog, selector, DialectRegistry(listOf(compatPort, geminiPort))) { it in blocked }
            val gemAcc = accounts.addAccount("Gemini", Dialect.GEMINI, AuthKind.API_KEY, "https://generativelanguage.googleapis.com", "k").ok()
            routes.addRoute(gemAcc.id, "gemini-4-helium", "Gemini 4 Helium", ModelRole.MAIN).ok()
            routes.addRoute(gemAcc.id, "gemini-nano-banana-3", "Nano Banana 3", role = null).ok()
            geminiPicker.refreshDiscovery(ProviderFamily.GEMINI)

            val chatModels = geminiPicker.sections().single { it.family == ProviderFamily.GEMINI }.models.map { it.modelId }
            assertTrue("gemini-4-helium" in chatModels)
            assertFalse("gemini-nano-banana-3" in chatModels, "nano-banana image model must be excluded from Chat picker: $chatModels")
            assertFalse("imagen-3.0-generate-002" in chatModels, "imagen model must be excluded from Chat picker: $chatModels")

            val imageModels = geminiPicker.discoveredImageModels().map { (_, m) -> m.id }
            assertTrue("gemini-nano-banana-3" in imageModels, "nano-banana must remain selectable in Image Generation settings: $imageModels")
            assertTrue("imagen-3.0-generate-002" in imageModels, "imagen must remain selectable in Image Generation settings: $imageModels")
        }
    }
}

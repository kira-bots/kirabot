package dev.kira.app.di

import dev.kira.core.common.KiraClock
import dev.kira.core.common.UlidFactory
import dev.kira.core.database.EncryptedDriverFactory
import dev.kira.core.database.KiraStoreOpener
import dev.kira.core.database.StoreKeyProvider
import dev.kira.core.database.StoreKeySource
import dev.kira.core.database.StoreSession
import dev.kira.core.net.DestinationPolicy
import dev.kira.core.net.EgressBroker
import dev.kira.core.net.EgressLogEntry
import dev.kira.core.net.EgressLogSink
import dev.kira.core.net.InMemoryEgressLog
import dev.kira.core.logging.LogRingBuffer
import dev.kira.core.secrets.SecretStore
import dev.kira.domain.providers.CatalogService
import dev.kira.domain.providers.CredentialResolver
import dev.kira.domain.providers.DialectRegistry
import dev.kira.domain.providers.InferencePort
import dev.kira.providers.anthropic.AnthropicMessagesAdapter
import dev.kira.providers.gemini.GeminiAdapter
import dev.kira.providers.gemini.GeminiAudioTranscription
import dev.kira.providers.openai.OpenAiRealtimeSecrets
import dev.kira.providers.openai.OpenAiResponsesAdapter
import dev.kira.providers.openai.OpenAiTranscription
import dev.kira.providers.openaicompat.OpenAiCompatAdapter
import org.koin.core.KoinApplication
import org.koin.core.context.startKoin
import org.koin.core.module.Module
import org.koin.dsl.bind
import org.koin.dsl.koinApplication
import org.koin.dsl.module

/**
 * What each app shell supplies to the composition root (T-R1-CORE-01). Android passes its Context-backed
 * implementations, iOS the Keychain and the app container, desktop the per-OS secret service.
 */
class PlatformServices(
    val driverFactory: EncryptedDriverFactory,
    val secrets: SecretStore,
    val appVersion: String,
    val clock: KiraClock = KiraClock.System,
    val catalogPublicKey: ByteArray? = null,
)

/** Time, ids, secrets, egress broker and the store (architecture §3: modules per layer, composed here). */
fun foundationModule(platform: PlatformServices): Module = module {
    single { platform.clock }
    single { UlidFactory(nowMillis = get<KiraClock>()::nowMillis) }
    single { platform.secrets }
    single { platform.driverFactory }
    single { DestinationPolicy() }
    single { LogRingBuffer() }
    single { InMemoryEgressLog() }
    single<StoreKeySource> { StoreKeyProvider(get()) }
    single {
        KiraStoreOpener(
            factory = get(),
            keys = get(),
            appVersion = platform.appVersion,
            clock = get<KiraClock>()::nowMillis,
        )
    }
    single { StoreSession(get()) }
    single<EgressLogSink> {
        val mem = get<InMemoryEgressLog>()
        val session = get<StoreSession>()
        EgressLogSink { entry: EgressLogEntry ->
            mem.record(entry)
            (session.state.value as? StoreSession.State.Ready)?.data?.let { data ->
                runCatching {
                    data.recordEgress(
                        at = entry.atEpochMillis,
                        purpose = entry.purpose.name,
                        origin = entry.origin,
                        method = entry.method,
                        result = entry.result.name,
                        status = entry.status,
                        requestBytes = entry.requestBytes,
                        responseBytes = entry.responseBytes,
                        denialReason = entry.denialReason?.name,
                    )
                }
            }
        }
    }
    single { EgressBroker(policy = get(), log = get(), nowMillis = get<KiraClock>()::nowMillis) }
}

/** Provider core and all four R1 dialect adapters (T-R1-PROV-01..05). */
fun providersModule(catalogPublicKey: ByteArray? = null): Module = module {
    single { CatalogService(pinnedPublicKey = catalogPublicKey, clock = get()) }
    single { CredentialResolver(secrets = get()) }
    single { OpenAiResponsesAdapter(broker = get(), credentials = get()) } bind InferencePort::class
    single { AnthropicMessagesAdapter(broker = get(), credentials = get()) } bind InferencePort::class
    single { GeminiAdapter(broker = get(), credentials = get()) } bind InferencePort::class
    single { OpenAiCompatAdapter(broker = get(), credentials = get()) } bind InferencePort::class
    single { OpenAiTranscription(broker = get(), credentials = get()) }
    single { OpenAiRealtimeSecrets(broker = get(), credentials = get()) }
    single { GeminiAudioTranscription(broker = get(), credentials = get()) }
    single { DialectRegistry(getAll<InferencePort>()) }
}

/** Every module of the app, in dependency order. Later tasks append their layer's module here. */
fun kiraModules(platform: PlatformServices): List<Module> = listOf(
    foundationModule(platform),
    providersModule(platform.catalogPublicKey),
)

/** Starts the process-wide graph. Called once by each shell at launch. */
fun startKira(platform: PlatformServices, extra: List<Module> = emptyList()): KoinApplication =
    startKoin { modules(kiraModules(platform) + extra) }

/** A graph that is not registered globally, for tests and previews. */
fun isolatedKira(platform: PlatformServices, extra: List<Module> = emptyList()): KoinApplication =
    koinApplication { modules(kiraModules(platform) + extra) }

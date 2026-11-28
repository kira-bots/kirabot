package dev.kira.app.di

import dev.kira.core.common.KiraClock
import dev.kira.core.common.UlidFactory
import dev.kira.core.database.EncryptedDriverFactory
import dev.kira.core.database.KiraStoreOpener
import dev.kira.core.database.StoreKeyProvider
import dev.kira.core.database.StoreKeySource
import dev.kira.core.database.StoreSession
import dev.kira.core.secrets.SecretStore
import org.koin.core.KoinApplication
import org.koin.core.context.startKoin
import org.koin.core.module.Module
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
)

/** Time, ids, secrets and the store (architecture §3: modules per layer, composed here). */
fun foundationModule(platform: PlatformServices): Module = module {
    single { platform.clock }
    single { UlidFactory(nowMillis = get<KiraClock>()::nowMillis) }
    single { platform.secrets }
    single { platform.driverFactory }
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
}

/** Every module of the app, in dependency order. Later tasks append their layer's module here. */
fun kiraModules(platform: PlatformServices): List<Module> = listOf(foundationModule(platform))

/** Starts the process-wide graph. Called once by each shell at launch. */
fun startKira(platform: PlatformServices, extra: List<Module> = emptyList()): KoinApplication =
    startKoin { modules(kiraModules(platform) + extra) }

/** A graph that is not registered globally, for tests and previews. */
fun isolatedKira(platform: PlatformServices, extra: List<Module> = emptyList()): KoinApplication =
    koinApplication { modules(kiraModules(platform) + extra) }

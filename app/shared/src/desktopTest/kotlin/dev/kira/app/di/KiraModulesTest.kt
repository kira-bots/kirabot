package dev.kira.app.di

import dev.kira.core.common.UlidFactory
import dev.kira.core.database.JvmEncryptedDriverFactory
import dev.kira.core.database.SpaceRepository
import dev.kira.core.database.StoreSession
import dev.kira.core.testing.InMemorySecretStore
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertSame
import kotlin.test.assertTrue

/** The composition root resolves and opens a real encrypted store (T-R1-CORE-01). */
class KiraModulesTest {
    private val directory = Files.createTempDirectory("kira-graph").toFile().apply { deleteOnExit() }

    private fun platform(secrets: InMemorySecretStore = InMemorySecretStore()) =
        PlatformServices(JvmEncryptedDriverFactory(directory), secrets, appVersion = "test")

    @Test fun graphOpensTheStoreOnce() = runTest {
        val koin = isolatedKira(platform()).koin
        val session = koin.get<StoreSession>()
        assertSame(session, koin.get<StoreSession>())
        assertTrue(UlidFactory.isValid(koin.get<UlidFactory>().next()))

        val ready = assertIs<StoreSession.State.Ready>(session.open())
        assertTrue(ready.created)
        assertEquals(listOf(SpaceRepository.PERSONAL_NAME), ready.data.spaces().first().map { it.name })
        assertSame(ready, session.open())
        assertSame(ready, session.state.value)

        session.close()
        assertEquals(StoreSession.State.Closed, session.state.value)
    }

    @Test fun reopeningWithTheSameSecretsKeepsTheStore() = runTest {
        val secrets = InMemorySecretStore()
        val first = isolatedKira(platform(secrets)).koin.get<StoreSession>()
        val opened = assertIs<StoreSession.State.Ready>(first.open())
        val space = opened.data.createSpace("Work")
        first.close()

        val second = isolatedKira(platform(secrets)).koin.get<StoreSession>()
        val again = assertIs<StoreSession.State.Ready>(second.open())
        assertEquals(false, again.created)
        assertEquals(2, again.data.spaces().first().size)
        assertIs<dev.kira.core.model.Outcome.Success<*>>(space)
        second.close()
    }

    @Test fun lostKeyIsReportedWithoutTouchingTheStore() = runTest {
        val first = isolatedKira(platform()).koin.get<StoreSession>()
        assertIs<StoreSession.State.Ready>(first.open())
        first.close()

        // A new, empty secret store: the file exists but its key is gone.
        val second = isolatedKira(platform(InMemorySecretStore())).koin.get<StoreSession>()
        assertEquals(StoreSession.State.KeyLost, second.open())
        assertTrue(directory.listFiles().orEmpty().any { it.name == "kira.db" })
    }
}

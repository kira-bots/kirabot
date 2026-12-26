package dev.kira.domain.voice

import dev.kira.security.crypto.Sha256
import dev.kira.security.crypto.Sha256.toHex
import dev.kira.core.database.JvmEncryptedDriverFactory
import dev.kira.core.database.KiraStoreOpener
import dev.kira.core.database.StoreKeyProvider
import dev.kira.core.database.StoreOpenResult
import dev.kira.core.model.KiraError
import dev.kira.core.testing.InMemorySecretStore
import dev.kira.core.model.Outcome
import dev.kira.security.net.AllowedDestination
import dev.kira.security.net.EgressBroker
import dev.kira.security.net.EgressLogEntry
import dev.kira.security.net.EgressLogSink
import dev.kira.security.net.EgressPurpose
import dev.kira.security.net.Origin
import dev.kira.security.net.DestinationPolicy
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.http.HttpStatusCode
import kotlinx.coroutines.test.runTest
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue

class OfflinePackManagerTest {
    private class FakePackStorage : OfflinePackStoragePort {
        val staged = linkedMapOf<String, ByteArray>()
        val activated = linkedMapOf<String, ByteArray>()

        override suspend fun stageBytes(packId: String, version: String, bytes: ByteArray): Outcome<String> {
            val path = "staging/$packId-$version.tmp"
            staged[path] = bytes.copyOf()
            return Outcome.Success(path)
        }

        override suspend fun activateStaged(packId: String, version: String, stagingPath: String): Outcome<String> {
            val bytes = staged.remove(stagingPath)
                ?: return Outcome.Failure(KiraError.Storage("missing staged file $stagingPath"))
            val dest = "packs/$packId-$version.onnx"
            activated[dest] = bytes
            return Outcome.Success(dest)
        }

        override suspend fun discardStaged(stagingPath: String) {
            staged.remove(stagingPath)
        }

        override suspend fun deleteActivated(packId: String, version: String): Outcome<Unit> {
            activated.remove("packs/$packId-$version.onnx")
            return Outcome.Success(Unit)
        }

        override fun activatedPathOrNull(packId: String, version: String): String? {
            val path = "packs/$packId-$version.onnx"
            return if (path in activated) path else null
        }
    }

    private class FakeInferenceRuntime : OfflineInferencePort {
        override val supported: Boolean = true
        private val loaded = linkedSetOf<String>()
        val loadHistory = mutableListOf<String>()
        val unloadHistory = mutableListOf<String>()

        override val loadedPackIds: Set<String> get() = loaded.toSet()

        override suspend fun loadPack(descriptor: OfflinePackDescriptor, localPath: String): Outcome<Unit> {
            loaded += descriptor.id
            loadHistory += descriptor.id
            return Outcome.Success(Unit)
        }

        override suspend fun unloadPack(packId: String): Outcome<Unit> {
            loaded.remove(packId)
            unloadHistory += packId
            return Outcome.Success(Unit)
        }

        override suspend fun unloadAll(): Outcome<Unit> {
            unloadHistory.addAll(loaded)
            loaded.clear()
            return Outcome.Success(Unit)
        }

        override suspend fun runVad(packId: String, pcm16: ByteArray, sampleRateHz: Int): Outcome<Float> =
            Outcome.Success(0.92f)

        override suspend fun transcribe(packId: String, pcm16: ByteArray, sampleRateHz: Int, languageHint: String?): Outcome<String> =
            Outcome.Success("مرحبا Kira")

        override suspend fun embed(packId: String, texts: List<String>, dimensions: Int): Outcome<List<FloatArray>> =
            Outcome.Success(texts.map { FloatArray(dimensions) { 0.1f } })
    }

    @Test fun catalogListsRequiredPacksWithZeroGplComponents() {
        val ids = OfflinePackCatalog.defaultPacks.map { it.id }.toSet()
        assertTrue(OfflinePackCatalog.SILERO_VAD_ID in ids)
        assertTrue(OfflinePackCatalog.WHISPER_BASE_INT8_ID in ids)
        assertTrue(OfflinePackCatalog.EMBEDDING_GEMMA_300M_ID in ids)
        assertTrue(OfflinePackCatalog.defaultPacks.none { it.requiresGplComponents })
        assertTrue(OfflinePackCatalog.defaultPacks.none { it.license.contains("GPL", ignoreCase = true) && !it.license.contains("non-GPL", ignoreCase = true) })
        assertTrue(OfflinePackCatalog.defaultPacks.none { it.displayName.contains("espeak", ignoreCase = true) })
    }

    @Test fun verifiesSha256BeforeActivationRejectsTamperedAndManagesTransientLifecycle() = runTest {
        val dir = Files.createTempDirectory("kira-offline-packs").toFile()
        val store = (KiraStoreOpener(JvmEncryptedDriverFactory(dir), StoreKeyProvider(InMemorySecretStore()), "0.1.0").open() as StoreOpenResult.Opened).store
        val validBytes = "silero-vad-v5-verified-onnx-weights".encodeToByteArray()
        val validSha = Sha256.digest(validBytes).toHex()
        val tamperedBytes = "corrupted-mitm-payload".encodeToByteArray()

        val catalog = listOf(
            OfflinePackDescriptor(
                id = OfflinePackCatalog.SILERO_VAD_ID,
                displayName = "Silero VAD v5",
                capability = OfflinePackCapability.VAD,
                version = "5.1.2",
                license = "MIT",
                approxBytes = validBytes.size.toLong(),
                sha256 = validSha,
                downloadUrl = "https://models.kira.dev/packs/silero-vad-v5.1.2.onnx",
                languages = listOf("en", "ar"),
            ),
            OfflinePackDescriptor(
                id = OfflinePackCatalog.EMBEDDING_GEMMA_300M_ID,
                displayName = "EmbeddingGemma-300M 512d Q4",
                capability = OfflinePackCapability.EMBEDDINGS,
                version = "1.0.0",
                license = "Gemma Terms (non-GPL ONNX)",
                approxBytes = 195_000_000L,
                sha256 = Sha256.digest("expected-gemma".encodeToByteArray()).toHex(),
                downloadUrl = "https://models.kira.dev/packs/embeddinggemma.onnx",
                languages = listOf("en", "ar"),
                dimensions = 512,
            ),
        )

        val origin = Origin("https", "models.kira.dev", 443)
        val egressLogs = mutableListOf<EgressLogEntry>()
        val mockEngine = MockEngine { req ->
            when (req.url.encodedPath) {
                "/packs/silero-vad-v5.1.2.onnx" -> respond(validBytes, HttpStatusCode.OK)
                "/packs/embeddinggemma.onnx" -> respond(tamperedBytes, HttpStatusCode.OK)
                else -> respond("", HttpStatusCode.NotFound)
            }
        }
        val broker = EgressBroker(
            policy = DestinationPolicy(listOf(AllowedDestination(origin, setOf(EgressPurpose.KIRA_DOMAIN), label = "Kira Packs"))),
            log = EgressLogSink { egressLogs += it },
            engines = { mockEngine },
        )
        try {
            val storage = FakePackStorage()
            val runtime = FakeInferenceRuntime()
            val manager = OfflinePackManager(store, storage, EgressOfflinePackDownloader(broker), runtime, catalog)

            // Cannot enable before verified install
            val earlyEnable = manager.setEnabled(OfflinePackCatalog.SILERO_VAD_ID, true)
            assertIs<Outcome.Failure>(earlyEnable)
            assertIs<KiraError.Policy>(earlyEnable.error)

            // Tampered pack download MUST fail SHA-256 check, discard staging, and NEVER activate!
            val badDownload = manager.downloadAndVerify(OfflinePackCatalog.EMBEDDING_GEMMA_300M_ID)
            assertIs<Outcome.Failure>(badDownload)
            assertIs<KiraError.Policy>(badDownload.error)
            assertTrue(storage.staged.isEmpty(), "failed staging file must be discarded")
            assertNull(storage.activatedPathOrNull(OfflinePackCatalog.EMBEDDING_GEMMA_300M_ID, "1.0.0"))
            assertEquals(OfflinePackState.FAILED, manager.statusOf(OfflinePackCatalog.EMBEDDING_GEMMA_300M_ID)?.state)

            // Valid pack download succeeds, verifies SHA-256, activates, and stays unloaded until borrowed.
            val okDownload = assertIs<Outcome.Success<OfflinePackStatus>>(
                manager.downloadAndVerify(OfflinePackCatalog.SILERO_VAD_ID, autoEnable = true),
            ).value
            assertEquals(OfflinePackState.ACTIVE, okDownload.state)
            assertTrue(okDownload.enabled)
            assertFalse(okDownload.loadedInMemory)

            // Transient borrow loads pack, executes inference, then unloads cleanly in finally!
            val vadRes = assertIs<Outcome.Success<Float>>(
                manager.withLoadedPack(OfflinePackCatalog.SILERO_VAD_ID, unloadAfterUse = true) { rt ->
                    assertTrue(OfflinePackCatalog.SILERO_VAD_ID in rt.loadedPackIds)
                    rt.runVad(OfflinePackCatalog.SILERO_VAD_ID, ByteArray(320), 16_000)
                },
            ).value
            assertEquals(0.92f, vadRes)
            assertTrue(runtime.loadedPackIds.isEmpty(), "transient pack must unload after use")
            assertEquals(listOf(OfflinePackCatalog.SILERO_VAD_ID), runtime.loadHistory)
            assertEquals(listOf(OfflinePackCatalog.SILERO_VAD_ID), runtime.unloadHistory)

            // Remove pack deletes activated files & resets state to NOT_INSTALLED
            val removed = assertIs<Outcome.Success<OfflinePackStatus>>(
                manager.removePack(OfflinePackCatalog.SILERO_VAD_ID),
            ).value
            assertEquals(OfflinePackState.NOT_INSTALLED, removed.state)
            assertNull(removed.installedPath)
            assertTrue(egressLogs.all { it.purpose == EgressPurpose.KIRA_DOMAIN })
        } finally {
            broker.close()
            store.close()
            dir.deleteRecursively()
        }
    }
}

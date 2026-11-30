package dev.kira.domain.conversations

import dev.kira.core.common.KiraClock
import dev.kira.core.database.AttachmentStore
import dev.kira.core.database.FileBlobStorage
import dev.kira.core.database.JvmEncryptedDriverFactory
import dev.kira.core.database.KiraStore
import dev.kira.core.database.KiraStoreOpener
import dev.kira.core.database.StoreKeyProvider
import dev.kira.core.database.StoreOpenResult
import dev.kira.core.model.ChatId
import dev.kira.core.model.KiraError
import dev.kira.core.model.MessageRole
import dev.kira.core.model.MessageState
import dev.kira.core.model.Outcome
import dev.kira.core.model.SpaceId
import dev.kira.core.model.map
import dev.kira.core.testing.InMemorySecretStore
import dev.kira.domain.providers.AccountRepository
import dev.kira.domain.providers.AttachmentSource
import dev.kira.domain.providers.AuthKind
import dev.kira.domain.providers.BundledCatalog
import dev.kira.domain.providers.CapabilityOverrides
import dev.kira.domain.providers.CatalogService
import dev.kira.domain.providers.Dialect
import dev.kira.domain.providers.DialectRegistry
import dev.kira.domain.providers.EmbedRequest
import dev.kira.domain.providers.EmbedResult
import dev.kira.domain.providers.InferenceEvent
import dev.kira.domain.providers.InferencePart
import dev.kira.domain.providers.InferencePort
import dev.kira.domain.providers.InferenceRequest
import dev.kira.domain.providers.ModelRole
import dev.kira.domain.providers.ProviderAccount
import dev.kira.domain.providers.RemoteModel
import dev.kira.domain.providers.RouteRepository
import dev.kira.domain.providers.RouteSelector
import dev.kira.domain.providers.StopReason
import dev.kira.domain.providers.StoredAttachment
import dev.kira.domain.usage.BudgetGuard
import dev.kira.domain.usage.UsageService
import java.nio.file.Files
import java.util.Base64
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue

/**
 * Attachments from the composer to the provider request (T-R1-CORE-05, AT-CHAT-02, #58): the stored, encrypted file
 * is read back for the turn, mapped for the route, and routing picks a model that can read it or says none can.
 */
class ConversationAttachmentTest {
    private class RecordingPort(private val requests: MutableList<InferenceRequest>) : InferencePort {
        override val dialect = Dialect.OPENAI_RESPONSES
        override suspend fun listModels(account: ProviderAccount): Outcome<List<RemoteModel>> = Outcome.Success(emptyList())
        override fun stream(request: InferenceRequest): Flow<InferenceEvent> = flow {
            requests += request
            emit(InferenceEvent.TextDelta("Seen."))
            emit(InferenceEvent.Completed(StopReason.END_TURN))
        }
        override suspend fun embed(request: EmbedRequest): Outcome<EmbedResult> = Outcome.Failure(KiraError.Policy("unused"))
    }

    private class Env(
        val store: KiraStore,
        val attachments: AttachmentStore,
        val spaceId: SpaceId,
        val chatId: ChatId,
        val engine: ConversationEngine,
        val requests: List<InferenceRequest>,
    )

    /** [routes] are (model id, can read images), added in priority order as main routes. */
    private suspend fun withEnv(routes: List<Pair<String, Boolean>>, block: suspend (Env) -> Unit) {
        val now = BundledCatalog.GENERATED_AT_MILLIS + 10_000L
        val dir = Files.createTempDirectory("kira-attach-test").toFile()
        val secrets = InMemorySecretStore()
        val opened = KiraStoreOpener(JvmEncryptedDriverFactory(dir), StoreKeyProvider(secrets), "0.1.0-test", clock = { now })
            .open() as StoreOpenResult.Opened
        val store = opened.store
        try {
            val clock = KiraClock { now }
            val accounts = AccountRepository(store, secrets)
            val routeRepo = RouteRepository(store)
            val acc = (accounts.addAccount("Fixture", Dialect.OPENAI_RESPONSES, AuthKind.API_KEY, "https://api.openai.com/v1", "sk-1") as Outcome.Success).value
            routes.forEachIndexed { index, (model, vision) ->
                routeRepo.addRoute(
                    acc.id, model, model, ModelRole.MAIN, priority = index,
                    capabilityOverrides = CapabilityOverrides(vision = vision, pdf = false),
                )
            }
            val catalog = CatalogService(pinnedPublicKey = null, clock = clock)
            val attachmentStore = AttachmentStore(store, opened.key, FileBlobStorage(dir.resolve("blobs")), clock = clock)
            val source = AttachmentSource { space, sha256 ->
                val meta = attachmentStore.getMetadata(sha256, space.value)
                    ?: return@AttachmentSource Outcome.Failure(KiraError.Storage("attachment missing"))
                attachmentStore.getBytes(sha256, space.value).map { StoredAttachment(meta.mime, it) }
            }
            val requests = mutableListOf<InferenceRequest>()
            val spaceId = SpaceId(store.spaces.list().first().id)
            val chatId = ChatId(store.chats.create(spaceId.value, "Files").id)
            coroutineScope {
                val engine = ConversationEngine(
                    store = store,
                    routeSelector = RouteSelector(accounts, routeRepo, catalog),
                    turnExecutor = DirectProviderTurnExecutor(DialectRegistry(listOf(RecordingPort(requests))), source),
                    usageService = UsageService(store, catalog, clock),
                    budgetGuard = BudgetGuard(store, clock),
                    scope = this,
                    clock = clock,
                    checkpointIntervalMillis = 10L,
                )
                block(Env(store, attachmentStore, spaceId, chatId, engine, requests))
            }
        } finally {
            store.close()
            dir.deleteRecursively()
        }
    }

    private suspend fun Env.put(mime: String, bytes: ByteArray): String =
        (attachments.put(spaceId.value, mime, bytes) as Outcome.Success).value.sha256

    @Test fun anImageAndATextFileReachTheModelWithTheMessage() = runTest {
        withEnv(listOf("vision-model" to true)) { env ->
            val image = byteArrayOf(0x47, 0x49, 0x46, 0x38, 0x39, 0x61, 1, 0, 1, 0)
            val imageSha = env.put("image/gif", image)
            val notesSha = env.put("text/markdown", "# Notes\nThe launch is on Tuesday.".encodeToByteArray())

            val sent = env.engine.send(
                env.spaceId, env.chatId, "What do these say?",
                attachments = listOf(
                    OutgoingAttachment(imageSha, "chart.gif", "image/gif"),
                    OutgoingAttachment(notesSha, "notes.md", "text/markdown"),
                ),
            )
            assertIs<Outcome.Success<SendResult>>(sent)
            env.engine.awaitTurn(env.chatId)

            val request = env.requests.single()
            val user = request.messages.last { it.role == MessageRole.USER }
            assertEquals(InferencePart.Text("What do these say?"), user.parts.first())
            val native = user.parts.filterIsInstance<InferencePart.Attachment>().single { it.mime == "image/gif" }
            val stored = (env.attachments.getBytes(imageSha, env.spaceId.value) as Outcome.Success).value
            assertContentEquals(stored, Base64.getDecoder().decode(native.base64Data))
            val inlined = user.parts.joinToString("\n") {
                when (it) {
                    is InferencePart.Text -> it.text
                    is InferencePart.Attachment -> it.extractedText.orEmpty()
                    else -> ""
                }
            }
            assertTrue("The launch is on Tuesday." in inlined, "the text file is given to the model: $inlined")

            // The stored message keeps the files, so history and search show them.
            val userRow = env.store.messages.list(env.chatId.value).first { it.role == "user" }
            val refs = env.store.messages.parts(userRow.id).filter { it.kind == "attachment" }.map { it.ref }
            assertEquals(listOf(imageSha, notesSha), refs)
        }
    }

    @Test fun aFileAloneCanBeSent() = runTest {
        withEnv(listOf("vision-model" to true)) { env ->
            val sha = env.put("text/plain", "only a file".encodeToByteArray())
            val sent = env.engine.send(env.spaceId, env.chatId, "", attachments = listOf(OutgoingAttachment(sha, "a.txt", "text/plain")))
            assertIs<Outcome.Success<SendResult>>(sent)
            env.engine.awaitTurn(env.chatId)
            assertEquals(1, env.requests.size)
        }
    }

    @Test fun automaticRoutingPicksAModelThatCanSeeTheImage() = runTest {
        withEnv(listOf("text-model" to false, "vision-model" to true)) { env ->
            val sha = env.put("image/gif", byteArrayOf(0x47, 0x49, 0x46, 0x38, 0x39, 0x61))
            env.engine.send(env.spaceId, env.chatId, "Describe", attachments = listOf(OutgoingAttachment(sha, "x.gif", "image/gif")))
            env.engine.awaitTurn(env.chatId)
            assertEquals("vision-model", env.requests.single().route.modelId)

            // A later text-only message goes back to the first model, which no longer has to read the old image.
            env.engine.send(env.spaceId, env.chatId, "Thanks")
            env.engine.awaitTurn(env.chatId)
            assertEquals("text-model", env.requests.last().route.modelId)
        }
    }

    @Test fun noModelThatCanReadTheFileFailsTheMessageClearly() = runTest {
        withEnv(listOf("text-model" to false)) { env ->
            val sha = env.put("image/gif", byteArrayOf(0x47, 0x49, 0x46, 0x38, 0x39, 0x61))
            val sent = env.engine.send(env.spaceId, env.chatId, "Describe", attachments = listOf(OutgoingAttachment(sha, "x.gif", "image/gif")))
            val failure = assertIs<Outcome.Failure>(sent)
            assertEquals(KiraError.InvalidRequest(ConversationEngine.ATTACHMENT_NOT_SUPPORTED), failure.error)
            assertTrue(env.requests.isEmpty(), "nothing is sent to a model that can't read the file")
            val userRow = env.store.messages.list(env.chatId.value).single { it.role == "user" }
            assertEquals(MessageState.FAILED.wire, userRow.state)
        }
    }
}

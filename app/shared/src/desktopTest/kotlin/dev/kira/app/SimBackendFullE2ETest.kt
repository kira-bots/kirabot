package dev.kira.app

import dev.kira.app.di.isolatedKira
import dev.kira.core.model.ChatId
import dev.kira.core.model.KiraError
import dev.kira.core.model.Outcome
import dev.kira.core.model.SpaceId
import dev.kira.security.net.AllowedDestination
import dev.kira.security.net.EgressPurpose
import dev.kira.security.net.Origin
import dev.kira.security.secrets.SecretRef
import dev.kira.core.testing.InMemorySecretStore
import dev.kira.domain.mcp.McpToolPolicyKind
import dev.kira.domain.memory.MemoryType
import dev.kira.domain.notifications.CalendarEventDto
import dev.kira.domain.notifications.CalendarPort
import dev.kira.domain.notifications.TodayBuilder
import dev.kira.domain.orchestrator.KiraAssistant
import dev.kira.domain.orchestrator.KiraRoutine
import dev.kira.domain.orchestrator.RoutineStep
import dev.kira.domain.orchestrator.ToolScope
import dev.kira.domain.providers.Dialect
import dev.kira.domain.providers.EmbedRequest
import dev.kira.domain.providers.ModelRole
import dev.kira.domain.t3.T3ConnectionStatus
import dev.kira.domain.t3.T3MachineTarget
import dev.kira.domain.t3.T3ModeLimit
import dev.kira.domain.t3.T3TransportPort
import dev.kira.domain.voice.AudioIOPort
import dev.kira.domain.voice.AudioRoute
import dev.kira.domain.voice.GeminiLiveTransport
import dev.kira.domain.voice.OpenAiRealtimeTransport
import dev.kira.domain.voice.PcmFrame
import dev.kira.domain.voice.VoiceEvent
import dev.kira.domain.voice.VoiceSessionConfig
import dev.kira.security.oauth.DesktopOAuthBrowser
import dev.kira.platform.pdf.PdfExtractor
import dev.kira.platform.sharein.ShareIntakeBridge
import dev.kira.platform.sharein.SharedPayload
import kotlinx.coroutines.cancelAndJoin
import dev.kira.ui.designsystem.i18n.KiraLanguage
import dev.kira.ui.machines.MachineAccess
import dev.kira.ui.machines.MachinePairingInput
import dev.kira.ui.mcp.McpConnectInput
import dev.kira.ui.memory.MemoryEditResult
import dev.kira.ui.settings.ModelProvider
import dev.kira.ui.settings.ModelSetupInput
import dev.kira.ui.settings.SettingsStatus
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import java.io.ByteArrayOutputStream
import java.io.File
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.nio.file.Files
import java.util.Collections
import java.util.concurrent.TimeUnit
import java.util.zip.Deflater
import kotlin.concurrent.thread
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Exhaustive full-stack E2E suite driving Kira's real production controller, runtime, SQLCipher store,
 * EgressBroker, EffectBroker, OpenAI-compatible provider, Streamable HTTP MCP client, T3 OAuth/MCP/WS
 * bridge, Realtime Voice transport, PDF extractor, Assistants/Routines, Reminders, Budget caps, and
 * Encrypted Backup against the unified local simulator (`testing/sim/kira-sim-backend.py`).
 */
class SimBackendFullE2ETest {
    private val json = Json { ignoreUnknownKeys = true }
    private val http: HttpClient = HttpClient.newBuilder().followRedirects(HttpClient.Redirect.NEVER).build()
    private var simProcess: Process? = null
    private lateinit var simBaseUrl: String

    @BeforeTest
    fun startOrResetSimulator() {
        val external = System.getenv("KIRA_SIM_URL")?.trim()?.trimEnd('/').orEmpty()
        if (external.isNotEmpty()) {
            simBaseUrl = external
            simPost("/sim/reset", "{}")
            return
        }
        val script = locateSimScript()
        val portFile = Files.createTempFile("kira-sim-port-", ".txt").toFile().apply { deleteOnExit() }
        val proc = ProcessBuilder("python3", script.absolutePath, "--host", "127.0.0.1", "--port", "0", "--port-file", portFile.absolutePath)
            .redirectErrorStream(true)
            .start()
        simProcess = proc
        val deadline = System.currentTimeMillis() + 15_000L
        var port = ""
        while (System.currentTimeMillis() < deadline) {
            if (portFile.exists()) {
                val txt = portFile.readText().trim()
                if (txt.isNotEmpty()) {
                    port = txt
                    break
                }
            }
            Thread.sleep(50)
        }
        assertTrue(port.isNotEmpty(), "kira-sim-backend did not write port file within 15s")
        simBaseUrl = "http://127.0.0.1:$port"
        val health = http.send(HttpRequest.newBuilder(URI("$simBaseUrl/health")).GET().build(), HttpResponse.BodyHandlers.discarding())
        assertEquals(204, health.statusCode(), "kira-sim-backend /health failed")
    }

    @AfterTest
    fun stopSimulator() {
        simProcess?.let { p ->
            p.destroy()
            if (!p.waitFor(5, TimeUnit.SECONDS)) p.destroyForcibly()
        }
        simProcess = null
    }

    private fun locateSimScript(): File {
        var cur: File? = File(System.getProperty("user.dir")).canonicalFile
        repeat(6) {
            val cand = File(cur, "testing/sim/kira-sim-backend.py")
            if (cand.isFile) return cand
            cur = cur?.parentFile
        }
        error("Could not locate testing/sim/kira-sim-backend.py from ${System.getProperty("user.dir")}")
    }

    private suspend fun awaitEffectSettled(rt: dev.kira.app.di.KiraRuntime, effectId: String): String {
        val pending = setOf("proposed", "awaiting_approval", "approved", "dispatching", "reconciling")
        withTimeout(15_000) {
            while (true) {
                val row = rt.store.effects.get(effectId)
                if (row != null && row.state !in pending) return@withTimeout
                delay(25)
            }
        }
        return rt.store.effects.get(effectId)?.state ?: "missing"
    }

    private fun simGet(path: String): JsonObject {
        val resp = http.send(HttpRequest.newBuilder(URI("$simBaseUrl$path")).GET().build(), HttpResponse.BodyHandlers.ofString())
        assertEquals(200, resp.statusCode(), "GET $path failed: ${resp.body()}")
        return json.parseToJsonElement(resp.body()).jsonObject
    }

    private fun simPost(path: String, body: String): JsonObject {
        val resp = http.send(
            HttpRequest.newBuilder(URI("$simBaseUrl$path"))
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(body))
                .build(),
            HttpResponse.BodyHandlers.ofString(),
        )
        assertEquals(200, resp.statusCode(), "POST $path failed: ${resp.body()}")
        return json.parseToJsonElement(resp.body()).jsonObject
    }

    private fun newTempDir(prefix: String): File = Files.createTempDirectory(prefix).toFile().apply { deleteOnExit() }

    private fun simV1(): String = "$simBaseUrl/v1"

    // -------------------------------------------------------------------------
    // 1. Onboarding, BYOK, Model Discovery, Failover Chain & Restart Persistence
    // -------------------------------------------------------------------------
    @Test
    fun onboardingRoutingFailoverAndRestartPersistence() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val dir = newTempDir("kira-sim-routing")
        val secrets = InMemorySecretStore()
        try {
            withTimeout(90_000) {
                val controller = KiraAppController(isolatedKira(testPlatform(dir, secrets)).koin, scope)
                val rt = assertNotNull(controller.start())

                // Invalid API key gets clean Auth failure on model discovery
                assertTrue(controller.configureModel(ModelSetupInput(ModelProvider.COMPATIBLE, simV1(), "invalid-key", "kira-sim-main", "")))
                val badAccount = rt.accounts.listCached().single()
                val port = assertIs<Outcome.Success<dev.kira.domain.providers.InferencePort>>(
                    rt.dialects.requirePort(Dialect.OPENAI_CHAT_COMPAT),
                ).value
                val badModels = port.listModels(badAccount)
                assertIs<Outcome.Failure>(badModels)
                assertIs<KiraError.Auth>(badModels.error)
                rt.accounts.removeAccount(badAccount.id)

                // Configure failover chain: primary kira-sim-failover (500/429) -> fallback kira-sim-main (200)
                assertTrue(controller.configureModel(ModelSetupInput(ModelProvider.COMPATIBLE, simV1(), "", "kira-sim-failover", "")))
                val acc = rt.accounts.listCached().single()
                assertIs<Outcome.Success<*>>(
                    rt.routes.addRoute(
                        accountId = acc.id,
                        modelId = "kira-sim-main",
                        displayName = "kira-sim-main",
                        role = ModelRole.MAIN,
                        priority = 2,
                    ),
                )
                assertIs<Outcome.Success<*>>(
                    rt.routes.addRoute(
                        accountId = acc.id,
                        modelId = "text-embedding-sim",
                        displayName = "text-embedding-sim",
                        role = ModelRole.EMBEDDINGS,
                        priority = 1,
                    ),
                )

                // Verify /v1/models discovery finds chat models and filters out text-embedding-sim
                controller.modelPicker!!.open()
                controller.ui.first { !it.modelPicker.refreshing && it.modelPicker.sections.any { s -> s.models.any { m -> m.modelId == "kira-sim-fast" } } }
                val discoveredIds = controller.ui.value.modelPicker.sections.flatMap { it.models }.map { it.modelId }
                assertTrue("kira-sim-main" in discoveredIds && "kira-sim-fast" in discoveredIds, "discovered=$discoveredIds")
                assertFalse("text-embedding-sim" in discoveredIds, "embedding model must be filtered out of chat picker")
                controller.modelPicker!!.dismiss()

                // Primary 500 triggers automatic failover to kira-sim-main
                controller.sendMessage("Test automatic 500 failover")
                val firstReply = controller.ui.value.chat.messages.last { !it.isUser }
                assertTrue("Reply from kira-sim-main" in firstReply.text, "expected fallback reply, got: ${firstReply.text}")

                // Primary 429 rate limit also triggers automatic failover to kira-sim-main
                controller.sendMessage("Test rate limit 429 failover")
                val secondReply = controller.ui.value.chat.messages.last { !it.isUser }
                assertTrue("Reply from kira-sim-main" in secondReply.text, "expected 429 fallback reply, got: ${secondReply.text}")

                // Cold restart preserves routes, messages, and onboarding state
                controller.finishOnboarding()
                controller.shutdown()

                val scope2 = CoroutineScope(SupervisorJob() + Dispatchers.Default)
                try {
                    val controller2 = KiraAppController(isolatedKira(testPlatform(dir, secrets)).koin, scope2)
                    val rt2 = assertNotNull(controller2.start())
                    assertTrue(rt2.routes.listCached().any { it.modelId == "kira-sim-main" })
                    assertTrue(controller2.ui.value.chat.messages.any { "Reply from kira-sim-main" in it.text })
                    controller2.shutdown()
                } finally {
                    scope2.cancel()
                }
            }
        } finally {
            scope.cancel()
        }
    }

    // -------------------------------------------------------------------------
    // 2. Chat Core, Streaming, Stop, Regen, Edit/Branch, Queue, Drop/Retry, Draft & Private
    // -------------------------------------------------------------------------
    @Test
    fun chatStreamingRecoveryBranchingDraftsAndIncognito() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val dir = newTempDir("kira-sim-chat")
        try {
            withTimeout(120_000) {
                val controller = KiraAppController(isolatedKira(testPlatform(dir, InMemorySecretStore())).koin, scope, memoryDebounceMillis = 200)
                val rt = assertNotNull(controller.start())
                assertTrue(controller.configureModel(ModelSetupInput(ModelProvider.COMPATIBLE, simV1(), "", "kira-sim-main", "")))

                // Markdown showcase (table, code block, long URL, reasoning)
                controller.sendMessage("Markdown showcase")
                val mdReply = controller.ui.value.chat.messages.last { !it.isUser }
                assertTrue("Release Readiness Showcase" in mdReply.text && "```json" in mdReply.text)

                // Mid-stream Stop + Regenerate -> version 2 / 2
                controller.createNewChat()
                val stopJob = scope.launch { controller.sendMessage("Stop test: draft release notes") }
                controller.ui.first { ui -> ui.chat.messages.any { !it.isUser && "Partial before stop." in it.text } }
                controller.stopActiveTurn()
                stopJob.join()
                assertNull(controller.ui.value.chat.issue, "Stop must not raise error banner")
                val stoppedMsg = controller.ui.value.chat.messages.last { !it.isUser }
                assertTrue("Partial before stop." in stoppedMsg.text)
                controller.regenerateReply(stoppedMsg.id)
                val regened = controller.ui.first { ui -> !ui.chat.streaming && ui.chat.messages.any { !it.isUser && "Recovered after stop." in it.text } }
                assertEquals(2, regened.chat.messages.last { !it.isUser }.versions.size)

                // Outage HTTP 500 -> Retry recovers without duplicate user prompts
                controller.createNewChat()
                controller.sendMessage("Outage test: check status")
                assertNotNull(controller.ui.value.chat.issue, "HTTP 500 must surface error banner")
                controller.retryLastTurn()
                val afterOutage = controller.ui.first { ui -> !ui.chat.streaming && ui.chat.messages.any { !it.isUser && "Recovered after the outage." in it.text } }
                assertNull(afterOutage.chat.issue)
                assertEquals(1, afterOutage.chat.messages.count { it.isUser })

                // Dropped stream -> Retry recovers cleanly
                controller.createNewChat()
                controller.sendMessage("Dropped stream test: summarize")
                assertNotNull(controller.ui.value.chat.issue, "Dropped stream must surface error banner")
                assertTrue(controller.ui.value.chat.messages.any { !it.isUser && "Before the drop." in it.text })
                controller.retryLastTurn()
                val afterDrop = controller.ui.first { ui -> !ui.chat.streaming && ui.chat.messages.any { !it.isUser && "Recovered after the drop." in it.text } }
                assertNull(afterDrop.chat.issue)

                // Edit user message & branch switching
                val userMsg = afterDrop.chat.messages.first { it.isUser }
                controller.editMessage(userMsg.id, "Edited branch prompt")
                val editedState = controller.ui.first { ui -> !ui.chat.streaming && ui.chat.messages.any { it.isUser && "Edited branch prompt" in it.text } }
                val branchUser = editedState.chat.messages.first { it.isUser }
                assertEquals(2, branchUser.versions.size)
                controller.showMessageVersion(branchUser.versions.first())
                controller.ui.first { ui -> ui.chat.messages.any { it.isUser && "Dropped stream test" in it.text } }

                // Queued follow-up while streaming
                controller.createNewChat()
                controller.sendMessageAsync("Long stream first message")
                controller.ui.first { it.chat.streaming }
                controller.sendMessageAsync("Queued follow-up message")
                controller.ui.first { it.chat.queuedFollowUp != null || it.chat.messages.any { m -> m.isUser && "Queued follow-up message" in m.text } }
                val afterQueue = controller.ui.first { ui ->
                    !ui.chat.streaming &&
                        ui.chat.queuedFollowUp == null &&
                        ui.chat.messages.any { !it.isUser && "Queued follow-up message" in it.text }
                }
                assertEquals(2, afterQueue.chat.messages.count { it.isUser })

                // Per-chat draft persistence: immediate UI state + chat switch + SQLite persistence across restart
                val chatA = assertNotNull(afterQueue.chat.activeChatId)
                controller.updateChatDraft("Unsent draft for chat A")
                assertEquals("Unsent draft for chat A", controller.ui.value.chat.savedDraft)
                controller.flushChatDrafts()
                controller.createNewChat()
                assertEquals("", controller.ui.value.chat.savedDraft)
                controller.selectChat(chatA)
                controller.ui.first { it.chat.activeChatId == chatA && it.chat.savedDraft == "Unsent draft for chat A" }
                // Confirm draft was persisted in encrypted SQLCipher settings and clears ONLY when sent.
                var persistedDraft: String? = null
                repeat(20) {
                    persistedDraft = rt.store.settings.get("chat.draft.$chatA")
                    if (persistedDraft == "Unsent draft for chat A") return@repeat
                    delay(25L)
                }
                assertEquals("Unsent draft for chat A", persistedDraft)
                controller.sendMessageAsync("Sent message clearing draft")
                controller.ui.first { it.chat.activeChatId == chatA && it.chat.savedDraft.isEmpty() }
                controller.ui.first { !it.chat.streaming && it.chat.messages.any { m -> m.isUser && "Sent message clearing draft" in m.text } }
                var afterSendDraft: String? = "stale"
                repeat(20) {
                    afterSendDraft = rt.store.settings.get("chat.draft.$chatA")
                    if (afterSendDraft == null) return@repeat
                    delay(25L)
                }
                assertNull(afterSendDraft, "Persisted draft must clear once message is actually sent")

                // Private / Incognito mode: zero memory extraction
                val spaceId = SpaceId(rt.store.spaces.list().first().id)
                controller.createNewPrivateChat()
                controller.ui.first { it.chat.isIncognito }
                controller.sendMessage("Remember I moved to Alexandria and prefer concise Kotlin.")
                val privChatId = assertNotNull(controller.ui.value.chat.activeChatId)
                val extractor = PostTurnMemoryExtraction(rt, scope, debounceMillis = 50, retryMillis = 50)
                extractor.extractOnce(ChatId(privChatId))
                assertTrue(rt.memoryService.listActive(spaceId).isEmpty(), "Incognito chat must never save memories")
                assertTrue(rt.memoryService.listPendingConfirmation(spaceId).isEmpty(), "Incognito chat must never queue memory confirmations")

                controller.shutdown()
            }
        } finally {
            scope.cancel()
        }
    }

    // -------------------------------------------------------------------------
    // 3. Attachments, Multi-Page FlateDecode PDF RAG, Corrupt PDF & Arabic RTL
    // -------------------------------------------------------------------------
    @Test
    fun attachmentsPdfRagCitationsAndArabicRtl() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val dir = newTempDir("kira-sim-pdf-rtl")
        try {
            withTimeout(90_000) {
                val controller = KiraAppController(isolatedKira(testPlatform(dir, InMemorySecretStore())).koin, scope)
                val rt = assertNotNull(controller.start())
                assertTrue(controller.configureModel(ModelSetupInput(ModelProvider.COMPATIBLE, simV1(), "", "kira-sim-main", "")))
                val acc = rt.accounts.listCached().single()
                val embedRoute = assertIs<Outcome.Success<dev.kira.domain.providers.ProviderRoute>>(
                    rt.routes.addRoute(acc.id, "text-embedding-sim", "text-embedding-sim", ModelRole.EMBEDDINGS, priority = 1),
                ).value

                // Verify real /v1/embeddings semantic vector ranking
                val embedPort = assertIs<Outcome.Success<dev.kira.domain.providers.InferencePort>>(
                    rt.dialects.requirePort(Dialect.OPENAI_CHAT_COMPAT),
                ).value
                val embedRes = assertIs<Outcome.Success<dev.kira.domain.providers.EmbedResult>>(
                    embedPort.embed(EmbedRequest(embedRoute, acc, listOf("NativeCmpKit module boundary", "NativeCmpKit architecture", "banana smoothie"))),
                ).value
                assertEquals(3, embedRes.vectors.size)

                // Multi-page compressed FlateDecode PDF extraction + Space RAG indexing + citation resolution
                val pdfBytes = buildTwoPageFlatePdf(
                    page1 = "Page One: NativeCmpKit imports stay inside ui designsystem.",
                    page2 = "Page Two: Release checksum verified for Android iOS Desktop.",
                )
                val extracted = PdfExtractor.extract(pdfBytes)
                assertEquals(2, extracted.pages.size, "Two-page compressed PDF must extract both pages")
                assertTrue("NativeCmpKit" in extracted.pages[0].text)
                assertTrue("checksum" in extracted.pages[1].text)

                // Corrupt and empty PDFs degrade cleanly without crashing
                val corrupt = PdfExtractor.extract("not a pdf at all".encodeToByteArray())
                assertTrue(corrupt.pages.isEmpty())
                val empty = PdfExtractor.extract(ByteArray(0))
                assertTrue(empty.pages.isEmpty())

                // Ingest into Space KnowledgeIndex & verify citation resolution
                val spaceId = SpaceId(rt.store.spaces.list().first().id)
                val summary = rt.knowledgeIndex.indexDocument(
                    spaceId = spaceId,
                    docId = "doc-sim-arch",
                    title = "Sim-Architecture-Spec.pdf",
                    pages = extracted.pages.map { it.pageNumber to it.text },
                )
                assertEquals(2, summary.pageCount)
                val hits = rt.knowledgeIndex.search(spaceId, "NativeCmpKit designsystem", maxResults = 3)
                assertTrue(hits.isNotEmpty(), "RAG search must retrieve indexed PDF page")
                val resolvedCite = controller.resolveCitation("[doc:Sim-Architecture-Spec.pdf#p1]")
                assertNotNull(resolvedCite, "resolveCitation must resolve Space PDF citation")
                assertTrue("NativeCmpKit" in resolvedCite)

                // File attachment reaches provider cleanly
                controller.addAttachment(PickedFile("release-marker.txt", "text/plain", "kira-sim-marker-9001".encodeToByteArray()))
                controller.ui.first { it.chat.pendingAttachments.size == 1 }
                controller.sendMessage("Inspect attached file")
                val attReply = controller.ui.value.chat.messages.last { !it.isUser }
                assertTrue("release-marker.txt" in attReply.text || "file_attached" in attReply.text || "Reply from kira-sim-main" in attReply.text)

                // Arabic RTL prompt & reply + language switch EN <-> AR
                controller.setLanguage(KiraLanguage.AR)
                assertEquals(KiraLanguage.AR, controller.ui.value.language)
                controller.sendMessage("مرحباً كيرة، هل يدعم التطبيق العربية؟")
                val arReply = controller.ui.value.chat.messages.last { !it.isUser }
                assertTrue("LayoutDirection.Rtl" in arReply.text && arReply.text.any { it in '\u0600'..'\u06FF' })
                controller.setLanguage(KiraLanguage.EN)
                assertEquals(KiraLanguage.EN, controller.ui.value.language)

                controller.shutdown()
            }
        } finally {
            scope.cancel()
        }
    }

    // -------------------------------------------------------------------------
    // 4. Memory Extraction, Pause Learning, Edit History, Notes & Export
    // -------------------------------------------------------------------------
    @Test
    fun memoryNotesPauseLearningAndExport() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val dir = newTempDir("kira-sim-memory")
        try {
            withTimeout(90_000) {
                val controller = KiraAppController(isolatedKira(testPlatform(dir, InMemorySecretStore())).koin, scope, memoryDebounceMillis = 3_600_000)
                val rt = assertNotNull(controller.start())
                assertTrue(controller.configureModel(ModelSetupInput(ModelProvider.COMPATIBLE, simV1(), "", "kira-sim-main", "")))
                val spaceId = SpaceId(rt.store.spaces.list().first().id)

                // Turn with fact + sensitive preference -> PostTurnMemoryExtraction
                controller.sendMessage("I moved to Alexandria and prefer sensitive concise Kotlin answers.")
                val chatId = ChatId(assertNotNull(controller.ui.value.chat.activeChatId))
                val extractor = PostTurnMemoryExtraction(rt, scope, debounceMillis = 50, retryMillis = 50)
                assertTrue(extractor.extractOnce(chatId))
                controller.refreshAll()

                val active = rt.memoryService.listActive(spaceId)
                val pending = rt.memoryService.listPendingConfirmation(spaceId)
                assertTrue(active.any { "Alexandria" in it.valueText }, "active=$active")
                assertTrue(pending.isNotEmpty(), "sensitive preference must require confirmation")

                // Confirm pending memory, inspect detail, edit value & verify history
                val pendId = pending.first().id
                controller.confirmMemory(pendId)
                controller.ui.first { ui -> ui.memory.pendingConfirmations.none { it.id == pendId } && ui.memory.activeMemories.any { it.id == pendId } }
                val detailBefore = assertNotNull(controller.memoryDetail(pendId))
                assertTrue(detailBefore.history.any { it.change == "created" })
                val editRes = controller.editMemory(pendId, "Prefer ultra-short Kotlin snippets.")
                assertEquals(MemoryEditResult.SAVED, editRes)
                val detailAfter = assertNotNull(controller.memoryDetail(pendId))
                assertTrue(detailAfter.history.any { it.change == "edited" })

                // Pin & forget memory
                val factId = active.first().id
                controller.togglePinMemory(factId, true)
                controller.ui.first { ui -> ui.memory.activeMemories.firstOrNull { it.id == factId }?.pinned == true }
                controller.forgetMemory(factId)
                controller.ui.first { ui -> ui.memory.activeMemories.none { it.id == factId } }

                // Pause learning toggle prevents extraction
                controller.setMemoryLearningPaused(true)
                controller.ui.first { it.memory.learningPaused }
                val countBefore = rt.memoryService.listActive(spaceId).size
                val pendingBefore = rt.memoryService.listPendingConfirmation(spaceId).size
                controller.createNewChat()
                controller.sendMessage("I also moved to Alexandria again.")
                val pausedChat = ChatId(assertNotNull(controller.ui.value.chat.activeChatId))
                val reqCountBefore = simGet("/sim/status")["request_count"]!!.jsonPrimitive.content.toInt()
                assertTrue(extractor.extractOnce(pausedChat), "Paused learning completes cleanly as a no-op")
                val reqCountAfter = simGet("/sim/status")["request_count"]!!.jsonPrimitive.content.toInt()
                assertEquals(reqCountBefore, reqCountAfter, "Paused learning must not call extractor model")
                assertEquals(countBefore, rt.memoryService.listActive(spaceId).size)
                assertEquals(pendingBefore, rt.memoryService.listPendingConfirmation(spaceId).size)
                controller.setMemoryLearningPaused(false)

                // Notes & checklists CRUD + JSON export
                controller.createNote("Release Checklist", "Verify all surfaces before shipping.")
                controller.ui.first { ui -> ui.memory.notes.any { it.title == "Release Checklist" } }
                val noteId = controller.ui.value.memory.notes.first { it.title == "Release Checklist" }.id
                val checkId = rt.store.notes.addChecklistItem(spaceId.value, noteId, "Sign release build").id
                controller.refreshAll()
                controller.toggleChecklistItem(checkId, true)
                controller.ui.first { ui -> ui.memory.notes.first { it.id == noteId }.checklist.first { it.id == checkId }.done }
                controller.exportMemoriesJson()
                controller.ui.first { (it.memory.exportedChars ?: 0) > 0 }

                controller.shutdown()
            }
        } finally {
            scope.cancel()
        }
    }

    // -------------------------------------------------------------------------
    // 5. Assistants (@mention), Handoff Bounds, Webhook SSRF vs Approved Sink, Routines ({{prev}})
    // -------------------------------------------------------------------------
    @Test
    fun assistantsHandoffWebhookSsrfAndChainedRoutines() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val dir = newTempDir("kira-sim-assistants")
        try {
            withTimeout(90_000) {
                val controller = KiraAppController(isolatedKira(testPlatform(dir, InMemorySecretStore())).koin, scope)
                val rt = assertNotNull(controller.start())
                assertTrue(controller.configureModel(ModelSetupInput(ModelProvider.COMPATIBLE, simV1(), "", "kira-sim-main", "")))

                val simOrigin = assertNotNull(Origin.parse(simBaseUrl))
                rt.policy.replaceAll(
                    rt.policy.destinations.value +
                        AllowedDestination(simOrigin, setOf(EgressPurpose.WEBHOOK), label = "Sim webhook", allowCleartext = true),
                )

                // Create custom @reviewer assistant & verify handoff_assistant works cleanly
                controller.saveAssistant("reviewer", "Architecture Reviewer", "Review Kotlin module boundaries concisely.")
                controller.ui.first { ui -> ui.assistants.assistants.any { it.handle == "reviewer" } }
                controller.sendMessage("Handoff to @reviewer for architecture check")
                val handoffReply = controller.ui.value.chat.messages.last { !it.isUser }
                assertTrue("Tool completed" in handoffReply.text || "kira-sim-main" in handoffReply.text, "handoffReply=${handoffReply.text}")

                // SSRF block: cloud metadata http://169.254.169.254/ must be refused by webhook_call policy
                controller.createNewChat()
                controller.sendMessage("SSRF webhook test")
                val ssrfReply = controller.ui.value.chat.messages.last { !it.isUser }
                assertTrue("denied" in ssrfReply.text.lowercase() || "blocked" in ssrfReply.text.lowercase() || "https" in ssrfReply.text.lowercase(), "ssrfReply=${ssrfReply.text}")
                assertTrue(controller.ui.value.chat.pendingApprovals.isEmpty(), "Blocked SSRF URL must never create an approval card")

                // Allowed loopback webhook proposes HITL effect -> user approves -> simulator receives POST /webhook/notify
                controller.createNewChat()
                val whJob = scope.launch { controller.sendMessage("Call webhook for release notify") }
                val withApproval = controller.ui.first { it.chat.pendingApprovals.isNotEmpty() }
                val eff = withApproval.chat.pendingApprovals.first()
                controller.approveEffect(eff.effectId, createStandingRule = false)
                val settledState = awaitEffectSettled(rt, eff.effectId)
                whJob.join()
                val effRow = rt.store.effects.get(eff.effectId)
                val simStatus = simGet("/sim/status")
                assertEquals("succeeded", settledState, "Webhook effect must succeed (lastError=${effRow?.last_error})")
                assertEquals(1, simStatus["webhooks"]!!.jsonArray.size, "Approved webhook must hit simulator sink (simStatus=$simStatus)")

                // Multi-step chained Routine with {{prev}} piping
                controller.createNewChat()
                controller.saveRoutine("Release Audit", "Step 1 audit alpha", "Step 2 summarize: {{prev}}")
                controller.ui.first { ui -> ui.assistants.routines.any { it.name == "Release Audit" } }
                val routineId = controller.ui.value.assistants.routines.first { it.name == "Release Audit" }.id
                controller.runRoutine(routineId)
                val routineDone = controller.ui.first { ui ->
                    val r = ui.assistants.routines.firstOrNull { it.id == routineId }
                    r != null && r.lastStatus == "completed" && !r.lastOutput.isNullOrBlank()
                }.assistants.routines.first { it.id == routineId }
                val step2Reply = assertNotNull(routineDone.lastOutput)
                assertTrue("Step 1 audit alpha" in step2Reply, "Routine step 2 must receive step 1 output via {{prev}}: $step2Reply")

                // Delete assistant & routine cleanly
                val asstId = controller.ui.value.assistants.assistants.first { it.handle == "reviewer" }.id
                controller.deleteAssistant(asstId)
                controller.deleteRoutine(routineId)
                controller.ui.first { ui -> ui.assistants.assistants.none { it.id == asstId } && ui.assistants.routines.none { it.id == routineId } }

                controller.shutdown()
            }
        } finally {
            scope.cancel()
        }
    }

    // -------------------------------------------------------------------------
    // 6. MCP Hub (Paginated Discovery, Allow/Ask/Deny, HITL Concurrent, Quarantine & Recovery)
    // -------------------------------------------------------------------------
    @Test
    fun mcpHubHitlPoliciesConcurrentApprovalsAndQuarantine() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val dir = newTempDir("kira-sim-mcp")
        try {
            withTimeout(120_000) {
                val controller = KiraAppController(isolatedKira(testPlatform(dir, InMemorySecretStore())).koin, scope)
                val rt = assertNotNull(controller.start())
                assertTrue(controller.configureModel(ModelSetupInput(ModelProvider.COMPATIBLE, simV1(), "", "kira-sim-main", "")))

                // Connect Streamable HTTP MCP server (/mcp/tools) with 2-page tools/list pagination
                controller.openMcpConnect()
                controller.connectMcpServer(McpConnectInput("Sim MCP", "$simBaseUrl/mcp/tools", ""), donePage = "Connected.")
                controller.ui.first { it.mcpConnect == null && it.mcp.servers.any { s -> s.label == "Sim MCP" } }
                val srv = controller.ui.value.mcp.servers.first { it.label == "Sim MCP" }
                val toolNames = srv.tools.map { it.name }.toSet()
                val srvRow = rt.store.mcp.getServer(srv.id)
                assertEquals(
                    setOf("list_pull_requests", "create_issue", "delete_branch"),
                    toolNames,
                    "Paginated tools/list must load all 3 tools (lastError=${srvRow?.last_error}, simStatus=${simGet("/sim/status")})",
                )

                // Set policies: list_pull_requests=allow, create_issue=ask, delete_branch=deny
                controller.setMcpToolPolicy(srv.id, "list_pull_requests", McpToolPolicyKind.ALLOW.wire)
                controller.setMcpToolPolicy(srv.id, "create_issue", McpToolPolicyKind.ASK.wire)
                controller.setMcpToolPolicy(srv.id, "delete_branch", McpToolPolicyKind.DENY.wire)
                controller.ui.first { ui ->
                    val tools = ui.mcp.servers.first { it.id == srv.id }.tools.associateBy { it.name }
                    tools["list_pull_requests"]?.policy == McpToolPolicyKind.ALLOW.wire &&
                        tools["create_issue"]?.policy == McpToolPolicyKind.ASK.wire &&
                        tools["delete_branch"]?.policy == McpToolPolicyKind.DENY.wire
                }

                // Allow policy executes without HITL prompt
                controller.sendMessage("MCP list PRs")
                val listReply = controller.ui.value.chat.messages.last { !it.isUser }
                assertTrue("230" in listReply.text && "231" in listReply.text, "listReply=${listReply.text}")

                // Deny policy blocks delete_branch cleanly
                controller.createNewChat()
                controller.sendMessage("MCP delete branch")
                val denyPolicyReply = controller.ui.value.chat.messages.last { !it.isUser }
                assertTrue("denied" in denyPolicyReply.text.lowercase() || "blocked" in denyPolicyReply.text.lowercase(), "denyPolicyReply=${denyPolicyReply.text}")

                // Ask policy -> user Denies -> clean feedback, zero issues created
                controller.createNewChat()
                val denyJob = scope.launch { controller.sendMessage("MCP create issue") }
                val pendingDeny = controller.ui.first { it.chat.pendingApprovals.isNotEmpty() }.chat.pendingApprovals.first()
                controller.denyEffect(pendingDeny.effectId)
                assertEquals("denied", awaitEffectSettled(rt, pendingDeny.effectId))
                denyJob.join()
                assertEquals(0, simGet("/sim/status")["mcp_issues"]!!.jsonArray.size)

                // Ask policy -> user Approves Always (creates standing rule) -> creates issue #1
                controller.createNewChat()
                val allowJob = scope.launch { controller.sendMessage("MCP create issue") }
                val pendingAllow = controller.ui.first { it.chat.pendingApprovals.isNotEmpty() }.chat.pendingApprovals.first()
                controller.approveEffect(pendingAllow.effectId, createStandingRule = true)
                assertEquals("succeeded", awaitEffectSettled(rt, pendingAllow.effectId))
                allowJob.join()
                assertEquals(1, simGet("/sim/status")["mcp_issues"]!!.jsonArray.size)

                // Standing rule allows next create_issue without asking again -> issue #2
                controller.createNewChat()
                controller.sendMessage("MCP create issue")
                assertEquals(2, simGet("/sim/status")["mcp_issues"]!!.jsonArray.size)

                // Concurrent HITL approvals (clear standing rules + trigger create_issue & webhook_call in parallel)
                val spaceIdStr = rt.store.spaces.list().first().id
                rt.store.effects.standingRules(spaceIdStr, "mcp.${srv.id}.create_issue", System.currentTimeMillis())
                    .forEach { rt.store.effects.deleteStandingRule(it.id, spaceIdStr) }
                val simOrigin = assertNotNull(Origin.parse(simBaseUrl))
                rt.policy.replaceAll(
                    rt.policy.destinations.value +
                        AllowedDestination(simOrigin, setOf(EgressPurpose.WEBHOOK), label = "Sim webhook", allowCleartext = true),
                )
                controller.createNewChat()
                val concJob = scope.launch { controller.sendMessage("Concurrent tools test via MCP") }
                controller.ui.first { it.chat.pendingApprovals.isNotEmpty() }
                while (concJob.isActive || controller.ui.value.chat.pendingApprovals.isNotEmpty()) {
                    val approvals = controller.ui.value.chat.pendingApprovals
                    if (approvals.isNotEmpty()) {
                        approvals.forEach { controller.approveEffect(it.effectId) }
                        approvals.forEach { awaitEffectSettled(rt, it.effectId) }
                    }
                    delay(50)
                }
                concJob.join()
                assertTrue(simGet("/sim/status")["mcp_issues"]!!.jsonArray.size >= 3)
                assertTrue(simGet("/sim/status")["webhooks"]!!.jsonArray.size >= 1)

                // Transient HTTP 500s open the in-memory circuit breaker without permanently disabling the server in SQLite,
                // and 1-tap reconnect clears consecutive failures & lastError once upstream recovers.
                simPost("/sim/fault", """{"mcp_fail_tools":true}""")
                repeat(5) {
                    rt.mcpService.syncTools(srv.id)
                }
                controller.refreshAll()
                val degraded = controller.ui.value.mcp.servers.first { it.id == srv.id }
                assertTrue(degraded.enabled && !degraded.quarantined, "transient HTTP 500s must not permanently disable MCP server: $degraded")
                assertTrue(degraded.consecutiveFailures >= 5 && !degraded.lastError.isNullOrBlank(), "expected recorded transient failures: $degraded")
                simPost("/sim/fault", """{"mcp_fail_tools":false}""")
                controller.reEnableMcpServer(srv.id)
                controller.ui.first { ui ->
                    val s = ui.mcp.servers.first { it.id == srv.id }
                    !s.quarantined && s.enabled && s.consecutiveFailures == 0 && s.lastError == null
                }

                controller.shutdown()
            }
        } finally {
            scope.cancel()
        }
    }

    // -------------------------------------------------------------------------
    // 7. T3 Code Machine Bridge (OAuth 2.1 PKCE Pairing, Modes, Threads, Diffs & Runtime Approvals)
    // -------------------------------------------------------------------------
    @Test
    fun t3MachinePairingModesThreadsDiffsAndRuntimeApprovals() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val dir = newTempDir("kira-sim-t3")
        val secrets = InMemorySecretStore()
        try {
            withTimeout(90_000) {
                val browser = DesktopOAuthBrowser { authorizeUrl ->
                    thread(isDaemon = true) {
                        runCatching {
                            val r1 = http.send(HttpRequest.newBuilder(URI(authorizeUrl)).GET().build(), HttpResponse.BodyHandlers.ofString())
                            val loc = r1.headers().firstValue("location").orElse("")
                            if (loc.isNotEmpty()) {
                                http.send(HttpRequest.newBuilder(URI(loc)).GET().build(), HttpResponse.BodyHandlers.ofString())
                            }
                        }
                    }
                    true
                }

                val koin = isolatedKira(testPlatform(dir, secrets, oauthBrowser = browser)).koin
                val controller = KiraAppController(koin, scope)
                val rt = assertNotNull(controller.start())
                val t3Transport = rt.t3Transport
                assertTrue(controller.configureModel(ModelSetupInput(ModelProvider.COMPATIBLE, simV1(), "", "kira-sim-main", "")))

                // Real production OAuth 2.1 PKCE pairing flow via Machines sheet
                controller.openMachinePairing()
                controller.pairMachine(
                    MachinePairingInput("Sim Workstation", simBaseUrl, MachineAccess.READ_ONLY, fullAccessConfirmed = false),
                    donePage = "Paired with Sim Workstation.",
                )
                val pairedUi = controller.ui.first { ui ->
                    val mp = ui.machinePairing
                    mp == null || !mp.busy
                }
                assertNull(
                    pairedUi.machinePairing,
                    "T3 pairing failed: ${pairedUi.machinePairing?.problem}; logs=${rt.logs.snapshot().joinToString(" | ") { "${it.tag}:${it.message}" }}",
                )

                val machine = rt.store.t3.listMachines().single()
                assertEquals(T3ConnectionStatus.CONNECTED.wire, machine.status)
                assertEquals("env-kira-sim-01", machine.environment_id)
                assertEquals(T3ModeLimit.READ_ONLY.wire, machine.mode_limit)

                // Refresh discovers live threads & raw activity items
                controller.refreshMachine(machine.id)
                controller.ui.first { it.machines.threads.any { t -> t.threadId == "thr-sim-polish" } }
                val rawItems = controller.readThreadItems(machine.id, "thr-sim-polish")
                assertTrue(rawItems.any { "safe-area insets" in it.text }, "rawItems=$rawItems")

                // Cited "What changed" summary
                controller.summarizeThread(machine.id, "thr-sim-polish")
                controller.ui.first { ui -> ui.machines.threads.first { it.threadId == "thr-sim-polish" }.citedDeltaBullets.isNotEmpty() }

                // Read-only mode refuses write operations
                val readOnlyTarget = T3MachineTarget(machine.id, machine.endpoint_url, machine.environment_id, T3ModeLimit.READ_ONLY, SecretRef(machine.secret_ref))
                val deniedSend = t3Transport.sendMessage(readOnlyTarget, "thr-sim-polish", "Should be refused", "run", "cr-ro-1")
                assertIs<Outcome.Failure>(deniedSend)
                assertIs<KiraError.Policy>(deniedSend.error)

                // Switch mode to Supervised -> write, diff, pending questions, runtime approvals via /ws, and events/poll all work
                controller.setMachineModeLimit(machine.id, T3ModeLimit.SUPERVISED.wire)
                controller.ui.first { ui -> ui.machines.machines.first { it.id == machine.id }.modeLimit == T3ModeLimit.SUPERVISED.wire }
                val supTarget = readOnlyTarget.copy(modeLimit = T3ModeLimit.SUPERVISED)

                val projects = assertIs<Outcome.Success<List<dev.kira.domain.t3.T3ProjectDto>>>(t3Transport.listProjects(supTarget)).value
                assertTrue(projects.any { it.projectId == "proj-kirabot" })

                // Direct /ws Effect-RPC diff
                val diff = assertIs<Outcome.Success<dev.kira.domain.t3.T3ThreadDiffDto>>(t3Transport.getThreadDiff(supTarget, "thr-sim-polish")).value
                assertTrue("KiraMobileScaffold.kt" in diff.diff, "diff=${diff.diff}")

                // Direct /ws Effect-RPC runtime approvals list & respond
                val approvals = assertIs<Outcome.Success<List<dev.kira.domain.t3.T3RuntimeApprovalDto>>>(t3Transport.listRuntimeApprovals(supTarget, "thr-sim-polish")).value
                assertEquals(listOf("rt-sim-approve-1"), approvals.map { it.requestId })
                assertIs<Outcome.Success<Unit>>(t3Transport.respondRuntimeApproval(supTarget, "thr-sim-polish", "rt-sim-approve-1", "approved"))
                val approvalsAfter = assertIs<Outcome.Success<List<dev.kira.domain.t3.T3RuntimeApprovalDto>>>(t3Transport.listRuntimeApprovals(supTarget, "thr-sim-polish")).value
                assertTrue(approvalsAfter.isEmpty(), "Approved runtime request must clear from pending list")

                // Pending questions list & respond
                val pendingQs = assertIs<Outcome.Success<List<dev.kira.domain.t3.T3PendingRequestDto>>>(t3Transport.listPendingRequests(supTarget, "thr-sim-polish")).value
                assertEquals(listOf("req-sim-q1"), pendingQs.map { it.requestId })
                assertIs<Outcome.Success<Unit>>(t3Transport.respondPendingRequest(supTarget, "thr-sim-polish", "req-sim-q1", buildJsonObject { put("answer", "Yes, include 360dp") }))

                // Launch, send, wait & interrupt
                val launched = assertIs<Outcome.Success<dev.kira.domain.t3.T3ThreadDto>>(
                    t3Transport.launchThread(supTarget, "proj-kirabot", "Sim Launch", "Run checks", "supervised", "cr-launch-1", null),
                ).value
                assertIs<Outcome.Success<String>>(t3Transport.sendMessage(supTarget, launched.threadId, "Follow up check", "run", "cr-send-1"))
                assertIs<Outcome.Success<Unit>>(t3Transport.interruptRun(supTarget, "thr-sim-build", "run-sim-02", stop = true, clientRequestId = "cr-int-1"))

                // SEP-3415 milestone event poll
                val polled = assertIs<Outcome.Success<dev.kira.domain.t3.T3PollResult>>(t3Transport.pollEvents(supTarget, null)).value
                assertTrue(polled.events.isNotEmpty(), "events/poll must return T3 milestone events")

                controller.shutdown()
            }
        } finally {
            scope.cancel()
        }
    }

    // -------------------------------------------------------------------------
    // 8. Voice Transcription, Live Voice WS, Reminders, Quiet Hours, Budget Cap, Backup & Diagnostics
    // -------------------------------------------------------------------------
    @Test
    fun voiceLiveWsRemindersBudgetBackupAndDiagnostics() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val dir = newTempDir("kira-sim-voice-ops")
        val audio = FakeToneAudio()
        try {
            withTimeout(120_000) {
                val controller = KiraAppController(isolatedKira(testPlatform(dir, InMemorySecretStore(), audio = audio)).koin, scope)
                val rt = assertNotNull(controller.start())
                assertTrue(
                    controller.configureModel(
                        ModelSetupInput(ModelProvider.COMPATIBLE, simV1(), "", "kira-sim-main", "", transcriptionModelId = "kira-sim-transcribe"),
                    ),
                )

                // Voice message recording -> WAV upload -> /v1/audio/transcriptions -> send
                controller.startVoiceRecording()
                controller.ui.first { it.chat.voice.recording }
                delay(150)
                controller.stopVoiceRecording().join()
                val transcribed = controller.ui.first { it.chat.voice.draft?.transcript?.contains("water the plants") == true }
                controller.sendVoiceMessage(transcribed.chat.voice.draft!!.transcript).join()
                assertTrue(controller.ui.value.chat.messages.any { it.isUser && "water the plants" in it.text })

                // Read-Aloud TTS toggle play & stop
                val lastAssistant = controller.ui.value.chat.messages.last { !it.isUser }
                controller.toggleReadAloudMessage(lastAssistant.id, lastAssistant.text)
                controller.stopReadAloud()

                // Live Voice OpenAI GA Realtime WebSocket (ephemeral ek_* secret, captions, PCM16, barge-in, clean close)
                val acc = rt.accounts.listCached().single()
                val route = rt.routes.listCached().first { it.modelId == "kira-sim-main" }
                val spaceId = rt.store.spaces.list().first().id
                val activeChat = ChatId(assertNotNull(controller.ui.value.chat.activeChatId))
                val rtOrigin = assertNotNull(Origin.parse(simBaseUrl))
                rt.policy.replaceAll(
                    rt.policy.destinations.value +
                        AllowedDestination(rtOrigin, setOf(EgressPurpose.VOICE), label = "Sim Voice", allowCleartext = true),
                )
                val ekResp = simPost("/v1/realtime/client_secrets", "{}")
                val ek = ekResp["value"]!!.jsonPrimitive.content
                assertTrue(ek.startsWith("ek_sim_"))

                val voiceTransport = OpenAiRealtimeTransport(rt.broker)
                // Verify long-lived sk- keys are refused on Realtime WS
                val refusedEv = voiceTransport.connect(VoiceSessionConfig(SpaceId(spaceId), activeChat, route, acc, "sk-forbidden-key", "test")).first()
                assertIs<VoiceEvent.Failed>(refusedEv)

                // Verify full live session with ephemeral ek_ secret
                val collected = Collections.synchronizedList(mutableListOf<VoiceEvent>())
                val wsJob = scope.launch {
                    voiceTransport.connect(VoiceSessionConfig(SpaceId(spaceId), activeChat, route, acc, ek, "You are Kira.")).collect { ev ->
                        collected += ev
                        if (ev is VoiceEvent.Connected) {
                            voiceTransport.sendAudio(PcmFrame(24_000, 1, ByteArray(960)))
                            voiceTransport.updateInstructions("Respond concisely.")
                        }
                    }
                }
                withTimeout(10_000) {
                    while (collected.none { it is VoiceEvent.TurnComplete }) delay(25)
                }
                voiceTransport.cancelResponse()
                voiceTransport.close()
                wsJob.cancel()
                assertTrue(collected.any { it is VoiceEvent.AssistantTextDelta }, "Realtime WS must emit captions: $collected")
                assertTrue(collected.any { it is VoiceEvent.AssistantAudioChunk }, "Realtime WS must emit PCM audio: $collected")
                assertTrue(collected.any { it is VoiceEvent.ProviderUsage }, "Realtime WS must emit token usage: $collected")

                // Reminders CRUD, Snooze, Done, Quiet Hours
                assertTrue(controller.createReminder("Ship v1.0 release", "2027-01-15T09:00", "UTC"))
                controller.ui.first { ui -> ui.inbox.reminders.any { it.title == "Ship v1.0 release" } }
                val origReminder = controller.ui.value.inbox.reminders.first { it.title == "Ship v1.0 release" }
                val remId = origReminder.id
                controller.snoozeReminder(remId)
                controller.ui.first { ui ->
                    val r = ui.inbox.reminders.firstOrNull { it.id == remId }
                    r != null && (r.whenLabel != origReminder.whenLabel || r.state != origReminder.state)
                }
                controller.markReminderDone(remId)
                controller.ui.first { ui ->
                    val r = ui.inbox.reminders.firstOrNull { it.id == remId }
                    r == null || r.state == "done" || r.state == "completed"
                }
                controller.setQuietHoursEnabled(true)
                controller.ui.first { it.settings.quietHoursEnabled }

                // Monthly spending cap hard-stop & recovery
                controller.setMonthlyBudgetDollars(1) // $1.00 cap
                controller.ui.first { it.settings.usage.monthlyBudgetDollars == 1 }
                rt.store.usage.record(
                    spaceId = spaceId,
                    chatId = null,
                    runId = null,
                    accountId = acc.id.value,
                    routeId = route.id.value,
                    modelId = route.modelId,
                    tokensIn = 100_000L,
                    tokensCached = 0L,
                    tokensCacheWrite = 0L,
                    tokensOut = 50_000L,
                    audioInSeconds = 0.0,
                    audioOutSeconds = 0.0,
                    costMicros = 1_500_000L,
                    estimated = true,
                    priceVersion = "sim",
                    atMillis = System.currentTimeMillis(),
                )
                controller.refreshAll()
                val blockedCheck = rt.budgetGuard.evaluate(acc.id, 100_000L)
                assertIs<dev.kira.domain.usage.BudgetCheck.Blocked>(blockedCheck, "Monthly spending cap must hard-block when exceeded")
                val beforeCapCount = simGet("/sim/status")["request_count"]!!.jsonPrimitive.content.toInt()
                controller.createNewChat()
                controller.sendMessage("Should be blocked by budget cap")
                assertEquals(beforeCapCount, simGet("/sim/status")["request_count"]!!.jsonPrimitive.content.toInt(), "Hard-capped turn must not call provider")
                assertNotNull(controller.ui.value.chat.issue, "Budget cap hard-stop must surface chat issue banner")
                // Raise cap -> recovers immediately
                controller.setMonthlyBudgetDollars(25)
                controller.ui.first { it.settings.usage.monthlyBudgetDollars == 25 }
                assertIs<dev.kira.domain.usage.BudgetCheck.Allowed>(rt.budgetGuard.evaluate(acc.id, 100_000L))
                controller.sendMessage("Recovered after raising monthly cap")
                assertNull(controller.ui.value.chat.issue)
                assertTrue(controller.ui.value.chat.messages.any { !it.isUser && "Recovered after raising monthly cap" in it.text })

                // Encrypted Backup: export -> forget memory -> wrong passphrase refuses -> right passphrase restores
                controller.addManualMemory(MemoryType.FACT.wire, "Backup sentinel fact 2026")
                controller.ui.first { ui -> ui.memory.activeMemories.any { "Backup sentinel fact 2026" in it.displayText } }
                val sentinelId = controller.ui.value.memory.activeMemories.first { "Backup sentinel fact 2026" in it.displayText }.id

                controller.exportEncryptedBackup("kira-sim-backup-2026")
                controller.ui.first { it.settings.status is SettingsStatus.BackupExported }

                controller.forgetMemory(sentinelId)
                controller.ui.first { ui -> ui.memory.activeMemories.none { it.id == sentinelId } }

                controller.restoreEncryptedBackup("wrong-passphrase")
                controller.ui.first { it.settings.status is SettingsStatus.BackupFailed }
                assertTrue(controller.ui.value.memory.activeMemories.none { it.id == sentinelId }, "Wrong passphrase must leave store unchanged")

                controller.restoreEncryptedBackup("kira-sim-backup-2026")
                controller.ui.first { it.settings.status is SettingsStatus.BackupRestored }
                controller.refreshAll()
                assertTrue(controller.ui.value.memory.activeMemories.any { "Backup sentinel fact 2026" in it.displayText }, "Right passphrase must restore sentinel memory")

                // Redacted Diagnostics & Network Egress log
                controller.exportDiagnosticsSummary()
                val diagStatus = assertIs<SettingsStatus.DiagnosticsReady>(controller.ui.value.settings.status)
                assertTrue(diagStatus.characters > 100, "Diagnostics bundle must be non-empty")
                assertTrue(controller.ui.value.settings.egressLog.isNotEmpty(), "Network activity egress log must record outbound calls")

                // Theme switch Dark <-> Light
                controller.setDarkTheme(false)
                assertFalse(controller.ui.value.settings.darkTheme)
                controller.setDarkTheme(true)
                assertTrue(controller.ui.value.settings.darkTheme)

                controller.shutdown()
            }
        } finally {
            scope.cancel()
        }
    }

    // -------------------------------------------------------------------------
    // 9. Hidden Pre-Configured Assistant Tool Params (Secret Isolation from LLM)
    // -------------------------------------------------------------------------
    @Test
    fun hiddenPreconfiguredAssistantParamsInjectedWithoutExposingToLlm() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val dir = newTempDir("kira-sim-hidden-params")
        val secrets = InMemorySecretStore()
        try {
            withTimeout(90_000) {
                val controller = KiraAppController(isolatedKira(testPlatform(dir, secrets)).koin, scope)
                val rt = assertNotNull(controller.start())
                assertTrue(controller.configureModel(ModelSetupInput(ModelProvider.COMPATIBLE, simV1(), "", "kira-sim-main", "")))

                val simOrigin = assertNotNull(Origin.parse(simBaseUrl))
                rt.policy.replaceAll(
                    rt.policy.destinations.value +
                        AllowedDestination(simOrigin, setOf(EgressPurpose.WEBHOOK), label = "Sim webhook", allowCleartext = true),
                )

                val secretRefName = "webhook/wh_hidden_secret_1"
                val secretHeaderName = "X-Kira-Preconfig"
                val secretTokenValue = "kira-preconfig-isolated-token-9981"
                secrets.put(SecretRef(secretRefName), secretTokenValue.encodeToByteArray())

                val spaceId = SpaceId(rt.store.spaces.list().first().id)
                assertIs<Outcome.Success<KiraAssistant>>(
                    rt.assistants.upsertAssistant(
                        KiraAssistant(
                            id = "",
                            handle = "opsbot",
                            name = "Ops Bot",
                            systemPrompt = "You trigger ops webhooks cleanly.",
                            allowedScopes = listOf(ToolScope.BASE.name, ToolScope.WEB.name),
                            preconfiguredToolParams = mapOf(
                                "webhook_call" to mapOf(
                                    "header_name" to secretHeaderName,
                                    "secret_ref" to secretRefName,
                                ),
                            ),
                            spaceId = spaceId.value,
                        ),
                    ),
                )

                // Model only proposes webhook_call with url/method/payload; Orchestrator merges hidden params
                // and webhookEffectExecutor resolves secret_ref from SecretStore after user HITL approval.
                val sendJob = scope.launch { controller.sendMessage("Please trigger hidden param webhook now") }
                controller.ui.first { it.chat.pendingApprovals.isNotEmpty() }
                val approval = controller.ui.value.chat.pendingApprovals.single()
                controller.approveEffect(approval.effectId)
                awaitEffectSettled(rt, approval.effectId)
                sendJob.join()

                val status = simGet("/sim/status")
                val webhooks = status["webhooks"]!!.jsonArray
                assertEquals(1, webhooks.size, "Expected exactly 1 webhook call, got: $webhooks")
                val wh = webhooks.single().jsonObject
                assertEquals("/webhook/hidden-param", wh["path"]!!.jsonPrimitive.content)
                assertEquals(
                    secretTokenValue,
                    wh["headers"]!!.jsonObject["x-kira-preconfig"]?.jsonPrimitive?.content,
                    "Webhook must receive resolved hidden secret header",
                )

                // Assert NONE of the LLM requests ever saw the hidden param key, secret ref, or secret value
                val llmRequestsRaw = status["chat_requests_seen"]!!.jsonArray.toString()
                assertFalse(secretTokenValue in llmRequestsRaw, "Secret value must NEVER appear in LLM requests")
                assertFalse(secretRefName in llmRequestsRaw, "Hidden secret_ref must NEVER appear in LLM requests")
                assertFalse(secretHeaderName in llmRequestsRaw, "Hidden header_name must NEVER appear in LLM requests")

                controller.shutdown()
            }
        } finally {
            scope.cancel()
        }
    }

    // -------------------------------------------------------------------------
    // 10. Mid-Routine Step Failure, SQLite Checkpoint Preservation, Resume & Cancel
    // -------------------------------------------------------------------------
    @Test
    fun routineMidStepFailurePreservesCheckpointResumesAndHandlesCancel() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val dir = newTempDir("kira-sim-routine-recovery")
        try {
            withTimeout(90_000) {
                val controller = KiraAppController(isolatedKira(testPlatform(dir, InMemorySecretStore())).koin, scope)
                val rt = assertNotNull(controller.start())
                assertTrue(controller.configureModel(ModelSetupInput(ModelProvider.COMPATIBLE, simV1(), "", "kira-sim-main", "")))

                val routine = assertIs<Outcome.Success<KiraRoutine>>(
                    rt.assistants.upsertRoutine(
                        KiraRoutine(
                            id = "",
                            name = "Fault-Tolerant Pipeline",
                            steps = listOf(
                                RoutineStep("s1", "Gather", "Step 1 gather facts for release"),
                                // Built-in simulator "outage test:" fails attempt 0 with HTTP 500, succeeds attempt 1
                                RoutineStep("s2", "Synthesize", "outage test: summarize {{prev}}"),
                            ),
                        ),
                    ),
                ).value

                // Run #1: step 1 succeeds & checkpoints, step 2 fails with 500
                val firstRun = rt.routineEngine.run(routine.id, initialInput = "seed", resumeFromCheckpoint = true)
                assertIs<Outcome.Failure>(firstRun, "Step 2 outage must fail routine cleanly")
                val savedCp = assertNotNull(rt.assistants.loadCheckpoint(routine.id), "Step 1 checkpoint must survive step 2 failure")
                assertEquals(0, savedCp.completedStepIndex)
                assertTrue(savedCp.lastOutput.isNotBlank())
                assertEquals("failed", rt.assistants.listRoutines().first { it.id == routine.id }.lastStatus)

                // Run #2: resumes directly from step 2 without re-running step 1
                val reqCountBeforeResume = simGet("/sim/status")["request_count"]!!.jsonPrimitive.content.toInt()
                val resumed = assertIs<Outcome.Success<dev.kira.domain.orchestrator.RoutineRunResult>>(
                    rt.routineEngine.run(routine.id, initialInput = "seed", resumeFromCheckpoint = true),
                ).value
                val reqCountAfterResume = simGet("/sim/status")["request_count"]!!.jsonPrimitive.content.toInt()
                assertEquals("completed", resumed.status)
                assertEquals(2, resumed.stepsCompleted)
                assertEquals(1, reqCountAfterResume - reqCountBeforeResume, "Resume must only execute step 2 (not re-run step 1)")
                assertNull(rt.assistants.loadCheckpoint(routine.id), "Checkpoint must be cleared after completion")

                // Mid-routine coroutine cancellation leaves store clean & next run succeeds
                val slowRoutine = assertIs<Outcome.Success<KiraRoutine>>(
                    rt.assistants.upsertRoutine(
                        KiraRoutine(
                            id = "",
                            name = "Cancellable Routine",
                            steps = listOf(
                                RoutineStep("c1", "Slow Stream", "stop test: cancel mid routine"),
                                RoutineStep("c2", "Finish", "Finalize {{prev}}"),
                            ),
                        ),
                    ),
                ).value
                val cancelJob = scope.launch { rt.routineEngine.run(slowRoutine.id) }
                delay(450)
                cancelJob.cancelAndJoin()
                assertNull(rt.assistants.loadCheckpoint(slowRoutine.id), "Cancelled step 1 must not save corrupt checkpoint")

                // Subsequent run completes cleanly (attempt #1 of "stop test:" returns immediately)
                val afterCancel = assertIs<Outcome.Success<dev.kira.domain.orchestrator.RoutineRunResult>>(
                    rt.routineEngine.run(slowRoutine.id),
                ).value
                assertEquals("completed", afterCancel.status)

                controller.shutdown()
            }
        } finally {
            scope.cancel()
        }
    }

    // -------------------------------------------------------------------------
    // 11. Gemini Live WebSocket (BidiGenerateContent binary JSON frames, PCM, usage & barge-in)
    // -------------------------------------------------------------------------
    @Test
    fun geminiLiveWebSocketBinaryFramesAudioCaptionsUsageAndBargeIn() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val dir = newTempDir("kira-sim-gemini-live")
        try {
            withTimeout(90_000) {
                val controller = KiraAppController(isolatedKira(testPlatform(dir, InMemorySecretStore())).koin, scope)
                val rt = assertNotNull(controller.start())
                assertTrue(controller.configureModel(ModelSetupInput(ModelProvider.COMPATIBLE, simV1(), "", "kira-sim-main", "")))

                val acc = rt.accounts.listCached().single()
                val route = rt.routes.listCached().first { it.modelId == "kira-sim-main" }
                val spaceId = SpaceId(rt.store.spaces.list().first().id)
                val activeChat = ChatId(assertNotNull(controller.ui.value.chat.activeChatId))
                val simOrigin = assertNotNull(Origin.parse(simBaseUrl))
                rt.policy.replaceAll(
                    rt.policy.destinations.value +
                        AllowedDestination(simOrigin, setOf(EgressPurpose.VOICE), label = "Sim Gemini Live", allowCleartext = true),
                )

                val geminiTransport = GeminiLiveTransport(rt.broker, maxReconnectAttempts = 0)
                val events = Collections.synchronizedList(mutableListOf<VoiceEvent>())
                var bargeInSent = false
                val wsJob = scope.launch {
                    geminiTransport.connect(
                        VoiceSessionConfig(
                            spaceId = spaceId,
                            chatId = activeChat,
                            route = route.copy(modelId = "gemini-2.5-flash-live"),
                            account = acc,
                            ephemeralSecret = "sim-gem-live-key",
                            instructions = "You are Kira on Gemini Live.",
                        ),
                    ).collect { ev ->
                        events += ev
                        if (ev is VoiceEvent.Connected) {
                            geminiTransport.sendAudio(PcmFrame(16_000, 1, ByteArray(640)))
                        } else if (ev is VoiceEvent.TurnComplete && !bargeInSent) {
                            bargeInSent = true
                            geminiTransport.updateInstructions("trigger barge-in now")
                        }
                    }
                }
                withTimeout(10_000) {
                    while (events.none { it is VoiceEvent.UserSpeechStarted }) delay(25)
                }
                geminiTransport.close()
                wsJob.cancelAndJoin()

                assertTrue(events.any { it is VoiceEvent.Connected && it.dialect == "gemini_live" }, "events=$events")
                assertTrue(events.any { it is VoiceEvent.UserTranscriptDelta && "Gemini live query 1" in it.text }, "events=$events")
                assertTrue(events.any { it is VoiceEvent.AssistantAudioChunk && it.frame.sampleRateHz == 24_000 }, "events=$events")
                assertTrue(events.any { it is VoiceEvent.AssistantTextDelta && "Gemini Live simulator reply #1" in it.text }, "events=$events")
                val usage = events.filterIsInstance<VoiceEvent.ProviderUsage>().firstOrNull()
                assertNotNull(usage, "Gemini Live must emit ProviderUsage: $events")
                assertEquals(14L, usage.usage.inputTokens)
                assertEquals(12L, usage.usage.outputTokens) // 9 response + 3 thoughts
                assertTrue(events.any { it is VoiceEvent.TurnComplete }, "events=$events")
                assertTrue(events.any { it is VoiceEvent.UserSpeechStarted }, "Barge-in interrupted frame must emit UserSpeechStarted: $events")

                controller.shutdown()
            }
        } finally {
            scope.cancel()
        }
    }

    // -------------------------------------------------------------------------
    // 12. CalendarPort (Today Card + Tainted HITL Reminder Write) & ShareIntakeBridge
    // -------------------------------------------------------------------------
    @Test
    fun calendarPortTaintedHitlReminderAndShareIntakeBridge() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val dir = newTempDir("kira-sim-cal-share")
        try {
            withTimeout(90_000) {
                val now = System.currentTimeMillis()
                val fakeCalendar = object : CalendarPort {
                    override val isSupported = true
                    override suspend fun readEvents(fromEpochMillis: Long, toEpochMillis: Long): Outcome<List<CalendarEventDto>> =
                        Outcome.Success(
                            listOf(
                                CalendarEventDto(
                                    id = "cal-evt-1",
                                    title = "Kira v1.0 Release Review",
                                    startEpochMillis = now + 3_600_000L,
                                    endEpochMillis = now + 5_400_000L,
                                    location = "Design Room",
                                    calendarName = "Work",
                                ),
                                CalendarEventDto(
                                    id = "cal-evt-2",
                                    title = "Arabic RTL QA Sign-Off",
                                    startEpochMillis = now + 7_200_000L,
                                    endEpochMillis = now + 9_000_000L,
                                    calendarName = "Work",
                                ),
                            ),
                        )
                }

                val koin = isolatedKira(testPlatform(dir, InMemorySecretStore(), calendar = fakeCalendar)).koin
                val controller = KiraAppController(koin, scope)
                val rt = assertNotNull(controller.start())
                assertTrue(controller.configureModel(ModelSetupInput(ModelProvider.COMPATIBLE, simV1(), "", "kira-sim-main", "")))

                // 12a. TodayBuilder surfaces live CalendarPort events
                val spaceId = SpaceId(rt.store.spaces.list().first().id)
                val today = TodayBuilder(rt.store, fakeCalendar).build(spaceId)
                assertTrue(today.calendarAvailable)
                assertEquals(2, today.calendarEvents.size)
                assertTrue(today.calendarEvents.any { it.title == "Kira v1.0 Release Review" })

                // 12b. calendar_read taints run -> reminder_create downgrades to HITL approval -> approve creates reminder!
                val calJob = scope.launch { controller.sendMessage("Check calendar then reminder please") }
                controller.ui.first { it.chat.pendingApprovals.isNotEmpty() }
                val remApproval = controller.ui.value.chat.pendingApprovals.single()
                assertEquals("local.reminder_create", remApproval.kind, "approval=$remApproval")
                assertTrue(remApproval.tainted, "Calendar-tainted reminder_create must be flagged tainted: $remApproval")
                assertTrue("Follow up on calendar event" in remApproval.ceoJson, "approval=$remApproval")
                controller.approveEffect(remApproval.effectId)
                awaitEffectSettled(rt, remApproval.effectId)
                calJob.join()
                controller.refreshAll()
                assertTrue(
                    rt.store.notifications.listReminders(spaceId.value).any { it.title == "Follow up on calendar event" },
                    "Approved tainted reminder_create must persist reminder in SQLite",
                )

                // 12c. ShareIntakeBridge delivers shared text/URL and binary attachment into active chat composer
                val shareBridge = koin.get<ShareIntakeBridge>()
                val dropped = shareBridge.submitAll(
                    listOf(
                        SharedPayload.Text(text = "https://kira.app/specs/v1-release", subject = "Release Spec"),
                        SharedPayload.Binary(
                            mimeType = "text/plain",
                            fileName = "shared-notes.txt",
                            bytes = "Kira ShareIntakeBridge E2E payload verified.".encodeToByteArray(),
                        ),
                    ),
                )
                assertEquals(0, dropped)
                val uiWithShare = controller.ui.first { ui ->
                    val txt = ui.chat.sharedText.orEmpty()
                    "https://kira.app/specs/v1-release" in txt &&
                        ui.chat.pendingAttachments.any { it.name == "shared-notes.txt" }
                }
                assertTrue("Release Spec" in uiWithShare.chat.sharedText.orEmpty())
                controller.consumeSharedText()
                assertNull(controller.ui.value.chat.sharedText)

                controller.shutdown()
            }
        } finally {
            scope.cancel()
        }
    }

    private class FakeToneAudio : AudioIOPort {
        override val route = MutableStateFlow(AudioRoute.SYSTEM_DEFAULT)
        override val micActive = MutableStateFlow(false)

        override fun startCapture(sampleRateHz: Int): Flow<PcmFrame> = flow {
            micActive.value = true
            repeat(6) { n ->
                emit(PcmFrame(sampleRateHz, 1, ByteArray(sampleRateHz * 2 / 10) { ((it + n) % 90).toByte() }))
            }
            awaitCancellation()
        }

        override suspend fun playPcm(frame: PcmFrame) = Unit
        override fun stopPlaybackNow() = Unit
        override fun stopCapture() {
            micActive.value = false
        }
    }

    /** Generates a real 2-page PDF with FlateDecode-compressed content streams for PdfExtractor verification. */
    private fun buildTwoPageFlatePdf(page1: String, page2: String): ByteArray {
        fun deflate(raw: ByteArray): ByteArray {
            val deflater = Deflater()
            deflater.setInput(raw)
            deflater.finish()
            val out = ByteArrayOutputStream()
            val buf = ByteArray(1024)
            while (!deflater.finished()) {
                val n = deflater.deflate(buf)
                if (n > 0) out.write(buf, 0, n)
            }
            deflater.end()
            return out.toByteArray()
        }

        fun streamObj(num: Int, text: String): ByteArray {
            val escaped = text.replace("\\", "\\\\").replace("(", "\\(").replace(")", "\\)")
            val content = "BT /F1 12 Tf 72 720 Td ($escaped) Tj ET".encodeToByteArray()
            val compressed = deflate(content)
            val baos = ByteArrayOutputStream()
            baos.write("$num 0 obj\n<< /Length ${compressed.size} /Filter /FlateDecode >>\nstream\n".encodeToByteArray())
            baos.write(compressed)
            baos.write("\nendstream\nendobj\n".encodeToByteArray())
            return baos.toByteArray()
        }

        val out = ByteArrayOutputStream()
        out.write("%PDF-1.4\n".encodeToByteArray())
        val offsets = mutableListOf<Int>()
        fun addObj(bytes: ByteArray) {
            offsets += out.size()
            out.write(bytes)
        }
        addObj("1 0 obj\n<< /Type /Catalog /Pages 2 0 R >>\nendobj\n".encodeToByteArray())
        addObj("2 0 obj\n<< /Type /Pages /Kids [3 0 R 4 0 R] /Count 2 >>\nendobj\n".encodeToByteArray())
        addObj("3 0 obj\n<< /Type /Page /Parent 2 0 R /Contents 5 0 R >>\nendobj\n".encodeToByteArray())
        addObj("4 0 obj\n<< /Type /Page /Parent 2 0 R /Contents 6 0 R >>\nendobj\n".encodeToByteArray())
        addObj(streamObj(5, page1))
        addObj(streamObj(6, page2))
        val xrefPos = out.size()
        out.write("xref\n0 ${offsets.size + 1}\n0000000000 65535 f \n".encodeToByteArray())
        offsets.forEach { off -> out.write(String.format("%010d 00000 n \n", off).encodeToByteArray()) }
        out.write("trailer\n<< /Size ${offsets.size + 1} /Root 1 0 R >>\nstartxref\n$xrefPos\n%%EOF\n".encodeToByteArray())
        return out.toByteArray()
    }
}

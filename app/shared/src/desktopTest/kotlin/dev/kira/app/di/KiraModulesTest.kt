package dev.kira.app.di

import dev.kira.app.KiraAppController
import dev.kira.core.common.UlidFactory
import dev.kira.core.database.FileBlobStorage
import dev.kira.core.database.JvmEncryptedDriverFactory
import dev.kira.core.database.SpaceRepository
import dev.kira.core.database.StoreSession
import dev.kira.core.model.KiraError
import dev.kira.core.model.MemoryScope
import dev.kira.core.model.Outcome
import dev.kira.core.model.SpaceId
import dev.kira.core.testing.InMemorySecretStore
import dev.kira.domain.memory.MemoryItem
import dev.kira.domain.memory.MemoryType
import dev.kira.domain.notifications.BackgroundJobKind
import dev.kira.domain.notifications.BackgroundSchedulerPort
import dev.kira.domain.notifications.CalendarEventDto
import dev.kira.domain.notifications.CalendarPort
import dev.kira.domain.notifications.LocalNotifierPort
import dev.kira.domain.notifications.NotificationPermissionState
import dev.kira.domain.notifications.ScheduledOsNotification
import dev.kira.domain.providers.AuthKind
import dev.kira.domain.providers.Dialect
import dev.kira.domain.providers.DialectRegistry
import dev.kira.domain.providers.EmbedRequest
import dev.kira.domain.providers.InferenceEvent
import dev.kira.domain.providers.InferencePort
import dev.kira.domain.providers.InferenceRequest
import dev.kira.domain.providers.ModelRole
import dev.kira.domain.providers.ProviderAccount
import dev.kira.domain.providers.RemoteModel
import dev.kira.domain.providers.StopReason
import dev.kira.domain.providers.TokenUsage
import dev.kira.domain.voice.AudioIOPort
import dev.kira.domain.voice.AudioRoute
import dev.kira.domain.voice.PcmFrame
import dev.kira.ui.settings.ModelProvider
import dev.kira.ui.settings.ModelSetupInput
import dev.kira.ui.machines.T3RawItemUi
import dev.kira.ui.voice.VoiceIssue
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import org.koin.dsl.module
import java.io.File
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

/** Composition root, encrypted store lifecycle, and full end-to-end app persistence wiring (T-R1-CORE-01, Issue #7). */
class KiraModulesTest {
    private val directory = Files.createTempDirectory("kira-graph").toFile().apply { deleteOnExit() }

    private fun platform(
        secrets: InMemorySecretStore = InMemorySecretStore(),
        backgroundScheduler: BackgroundSchedulerPort = object : BackgroundSchedulerPort {
            override suspend fun schedulePeriodic(kind: BackgroundJobKind, intervalMinutes: Long) = Outcome.Success(Unit)
            override suspend fun cancel(kind: BackgroundJobKind) {}
        },
    ) = PlatformServices(
        driverFactory = JvmEncryptedDriverFactory(directory),
        secrets = secrets,
        blobs = FileBlobStorage(File(directory, "blobs")),
        notifier = object : LocalNotifierPort {
            override suspend fun permissionState() = NotificationPermissionState.GRANTED
            override suspend fun replaceScheduled(items: List<ScheduledOsNotification>) = Outcome.Success(items.size)
            override suspend fun cancelAll() {}
        },
        backgroundScheduler = backgroundScheduler,
        calendar = object : CalendarPort {
            override val isSupported = false
            override suspend fun readEvents(fromEpochMillis: Long, toEpochMillis: Long) =
                Outcome.Failure(KiraError.Policy("unsupported"))
        },
        audio = object : AudioIOPort {
            override val route = MutableStateFlow(AudioRoute.SYSTEM_DEFAULT)
            override val micActive = MutableStateFlow(false)
            override fun startCapture(sampleRateHz: Int) = emptyFlow<PcmFrame>()
            override suspend fun playPcm(frame: PcmFrame) {}
            override fun stopPlaybackNow() {}
            override fun stopCapture() {}
        },
        appVersion = "test",
    )

    /** #91: a recreated Android activity gets the same controller, so it can stop a reply the old one started. */
    @Test fun aRecreatedHostGetsTheSameControllerForTheSameGraph() {
        val koin = isolatedKira(platform()).koin
        val first = processKiraController(koin)
        assertSame(first, processKiraController(koin), "one runtime, engine and set of workers per graph")
        val other = isolatedKira(platform()).koin
        assertTrue(processKiraController(other) !== first, "a new graph (a new process) gets its own controller")
    }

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
        assertIs<Outcome.Success<*>>(space)
        second.close()
    }

    @Test fun firstLaunchSkipResumeAndCompletionSurviveRestarts() = runTest {
        val secrets = InMemorySecretStore()
        suspend fun reopen() = KiraAppController(isolatedKira(platform(secrets)).koin, backgroundScope).also {
            assertNotNull(it.start())
        }

        val first = reopen()
        assertTrue(first.ui.value.offerOnboarding)
        assertEquals(0, first.ui.value.onboardingStep)
        first.setOnboardingStep(1)
        first.skipOnboarding()
        first.shutdown()

        val skipped = reopen()
        assertFalse(skipped.ui.value.offerOnboarding)
        assertEquals(1, skipped.ui.value.onboardingStep)
        skipped.resumeOnboarding()
        assertTrue(skipped.ui.value.offerOnboarding)
        assertEquals(1, skipped.ui.value.onboardingStep)
        skipped.setOnboardingStep(2)
        skipped.shutdown()

        val resumed = reopen()
        assertTrue(resumed.ui.value.offerOnboarding)
        assertEquals(2, resumed.ui.value.onboardingStep)
        resumed.finishOnboarding()
        resumed.shutdown()

        val finished = reopen()
        assertFalse(finished.ui.value.offerOnboarding)
        assertEquals(0, finished.ui.value.onboardingStep)
        finished.shutdown()
    }

    @Test fun existingStoreWithoutAnOnboardingPreferenceOpensWithoutTheTour() = runTest {
        val secrets = InMemorySecretStore()
        val session = isolatedKira(platform(secrets)).koin.get<StoreSession>()
        val previous = assertIs<StoreSession.State.Ready>(session.open())
        assertIs<Outcome.Success<*>>(previous.data.createSpace("Existing workspace"))
        session.close()

        val controller = KiraAppController(isolatedKira(platform(secrets)).koin, backgroundScope)
        val rt = assertNotNull(controller.start())
        assertFalse(controller.ui.value.offerOnboarding)
        assertTrue(rt.store.spaces.list().any { it.name == "Existing workspace" })
        controller.resumeOnboarding()
        assertTrue(controller.ui.value.offerOnboarding)
        assertEquals(0, controller.ui.value.onboardingStep)
        controller.shutdown()
    }

    @Test fun seededThreadCitationOpensTheRawItemFromItsOwnMachine() = runTest {
        val controller = KiraAppController(isolatedKira(platform()).koin, backgroundScope)
        val rt = assertNotNull(controller.start(seedPopulated = true))
        assertFalse(controller.ui.value.offerOnboarding)
        val seeded = controller.ui.first { ui -> ui.machines.threads.any { it.threadId == "thr-ui-polish" } }
        val thread = seeded.machines.threads.single { it.threadId == "thr-ui-polish" }
        val position = Regex("""^- \[pos:(\d+)\]""").find(thread.citedDeltaBullets.single())
            ?.groupValues?.get(1)?.toLong()
        assertEquals(18L, position)

        rt.store.t3.upsertThread(
            machineId = "linux-builder-1", threadId = thread.threadId, projectId = "kirabot",
            title = "Independent thread", status = "running", lastPosition = 18L, lastSeenPosition = 18L,
            itemsJson = """[{"position":18,"role":"user","text":"Different machine, same thread and position"}]""",
        )
        assertEquals(
            T3RawItemUi(18L, "assistant", "Reviewed the compact navigation and composer on both mobile platforms."),
            controller.readThreadItems(thread.machineId, thread.threadId).single { it.position == position },
        )
        assertEquals(
            listOf(T3RawItemUi(18L, "user", "Different machine, same thread and position")),
            controller.readThreadItems("linux-builder-1", thread.threadId),
        )
        assertTrue(controller.readThreadItems(thread.machineId, "unknown-thread").isEmpty())
        controller.shutdown()
    }

    // Full iOS replay 47540113713: a seeded reminder due 45 minutes ahead fired mid-run and its banner took a later flow's
    // tap. Seeded reminders are due only after any UI job has ended.
    @Test fun seededRemindersAreDueOnlyAfterAnyUiJobEnds() = runTest {
        val controller = KiraAppController(isolatedKira(platform()).koin, backgroundScope)
        val rt = assertNotNull(controller.start(seedPopulated = true))
        val space = rt.store.spaces.list().first().id
        var reminders = rt.store.notifications.listReminders(space)
        while (reminders.isEmpty()) {
            kotlinx.coroutines.delay(10)
            reminders = rt.store.notifications.listReminders(space)
        }
        val now = rt.clock.nowMillis()
        assertTrue(reminders.all { it.due_at >= now + 6 * 3_600_000L }, "due ${reminders.map { (it.due_at - now) / 60_000 }} minutes ahead")
        controller.shutdown()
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

    @Test fun endToEndControllerSendsMessagePersistsReplyAndSurvivesRestart() = runTest {
        val secrets = InMemorySecretStore()
        val fakeOpenAi = object : InferencePort {
            override val dialect = Dialect.OPENAI_RESPONSES
            override suspend fun listModels(account: ProviderAccount) = Outcome.Success(emptyList<RemoteModel>())
            override suspend fun embed(request: EmbedRequest) = Outcome.Failure(KiraError.Policy("unused"))
            override fun stream(request: InferenceRequest) = flow {
                emit(InferenceEvent.TextDelta("Hello from wired Kira runtime!"))
                emit(InferenceEvent.Usage(TokenUsage(inputTokens = 12, outputTokens = 8)))
                emit(InferenceEvent.Completed(StopReason.END_TURN))
            }
        }
        val fakeDialectModule = module {
            single { DialectRegistry(listOf(fakeOpenAi)) }
        }

        // 1. Start app graph, configure provider & route, send message via KiraAppController
        val app1 = isolatedKira(platform(secrets), extra = listOf(fakeDialectModule))
        val controller1 = KiraAppController(app1.koin, backgroundScope)
        val rt1 = assertNotNull(controller1.start())
        assertTrue(controller1.configureModel(ModelSetupInput(ModelProvider.OPENAI, "", "fixture-key", "gpt-4.1", "gpt-realtime")))
        assertEquals("gpt-4.1", rt1.routeSelector.resolveAll().single { it.route.role == ModelRole.MAIN }.route.modelId)
        assertEquals("gpt-realtime", rt1.routeSelector.resolveAll().single { it.route.role == ModelRole.VOICE_LIVE }.route.modelId)
        controller1.startVoiceSession(requestMicrophone = { false })
        assertEquals(VoiceIssue.MICROPHONE, controller1.ui.value.voice.issue)

        controller1.sendMessage("Remember my trip to Cairo")
        val msgs1 = controller1.ui.value.chat.messages
        assertEquals(2, msgs1.size)
        assertEquals("Remember my trip to Cairo", msgs1[0].text)
        assertEquals("Hello from wired Kira runtime!", msgs1[1].text)
        controller1.shutdown()

        // 2. Restart fresh app graph + controller on same encrypted store -> messages survive restart!
        val app2 = isolatedKira(platform(secrets), extra = listOf(fakeDialectModule))
        val controller2 = KiraAppController(app2.koin, backgroundScope)
        assertNotNull(controller2.start())
        val msgs2 = controller2.ui.value.chat.messages
        assertEquals(2, msgs2.size)
        assertEquals("Remember my trip to Cairo", msgs2[0].text)
        assertEquals("Hello from wired Kira runtime!", msgs2[1].text)
        controller2.shutdown()
    }

    /** C-04: a chat made with New chat is named after its first prompt; later prompts and user names are kept. */
    @Test fun newChatIsNamedAfterItsFirstPromptAndAUserNameIsNeverReplaced() = runTest {
        val replying = object : InferencePort {
            override val dialect = Dialect.OPENAI_RESPONSES
            override suspend fun listModels(account: ProviderAccount) = Outcome.Success(emptyList<RemoteModel>())
            override suspend fun embed(request: EmbedRequest) = Outcome.Failure(KiraError.Policy("unused"))
            override fun stream(request: InferenceRequest) = flow {
                emit(InferenceEvent.TextDelta("ok"))
                emit(InferenceEvent.Completed(StopReason.END_TURN))
            }
        }
        val app = isolatedKira(platform(), extra = listOf(module { single { DialectRegistry(listOf(replying)) } }))
        val controller = KiraAppController(app.koin, backgroundScope)
        val rt = assertNotNull(controller.start())
        val acc = assertIs<Outcome.Success<ProviderAccount>>(
            rt.accounts.addAccount("Fixture OpenAI", Dialect.OPENAI_RESPONSES, AuthKind.API_KEY, "https://api.openai.com/v1", "sk-fixture-12345"),
        ).value
        assertIs<Outcome.Success<*>>(rt.routes.addRoute(acc.id, "gpt-4.1", "GPT-4.1", ModelRole.MAIN, priority = 0))

        controller.createNewChat()
        controller.refreshAll()
        // A new chat has no stored name yet; the UI shows the localized "New chat" for it.
        assertEquals("", controller.ui.value.chatOrganize.title)

        controller.sendMessage("Plan the organize test\nwith a second line")
        assertEquals("Plan the organize test", controller.ui.value.chatOrganize.title)
        controller.sendMessage("A later prompt")
        assertEquals("Plan the organize test", controller.ui.value.chatOrganize.title)

        controller.createNewChat()
        val untitled = rt.store.spaces.list().flatMap { rt.store.chats.list(it.id) }.single { it.title == null }
        assertTrue(rt.store.chats.rename(untitled.id, "Trip notes", "user"))
        controller.refreshAll()
        controller.sendMessage("Book the felucca")
        assertEquals("Trip notes", controller.ui.value.chatOrganize.title)
        controller.shutdown()
    }

    @Test fun aChosenChatIsNotReplacedByARefreshThatWasAlreadyRunning() = runTest {
        val app = isolatedKira(platform())
        val controller = KiraAppController(app.koin, backgroundScope)
        val rt = assertNotNull(controller.start())
        controller.createNewChat()
        val empty = rt.store.spaces.list().flatMap { rt.store.chats.list(it.id) }.single { it.title == null }
        val target = rt.store.chats.create(empty.space_id, "KMP Architecture Review")
        // Load sample workspace chose its chat while store-change refreshes were running; one of them had read the
        // empty chat first and wrote it back, so the app stayed on the empty chat.
        repeat(40) {
            controller.selectChat(empty.id)
            controller.refreshAll()
            withContext(Dispatchers.Default) {
                coroutineScope {
                    repeat(6) { launch { controller.refreshAll() } }
                    launch { controller.selectChat(target.id) }
                }
            }
            controller.refreshAll()
            assertEquals(target.id, controller.ui.value.chat.activeChatId, "iteration $it")
        }
        controller.shutdown()
    }

    @Test fun realConversationFlowRetrievesMemoriesAndNeverLeaksThemIntoIsolatedSpaces() = runTest {
        val prompts = java.util.Collections.synchronizedList(mutableListOf<String>())
        val personalExtractions = java.util.Collections.synchronizedList(mutableListOf<String>())
        val capturingOpenAi = object : InferencePort {
            override val dialect = Dialect.OPENAI_RESPONSES
            override suspend fun listModels(account: ProviderAccount) = Outcome.Success(emptyList<RemoteModel>())
            override suspend fun embed(request: EmbedRequest) = Outcome.Failure(KiraError.Policy("unused"))
            override fun stream(request: InferenceRequest) = flow {
                val text = request.systemPrompt.orEmpty() + "\n" + request.messages.joinToString("\n")
                // The personal chat's own memory extraction can run during a later turn (its debounce runs in
                // virtual time). It reads the personal space's memories by design, so it is kept apart; every other
                // request, including extraction of the isolated chat, is checked.
                val personalExtraction = request.responseSchema?.name == "memory_extraction" && ISOLATED_QUESTION !in text
                if (personalExtraction) personalExtractions += text else prompts += text
                emit(InferenceEvent.TextDelta("ok"))
                emit(InferenceEvent.Usage(TokenUsage(inputTokens = 5, outputTokens = 1)))
                emit(InferenceEvent.Completed(StopReason.END_TURN))
            }
        }
        // The production graph (KiraModules) builds the engine, so this covers the DI wiring too (Issue #35).
        val app = isolatedKira(platform(), extra = listOf(module { single { DialectRegistry(listOf(capturingOpenAi)) } }))
        val controller = KiraAppController(app.koin, backgroundScope)
        val rt = assertNotNull(controller.start())
        val acc = assertIs<Outcome.Success<ProviderAccount>>(
            rt.accounts.addAccount("Fixture OpenAI", Dialect.OPENAI_RESPONSES, AuthKind.API_KEY, "https://api.openai.com/v1", "sk-fixture-12345"),
        ).value
        assertIs<Outcome.Success<*>>(rt.routes.addRoute(acc.id, "gpt-4.1", "GPT-4.1", ModelRole.MAIN, priority = 0))

        val personal = SpaceId(rt.store.spaces.list().first { it.name == SpaceRepository.PERSONAL_NAME }.id)
        val profile = assertIs<Outcome.Success<MemoryItem>>(
            rt.memoryService.saveExplicit(personal, MemoryType.PREFERENCE, "user", "drink", "cardamom tea", "Prefers cardamom tea", pinned = true),
        ).value
        // CONTEXT memories are not part of the profile block, so this one reaches the prompt only through retrieval.
        val trip = assertIs<Outcome.Success<MemoryItem>>(
            rt.memoryService.saveExplicit(personal, MemoryType.CONTEXT, "user", "trip", "Aswan", "Booked a felucca ride in Aswan for March"),
        ).value

        controller.sendMessage("When is my felucca ride?")
        val sharedPrompt = prompts.joinToString("\n")
        assertTrue("[m:${profile.id}]" in sharedPrompt, "profile memory missing from the shared space prompt")
        assertTrue("[m:${trip.id}]" in sharedPrompt, "retrieved memory missing from the shared space prompt")

        rt.store.spaces.create("Clinic", MemoryScope.ISOLATED.wire)
        controller.selectSpace("Clinic")
        prompts.clear()
        controller.sendMessage(ISOLATED_QUESTION)
        val isolatedPrompt = prompts.joinToString("\n")
        assertTrue(isolatedPrompt.isNotEmpty(), "the isolated space turn never reached the provider")
        assertFalse("[m:${profile.id}]" in isolatedPrompt, "personal profile memory leaked into an isolated space")
        assertFalse("[m:${trip.id}]" in isolatedPrompt, "personal memory was retrieved into an isolated space")
        fun leakedIn(text: String) = prompts.filter { text in it }.joinToString(" || ") { it.take(400) }
        assertFalse("cardamom" in isolatedPrompt, "personal memory text leaked into an isolated space: ${leakedIn("cardamom")}")
        assertFalse("Booked a felucca" in isolatedPrompt, "personal memory text leaked into an isolated space: ${leakedIn("Booked a felucca")}")
        controller.shutdown()
    }

    @Test fun approveEffectRoutesThroughDispatcherAndRejectsTaintedStandingRules() = runTest {
        val controller = KiraAppController(isolatedKira(platform()).koin, backgroundScope)
        val rt = assertNotNull(controller.start())
        val spaceId = SpaceId(rt.store.spaces.list().first().id)
        val chatId = dev.kira.core.model.ChatId(rt.store.chats.create(spaceId.value, "Approval").id)
        val msg = rt.store.messages.insertUserMessage(chatId.value, "cm-taint-test", "Save a note").message
        val runId = dev.kira.core.model.RunId(rt.store.runs.start(chatId.value, msg.id).id)
        rt.taintTracker.mark(runId, dev.kira.domain.tools.effects.TaintSource.URL_READ)

        val tainted = assertIs<Outcome.Success<dev.kira.domain.tools.effects.Proposal>>(
            rt.effectBroker.propose(
                dev.kira.domain.tools.effects.EffectRequest(
                    spaceId = spaceId,
                    runId = runId,
                    kind = "local.note_create",
                    tool = "local.note_create",
                    target = "notes",
                    args = kotlinx.serialization.json.buildJsonObject {
                        put("title", kotlinx.serialization.json.JsonPrimitive("Tainted note"))
                        put("body", kotlinx.serialization.json.JsonPrimitive("Body"))
                    },
                ),
            ),
        ).value
        val taintedId = assertIs<dev.kira.domain.tools.effects.Proposal.NeedsApproval>(tainted).effect.id

        // Tainted effects must NEVER bypass EffectBroker to create a standing rule.
        controller.approveEffect(taintedId.value, createStandingRule = true)
        kotlinx.coroutines.delay(50)
        assertTrue(
            rt.store.effects.standingRules(spaceId.value, "local.note_create", rt.clock.nowMillis()).isEmpty(),
            "tainted approval must not create a standing rule",
        )
        assertEquals("awaiting_approval", rt.store.effects.get(taintedId.value)?.state)

        // Untainted approval dispatches the note AND creates a standing rule with canonical tool name.
        val clean = assertIs<Outcome.Success<dev.kira.domain.tools.effects.Proposal>>(
            rt.effectBroker.propose(
                dev.kira.domain.tools.effects.EffectRequest(
                    spaceId = spaceId,
                    runId = null,
                    kind = "local.note_create",
                    tool = "local.note_create",
                    target = "notes",
                    args = kotlinx.serialization.json.buildJsonObject {
                        put("title", kotlinx.serialization.json.JsonPrimitive("Clean note"))
                        put("body", kotlinx.serialization.json.JsonPrimitive("Saved via dispatcher"))
                    },
                ),
            ),
        ).value
        val cleanId = assertIs<dev.kira.domain.tools.effects.Proposal.NeedsApproval>(clean).effect.id
        controller.approveEffect(cleanId.value, createStandingRule = true)
        withContext(Dispatchers.Default) {
            repeat(50) {
                if (rt.store.effects.get(cleanId.value)?.state == "succeeded") return@withContext
                kotlinx.coroutines.delay(20)
            }
        }
        assertEquals("succeeded", rt.store.effects.get(cleanId.value)?.state)
        assertTrue(rt.store.notes.listNotes(spaceId.value).any { it.title == "Clean note" }, "dispatcher should execute local.note_create")
        val rule = rt.store.effects.standingRules(spaceId.value, "local.note_create", rt.clock.nowMillis()).single()
        assertEquals("local.note_create", rule.tool)
        assertEquals("notes", rule.target_selector)
        controller.shutdown()
    }

    @Test fun phase4BackgroundJobsAndReminderActionDeepLinksWorkEndToEnd() = runTest {
        val snooze = dev.kira.app.DeepLinkRouter.resolve("kira://reminders/rem-1?action=snooze").route
        assertEquals(dev.kira.app.KiraRoute.Inbox("rem-1", "snooze"), snooze)
        val done = dev.kira.app.DeepLinkRouter.resolve("kira://reminders/rem-1?action=done").route
        assertEquals(dev.kira.app.KiraRoute.Inbox("rem-1", "done"), done)

        val scheduledKinds = mutableListOf<dev.kira.domain.notifications.BackgroundJobKind>()
        var registered: (suspend (dev.kira.domain.notifications.BackgroundJobKind) -> Unit)? = null
        val trackingScheduler = object : BackgroundSchedulerPort {
            override fun registerRunner(runner: suspend (dev.kira.domain.notifications.BackgroundJobKind) -> Unit) {
                registered = runner
            }
            override suspend fun schedulePeriodic(
                kind: dev.kira.domain.notifications.BackgroundJobKind,
                intervalMinutes: Long,
            ): Outcome<Unit> {
                scheduledKinds += kind
                return Outcome.Success(Unit)
            }
            override suspend fun cancel(kind: dev.kira.domain.notifications.BackgroundJobKind) = Unit
        }
        val koin = isolatedKira(platform(backgroundScheduler = trackingScheduler)).koin
        val opened = assertIs<StoreSession.State.Ready>(koin.get<StoreSession>().open())
        val rt = KiraRuntime.create(koin, opened.data.store, opened.key)
        rt.startup()

        assertNotNull(registered, "startup must register live background job runner")
        assertTrue(scheduledKinds.containsAll(BackgroundJobKind.entries))
        for (kind in BackgroundJobKind.entries) {
            registered.invoke(kind)
        }
        opened.data.store.close()
    }

    private companion object {
        const val ISOLATED_QUESTION = "When is my felucca ride? What do I like to drink?"
    }
}

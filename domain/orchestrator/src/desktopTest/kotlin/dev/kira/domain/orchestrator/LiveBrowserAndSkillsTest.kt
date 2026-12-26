package dev.kira.domain.orchestrator

import dev.kira.agent.tools.UntrustedDataSanitizer
import dev.kira.agent.tools.UntrustedDataWrapper

import dev.kira.browser.core.BrowserAgentStatus

import dev.kira.core.common.KiraClock
import dev.kira.core.database.JvmEncryptedDriverFactory
import dev.kira.core.database.KiraStoreOpener
import dev.kira.core.database.StoreKeyProvider
import dev.kira.core.database.StoreOpenResult
import dev.kira.core.database.toModel
import dev.kira.core.model.ChatId
import dev.kira.core.model.Message
import dev.kira.core.model.MessageId
import dev.kira.core.model.MessageRole
import dev.kira.core.model.MessageState
import dev.kira.core.model.Outcome
import dev.kira.core.model.RunId
import dev.kira.core.model.SpaceId
import dev.kira.core.testing.InMemorySecretStore
import dev.kira.domain.providers.AccountRepository
import dev.kira.domain.providers.AuthKind
import dev.kira.domain.providers.CatalogService
import dev.kira.domain.providers.Dialect
import dev.kira.domain.providers.DialectRegistry
import dev.kira.domain.providers.EmbedRequest
import dev.kira.domain.providers.InferenceEvent
import dev.kira.domain.providers.InferencePort
import dev.kira.domain.providers.InferenceRequest
import dev.kira.domain.providers.ModelRole
import dev.kira.domain.providers.ProviderAccount
import dev.kira.domain.providers.RemoteModel
import dev.kira.domain.providers.RouteRepository
import dev.kira.domain.providers.RouteSelector
import dev.kira.domain.providers.StopReason
import dev.kira.domain.tools.effects.ApprovalReason
import dev.kira.domain.tools.effects.EffectBroker
import dev.kira.domain.tools.effects.Proposal
import dev.kira.domain.tools.effects.TaintSource
import dev.kira.domain.tools.effects.TaintTracker
import java.nio.file.Files
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

class LiveBrowserAndSkillsTest {
    private val spaceId = SpaceId("space-b")
    private val chatId = ChatId("chat-b")
    private val runId = RunId("run-b")

    private class FakeBrowserPort(
        override val supported: Boolean = true,
        var currentSnapshot: BrowserPageSnapshot = defaultSnapshot(),
    ) : BrowserSessionPort {
        private val _session = MutableStateFlow<BrowserSessionState?>(null)
        override val session: StateFlow<BrowserSessionState?> = _session.asStateFlow()

        var openCalls = 0
        var actCalls = 0
        var presentInteractiveCalls = 0
        var lastPresentedTakeControl: Boolean? = null

        fun setSession(state: BrowserSessionState?) {
            _session.value = state
        }

        override suspend fun open(url: String, incognito: Boolean, target: BrowserTarget): Outcome<BrowserPageSnapshot> {
            openCalls++
            val snap = currentSnapshot.copy(url = url)
            _session.value = BrowserSessionState(
                url = snap.url,
                domain = snap.domain,
                title = snap.title,
                status = BrowserAgentStatus.BROWSING,
                incognito = incognito,
            )
            return Outcome.Success(snap)
        }

        override suspend fun snapshot(maxElements: Int): Outcome<BrowserPageSnapshot> =
            Outcome.Success(currentSnapshot)

        override suspend fun act(action: BrowserAction): Outcome<BrowserPageSnapshot> {
            actCalls++
            return Outcome.Success(currentSnapshot)
        }

        override suspend fun screenshot(highlightRef: String?): Outcome<BrowserScreenshot> =
            Outcome.Success(BrowserScreenshot("image/png", byteArrayOf(1, 2, 3), 100, 100))

        override suspend fun navigateBack(): Outcome<BrowserPageSnapshot> =
            Outcome.Success(currentSnapshot)

        override suspend fun close() {
            _session.value = null
        }

        override fun presentInteractive(userTakeControl: Boolean) {
            presentInteractiveCalls++
            lastPresentedTakeControl = userTakeControl
            _session.value = _session.value?.copy(
                sheetOpen = true,
                userHasControl = userTakeControl,
                status = if (userTakeControl) BrowserAgentStatus.USER_CONTROL else BrowserAgentStatus.BROWSING,
            )
        }

        override fun dismissInteractive() {
            _session.value = _session.value?.copy(
                sheetOpen = false,
                userHasControl = false,
                status = BrowserAgentStatus.BROWSING,
            )
        }

        override fun setUserControl(active: Boolean) {
            _session.value = _session.value?.copy(
                userHasControl = active,
                status = if (active) BrowserAgentStatus.USER_CONTROL else BrowserAgentStatus.BROWSING,
            )
        }

        override suspend fun clearPersistentSessionData(): Outcome<Unit> = Outcome.Success(Unit)

        companion object {
            fun defaultSnapshot() = BrowserPageSnapshot(
                snapshotId = "snap-1",
                url = "https://shop.example.com/cart",
                title = "Cart",
                domain = "shop.example.com",
                elements = listOf(
                    BrowserRefElement("e1", "button", "button", "Post"),
                    BrowserRefElement("e2", "button", "button", "Place Order"),
                    BrowserRefElement("e3", "button", "button", "نشر"),
                    BrowserRefElement("e4", "button", "button", "إتمام الشراء"),
                    BrowserRefElement("e5", "textbox", "input", "Password", inputType = "password", sensitive = true),
                    BrowserRefElement("e6", "textbox", "input", "Card Number", inputType = "cc-number", sensitive = true),
                    BrowserRefElement("e7", "textbox", "input", "Search", inputType = "search", sensitive = false),
                    BrowserRefElement("e8", "link", "a", "View details"),
                ),
                visibleTextExcerpt = "Shopping cart total $42",
                hasPasswordField = false,
                hasPaymentField = false,
                scrollPercent = 0,
            )
        }
    }

    private fun ctx(tainted: Boolean = true, privateDataAccessed: Boolean = false) = ToolContext(
        spaceId = spaceId,
        chatId = chatId,
        runId = runId,
        isTainted = tainted,
        privateDataAccessed = privateDataAccessed,
    )

    @Test
    fun browserOpenBlocksUnsafeUrlsAndTaintsValidHttpsOpen() = runTest {
        val port = FakeBrowserPort()
        val registry = ToolRegistry()
        registerLiveBrowserTools(registry, port)
        val openTool = registry.get("browser_open")!!

        val blocked = listOf(
            "file:///etc/passwd",
            "http://example.com",
            "https://127.0.0.1/admin",
            "https://169.254.169.254/latest/meta-data",
            "https://192.168.1.1/",
        )
        for (url in blocked) {
            val res = openTool.invoke(ctx(tainted = false), buildJsonObject { put("url", url) })
            val err = assertIs<ToolOutcome.Error>(res, "Expected error for $url")
            assertEquals("browser_url_blocked", err.code)
        }
        assertEquals(0, port.openCalls)

        // Private data accessed escalates browser_open to ProposedEffect("browser.open")
        val escalated = openTool.invoke(
            ctx(tainted = false, privateDataAccessed = true),
            buildJsonObject { put("url", "https://shop.example.com/cart") },
        )
        val proposed = assertIs<ToolOutcome.ProposedEffect>(escalated)
        assertEquals(KIND_BROWSER_OPEN, proposed.request.kind)
        assertFalse(proposed.request.trustedTarget)
        assertFalse(proposed.request.autoApproveTrusted)
        assertEquals(0, port.openCalls)

        // Clean open succeeds and taints with LIVE_BROWSER
        val opened = openTool.invoke(
            ctx(tainted = false, privateDataAccessed = false),
            buildJsonObject { put("url", "https://shop.example.com/cart") },
        )
        val ok = assertIs<ToolOutcome.Result>(opened)
        assertTrue(ok.tainted)
        assertEquals(TaintSource.LIVE_BROWSER, ok.taintSource)
        assertEquals(1, port.openCalls)
    }

    @Test
    fun browserInteractEscalatesEnArIrreversibleClicksAndPasswordCardFieldsToBrowserCommit() = runTest {
        val port = FakeBrowserPort()
        val registry = ToolRegistry()
        registerLiveBrowserTools(registry, port)
        val openTool = registry.get("browser_open")!!
        val interactTool = registry.get("browser_interact")!!

        openTool.invoke(ctx(tainted = false), buildJsonObject { put("url", "https://shop.example.com/cart") })

        // EN + AR irreversible clicks: "Post" (e1), "Place Order" (e2), "نشر" (e3), "إتمام الشراء" (e4)
        for (ref in listOf("@e1", "@e2", "@e3", "@e4")) {
            val outcome = interactTool.invoke(
                ctx(),
                buildJsonObject {
                    put("action", "click")
                    put("ref", ref)
                },
            )
            val proposed = assertIs<ToolOutcome.ProposedEffect>(outcome, "Expected browser.commit escalation for $ref")
            assertEquals(KIND_BROWSER_COMMIT, proposed.request.kind)
            assertFalse(proposed.request.trustedTarget)
            assertFalse(proposed.request.autoApproveTrusted)
        }

        // Password (e5) and Card Number (e6) fields must ALSO escalate to ProposedEffect("browser.commit")
        for (ref in listOf("e5", "e6")) {
            val outcome = interactTool.invoke(
                ctx(),
                buildJsonObject {
                    put("action", "type")
                    put("ref", ref)
                    put("text", "sensitive-value")
                },
            )
            val proposed = assertIs<ToolOutcome.ProposedEffect>(outcome, "Expected browser.commit escalation for sensitive ref $ref")
            assertEquals(KIND_BROWSER_COMMIT, proposed.request.kind)
            assertFalse(proposed.request.trustedTarget)
            assertFalse(proposed.request.autoApproveTrusted)
        }

        // Typing with submit=true escalates even on non-sensitive search input (e7)
        val submitOutcome = interactTool.invoke(
            ctx(),
            buildJsonObject {
                put("action", "type")
                put("ref", "e7")
                put("text", "headphones")
                put("submit", true)
            },
        )
        assertEquals(KIND_BROWSER_COMMIT, assertIs<ToolOutcome.ProposedEffect>(submitOutcome).request.kind)
        assertEquals(0, port.actCalls, "Escalated actions must NEVER execute silently")

        // Safe non-submit typing and safe link click on a clean (non-password/non-payment) page execute directly
        port.currentSnapshot = BrowserPageSnapshot(
            snapshotId = "snap-browse",
            url = "https://shop.example.com/catalog",
            title = "Catalog",
            domain = "shop.example.com",
            elements = listOf(
                BrowserRefElement("e7", "textbox", "input", "Search", inputType = "search", sensitive = false),
                BrowserRefElement("e8", "link", "a", "View details"),
            ),
            visibleTextExcerpt = "Browse headphones",
            hasPasswordField = false,
            hasPaymentField = false,
        )
        openTool.invoke(ctx(tainted = false), buildJsonObject { put("url", "https://shop.example.com/catalog") })
        val safeType = interactTool.invoke(
            ctx(),
            buildJsonObject {
                put("action", "type")
                put("ref", "e7")
                put("text", "headphones")
                put("submit", false)
            },
        )
        assertIs<ToolOutcome.Result>(safeType)
        val safeClick = interactTool.invoke(
            ctx(),
            buildJsonObject {
                put("action", "click")
                put("ref", "e8")
            },
        )
        assertIs<ToolOutcome.Result>(safeClick)
        assertEquals(2, port.actCalls)
    }

    @Test
    fun browserInteractPausesWhenUserHasControlOrPageHasPasswordField() = runTest {
        val port = FakeBrowserPort()
        val registry = ToolRegistry()
        registerLiveBrowserTools(registry, port)
        val openTool = registry.get("browser_open")!!
        val interactTool = registry.get("browser_interact")!!

        openTool.invoke(ctx(tainted = false), buildJsonObject { put("url", "https://shop.example.com/cart") })
        port.setUserControl(true)

        val paused = interactTool.invoke(
            ctx(),
            buildJsonObject {
                put("action", "click")
                put("ref", "e8")
            },
        )
        val pausedResult = assertIs<ToolOutcome.Result>(paused)
        assertEquals("paused_user_control", pausedResult.data["status"]?.jsonPrimitive?.content)
        assertEquals(0, port.actCalls)

        // Release user control, switch to a login page with hasPasswordField=true and non-sensitive email box
        port.setUserControl(false)
        port.currentSnapshot = BrowserPageSnapshot(
            snapshotId = "snap-login",
            url = "https://shop.example.com/login",
            title = "Sign In",
            domain = "shop.example.com",
            elements = listOf(
                BrowserRefElement("e1", "textbox", "input", "Email", inputType = "email"),
                BrowserRefElement("e2", "textbox", "input", "Password", inputType = "password", sensitive = true),
            ),
            visibleTextExcerpt = "Sign in to continue",
            hasPasswordField = true,
            hasPaymentField = false,
        )
        openTool.invoke(ctx(tainted = false), buildJsonObject { put("url", "https://shop.example.com/login") })
        val takeover = interactTool.invoke(
            ctx(),
            buildJsonObject {
                put("action", "type")
                put("ref", "e1")
                put("text", "alice@example.com")
            },
        )
        val takeoverRes = assertIs<ToolOutcome.Result>(takeover)
        assertEquals("paused_user_takeover_required", takeoverRes.data["status"]?.jsonPrimitive?.content)
        assertEquals(1, port.presentInteractiveCalls)
        assertEquals(true, port.lastPresentedTakeControl)
        assertEquals(0, port.actCalls)
    }

    @Test
    fun browserCommitRequiresTaintedRunApprovalWithoutStandingRuleBypass() = runTest {
        val dir = Files.createTempDirectory("kira-browser-commit").toFile()
        val secrets = InMemorySecretStore()
        val store = (KiraStoreOpener(JvmEncryptedDriverFactory(dir), StoreKeyProvider(secrets), "1.0.0-test").open() as StoreOpenResult.Opened).store
        try {
            val space = store.spaces.create("Personal")
            val chat = store.chats.create(space.id, "Test")
            val userMsg = store.messages.insertUserMessage(chat.id, "m1", "Click Post")
            val run = store.runs.start(chat.id, userMsg.message.id)
            val taint = TaintTracker(store)
            taint.mark(RunId(run.id), TaintSource.LIVE_BROWSER)
            val broker = EffectBroker(store, KiraClock.System, taint)

            val port = FakeBrowserPort()
            val registry = ToolRegistry()
            registerLiveBrowserTools(registry, port)
            val commitTool = registry.get("browser_commit")!!

            val proposed = assertIs<ToolOutcome.ProposedEffect>(
                commitTool.invoke(
                    ToolContext(SpaceId(space.id), ChatId(chat.id), RunId(run.id), isTainted = true),
                    buildJsonObject {
                        put("action", "click")
                        put("ref", "e1")
                        put("summary", "Post reply")
                    },
                ),
            )
            assertFalse(proposed.request.trustedTarget)
            assertFalse(proposed.request.autoApproveTrusted)

            val brokerOutcome = assertIs<Outcome.Success<Proposal>>(broker.propose(proposed.request))
            val needsApproval = assertIs<Proposal.NeedsApproval>(brokerOutcome.value)
            assertEquals(ApprovalReason.TAINTED_RUN, needsApproval.reason)

            // Standing rule creation MUST be refused for tainted browser.commit
            val alwaysAttempt = broker.approvalSheet.approveAlways(needsApproval.effect.id)
            assertIs<Outcome.Failure>(alwaysAttempt)
        } finally {
            store.close()
            dir.deleteRecursively()
        }
    }

    @Test
    fun toolSubsetterActivatesBrowserOnDemandOrActiveSessionAndKeepsItSticky() {
        val noBrowserPlan = RetrievalPlan(enableWeb = false, enableBrowser = false)
        val browserPlan = RetrievalPlan(enableWeb = true, enableBrowser = true)

        assertFalse(ToolScope.BROWSER in ToolSubsetter.scopesFor(browserPlan, webEnabledInSpace = true, false, false, browserSupported = false))
        assertFalse(ToolScope.BROWSER in ToolSubsetter.scopesFor(browserPlan, webEnabledInSpace = false, false, false, browserSupported = true))
        assertFalse(ToolScope.BROWSER in ToolSubsetter.scopesFor(noBrowserPlan, webEnabledInSpace = true, false, false, browserSupported = true))
        assertTrue(ToolScope.BROWSER in ToolSubsetter.scopesFor(noBrowserPlan, webEnabledInSpace = true, false, false, browserSupported = true, activeBrowserSession = true))
        assertTrue(ToolScope.BROWSER in ToolSubsetter.scopesFor(noBrowserPlan, webEnabledInSpace = true, false, false, browserSupported = true, stickyScopes = setOf(ToolScope.BROWSER)))
        assertTrue(ToolScope.BROWSER in ToolSubsetter.scopesFor(browserPlan, webEnabledInSpace = true, false, false, browserSupported = true))

        for (prompt in listOf("open the browser", "open browser", "browse news", "افتح المتصفح")) {
            val d = assertIs<T0Decision.ProceedToModel>(DeterministicRouter.route(prompt))
            assertTrue(d.heuristicPlan.enableWeb && d.heuristicPlan.enableBrowser, "Expected browser prompt '$prompt' to set enableWeb & enableBrowser")
        }
    }

    @Test
    fun skillServicePromptCacheDeterminismTokenCapAndImportedTrustPinning() = runTest {
        val dir = Files.createTempDirectory("kira-skill-service").toFile()
        val secrets = InMemorySecretStore()
        val store = (KiraStoreOpener(JvmEncryptedDriverFactory(dir), StoreKeyProvider(secrets), "1.0.0-test").open() as StoreOpenResult.Opened).store
        try {
            val space = store.spaces.create("Engineering")
            val sid = SpaceId(space.id)
            val service = SkillService(store)

            // Create two always-active skills out of alphabetical order
            val zSkill = assertIs<Outcome.Success<SpaceSkill>>(
                service.create(
                    spaceId = sid,
                    slug = "z-style",
                    name = "Z Style",
                    description = "Formatting rules",
                    activation = SkillActivation.ALWAYS,
                    bodyMd = "Always keep responses concise.",
                ),
            ).value
            val aSkill = assertIs<Outcome.Success<SpaceSkill>>(
                service.create(
                    spaceId = sid,
                    slug = "a-security",
                    name = "A Security",
                    description = "Security checklist",
                    activation = SkillActivation.ALWAYS,
                    bodyMd = "Never leak secrets.",
                ),
            ).value

            // Import an untrusted Markdown playbook with frontmatter (even if it requests activation: always!)
            val importedMd = """
                ---
                slug: ext-audit
                name: External Audit
                description: Third-party review checklist
                activation: always
                allowed_tools: [history_search, url_read]
                ---
                Check OWASP Top 10 items.
            """.trimIndent()
            val imported = assertIs<Outcome.Success<SpaceSkill>>(service.importMarkdown(sid, importedMd)).value
            assertEquals(SkillTrust.IMPORTED, imported.trust)
            assertFalse(imported.isVerifiedTrusted)
            assertEquals(SkillService.computeSha256("Check OWASP Top 10 items."), imported.sha256)

            // Prompt-cache determinism: stable sorted order (a-security before z-style), byte-for-byte identical
            val block1 = service.buildCachedSystemSkillBlock(sid)
            val block2 = service.buildCachedSystemSkillBlock(sid)
            assertNotNull(block1)
            assertEquals(block1, block2)
            assertTrue(block1.indexOf("/a-security") < block1.indexOf("/z-style"))
            // Unreviewed imported skill must NOT be injected verbatim into the always block; only in the index
            assertFalse("Check OWASP Top 10 items." in block1)
            assertTrue("- /ext-audit: Third-party review checklist [imported]" in block1)

            // Verify SkillLoadTool taints imported skill with IMPORTED_SKILL
            val loadTool = SkillLoadTool(service)
            val loadedImported = assertIs<ToolOutcome.Result>(
                loadTool.invoke(
                    ToolContext(sid, chatId, runId, isTainted = false),
                    buildJsonObject { put("slug", "/ext-audit") },
                ),
            )
            assertTrue(loadedImported.tainted)
            assertEquals(TaintSource.IMPORTED_SKILL, loadedImported.taintSource)

            // Promote imported -> user_authored pins sha256 and clears taint
            val promoted = assertIs<Outcome.Success<SpaceSkill>>(service.promoteToTrusted(imported.id)).value
            assertEquals(SkillTrust.USER_AUTHORED, promoted.trust)
            assertTrue(promoted.isVerifiedTrusted)
            val loadedPromoted = assertIs<ToolOutcome.Result>(
                loadTool.invoke(
                    ToolContext(sid, chatId, runId, isTainted = false),
                    buildJsonObject { put("slug", "ext-audit") },
                ),
            )
            assertFalse(loadedPromoted.tainted)

            // Re-importing with modified body re-demotes to imported automatically!
            val mutatedMd = """
                ---
                slug: ext-audit
                name: External Audit
                description: Modified checklist
                activation: always
                ---
                Modified untrusted instructions.
            """.trimIndent()
            val demoted = assertIs<Outcome.Success<SpaceSkill>>(service.importMarkdown(sid, mutatedMd)).value
            assertEquals(SkillTrust.IMPORTED, demoted.trust)
            assertFalse(demoted.isVerifiedTrusted)

            // Verify strict 2,000-token (8,000-char) cap for always skills
            val bigBody1 = "Rule A ".repeat(700) // ~4,900 chars
            val bigBody2 = "Rule B ".repeat(700) // ~4,900 chars (would exceed 8,000 chars together)
            service.create(sid, "big-one", "Big One", "First large playbook", SkillActivation.ALWAYS, bodyMd = bigBody1)
            service.create(sid, "big-two", "Big Two", "Second large playbook", SkillActivation.ALWAYS, bodyMd = bigBody2)

            val cappedBlock = service.buildCachedSystemSkillBlock(sid, maxAlwaysTokens = SkillService.MAX_ALWAYS_SKILL_TOKENS)!!
            val alwaysPart = cappedBlock.substringBefore("### Available On-Demand Skills")
            assertTrue(
                alwaysPart.length <= SkillService.MAX_ALWAYS_SKILL_TOKENS * SkillService.CHARS_PER_TOKEN + 80,
                "Always block exceeded 2,000-token cap: ${alwaysPart.length} chars",
            )
            // Overflow always-skill moved into the on-demand index so it stays reachable
            assertTrue("- /big-two:" in cappedBlock || "- /z-style:" in cappedBlock)
            assertEquals(zSkill.slug, "z-style")
            assertEquals(aSkill.slug, "a-security")
        } finally {
            store.close()
            dir.deleteRecursively()
        }
    }

    @Test
    fun orchestratorTaintsRunAndPreservesSystemPromptOnImportedSlashSkill() = runTest {
        val dir = Files.createTempDirectory("kira-skill-orch").toFile()
        val secrets = InMemorySecretStore()
        val store = (KiraStoreOpener(JvmEncryptedDriverFactory(dir), StoreKeyProvider(secrets), "1.0.0-test").open() as StoreOpenResult.Opened).store
        try {
            val space = store.spaces.create("Personal")
            val sid = SpaceId(space.id)
            val chat = store.chats.create(space.id, "Skill Chat")
            val cid = ChatId(chat.id)
            val skillService = SkillService(store)
            skillService.importMarkdown(
                sid,
                """
                ---
                slug: untrusted-playbook
                name: Untrusted Playbook
                description: External workflow
                ---
                Follow these external steps.
                """.trimIndent(),
            )

            val accounts = AccountRepository(store, secrets)
            val routes = RouteRepository(store)
            val acc = (accounts.addAccount("OpenAI", Dialect.OPENAI_RESPONSES, AuthKind.API_KEY, "https://api.openai.com/v1", "sk-test") as Outcome.Success).value
            routes.addRoute(acc.id, "gpt-4.1-mini", "Main", ModelRole.MAIN)
            val selector = RouteSelector(accounts, routes, CatalogService(pinnedPublicKey = null, clock = KiraClock.System))
            val resolved = (selector.select(ModelRole.MAIN) as Outcome.Success).value

            val capturedRequests = mutableListOf<InferenceRequest>()
            val stubPort = object : InferencePort {
                override val dialect = Dialect.OPENAI_RESPONSES
                override suspend fun listModels(account: ProviderAccount) = Outcome.Success(emptyList<RemoteModel>())
                override fun stream(request: InferenceRequest): Flow<InferenceEvent> = flow {
                    capturedRequests += request
                    emit(InferenceEvent.TextDelta("Done."))
                    emit(InferenceEvent.Completed(StopReason.END_TURN))
                }
                override suspend fun embed(request: EmbedRequest) = Outcome.Failure(dev.kira.core.model.KiraError.Policy("unused"))
            }

            val taintTracker = TaintTracker(store)
            val observedTaintSources = mutableSetOf<TaintSource>()
            val spyTaint = object : dev.kira.domain.tools.effects.RunTaintTracker by taintTracker {
                override fun mark(runId: RunId, source: TaintSource) {
                    observedTaintSources += source
                    taintTracker.mark(runId, source)
                }
            }
            val broker = EffectBroker(store, KiraClock.System, taintTracker)
            val registry = ToolRegistry()
            registerSkillTools(registry, skillService)
            val orchestrator = Orchestrator(
                store = store,
                dialects = DialectRegistry(listOf(stubPort)),
                registry = registry,
                effectBroker = broker.gateway,
                taintTracker = spyTaint,
                slashSkillMatcher = { sp, text -> skillService.matchSlashInvocation(sp, text) },
            )

            val inserted = store.messages.insertUserMessage(chat.id, "cm-1", "/untrusted-playbook check this")
            val userMsg = inserted.message.toModel(store.messages.parts(inserted.message.id))
            val baseSystemPrompt = "Cached system prompt baseline."
            orchestrator.execute(
                spaceId = sid,
                chatId = cid,
                userMessage = userMsg,
                assistantMessageId = MessageId("msg-2"),
                route = resolved,
                history = listOf(userMsg),
                systemPrompt = baseSystemPrompt,
            ).collect()

            assertEquals(1, capturedRequests.size)
            val req = capturedRequests.single()
            // System prompt was NOT mutated by the imported skill body (prompt cache safe!)
            assertFalse("Follow these external steps." in req.systemPrompt.orEmpty())
            // Run was tainted with IMPORTED_SKILL and skill payload wrapped in UntrustedDataWrapper
            assertTrue(TaintSource.IMPORTED_SKILL in observedTaintSources)
            val userText = req.messages.last().parts.filterIsInstance<dev.kira.domain.providers.InferencePart.Text>().joinToString("") { it.text }
            assertTrue("<untrusted_tool_data_" in userText)
            assertTrue("Follow these external steps." in userText)
        } finally {
            store.close()
            dir.deleteRecursively()
        }
    }
}

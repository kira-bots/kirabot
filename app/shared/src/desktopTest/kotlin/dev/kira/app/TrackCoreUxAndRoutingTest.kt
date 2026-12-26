package dev.kira.app

import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.runDesktopComposeUiTest
import dev.kira.app.di.isolatedKira
import dev.kira.core.database.ImageExifStripper
import dev.kira.core.database.StoreSession
import dev.kira.core.database.UserMessageInsert
import dev.kira.security.net.EgressDecision
import dev.kira.security.net.EgressPurpose
import dev.kira.security.net.Origin
import dev.kira.core.testing.InMemorySecretStore
import dev.kira.ui.chat.ChatIssue
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.job
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runTest
import java.awt.Color
import java.awt.image.BufferedImage
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.nio.file.Files
import javax.imageio.ImageIO
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

@OptIn(ExperimentalTestApi::class)
class TrackCoreUxAndRoutingTest {

    /** Builds a real JPEG with an EXIF APP1 Orientation tag (1..8) so upright rotation can be verified on pixels. */
    private fun makeJpegWithExifOrientation(width: Int, height: Int, orientation: Int): ByteArray {
        val img = BufferedImage(width, height, BufferedImage.TYPE_INT_RGB).apply {
            val g = createGraphics()
            g.color = Color.BLUE
            g.fillRect(0, 0, width, height)
            // Paint top-left quadrant red so rotation is visually verifiable on pixel coordinates.
            g.color = Color.RED
            g.fillRect(0, 0, width / 2, height / 2)
            g.dispose()
        }
        val rawOut = ByteArrayOutputStream()
        ImageIO.write(img, "jpeg", rawOut)
        val raw = rawOut.toByteArray()
        assertTrue(raw.size > 2 && raw[0] == 0xFF.toByte() && raw[1] == 0xD8.toByte())

        // Little-endian TIFF header + 1 IFD entry for tag 0x0112 (Orientation)
        val tiff = byteArrayOf(
            'I'.code.toByte(), 'I'.code.toByte(), 0x2A, 0x00,
            0x08, 0x00, 0x00, 0x00, // IFD0 offset = 8
            0x01, 0x00, // 1 entry
            0x12, 0x01, // tag 0x0112 (Orientation)
            0x03, 0x00, // SHORT
            0x01, 0x00, 0x00, 0x00, // count = 1
            orientation.toByte(), 0x00, 0x00, 0x00, // value
            0x00, 0x00, 0x00, 0x00, // next IFD = 0
        )
        val exifPayload = "Exif\u0000\u0000".encodeToByteArray() + tiff
        val segLen = exifPayload.size + 2
        val app1 = byteArrayOf(
            0xFF.toByte(), 0xE1.toByte(),
            ((segLen ushr 8) and 0xFF).toByte(), (segLen and 0xFF).toByte(),
        ) + exifPayload

        return byteArrayOf(raw[0], raw[1]) + app1 + raw.copyOfRange(2, raw.size)
    }

    @Test fun exifUprightNormalizationRotatesAndDownscalesBeforeStripping() {
        // 40x20 landscape image tagged EXIF Orientation=6 (90° CW) must become 20x40 portrait upright!
        val rotatedInput = makeJpegWithExifOrientation(width = 40, height = 20, orientation = 6)
        assertEquals(6, ImageExifStripper.readJpegOrientation(rotatedInput))

        val (uprightBytes, uprightMime) = normalizeImageForAttachment(rotatedInput, "image/jpeg", maxLongEdgePx = 2048)
        assertEquals("image/jpeg", uprightMime)
        assertEquals(1, ImageExifStripper.readJpegOrientation(uprightBytes), "normalized JPEG has upright pixels with no rotated EXIF tag")
        val decoded = ImageIO.read(ByteArrayInputStream(uprightBytes))
        assertNotNull(decoded)
        assertEquals(20, decoded.width, "90° CW rotation must swap width and height")
        assertEquals(40, decoded.height)

        // Downscaling: 40x20 with maxLongEdgePx=16 scales long edge down to 16.
        val (scaledBytes, _) = normalizeImageForAttachment(rotatedInput, "image/jpeg", maxLongEdgePx = 16)
        val scaled = ImageIO.read(ByteArrayInputStream(scaledBytes))
        assertNotNull(scaled)
        assertTrue(maxOf(scaled.width, scaled.height) <= 16)

        // Animated GIF passes through untouched.
        val fakeGif = "GIF89a".encodeToByteArray()
        val (gifOut, gifMime) = normalizeImageForAttachment(fakeGif, "image/gif")
        assertEquals("image/gif", gifMime)
        assertTrue(fakeGif.contentEquals(gifOut))
    }

    @Test fun attachmentBatchDeduplicatesCapsAtEightAndReportsCameraIssues() = runTest {
        val dir = Files.createTempDirectory("kira-batch-attach").toFile().apply { deleteOnExit() }
        val kira = isolatedKira(testPlatform(dir, InMemorySecretStore()))
        val controller = KiraAppController(kira.koin, backgroundScope)
        assertNotNull(controller.start())
        controller.refreshAll()

        // 10 files with 1 duplicate (file-0 repeated) + 1 unsupported zip -> capped at 8 valid unique files.
        val batch = buildList {
            repeat(10) { idx ->
                add(PickedFile("note-$idx.txt", "text/plain", "content-$idx".encodeToByteArray()))
            }
            add(PickedFile("dup-0.txt", "text/plain", "content-0".encodeToByteArray()))
            add(PickedFile("bad.zip", "application/zip", ByteArray(4)))
        }
        controller.addAttachments(batch).join()
        assertEquals(MAX_PENDING_ATTACHMENTS, controller.ui.value.chat.pendingAttachments.size, "pending attachments must cap at 8")
        assertEquals(ChatIssue.ATTACHMENT_TYPE, controller.ui.value.chat.issue, "unsupported file reports ATTACHMENT_TYPE")

        controller.reportCameraPermissionDenied()
        assertEquals(ChatIssue.CAMERA_PERMISSION_DENIED, controller.ui.value.chat.issue)
        controller.reportCameraUnavailable()
        assertEquals(ChatIssue.CAMERA_UNAVAILABLE, controller.ui.value.chat.issue)
    }

    @Test fun composerPlusOpensAttachmentMenuAndCameraDeniedOffersOpenSettings() = runDesktopComposeUiTest(width = 412, height = 915) {
        val dir = Files.createTempDirectory("kira-attach-menu-ui").toFile().apply { deleteOnExit() }
        val koin = isolatedKira(testPlatform(dir, InMemorySecretStore())).koin
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val controller = KiraAppController(koin, scope)
        var openedSettings = 0
        try {
            setContent {
                KiraApp(
                    controller = controller,
                    attachmentPickers = AttachmentPickers(
                        pickCamera = { FilePickResult.PermissionDenied },
                        pickPhotos = {
                            FilePickResult.PickedMany(
                                listOf(
                                    PickedFile("p1.txt", "text/plain", "photo-1".encodeToByteArray()),
                                    PickedFile("p2.txt", "text/plain", "photo-2".encodeToByteArray()),
                                ),
                            )
                        },
                        pickFiles = { FilePickResult.Cancelled },
                    ),
                    openAppSettings = { openedSettings++ },
                )
            }
            waitUntil(timeoutMillis = 20_000) { controller.ui.value.ready && controller.ui.value.chat.activeChatId != null }
            waitForIdle()

            onNodeWithTag("chat.composer.attach").performClick()
            waitForIdle()
            onNodeWithTag("chat.attach.camera").assertExists()
            onNodeWithTag("chat.attach.photos").assertExists()
            onNodeWithTag("chat.attach.files").assertExists()

            // Tap Photos -> adds 2 attachments in a batch.
            onNodeWithTag("chat.attach.photos").performClick()
            waitUntil(timeoutMillis = 10_000) { controller.ui.value.chat.pendingAttachments.size == 2 }

            // Tap Camera (returns PermissionDenied) -> shows error banner with Open Settings CTA.
            onNodeWithTag("chat.composer.attach").performClick()
            waitForIdle()
            onNodeWithTag("chat.attach.camera").performClick()
            waitUntil(timeoutMillis = 10_000) { controller.ui.value.chat.issue == ChatIssue.CAMERA_PERMISSION_DENIED }
            waitForIdle()
            onNodeWithTag("chat.error.retry").performClick()
            assertEquals(1, openedSettings, "Open Settings CTA must invoke platform openAppSettings callback")
        } finally {
            runBlocking {
                scope.coroutineContext.job.cancelAndJoin()
                koin.get<StoreSession>().close()
            }
        }
    }

    @Test fun mainKiraHomeProtectionThreadCardReturnPillAndDirectoryFilteringWork() = runDesktopComposeUiTest(width = 412, height = 915) {
        val dir = Files.createTempDirectory("kira-main-kira-ui").toFile().apply { deleteOnExit() }
        val koin = isolatedKira(testPlatform(dir, InMemorySecretStore())).koin
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val controller = KiraAppController(koin, scope)
        try {
            setContent { KiraApp(controller = controller) }
            waitUntil(timeoutMillis = 20_000) { controller.ui.value.ready && controller.ui.value.chat.activeChatId != null }
            val rt = assertNotNull(controller.runtimeForTests)
            val spaceId = rt.store.spaces.list().single().id
            val home = rt.store.chats.ensureHomeChat(spaceId)
            assertTrue(controller.ui.value.chat.isHomeChat, "space must start on protected Main Kira home chat")

            // Home chat cannot be archived or trashed at repository level either.
            rt.store.chats.archive(home.id)
            rt.store.chats.trash(home.id)
            assertEquals("active", rt.store.chats.get(home.id)!!.state)

            // Open ChatActionsSheet on Main Kira -> Archive/Trash/Move MUST be hidden.
            onNodeWithTag("chat.actions").performClick()
            waitForIdle()
            onNodeWithTag("chat.actions.sheet").assertExists()
            onAllNodes(hasTestTag("chat.actions.archive")).assertCountEquals(0)
            onAllNodes(hasTestTag("chat.actions.trash")).assertCountEquals(0)
            onAllNodes(hasTestTag("chat.actions.move")).assertCountEquals(0)
            onNodeWithTag("chat.actions.close").performClick()
            waitForIdle()

            // Seed a Main Kira user message + 3 focused threads across Running / Waiting Approval / Completed states.
            val uHome = (rt.store.messages.insertUserMessage(home.id, "u-home-spawn", "Research KMP migration plan") as UserMessageInsert.Inserted).message
            rt.store.messages.transition(uHome.id, "sending", "complete")
            val spawned = rt.store.chats.createThread(
                spaceId = spaceId,
                parentChatId = home.id,
                spawnSourceMessageId = uHome.id,
                title = "KMP Migration Plan",
                threadStatus = "completed",
            )
            rt.store.chats.updateThreadMeta(spawned.id, "completed", "Completed 4-step migration checklist.")
            val runningThread = rt.store.chats.createThread(
                spaceId = spaceId,
                parentChatId = home.id,
                spawnSourceMessageId = null,
                title = "Live CI Triage",
                threadStatus = "running",
            )
            val waitingThread = rt.store.chats.createThread(
                spaceId = spaceId,
                parentChatId = home.id,
                spawnSourceMessageId = null,
                title = "Deploy Staging Approval",
                threadStatus = "waiting_approval",
            )
            runBlocking { controller.refreshAll() }
            waitUntil(timeoutMillis = 10_000) {
                onAllNodes(hasTestTag("chat.thread-card.${spawned.id}")).fetchSemanticsNodes().isNotEmpty()
            }

            // Attention dot must appear on the Chats bottom tab because running/waiting threads exist.
            onNodeWithTag("nav.threads").assertExists()
            onNodeWithTag("nav.threads.badge", useUnmergedTree = true).assertExists()

            // 1-tap Open thread from inline Thread Card -> switches to spawned thread & shows `← Kira` return pill.
            onNodeWithTag("chat.thread-card.${spawned.id}.open").performClick()
            waitUntil(timeoutMillis = 10_000) { controller.ui.value.chat.activeChatId == spawned.id }
            waitForIdle()
            assertFalse(controller.ui.value.chat.isHomeChat)
            onNodeWithTag("chat.back-to-home").assertExists()

            // 1-tap `← Kira` return pill -> jumps back to Main Kira.
            onNodeWithTag("chat.back-to-home").performClick()
            waitUntil(timeoutMillis = 10_000) { controller.ui.value.chat.activeChatId == home.id }
            waitForIdle()
            assertTrue(controller.ui.value.chat.isHomeChat)

            // Instant 1-tap Chats directory tab: open via bottom bar, filter by status & search, jump in 1 tap.
            onNodeWithTag("nav.threads").performClick()
            waitForIdle()
            onNodeWithTag("chats.directory.root").assertExists()
            onNodeWithTag("chats.directory.item.${spawned.id}").assertExists()
            onNodeWithTag("chats.directory.item.${runningThread.id}").assertExists()
            onNodeWithTag("chats.directory.item.${waitingThread.id}").assertExists()

            // Filter Running -> only runningThread shown.
            onNodeWithTag("chats.filter.running").performClick()
            waitForIdle()
            onNodeWithTag("chats.directory.item.${runningThread.id}").assertExists()
            onAllNodes(hasTestTag("chats.directory.item.${spawned.id}")).assertCountEquals(0)

            // Filter Needs Approval -> only waitingThread shown.
            onNodeWithTag("chats.filter.waiting_approval").performClick()
            waitForIdle()
            onNodeWithTag("chats.directory.item.${waitingThread.id}").assertExists()
            onAllNodes(hasTestTag("chats.directory.item.${runningThread.id}")).assertCountEquals(0)

            // Filter All + search "CI Triage" -> jump straight into runningThread!
            onNodeWithTag("chats.filter.all").performClick()
            waitForIdle()
            onNodeWithTag("chats.directory.search").performTextInput("CI Triage")
            waitForIdle()
            onNodeWithTag("chats.directory.item.${runningThread.id}").performClick()
            waitUntil(timeoutMillis = 10_000) { controller.ui.value.chat.activeChatId == runningThread.id }
        } finally {
            runBlocking {
                scope.coroutineContext.job.cancelAndJoin()
                koin.get<StoreSession>().close()
            }
        }
    }

    @Test fun searxngConfigRegistersEgressPurposeSearchAndDeepLinksWork() = runTest {
        val dir = Files.createTempDirectory("kira-searxng-links").toFile().apply { deleteOnExit() }
        val kira = isolatedKira(testPlatform(dir, InMemorySecretStore()))
        val controller = KiraAppController(kira.koin, backgroundScope)
        val rt = assertNotNull(controller.start())

        // DeepLinkRouter resolves kira://voice/start and kira://chat/new cleanly.
        val voiceStart = DeepLinkRouter.resolve("kira://voice/start")
        assertEquals(KiraRoute.Voice, voiceStart.route)
        assertEquals("start", voiceStart.action)

        val chatNew = DeepLinkRouter.resolve("kira://chat/new")
        assertIs<KiraRoute.Chat>(chatNew.route)
        assertEquals("new", chatNew.action)

        // SearXNG settings persist and register EgressPurpose.SEARCH in DestinationPolicy immediately.
        val origin = Origin("http", "192.168.1.99", 8080)
        assertIs<EgressDecision.Denied>(rt.policy.decide(EgressPurpose.SEARCH, origin))

        controller.setWebSearchConfig(
            provider = "searxng",
            apiKey = "",
            baseUrl = "http://192.168.1.99:8080",
            exclusiveMode = true,
        )
        // Wait for controller coroutine to persist, sync destinations, and publish updated UI snapshot.
        val enabledUi = controller.ui.first {
            it.settings.webSearchProvider == "searxng" &&
                rt.policy.decide(EgressPurpose.SEARCH, origin) is EgressDecision.Allowed
        }
        assertEquals("searxng", enabledUi.settings.webSearchProvider)
        assertEquals("http://192.168.1.99:8080", enabledUi.settings.webSearchBaseUrl)
        assertTrue(enabledUi.settings.webSearchExclusiveMode)

        // Clearing web search removes the EgressPurpose.SEARCH destination immediately.
        controller.setWebSearchConfig(null, "", null, false)
        val clearedUi = controller.ui.first {
            it.settings.webSearchProvider == null &&
                rt.policy.decide(EgressPurpose.SEARCH, origin) is EgressDecision.Denied
        }
        assertEquals(null, clearedUi.settings.webSearchProvider)
    }

    @Test fun kiraDeepLinksStartVoiceAndCreateNewChatInApp() = runDesktopComposeUiTest(width = 412, height = 915) {
        val dir = Files.createTempDirectory("kira-deeplinks-new").toFile().apply { deleteOnExit() }
        val koin = isolatedKira(testPlatform(dir, InMemorySecretStore())).koin
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val controller = KiraAppController(koin, scope)
        val links = MutableStateFlow<String?>(null)
        try {
            setContent { KiraApp(controller = controller, deepLinks = links) }
            waitUntil(timeoutMillis = 20_000) { controller.ui.value.ready && controller.ui.value.chat.activeChatId != null }
            waitForIdle()
            val initialChatId = assertNotNull(controller.ui.value.chat.activeChatId)

            links.value = "kira://chat/new"
            waitUntil(timeoutMillis = 10_000) {
                val cur = controller.ui.value.chat.activeChatId
                cur != null && cur != initialChatId
            }

            links.value = "kira://voice/start"
            waitUntil(timeoutMillis = 10_000) {
                onAllNodes(hasTestTag("voice.root")).fetchSemanticsNodes().isNotEmpty()
            }
        } finally {
            runBlocking {
                scope.coroutineContext.job.cancelAndJoin()
                koin.get<StoreSession>().close()
            }
        }
    }

    @Test fun nestedBackNavigationAndMultiKeyPickerDeduplicationWork() = runTest {
        val dir = Files.createTempDirectory("kira-nested-back-picker").toFile().apply { deleteOnExit() }
        val koin = isolatedKira(testPlatform(dir, InMemorySecretStore())).koin
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val controller = KiraAppController(koin, scope)
        try {
            controller.start()
            val rt = assertNotNull(controller.runtimeForTests)
            val sid = rt.store.spaces.list().single().id
            val chat1 = rt.store.chats.ensureHomeChat(sid)
            val chat2 = rt.store.chats.create(sid, "Level 2", parentChatId = chat1.id)
            val chat3 = rt.store.chats.create(sid, "Level 3", parentChatId = chat2.id)

            // Back navigation walks Chat 3 -> Chat 2 -> Chat 1 cleanly!
            controller.selectChat(chat3.id)
            controller.refreshAll()
            assertEquals(chat3.id, controller.ui.value.chat.activeChatId)
            assertEquals(chat2.id, controller.ui.value.chat.parentChatId)
            assertEquals("Level 2", controller.ui.value.chat.parentChatTitle)

            controller.openParentChat()
            controller.refreshAll()
            assertEquals(chat2.id, controller.ui.value.chat.activeChatId)
            assertEquals(chat1.id, controller.ui.value.chat.parentChatId)

            controller.openParentChat()
            controller.refreshAll()
            assertEquals(chat1.id, controller.ui.value.chat.activeChatId)

            // Two Gemini accounts with identical default label & host deduplicate into ONE Helium row with #1/#2 switchers
            // and never show raw "generativelanguage.googleapis.com" hostnames!
            val a1 = (rt.accounts.addAccount("Gemini", dev.kira.domain.providers.Dialect.GEMINI, dev.kira.domain.providers.AuthKind.API_KEY, "https://generativelanguage.googleapis.com", "k1") as dev.kira.core.model.Outcome.Success).value
            val a2 = (rt.accounts.addAccount("Gemini", dev.kira.domain.providers.Dialect.GEMINI, dev.kira.domain.providers.AuthKind.API_KEY, "https://generativelanguage.googleapis.com", "k2") as dev.kira.core.model.Outcome.Success).value
            rt.routes.addRoute(a1.id, "gemini-4-helium", "Gemini 4 Helium", dev.kira.domain.providers.ModelRole.MAIN)
            rt.routes.addRoute(a2.id, "gemini-4-helium", "Gemini 4 Helium", null)
            controller.modelPicker?.open()
            controller.refreshAll()
            val geminiSection = controller.ui.value.modelPicker.sections.first { it.id == "gemini" }
            val heliumRows = geminiSection.models.filter { it.modelId == "gemini-4-helium" }
            assertEquals(1, heliumRows.size, "Multi-key Gemini 4 Helium must deduplicate into one card")
            assertEquals(2, heliumRows.single().alternateKeys.size, "Card must expose compact #1/#2 key switchers")
            assertTrue(
                geminiSection.accountsLabel.orEmpty().contains("generativelanguage.googleapis.com").not(),
                "Raw hostname must be stripped from Gemini section header: ${geminiSection.accountsLabel}",
            )
            // Notifications table accepts kind="system" for daemon schedule inbox delivery without CHECK failure.
            val posted = rt.store.notifications.postInboxItem(
                spaceId = sid,
                kind = "system",
                title = "BTC Price",
                body = "BTC/USD: $44,788.24",
                deepLink = "kira://chat/${chat2.id}",
                dedupeKey = "daemon:oblien:99",
                priority = "high",
            )
            assertTrue(posted)

            // DeepLinkRouter parses ?space=<spaceId> on kira://chat/<chatId> links cleanly.
            val resolvedLink = assertNotNull(DeepLinkRouter.resolve("kira://chat/${chat2.id}?space=$sid"))
            val chatRoute = assertIs<KiraRoute.Chat>(resolvedLink.route)
            assertEquals(chat2.id, chatRoute.chatId)
            assertEquals(sid, chatRoute.spaceId)

            // Reopen push deduplication: recording NSE-seen IDs persists canonical IDs so foreground catch-up skips duplicates.
            controller.recordSeenPushEventIds(setOf("daemon:oblien:77", "daemon-event:oblien:77"))
            val deadline = System.currentTimeMillis() + 5_000L
            while (System.currentTimeMillis() < deadline && rt.store.settings.get("push.seen_event_ids") == null) {
                kotlinx.coroutines.delay(25)
            }
            val storedSeen = dev.kira.domain.notifications.PushEventDedupe.parseSeenIds(rt.store.settings.get("push.seen_event_ids"))
            assertTrue("daemon:oblien:77" in storedSeen, "NSE-seen canonical push event ID must persist in settings: $storedSeen")
        } finally {
            controller.shutdown()
        }
    }

    @Test fun mcpServersScreenExpands55ToolsLazilyAndFiltersByQuery() = runDesktopComposeUiTest(width = 412, height = 915) {
        val fiftyFiveTools = (1..55).map { idx ->
            dev.kira.ui.mcp.McpToolUi(
                serverId = "srv-big",
                name = if (idx == 42) "t3_read_messages_special" else "tool_item_$idx",
                description = "Tool description #$idx for lazy list verification",
                policy = "allow",
                digestChanged = false,
            )
        }
        val state = dev.kira.ui.mcp.McpScreenState(
            servers = listOf(
                dev.kira.ui.mcp.McpServerUi(
                    id = "srv-big",
                    label = "Big T3 Relay",
                    transport = "http",
                    endpoint = "https://relay.example.test/mcp",
                    enabled = true,
                    quarantined = false,
                    tools = fiftyFiveTools,
                ),
            ),
            stdioSupported = false,
        )
        setContent {
            dev.kira.ui.designsystem.theme.KiraTheme(dark = true) {
                dev.kira.ui.mcp.McpServersScreen(
                    state = state,
                    onAddServer = {},
                    onSetPolicy = { _, _, _ -> },
                    onApproveDigest = { _, _ -> },
                    onRemoveServer = {},
                )
            }
        }
        waitForIdle()
        // Expand the 55-tool server card; flattened LazyColumn items must render cleanly without nesting crash!
        onNodeWithTag("mcp.tools.toggle.srv-big").performClick()
        waitForIdle()
        // Filter tools using search input and verify tool #42 surfaces immediately.
        onNodeWithTag("mcp.tools.search.srv-big").performTextInput("t3_read_messages_special")
        waitForIdle()
        assertTrue(
            onAllNodes(hasTestTag("mcp.tool.srv-big.t3_read_messages_special")).fetchSemanticsNodes().isNotEmpty(),
            "Search filter inside flattened 55-tool LazyColumn must surface matching tool",
        )
    }
}

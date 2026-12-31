package dev.kira.ui.chat

import androidx.compose.foundation.layout.Column
import androidx.compose.material3.Text
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.platform.ClipboardManager
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertContentDescriptionEquals
import androidx.compose.ui.test.assertHasClickAction
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.click
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.getBoundsInRoot
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.performScrollToIndex
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.runDesktopComposeUiTest
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.style.ResolvedTextDirection
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.height
import dev.kira.ui.designsystem.components.KiraMessageBubble
import dev.kira.ui.designsystem.i18n.KiraLanguage
import dev.kira.ui.designsystem.i18n.ProvideKiraLocale
import dev.kira.ui.kit.theme.KiraTheme
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

@OptIn(ExperimentalTestApi::class)
class ChatPresentationTest {
    @Test fun activeRoutineClearsTheOldestReplyInBothDirections() {
        for (language in listOf(KiraLanguage.EN, KiraLanguage.AR)) {
            for (dark in listOf(true, false)) {
                runDesktopComposeUiTest(width = 360, height = 720) {
                    val replies = List(12) { ChatMessageUi("reply$it", false, "Report $it", timestampLabel = "12:48 PM") }
                    setContent {
                        ProvideKiraLocale(language) {
                            KiraTheme(dark = dark) {
                                ChatScreen(
                                    state = ChatScreenState(
                                        activeChatId = "chat",
                                        messages = replies,
                                        activeAutomations = listOf(ActiveChatAutomationUi("d", "Studio", "r", "Report", "2h")),
                                    ),
                                    onSelectSpace = {}, onSelectChat = {}, onNewChat = {},
                                    onSend = {}, onStop = {}, onRetry = {}, onStopChatAutomation = { _, _ -> },
                                )
                            }
                        }
                    }
                    onNodeWithTag("chat.messages").performScrollToIndex(replies.lastIndex)
                    val pill = onNodeWithTag("chat.active-automation-pill", useUnmergedTree = true).assertIsDisplayed()
                    val first = onNodeWithTag("chat.msg.reply0", useUnmergedTree = true).assertIsDisplayed()
                    val gap = first.getUnclippedBoundsInRoot().top - pill.getBoundsInRoot().bottom
                    assertTrue(gap >= 16.dp, "Routine gap $gap for $language dark=$dark")
                }
            }
        }
    }

    /**
     * An older message has no permanent toolbar. A long press shows its actions in a row under the message (never a
     * menu beside it), using the action buttons themselves, and acting or long-pressing again hides the row.
     */
    @Suppress("DEPRECATION")
    @Test fun olderMessagesShowTheirActionsInARowUnderTheMessageOnLongPress() = runDesktopComposeUiTest(width = 320, height = 568) {
        val latest = mutableStateOf(false)
        val busy = mutableStateOf(false)
        val expanded = mutableStateOf(false)
        var edited = 0
        var clipboardText: String? = null
        val prompt = ChatMessageUi("m1", isUser = true, text = "Revise this.", canModify = true)
        setContent {
            ProvideKiraLocale(KiraLanguage.EN) {
                KiraTheme(dark = false) {
                    val platformClipboard = LocalClipboardManager.current
                    val clipboard = object : ClipboardManager by platformClipboard {
                        override fun setText(annotatedString: AnnotatedString) { clipboardText = annotatedString.text }
                    }
                    CompositionLocalProvider(LocalClipboardManager provides clipboard) {
                        MessageActionHost(
                            message = prompt,
                            showActions = latest.value || expanded.value,
                            expanded = expanded.value,
                            onExpandedChange = { expanded.value = it },
                            enabled = !busy.value,
                            onAction = { edited++ },
                            onSelectVersion = {},
                        ) { Text(prompt.text, modifier = Modifier.testTag("body")) }
                    }
                }
            }
        }
        onNodeWithTag("chat.message.edit").assertDoesNotExist()
        onNodeWithText("Edit message").assertDoesNotExist()
        onNodeWithTag("chat.message.m1.actions").performTouchInput { longClick() }
        // The row sits below the message, not beside it.
        val body = onNodeWithTag("body").getBoundsInRoot()
        val row = onNodeWithTag("chat.message.m1.toolbar").getBoundsInRoot()
        assertTrue(row.top >= body.bottom, "actions start at ${row.top}, message ends at ${body.bottom}")
        onNodeWithTag("chat.message.edit").performClick()
        assertEquals(1, edited)
        assertEquals(false, expanded.value, "acting closes the row")
        onNodeWithTag("chat.message.edit").assertDoesNotExist()
        // A second long press toggles the row closed again.
        onNodeWithTag("chat.message.m1.actions").performTouchInput { longClick() }
        onNodeWithTag("chat.message.edit").assertExists()
        onNodeWithTag("chat.message.m1.actions").performTouchInput { longClick() }
        onNodeWithTag("chat.message.edit").assertDoesNotExist()
        runOnIdle { latest.value = true }
        val edit = onNodeWithTag("chat.message.edit")
        val bounds = edit.getBoundsInRoot()
        assertTrue(bounds.right - bounds.left >= 32.dp && bounds.right - bounds.left <= 40.dp, "expected compact action icon width (32..40dp), got ${bounds.right - bounds.left}")
        edit.performClick()
        assertEquals(2, edited)
        runOnIdle { busy.value = true }
        onNodeWithTag("chat.message.edit").assertDoesNotExist()
        onNodeWithTag("chat.message.prompt.copy").performClick()
        assertEquals(prompt.text, clipboardText)
    }

    @Test fun deletingTheLastTrashedChatKeepsArchiveAtItsTapLocation() =
        runDesktopComposeUiTest(width = 420, height = 1000) {
            val trashed = mutableStateOf(listOf(ChatListItemUi("removed", "Discarded chat", "Personal")))
            var archived = false
            val actions = object : ChatActions by ChatActions.None {
                override fun deleteForever(chatId: String) {
                    trashed.value = trashed.value.filterNot { it.id == chatId }
                }

                override fun archive() { archived = true }
            }
            setContent {
                ProvideKiraLocale(KiraLanguage.EN) {
                    KiraTheme(dark = false) {
                        ChatActionsSheet(
                            organize = ChatOrganizeUi(title = "Current chat", trashed = trashed.value),
                            actions = actions,
                            streaming = false,
                            onDismiss = {},
                        )
                    }
                }
            }
            onNodeWithTag("chat.trash.0.delete").performClick()
            val archive = onNodeWithTag("chat.actions.archive")
            val sheet = onNodeWithTag("chat.actions.sheet")
            val archiveBefore = archive.assertIsDisplayed().getBoundsInRoot()
            val sheetBefore = sheet.getBoundsInRoot()
            onNodeWithTag("chat.trash.0.confirm").performClick()
            onNodeWithText("Discarded chat").assertDoesNotExist()
            assertEquals(sheetBefore, sheet.getBoundsInRoot())
            assertEquals(archiveBefore, archive.getBoundsInRoot())
            archive.performTouchInput { click() }
            runOnIdle { assertTrue(archived) }
        }

    /** A new chat shows the Kira mark large and centred directly above the welcome prompt, on phones and tablets. */
    @Test fun aNewChatShowsALargeCentredLogoAboveTheWelcomePrompt() {
        for ((width, height) in listOf(390 to 844, 820 to 1180)) {
            runDesktopComposeUiTest(width = width, height = height) {
                setContent {
                    ProvideKiraLocale(KiraLanguage.EN) {
                        KiraTheme(dark = false) {
                            ChatScreen(
                                state = ChatScreenState(),
                                onSelectSpace = {}, onSelectChat = {}, onNewChat = {},
                                onSend = {}, onStop = {}, onRetry = {},
                                chatActions = object : ChatActions by ChatActions.None {},
                            )
                        }
                    }
                }
                val logo = onNodeWithTag("chat.welcome.logo", useUnmergedTree = true).assertIsDisplayed().getBoundsInRoot()
                val prompt = onNodeWithText("What can I help with?").assertIsDisplayed().getBoundsInRoot()
                assertTrue(logo.right - logo.left >= 48.dp, "logo is ${logo.right - logo.left} wide at ${width}x$height")
                assertTrue(logo.bottom <= prompt.top, "logo overlaps the prompt at ${width}x$height")
                assertTrue(prompt.top - logo.bottom <= 24.dp, "logo is detached from the prompt at ${width}x$height")
                val logoCentre = (logo.left + logo.right) / 2
                val promptCentre = (prompt.left + prompt.right) / 2
                assertTrue((logoCentre - promptCentre).value in -2f..2f, "logo is off centre at ${width}x$height")
            }
        }
    }

    @Test fun interruptedReplyOffersRetryAndSelectsThePriorVersion() = runDesktopComposeUiTest(width = 320, height = 568) {
        var retried = false
        var selected: String? = null
        val reply = ChatMessageUi("r2", false, "Partial reply", stateLabel = "interrupted", versions = listOf("r1", "r2"), canModify = true)
        setContent {
            ProvideKiraLocale(KiraLanguage.EN) {
                KiraTheme(dark = true) {
                    MessageActionHost(
                        reply, showActions = true, expanded = false, onExpandedChange = {}, enabled = true,
                        onAction = { retried = true }, onSelectVersion = { selected = it },
                    ) {
                        Text(reply.text)
                    }
                }
            }
        }
        onNodeWithTag("chat.message.regenerate").performClick()
        assertTrue(retried)
        onNodeWithTag("chat.message.reply.previous").performClick()
        assertEquals("r1", selected)
    }

    @Test fun discoveryWarningsIdentifyEachFailingAccount() = runDesktopComposeUiTest(width = 320, height = 568) {
        val section = ModelSectionUi(
            "compatible", null, configured = true, accountsLabel = "Office, Home, Lab",
            error = DiscoveryErrorUi.NETWORK,
            accountErrors = listOf(ModelAccountErrorUi("Home", DiscoveryErrorUi.NETWORK), ModelAccountErrorUi("Lab", DiscoveryErrorUi.AUTH)),
        )
        setContent { ProvideKiraLocale(KiraLanguage.EN) { KiraTheme(dark = false) { SectionHeader(section) {} } } }
        onNodeWithTag("picker.section.compatible.error.0").assertTextContains("Home", substring = true)
        onNodeWithTag("picker.section.compatible.error.1").assertTextContains("Lab", substring = true)
        onNodeWithTag("picker.section.compatible.error.2").assertDoesNotExist()
    }

    @Test fun modelNamesAndAccountLabelsWrapAtCompactWidthsInBothDirections() {
        val title = "Atlas Extended Reasoning and Document Understanding"
        val account = "حساب العمل للمستندات والملخصات"
        for (language in listOf(KiraLanguage.EN, KiraLanguage.AR)) {
            for (scale in listOf(1f, 1.5f, 2f)) {
                runDesktopComposeUiTest(width = 320, height = 680) {
                    setContent {
                        val density = LocalDensity.current.density
                        CompositionLocalProvider(LocalDensity provides Density(density, scale)) {
                            ProvideKiraLocale(language) {
                                KiraTheme(dark = false) {
                                    Column {
                                        ModelRow(ModelOptionUi("key", title, title, accountLabel = account, selected = true)) {}
                                    }
                                }
                            }
                        }
                    }
                    for (label in listOf(title, account)) {
                        val results = mutableListOf<TextLayoutResult>()
                        onNodeWithText(label, useUnmergedTree = true).assertIsDisplayed()
                            .performSemanticsAction(SemanticsActions.GetTextLayoutResult) { action -> action(results) }
                        assertTrue(results.isNotEmpty())
                        val layout = results.single()
                        assertFalse(
                            layout.hasVisualOverflow,
                            "$language at ${scale}x clipped $label: box=${layout.size}, " +
                                "paragraph=${layout.multiParagraph.width}x${layout.multiParagraph.height}, lines=${layout.lineCount}",
                        )
                    }
                }
            }
        }
    }

    @Test fun compactChatShowsTheWholeSpaceNameBesideTheModelAndActions() {
        for (language in listOf(KiraLanguage.EN, KiraLanguage.AR)) {
            for (scale in listOf(1f, 1.5f, 2f)) {
                runDesktopComposeUiTest(width = 329, height = 640) {
                    val space = "Research and planning · فريق العمل"
                    val model = "Atlas Extended Reasoning"
                    setContent {
                        val density = LocalDensity.current.density
                        CompositionLocalProvider(LocalDensity provides Density(density, scale)) {
                            ProvideKiraLocale(language) {
                                KiraTheme(dark = true) {
                                    ChatScreen(
                                        state = ChatScreenState(
                                            activeChatId = "chat",
                                            spaceNames = listOf("Personal", space),
                                            activeSpace = space,
                                            messages = listOf(ChatMessageUi("reply", false, "Hello")),
                                        ),
                                        onSelectSpace = {}, onSelectChat = {}, onNewChat = {},
                                        onSend = {}, onStop = {}, onRetry = {},
                                        chatActions = object : ChatActions by ChatActions.None {},
                                        modelPicker = ModelPickerUi(auto = false, manualModel = model),
                                    )
                                }
                            }
                        }
                    }
                    val description = if (language == KiraLanguage.AR) "النموذج: $model. تغيير النموذج" else "Model: $model. Change model"
                    onNodeWithTag("chat.model").assertContentDescriptionEquals(description).assertHasClickAction()
                    val modelText = onNodeWithTag("chat.route", useUnmergedTree = true)
                    onNodeWithTag("chat.space").assertContentDescriptionEquals(space).assertHasClickAction()
                    val spaceText = onNodeWithTag("chat.space.label", useUnmergedTree = true)
                    for ((name, node) in listOf(model to modelText, space to spaceText)) {
                        val text = node.assertIsDisplayed().fetchSemanticsNode()
                        assertTrue(text.boundsInRoot.width + 1 >= text.size.width, "$language at ${scale}x clipped $name")
                    }
                    onNodeWithTag("chat.actions", useUnmergedTree = true).assertIsDisplayed()
                    onNodeWithTag("chat.new", useUnmergedTree = true).assertIsDisplayed()
                    onNodeWithTag("chat.composer.input", useUnmergedTree = true).assertIsDisplayed()
                }
            }
        }
    }

    /**
     * English messages with trailing punctuation and parentheses must keep LTR paragraph direction even in Arabic
     * RTL mode, while Arabic messages keep RTL paragraph direction in English LTR mode (#119).
     */
    @Test fun englishMessagesKeepLtrDirectionInArabicModeAndArabicStaysRtl() {
        val englishPrompt = "Can you check NativeCmpKit (v2)?"
        val englishHeading = "Status (R1)"
        val englishBullet = "Check the build (CI)."
        val englishParagraph = "Everything is ready for review!"
        val arabicPrompt = "هل راجعت الخطة (النسخة ٢)؟"
        val arabicParagraph = "تم التحقق من التحديث (الإصدار ٢)!"

        for (language in listOf(KiraLanguage.EN, KiraLanguage.AR)) {
            for (scale in listOf(1f, 2f)) {
                runDesktopComposeUiTest(width = 360, height = 1400) {
                    setContent {
                        val density = LocalDensity.current.density
                        CompositionLocalProvider(LocalDensity provides Density(density, scale)) {
                            ProvideKiraLocale(language) {
                                KiraTheme(dark = false) {
                                    Column {
                                        KiraMessageBubble(roleLabel = "You", text = englishPrompt, isUser = true)
                                        KiraMessageBubble(
                                            roleLabel = "Kira",
                                            text = "## $englishHeading\n- $englishBullet\n$englishParagraph",
                                            isUser = false,
                                        )
                                        KiraMessageBubble(roleLabel = "You", text = arabicPrompt, isUser = true)
                                        KiraMessageBubble(roleLabel = "Kira", text = arabicParagraph, isUser = false)
                                    }
                                }
                            }
                        }
                    }

                    fun assertDirection(expectedText: String, expectedDirection: ResolvedTextDirection) {
                        val results = mutableListOf<TextLayoutResult>()
                        onNodeWithText(expectedText, useUnmergedTree = true)
                            .assertIsDisplayed()
                            .performSemanticsAction(SemanticsActions.GetTextLayoutResult) { action -> action(results) }
                        val layout = results.single()
                        assertEquals(expectedText, layout.layoutInput.text.text)
                        assertEquals(
                            expectedDirection,
                            layout.getParagraphDirection(0),
                            "$language at ${scale}x resolved wrong paragraph direction for '$expectedText'",
                        )
                    }

                    assertDirection(englishPrompt, ResolvedTextDirection.Ltr)
                    assertDirection(englishHeading, ResolvedTextDirection.Ltr)
                    assertDirection(englishBullet, ResolvedTextDirection.Ltr)
                    assertDirection(englishParagraph, ResolvedTextDirection.Ltr)
                    assertDirection(arabicPrompt, ResolvedTextDirection.Rtl)
                    assertDirection(arabicParagraph, ResolvedTextDirection.Rtl)
                }
            }
        }
    }

    @Test fun phase1WorkLogRichMarkdownInlineApprovalsAndSlashMenuRenderCleanly() {
        var approvedId: String? = null
        var slashTarget: String? = null
        var cancelQueuedCalled = false
        runDesktopComposeUiTest(width = 420, height = 900) {
            setContent {
                ProvideKiraLocale(KiraLanguage.EN) {
                    KiraTheme(dark = true) {
                        ChatScreen(
                            state = ChatScreenState(
                                activeChatId = "c1",
                                streaming = true,
                                queuedFollowUp = "Follow up after this finishes",
                                pendingApprovals = listOf(
                                    ChatApprovalUi(
                                        effectId = "eff-1",
                                        kind = "mcp.call",
                                        target = "github/create_issue",
                                        ceoJson = """{"kind":"mcp.call","tool":"create_issue","title":"Fix drawer"}""",
                                        tainted = false,
                                        expired = false,
                                    ),
                                ),
                                messages = listOf(
                                    ChatMessageUi(
                                        id = "m-user",
                                        isUser = true,
                                        text = "Summarize and render HTML",
                                    ),
                                    ChatMessageUi(
                                        id = "m-asst",
                                        isUser = false,
                                        text = "1. First item\n> Important quote\n\n| ColA | ColB |\n| --- | --- |\n| v1 | v2 |\n\n```html\n<h1>Hello</h1>\n```",
                                        reasoningSummary = "Checked repository structure and drafted preview.",
                                        toolCalls = listOf(
                                            dev.kira.ui.designsystem.components.WorkLogToolItem(
                                                id = "tc-1",
                                                tool = "memory_search",
                                                status = "succeeded",
                                                durationMs = 12L,
                                                argsPreview = """{"query":"drawer"}""",
                                            ),
                                        ),
                                    ),
                                ),
                            ),
                            onSelectSpace = {},
                            onSelectChat = {},
                            onNewChat = {},
                            onSend = {},
                            onStop = {},
                            onRetry = {},
                            onApproveEffect = { approvedId = it },
                            onCancelQueuedFollowUp = { cancelQueuedCalled = true },
                            onSlashNavigate = { slashTarget = it },
                        )
                    }
                }
            }
            // Collapsible reasoning & tool work log expands on tap to crisp 1-line human summary; tapping row reveals raw JSON
            onNodeWithTag("chat.msg.m-asst.worklog").assertIsDisplayed().performClick()
            waitForIdle()
            onNodeWithTag("chat.msg.m-asst.reasoning", useUnmergedTree = true).assertIsDisplayed()
            onNodeWithText("Memory · drawer", useUnmergedTree = true).assertIsDisplayed().performClick()
            waitForIdle()
            onNodeWithText("""memory_search {"query":"drawer"}""", useUnmergedTree = true).assertIsDisplayed()

            // Rich markdown table + code copy & artifact preview
            onNodeWithText("ColA", useUnmergedTree = true).assertIsDisplayed()
            onNodeWithTag("code.copy.3").assertExists()
            onNodeWithTag("code.preview.3").assertExists().performClick()
            waitForIdle()
            onNodeWithTag("artifact.sheet").assertExists()
            onNodeWithTag("artifact.close").performClick()
            waitForIdle()

            // Inline approval card directly above composer
            onNodeWithTag("chat.inline.approval").assertIsDisplayed()
            onNodeWithTag("approval.eff-1.approve").performClick()
            assertEquals("eff-1", approvedId)

            // Queued follow-up pill while streaming + cancel button
            onNodeWithTag("chat.queued.followup").assertIsDisplayed()
            onNodeWithTag("chat.queued.cancel").performClick()
            assertTrue(cancelQueuedCalled)

            // Slash command popover appears when typing "/"
            onNodeWithTag("chat.composer.input").performTextInput("/mem")
            waitForIdle()
            onNodeWithTag("chat.slash.menu").assertIsDisplayed()
            onNodeWithTag("chat.slash.memory").performClick()
            assertEquals("memory", slashTarget)
        }
    }

    @Test fun compact360dpLongUrlWideTableArabicRtlAndTouchTargets() {
        val longUrl = "https://releases.kira-bots.example.invalid/artifacts/2026/12/v1-release-candidate/very_long_unbroken_identifier_segment_0123456789abcdefghijklmnopqrstuvwxyz"
        val wideTable = "| Surface | Runner | Theme | Locale | Status |\n| --- | --- | --- | --- | --- |\n| Android | ubuntu-24.04 | Light/Dark | EN/AR | PASS |"
        val rtlAndUrl = "مرحباً كيرة — تحقق من الرابط الطويل التالي:\n\n$longUrl\n\n$wideTable\n\n```json\n{\"ok\":true}\n```"
        for (lang in listOf(KiraLanguage.EN, KiraLanguage.AR)) {
            runDesktopComposeUiTest(width = 360, height = 780) {
                setContent {
                    ProvideKiraLocale(lang) {
                        KiraTheme(dark = lang == KiraLanguage.AR) {
                            ChatScreen(
                                state = ChatScreenState(
                                    activeChatId = "c-compact",
                                    assistantMentions = listOf("reviewer" to "Architecture Reviewer"),
                                    messages = listOf(
                                        ChatMessageUi(id = "u1", isUser = true, text = "Check $longUrl"),
                                        ChatMessageUi(id = "a1", isUser = false, text = rtlAndUrl),
                                    ),
                                ),
                                onSelectSpace = {},
                                onSelectChat = {},
                                onNewChat = {},
                                onSend = {},
                                onStop = {},
                                onRetry = {},
                            )
                        }
                    }
                }
                val rootBounds = onNodeWithTag("chat.composer.input").getUnclippedBoundsInRoot()
                assertTrue(rootBounds.right <= 360.dp, "Composer overflowed 360dp in $lang: $rootBounds")
                val copyBounds = onNodeWithTag("code.copy.3").getUnclippedBoundsInRoot()
                assertTrue(copyBounds.height >= 36.dp, "Code copy touch target too small in $lang: ${copyBounds.height}")
                assertTrue(copyBounds.right <= 360.dp, "Code copy overflowed 360dp in $lang: $copyBounds")

                // Slash popover touch target >= 44dp at 360dp width
                onNodeWithTag("chat.composer.input").performTextInput("/mem")
                waitForIdle()
                val slashBounds = onNodeWithTag("chat.slash.memory").getUnclippedBoundsInRoot()
                assertTrue(slashBounds.height >= 44.dp, "Slash row touch target < 44dp in $lang: ${slashBounds.height}")
                assertTrue(slashBounds.right <= 360.dp, "Slash row overflowed 360dp in $lang: $slashBounds")

                // @mention popover touch target >= 44dp at 360dp width
                onNodeWithTag("chat.composer.input").performTextReplacement("@rev")
                waitForIdle()
                val mentionBounds = onNodeWithTag("chat.mention.reviewer").getUnclippedBoundsInRoot()
                assertTrue(mentionBounds.height >= 44.dp, "Mention row touch target < 44dp in $lang: ${mentionBounds.height}")
                assertTrue(mentionBounds.right <= 360.dp, "Mention row overflowed 360dp in $lang: $mentionBounds")
            }
        }
    }
}

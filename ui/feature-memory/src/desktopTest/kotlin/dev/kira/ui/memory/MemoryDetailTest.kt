package dev.kira.ui.memory

import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertContentDescriptionEquals
import androidx.compose.ui.test.assertHasClickAction
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.test.runDesktopComposeUiTest
import androidx.compose.ui.unit.Density
import dev.kira.ui.designsystem.i18n.KiraLanguage
import dev.kira.ui.designsystem.i18n.ProvideKiraLocale
import dev.kira.ui.designsystem.theme.KiraTheme
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext
import kotlin.test.Test
import kotlin.test.assertEquals

@OptIn(ExperimentalTestApi::class)
class MemoryDetailTest {
    @Test
    fun cancelAndUnchangedKeepTheOriginalAndSavedRereadsFromTheController() = runDesktopComposeUiTest(width = 390, height = 760) {
        var stored = sampleDetail()
        var reads = 0
        val changes = mutableListOf<String>()
        setContent {
            MemoryFixture(
                readDetail = {
                    reads++
                    stored
                },
                onEdit = { _, draft ->
                    changes.add(draft)
                    when {
                        draft.isBlank() -> MemoryEditResult.BLANK
                        draft.trim() == stored.displayText -> MemoryEditResult.UNCHANGED
                        else -> {
                            stored = stored.copy(
                                value = draft.uppercase(),
                                displayText = draft.uppercase(),
                                history = stored.history + MemoryHistoryUi("edited", null, stored.updatedAt, byUser = true),
                            )
                            MemoryEditResult.SAVED
                        }
                    }
                },
            )
        }

        onNodeWithTag("memory.details.pending").assertExists()
        onNodeWithTag("memory.confirm.pending").assertExists()
        onNodeWithTag("memory.forget.active").assertExists()
        onNodeWithTag("memory.details.active").performClick()
        onNodeWithTag("memory.detail.value").performScrollTo().assertTextEquals("Blue")
        onNodeWithTag("memory.detail.sources.empty").performScrollTo().assertIsDisplayed()
        onNodeWithTag("memory.detail.history.created").performScrollTo().assertTextEquals("Created")

        onNodeWithTag("memory.detail.edit").performScrollTo().performClick()
        onNodeWithTag("memory.edit.value").assertTextEquals(savedItem.displayText).performTextReplacement("Discard this")
        onNodeWithTag("memory.edit.cancel").performClick()
        onNodeWithTag("memory.detail.value").assertTextEquals("Blue")

        onNodeWithTag("memory.detail.edit").performClick()
        onNodeWithTag("memory.edit.save").performClick()
        onNodeWithTag("memory.edit.value").assertDoesNotExist()
        onNodeWithTag("memory.detail.value").assertTextEquals("Blue")
        runOnIdle {
            assertEquals(emptyList(), changes)
            assertEquals(1, reads)
        }

        // An unchanged result from the controller also closes the editor without a new read.
        onNodeWithTag("memory.detail.edit").performClick()
        onNodeWithTag("memory.edit.value").performTextReplacement(savedItem.displayText + " ")
        onNodeWithTag("memory.edit.save").performClick()
        onNodeWithTag("memory.detail.value").assertTextEquals("Blue")
        runOnIdle { assertEquals(1, reads) }

        onNodeWithTag("memory.detail.edit").performClick()
        onNodeWithTag("memory.edit.value").performTextReplacement("")
        onNodeWithTag("memory.edit.save").performClick()
        onNodeWithTag("memory.edit.error").assertTextEquals("Enter a value")
        onNodeWithTag("memory.edit.value").performTextReplacement("Green")
        onNodeWithTag("memory.edit.save").performClick()
        onNodeWithTag("memory.edit.value").assertDoesNotExist()
        onNodeWithTag("memory.detail.value").assertTextEquals("GREEN")
        onNodeWithTag("memory.detail.history.edited").performScrollTo().assertTextEquals("Edited")
        runOnIdle {
            assertEquals(listOf(savedItem.displayText + " ", "", "Green"), changes)
            assertEquals(2, reads)
        }

        onNodeWithTag("memory.detail.close").performScrollTo().performClick()
        onNodeWithTag("memory.detail.sheet").assertDoesNotExist()
    }

    @Test
    fun savingAReviewedSentenceKeepsTheMemoryPending() = runDesktopComposeUiTest(width = 390, height = 760) {
        val original = sampleDetail().copy(id = "pending", status = "pending_confirmation")
        val updated = "Prefers deep blue."
        val stored = mutableStateOf(original)
        var confirmCalls = 0
        setContent {
            MemoryFixture(
                active = emptyList(),
                pending = listOf(savedItem.copy(id = original.id, status = original.status, displayText = stored.value.displayText)),
                readDetail = { id -> stored.value.takeIf { it.id == id } },
                onEdit = { id, sentence ->
                    assertEquals(original.id, id)
                    stored.value = stored.value.copy(value = sentence, displayText = sentence)
                    MemoryEditResult.SAVED
                },
                onConfirm = { confirmCalls++ },
            )
        }
        onNodeWithTag("memory.details.pending")
            .assertContentDescriptionEquals("Review: ${original.displayText}")
            .assertHasClickAction()
            .performClick()
        onNode(hasText("Waiting for review") and hasAnyAncestor(hasTestTag("memory.detail.sheet"))).assertIsDisplayed()
        onNodeWithTag("memory.detail.edit").performClick()
        onNode(hasText("Waiting for review") and hasAnyAncestor(hasTestTag("memory.detail.sheet"))).assertIsDisplayed()
        onNodeWithTag("memory.edit.value").assertTextEquals(original.displayText).performTextReplacement(updated)
        onNodeWithTag("memory.edit.save").performClick()
        onNodeWithTag("memory.detail.value").assertTextEquals(updated)
        onNode(hasText("Waiting for review") and hasAnyAncestor(hasTestTag("memory.detail.sheet"))).assertIsDisplayed()
        onNodeWithTag("memory.detail.close").performScrollTo().performClick()
        onNodeWithTag("memory.pending.pending").assertExists()
        onNodeWithTag("memory.confirm.pending").assertExists()
        onNodeWithTag("memory.item.pending").assertDoesNotExist()
        runOnIdle { assertEquals(0, confirmCalls) }
    }

    @Test
    fun removingTheSelectedMemoryDiscardsAnInFlightEdit() = runDesktopComposeUiTest(width = 390, height = 760) {
        val active = mutableStateOf(listOf(savedItem))
        val saveStarted = CompletableDeferred<Unit>()
        val finishSave = CompletableDeferred<Unit>()
        var reads = 0

        setContent {
            MemoryFixture(
                active = active.value,
                readDetail = {
                    reads++
                    sampleDetail()
                },
                onEdit = { _, _ ->
                    withContext(NonCancellable) {
                        saveStarted.complete(Unit)
                        finishSave.await()
                    }
                    MemoryEditResult.SAVED
                },
            )
        }
        onNodeWithTag("memory.details.active").performClick()
        onNodeWithTag("memory.detail.edit").performClick()
        onNodeWithTag("memory.edit.value").performTextReplacement("Discard this")
        onNodeWithTag("memory.edit.save").performClick()
        waitUntil { saveStarted.isCompleted }
        runOnIdle { active.value = emptyList() }
        onNodeWithTag("memory.detail.sheet").assertDoesNotExist()
        runOnIdle {
            active.value = listOf(savedItem)
            finishSave.complete(Unit)
        }
        onNodeWithTag("memory.detail.sheet").assertDoesNotExist()
        runOnIdle { assertEquals(1, reads) }
        onNodeWithTag("memory.details.active").performClick()
        onNodeWithTag("memory.detail.value").assertTextEquals("Blue")
    }

    @Test
    fun sourceLinksAndHistoryAreReachableAtDoubleTextSizeInEnglishAndArabic() {
        for (language in listOf(KiraLanguage.EN, KiraLanguage.AR)) {
            runDesktopComposeUiTest(width = 320, height = 640) {
                var opened: Triple<String, String, String?>? = null
                setContent {
                    val density = LocalDensity.current.density
                    CompositionLocalProvider(LocalDensity provides Density(density, 2f)) {
                        MemoryFixture(
                            language = language,
                            readDetail = {
                                sampleDetail().copy(
                                    sources = listOf(
                                        MemorySourceUi("اقتباس بالعربية", null, null, 1_765_000_000_000L),
                                        MemorySourceUi("Example quote", "chat", "message", 1_765_000_000_000L),
                                    ),
                                )
                            },
                            onEdit = { _, _ -> MemoryEditResult.FAILED },
                            onOpenSource = { memory, chat, message -> opened = Triple(memory, chat, message) },
                        )
                    }
                }
                onNodeWithTag("memory.list").performScrollToNode(hasTestTag("memory.details.active"))
                onNodeWithTag("memory.details.active").performClick()
                onNodeWithTag("memory.detail.history.created").performScrollTo().assertIsDisplayed()
                onNodeWithTag("memory.detail.source.open.0").assertDoesNotExist()
                onNodeWithTag("memory.detail.source.open.1").performScrollTo().performClick()
                onNodeWithTag("memory.detail.sheet").assertDoesNotExist()
                runOnIdle { assertEquals(Triple("active", "chat", "message"), opened) }
            }
        }
    }
}

@Composable
private fun MemoryFixture(
    readDetail: suspend (String) -> MemoryDetailUi?,
    onEdit: suspend (String, String) -> MemoryEditResult,
    active: List<MemoryItemUi> = listOf(savedItem),
    pending: List<MemoryItemUi> = listOf(savedItem.copy(id = "pending", status = "pending_confirmation")),
    onConfirm: (String) -> Unit = {},
    language: KiraLanguage = KiraLanguage.EN,
    onOpenSource: (String, String, String?) -> Unit = { _, _, _ -> },
) {
    ProvideKiraLocale(language) {
        KiraTheme(dark = false) {
            MemoryScreen(
                state = MemoryScreenState(
                    activeMemories = active,
                    pendingConfirmations = pending,
                ),
                onConfirmMemory = onConfirm,
                onForgetMemory = {},
                onApproveEffect = {},
                onApproveEffectAlways = {},
                onDenyEffect = {},
                readDetail = readDetail,
                onEditMemory = onEdit,
                onOpenSource = onOpenSource,
            )
        }
    }
}

private val savedItem = MemoryItemUi("active", "preference", "personal", "Enjoys shades of blue", "active", sensitive = false)

private fun sampleDetail() = MemoryDetailUi(
    id = savedItem.id,
    type = savedItem.type,
    displayText = savedItem.displayText,
    value = "Blue",
    status = savedItem.status,
    sensitive = false,
    pinned = false,
    spaceName = "Personal",
    recordedAt = 1_765_000_000_000L,
    updatedAt = 1_765_000_000_000L,
    sources = emptyList(),
    history = listOf(MemoryHistoryUi("created", null, 1_765_000_000_000L, byUser = false)),
)

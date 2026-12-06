package dev.kira.ui.machines

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasScrollToIndexAction
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.hasTextExactly
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.runDesktopComposeUiTest
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.Density
import dev.kira.ui.designsystem.i18n.KiraLanguage
import dev.kira.ui.designsystem.i18n.ProvideKiraLocale
import dev.kira.ui.designsystem.theme.KiraTheme
import java.util.Locale
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse

@OptIn(ExperimentalTestApi::class)
class MachinesThreadStatusTest {
    private val statuses = listOf(
        Triple("running", "Running", "قيد التنفيذ"),
        Triple("idle", "Idle", "خامل"),
        Triple("preparing", "Preparing", "قيد التحضير"),
        Triple("queued", "Queued", "في قائمة الانتظار"),
        Triple("starting", "Starting", "جارٍ البدء"),
        Triple("waiting", "Waiting", "في انتظار المتابعة"),
        Triple("completed", "Completed", "مكتمل"),
        Triple("interrupted", "Interrupted", "متوقف"),
        Triple("failed", "Failed", "فشل"),
        Triple("cancelled", "Cancelled", "ملغى"),
        Triple("rolled_back", "Rolled back", "تم التراجع"),
        Triple(
            "future_status",
            "Unknown status (\u2068future_status\u2069)",
            "حالة غير معروفة (\u2068future_status\u2069)",
        ),
        Triple(" ", "Unknown status", "حالة غير معروفة"),
    )

    @Test
    fun rendersEnglishThreadStatuses() = assertThreadStatuses(KiraLanguage.EN)

    @Test
    fun rendersArabicThreadStatuses() = assertThreadStatuses(KiraLanguage.AR)

    private fun assertThreadStatuses(language: KiraLanguage) {
        val previousLocale = Locale.getDefault()
        try {
            runDesktopComposeUiTest(width = 320, height = 640) {
                val status = mutableStateOf("running")
                val title = "Floating cobalt nav bar & NativeCmpKit polish"
                val excerpt = "Reviewed the compact navigation and composer on both mobile platforms."
                val machine = MachineUi("m1", "Mac Studio", "https://machine.example", "connected", "supervised", 1)
                setContent {
                    val density = LocalDensity.current.density
                    CompositionLocalProvider(LocalDensity provides Density(density, fontScale = 2f)) {
                        ProvideKiraLocale(language) {
                            KiraTheme(dark = false) {
                                MachinesScreen(
                                    state = MachinesScreenState(
                                        machines = listOf(machine),
                                        threads = listOf(T3ThreadUi("m1", "t1", title, status.value, listOf(excerpt))),
                                    ),
                                    onAddMachine = {},
                                    onRefreshMachine = {},
                                    onSummarizeThread = { _, _ -> },
                                    onRemoveMachine = {},
                                )
                            }
                        }
                    }
                }

                val row = hasTestTag("machines.thread.t1")
                val inThread = hasAnyAncestor(row)
                onNode(hasScrollToIndexAction()).performScrollToNode(row)
                onNode(inThread and hasText(title)).assertExists()
                onNode(inThread and hasText(excerpt)).assertExists()
                onNode(inThread and hasText("running")).assertDoesNotExist()

                for ((token, english, arabic) in statuses) {
                    runOnIdle { status.value = token }
                    val expected = if (language == KiraLanguage.AR) arabic else english
                    val label = inThread and hasTextExactly(expected)
                    onNode(label).assertIsDisplayed()
                    val layouts = mutableListOf<TextLayoutResult>()
                    onNode(label, useUnmergedTree = true)
                        .performSemanticsAction(SemanticsActions.GetTextLayoutResult) { it(layouts) }
                    val layout = layouts.single()
                    assertEquals(expected, layout.layoutInput.text.text)
                    assertFalse(layout.hasVisualOverflow,
                        "Status '$token' clipped in $language: box=${layout.size}, " +
                            "paragraph=${layout.multiParagraph.width}x${layout.multiParagraph.height}, constraints=${layout.layoutInput.constraints}")
                }
            }
        } finally {
            Locale.setDefault(previousLocale)
        }
    }

    /**
     * Tapping Read raw on a T3 thread summary opens the full cached activity beyond character 160 and Done returns
     * to the same thread (#136).
     */
    @Test
    fun readRawShowsFullActivityBeyond160CharsAndDismissReturnsToThread() {
        val previousLocale = Locale.getDefault()
        try {
            Locale.setDefault(Locale.ENGLISH)
            val tailMarker = "UNIQUE_TAIL_BEYOND_160_CHARS"
            val fullActivity = "A".repeat(180) + " " + tailMarker
            val machine = MachineUi("m1", "Mac Studio", "https://machine.example", "connected", "supervised", 1)
            val thread = T3ThreadUi(
                machineId = "m1",
                threadId = "t1",
                title = "Build audit",
                status = "completed",
                citedDeltaBullets = listOf("- [pos:18] Summary bullet referencing the cached activity."),
            )
            runDesktopComposeUiTest(width = 390, height = 844) {
                setContent {
                    ProvideKiraLocale(KiraLanguage.EN) {
                        KiraTheme(dark = false) {
                            MachinesScreen(
                                state = MachinesScreenState(machines = listOf(machine), threads = listOf(thread)),
                                onAddMachine = {},
                                onRefreshMachine = {},
                                onSummarizeThread = { _, _ -> },
                                onRemoveMachine = {},
                                readThreadItems = { _, _ -> listOf(T3RawItemUi(18L, "assistant", fullActivity)) },
                            )
                        }
                    }
                }
                onNode(hasScrollToIndexAction()).performScrollToNode(hasTestTag("machines.thread.t1"))
                onNodeWithTag("machines.thread.raw.t1").performClick()
                waitForIdle()
                onNodeWithTag("machines.raw.sheet").assertIsDisplayed()
                onNodeWithTag("machines.raw.18").assertExists()
                onNodeWithText(tailMarker, substring = true).assertIsDisplayed()
                onNodeWithTag("machines.raw.close").performClick()
                waitForIdle()
                onNodeWithTag("machines.raw.sheet").assertDoesNotExist()
                onNodeWithTag("machines.thread.t1").assertIsDisplayed()
            }
        } finally {
            Locale.setDefault(previousLocale)
        }
    }

    /**
     * Read raw exposes explicit recovery copy when no cached activity exists, when a cited position is missing from
     * the cache, or when loading fails (#136).
     */
    @Test
    fun readRawShowsExplicitEmptyMissingCitationAndFailureStates() {
        val previousLocale = Locale.getDefault()
        try {
            Locale.setDefault(Locale.ENGLISH)
            val machine = MachineUi("m1", "Mac Studio", "https://machine.example", "connected", "supervised", 1)
            val thread = T3ThreadUi(
                machineId = "m1",
                threadId = "t1",
                title = "Build audit",
                status = "completed",
                citedDeltaBullets = listOf("- [pos:18] Cited summary entry."),
            )
            val cases = listOf(
                Triple("machines.thread.raw.t1", { _: String, _: String -> emptyList<T3RawItemUi>() }, "No source activity is cached for this thread."),
                Triple("machines.citation.t1.18", { _: String, _: String -> listOf(T3RawItemUi(1L, "user", "Earlier item.")) }, "The cited item is no longer in the local cache."),
                Triple("machines.thread.raw.t1", { _: String, _: String -> throw IllegalStateException("cache read error") }, "Could not load the cached activity."),
            )
            for ((triggerTag, loader, expectedMessage) in cases) {
                runDesktopComposeUiTest(width = 390, height = 844) {
                    setContent {
                        ProvideKiraLocale(KiraLanguage.EN) {
                            KiraTheme(dark = false) {
                                MachinesScreen(
                                    state = MachinesScreenState(machines = listOf(machine), threads = listOf(thread)),
                                    onAddMachine = {},
                                    onRefreshMachine = {},
                                    onSummarizeThread = { _, _ -> },
                                    onRemoveMachine = {},
                                    readThreadItems = { m, t -> loader(m, t) },
                                )
                            }
                        }
                    }
                    onNode(hasScrollToIndexAction()).performScrollToNode(hasTestTag("machines.thread.t1"))
                    onNodeWithTag(triggerTag).performClick()
                    waitForIdle()
                    onNodeWithTag("machines.raw.sheet").assertIsDisplayed()
                    onNodeWithText(expectedMessage).assertIsDisplayed()
                    onNodeWithTag("machines.raw.close").performClick()
                    waitForIdle()
                    onNodeWithTag("machines.raw.sheet").assertDoesNotExist()
                }
            }
        } finally {
            Locale.setDefault(previousLocale)
        }
    }
}

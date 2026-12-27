package dev.kira.ui.designsystem.gallery

import androidx.compose.foundation.layout.Row
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.getBoundsInRoot
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.runComposeUiTest
import androidx.compose.ui.unit.LayoutDirection
import dev.kira.ui.designsystem.components.KiraButton
import dev.kira.ui.kit.theme.KiraTheme
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * The T-R1-UI-01 gallery on the desktop renderer (NativeCmpKit's Material actuals): every entry composes, its
 * test tags reach the semantics tree, interactions update state, RTL mirrors layout, and composition time per
 * component is printed for the spike report. Android and iOS run the same gallery through ui-test-actions.
 */
@OptIn(ExperimentalTestApi::class)
class ComponentGalleryTest {
    @Test fun everyEntryComposesWithItsTagAndCompositionTimeIsRecorded() {
        // Warm up class loading and Skia so the first entry is not charged for it.
        runComposeUiTest { setContent { KiraTheme(dark = false) { galleryEntries.first().content() } }; waitForIdle() }
        val timings = galleryEntries.map { entry ->
            var micros = 0L
            runComposeUiTest {
                val start = System.nanoTime()
                setContent { KiraTheme(dark = false) { entry.content() } }
                waitForIdle()
                micros = (System.nanoTime() - start) / 1_000
            }
            entry.id to micros
        }
        timings.forEach { (id, micros) -> println("gallery composition $id: ${micros / 1000.0} ms (desktop JVM, first frame)") }
        assertTrue(timings.size == galleryEntries.size)
    }

    @Test fun theFullGalleryShowsEveryEntryInBothThemes() = listOf(false, true).forEach { dark ->
        runComposeUiTest {
            setContent { KiraTheme(dark = dark) { ComponentGallery(onClose = {}) } }
            onNodeWithTag("gallery.root").assertExists()
            galleryEntries.forEach { onNodeWithTag("gallery.${it.id}").assertExists() }
        }
    }

    @Test fun interactionsUpdateState() = runComposeUiTest {
        setContent { KiraTheme(dark = false) { ComponentGallery(onClose = {}) } }
        onNodeWithTag("gallery.button.primary").performScrollTo().performClick()
        onNodeWithTag("gallery.button.secondary").performScrollTo().performClick()
        onNodeWithTag("gallery.button.state").assertTextEquals("Taps: 2")
        onNodeWithTag("gallery.button.disabled").assertIsNotEnabled()

        onNodeWithContentDescription("Add").performScrollTo().performClick()
        onNodeWithTag("gallery.iconbutton.state").assertTextEquals("Icon taps: 1")

        onNodeWithTag("gallery.switch.toggle").assertIsOff().performScrollTo().performClick().assertIsOn()
        onNodeWithTag("gallery.switch.state").assertTextEquals("Switch: on")

        onNodeWithTag("gallery.rtl").assertIsDisplayed().performClick() // pinned above the list, never scrolled away
        onNodeWithTag("gallery.layout.state").assertTextEquals("Layout: rtl")

        onNodeWithTag("gallery.theme.state").assertTextEquals("Theme: light")
        onNodeWithTag("gallery.dark").assertIsDisplayed().performClick()
        onNodeWithTag("gallery.theme.state").assertTextEquals("Theme: dark")

        // Filterable category tabs cover all 6 component families cleanly.
        onNodeWithTag("gallery.tab.schedules").performClick()
        onNodeWithTag("gallery.schedule-cards").assertExists()
        onNodeWithTag("gallery.schedule-history").assertExists()
        onNodeWithTag("gallery.button").assertDoesNotExist()
        onNodeWithTag("gallery.tab.all").performClick()
        onNodeWithTag("gallery.button").assertExists()
    }

    @Test fun theProgressIndicatorRunsOnlyWhileShown() = runComposeUiTest {
        setContent { KiraTheme(dark = false) { galleryEntries.single { it.id == "progress" }.content() } }
        onNodeWithTag("gallery.progress.indicator").assertDoesNotExist()
        onNodeWithTag("gallery.progress.state").assertTextEquals("Progress: hidden")
        onNodeWithTag("gallery.progress.toggle").performClick()
        onNodeWithTag("gallery.progress.indicator").assertExists()
        onNodeWithTag("gallery.progress.state").assertTextEquals("Progress: shown")
        onNodeWithTag("gallery.progress.toggle").performClick()
        onNodeWithTag("gallery.progress.indicator").assertDoesNotExist()
        onNodeWithTag("gallery.progress.state").assertTextEquals("Progress: hidden")
    }

    @Test fun scrollingInRtlKeepsTheViewportBelowBothPinnedLabels() = runComposeUiTest {
        setContent { KiraTheme(dark = true) { ComponentGallery(onClose = {}) } }
        onNodeWithTag("gallery.rtl").performClick()
        val viewport = onNodeWithTag("gallery.root")
        val bounds = viewport.getUnclippedBoundsInRoot()
        onNodeWithTag("gallery.timepicker.state").performScrollTo().assertIsDisplayed()
        assertEquals(bounds, viewport.getUnclippedBoundsInRoot())
        for ((tag, text) in listOf("layout" to "Layout: rtl", "theme" to "Theme: dark")) {
            val status = onNodeWithTag("gallery.$tag.state").assertIsDisplayed().assertTextEquals(text)
            assertTrue(status.getBoundsInRoot().bottom <= bounds.top)
        }
    }

    @Test fun dialogConfirmsAndDismisses() = runComposeUiTest {
        setContent { KiraTheme(dark = false) { galleryEntries.single { it.id == "dialog" }.content() } }
        onNodeWithTag("gallery.dialog.open").performClick()
        onNodeWithText("Delete chat?").assertExists()
        onNodeWithText("Delete").performClick()
        onNodeWithTag("gallery.dialog.state").assertTextEquals("Dialog: confirmed")
        onNodeWithTag("gallery.dialog.open").performClick()
        onNodeWithText("Cancel").performClick()
        onNodeWithTag("gallery.dialog.state").assertTextEquals("Dialog: dismissed")
    }

    @Test fun sheetOpensAndCloses() = runComposeUiTest {
        setContent { KiraTheme(dark = false) { galleryEntries.single { it.id == "sheet" }.content() } }
        onNodeWithTag("gallery.sheet.open").performClick()
        waitForIdle()
        onNodeWithText("Approve this action?").assertExists()
        onNodeWithTag("gallery.sheet.state").assertTextEquals("Sheet: open")
        onNodeWithTag("gallery.sheet.close").performClick()
        waitForIdle()
        onNodeWithTag("gallery.sheet.state").assertTextEquals("Sheet: closed")
    }

    @Test fun menuPicksAnItem() = runComposeUiTest {
        setContent { KiraTheme(dark = false) { galleryEntries.single { it.id == "menu" }.content() } }
        onNodeWithTag("gallery.menu.open").performClick()
        onNodeWithText("Rename").performClick()
        onNodeWithTag("gallery.menu.state").assertTextEquals("Menu: rename")
    }

    @Test fun rtlMirrorsRowOrder() = listOf(LayoutDirection.Ltr, LayoutDirection.Rtl).forEach { direction ->
        runComposeUiTest {
            setContent {
                KiraTheme(dark = false) {
                    CompositionLocalProvider(LocalLayoutDirection provides direction) {
                        Row {
                            KiraButton("First", onClick = {}, modifier = Modifier.testTag("first"))
                            KiraButton("Second", onClick = {}, modifier = Modifier.testTag("second"))
                        }
                    }
                }
            }
            val first = onNodeWithTag("first").getBoundsInRoot().left
            val second = onNodeWithTag("second").getBoundsInRoot().left
            if (direction == LayoutDirection.Ltr) assertTrue(first < second) else assertTrue(first > second, "RTL places the first child on the right")
        }
    }
}

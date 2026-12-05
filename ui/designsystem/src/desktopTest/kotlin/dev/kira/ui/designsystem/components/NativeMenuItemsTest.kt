package dev.kira.ui.designsystem.components

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.runComposeUiTest
import androidx.compose.ui.unit.LayoutDirection
import io.github.apdelrahman1911.kira.ui.dropdown.AdaptiveDropDownItem
import io.github.apdelrahman1911.kira.ui.navigation.UIKitUIBarButtonItem
import io.github.apdelrahman1911.kira.ui.uikit.UIKitImage
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotSame
import kotlin.test.assertSame

/**
 * NativeCmpKit replaces UIKit bar items and menus when their lists change, which closes an open
 * menu. In ui 47100780953 the iOS "More options" menu closed before its items could be read.
 */
@OptIn(ExperimentalTestApi::class)
class NativeMenuItemsTest {
    @Test
    fun changingLayoutDirectionUpdatesTheBackItemInTheMountedModel() = runComposeUiTest {
        var direction by mutableStateOf(LayoutDirection.Ltr)
        val menu = listOf(KiraMenuItem(title = "Settings", onClick = {}))
        lateinit var barItems: Pair<List<UIKitUIBarButtonItem>, List<UIKitUIBarButtonItem>>
        setContent {
            CompositionLocalProvider(LocalLayoutDirection provides direction) {
                val items = rememberNativeBarItems(
                    backLabel = "Back",
                    onBack = {},
                    searchLabel = "Search",
                    onSearch = {},
                    moreLabel = "More options",
                    menu = menu,
                )
                SideEffect { barItems = items }
            }
        }

        val (ltrLeading, ltrTrailing) = runOnIdle { barItems }
        val ltrBack = ltrLeading.single()
        assertEquals(UIKitImage.SystemName("chevron.left"), ltrBack.image)

        runOnIdle { direction = LayoutDirection.Rtl }

        val (rtlLeading, rtlTrailing) = runOnIdle { barItems }
        val rtlBack = rtlLeading.single()
        assertEquals(UIKitImage.SystemName("chevron.right"), rtlBack.image)
        assertEquals("Back", rtlBack.accessibilityLabel)
        assertSame(ltrBack.onClick, rtlBack.onClick)
        assertSame(ltrTrailing, rtlTrailing)
        assertEquals(listOf("More options", "Search"), rtlTrailing.map { it.accessibilityLabel })
        assertEquals("Settings", rtlTrailing.first().menuItems.single().title)
    }

    @Test
    fun recompositionKeepsTheNativeBarAndMenuItemsAndCallsTheLatestCallbacks() = runComposeUiTest {
        var generation by mutableIntStateOf(0)
        var title by mutableIntStateOf(0)
        val clicks = mutableListOf<String>()
        val trailing = mutableListOf<List<UIKitUIBarButtonItem>>()
        val leading = mutableListOf<List<UIKitUIBarButtonItem>>()
        val menus = mutableListOf<List<AdaptiveDropDownItem>>()
        setContent {
            val g = generation
            val menu = listOf(
                KiraMenuItem(title = "Settings $title", onClick = { clicks += "settings@$g" }),
                KiraMenuItem(title = "Light mode", onClick = { clicks += "theme@$g" }),
            )
            val (l, t) = rememberNativeBarItems(
                backLabel = "Back",
                onBack = { clicks += "back@$g" },
                searchLabel = "Search",
                onSearch = { clicks += "search@$g" },
                moreLabel = "More options",
                menu = menu,
            )
            leading += l
            trailing += t
            menus += rememberNativeMenuItems(menu)
        }
        waitForIdle()
        generation = 1
        waitForIdle()
        assertEquals(2, trailing.size, "a new generation of callbacks must recompose")
        assertSame(trailing[0], trailing[1])
        assertSame(leading[0], leading[1])
        assertSame(menus[0], menus[1])

        trailing.last()[0].menuItems[1].onClick()
        trailing.last()[1].onClick()
        leading.last()[0].onClick()
        menus.last()[0].onClick()
        assertEquals(listOf("theme@1", "search@1", "back@1", "settings@1"), clicks)

        title = 1
        waitForIdle()
        assertNotSame(trailing[1], trailing.last(), "a changed title must reach the native menu")
        assertEquals("Settings 1", trailing.last()[0].menuItems[0].title)
    }
}

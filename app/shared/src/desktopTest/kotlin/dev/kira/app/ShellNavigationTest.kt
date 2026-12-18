package dev.kira.app

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertSame

class ShellNavigationTest {
    @Test
    fun nestedSecondaryScreensReturnToTheirOriginatingWorkspace() {
        val inbox = KiraRoute.Inbox("reminder-1")
        val settings = KiraShellNavigation(inbox).open(KiraRoute.Settings)
        val search = settings.open(KiraRoute.Search())
        assertEquals(settings, search.backFrom(search.current))
        assertEquals(inbox, settings.backFrom(settings.current).current)
    }

    @Test
    fun selectingATabDiscardsTransientHistoryAndExternalScreensReturnHome() {
        val state = KiraShellNavigation().open(KiraRoute.Voice).open(KiraRoute.Settings).open(KiraRoute.Memory)
        assertFalse(state.canGoBack)
        assertSame(state, state.backFrom(state.current))
        assertEquals(KiraRoute.Chat(), KiraShellNavigation(KiraRoute.Settings).backFrom(KiraRoute.Settings).current)
    }

    @Test
    fun nativeModalAndImeTakePrecedenceOverTheUnderlyingRoute() {
        val settings = KiraShellNavigation().open(KiraRoute.Settings)
        assertEquals(ShellBackAction.None, settings.backAction(settings.current, modalOpen = true, keyboardOpen = true))
        assertEquals(ShellBackAction.HideKeyboard, settings.backAction(settings.current, modalOpen = false, keyboardOpen = true))
        assertEquals(ShellBackAction.Return, settings.backAction(settings.current, modalOpen = false, keyboardOpen = false))
    }

    @Test
    fun aStaleToolbarOrGestureCallbackCannotPopTheNextDestination() {
        val voice = KiraShellNavigation().open(KiraRoute.Voice)
        val settings = voice.open(KiraRoute.Settings)
        val back = settings.backFrom(KiraRoute.Settings)
        assertEquals(voice, back)
        assertEquals(ShellBackAction.None, back.backAction(KiraRoute.Settings, false, false))
        assertSame(back, back.backFrom(KiraRoute.Settings))
    }

    @Test
    fun settingsSubscreensReturnToSettingsAndPreserveParentAcrossPeerTabs() {
        val settings = KiraShellNavigation().open(KiraRoute.Settings)

        val mcp = settings.openSubscreen(KiraRoute.Mcp)
        assertEquals(KiraRoute.Mcp, mcp.current)
        assertEquals(true, mcp.canGoBack)
        assertEquals(true, mcp.hasParent)

        val machines = mcp.switchPeer(KiraRoute.Machines())
        assertEquals(KiraRoute.Machines(), machines.current)
        assertEquals(true, machines.canGoBack)
        assertEquals(settings, machines.backFrom(machines.current))

        val onboarding = settings.openSubscreen(KiraRoute.Onboarding)
        assertEquals(KiraRoute.Onboarding, onboarding.current)
        assertEquals(true, onboarding.canGoBack)
        assertEquals(true, onboarding.hasParent)
        assertEquals(settings, onboarding.backFrom(onboarding.current))

        val gallery = settings.open(KiraRoute.Gallery)
        assertEquals(settings, gallery.backFrom(gallery.current))
        assertEquals(KiraRoute.Chat(), settings.backFrom(settings.current).current)
    }
}

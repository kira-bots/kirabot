package dev.kira.app

import dev.kira.ui.settings.SettingsSection
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertSame

class ShellNavigationTest {
    @Test
    fun nestedSecondaryScreensReturnToTheirOriginatingWorkspace() {
        val inbox = KiraRoute.Inbox("reminder-1")
        val models = KiraShellNavigation(inbox).open(KiraRoute.SettingsSectionRoute(SettingsSection.MODELS))
        val search = models.open(KiraRoute.Search())
        assertEquals(models, search.backFrom(search.current))
        assertEquals(inbox, models.backFrom(models.current).current)
    }

    @Test
    fun selectingATabDiscardsTransientHistoryAndExternalScreensReturnHome() {
        val state = KiraShellNavigation().open(KiraRoute.Voice).open(KiraRoute.SettingsSectionRoute(SettingsSection.DIAGNOSTICS)).open(KiraRoute.Memory)
        assertFalse(state.canGoBack)
        assertSame(state, state.backFrom(state.current))
        val section = KiraRoute.SettingsSectionRoute(SettingsSection.MODELS)
        assertEquals(KiraRoute.Chat(), KiraShellNavigation(section).backFrom(section).current)
        // Primary 5 bottom tabs (Home, Chats, Memory, Workspaces, Settings) replace each other without Back history.
        val tabs = KiraShellNavigation().open(KiraRoute.Chats).open(KiraRoute.Settings)
        assertFalse(tabs.canGoBack)
        assertEquals(KiraRoute.Settings, tabs.current)
        // Secondary Inbox screen always offers Back (even from deep-link or after landscape->portrait rotation).
        val deepLinkedInbox = KiraShellNavigation(KiraRoute.Inbox("r-1"))
        assertEquals(true, deepLinkedInbox.canGoBack)
        assertEquals(KiraRoute.Chat(), deepLinkedInbox.backFrom(deepLinkedInbox.current).current)
    }

    @Test
    fun nativeModalAndImeTakePrecedenceOverTheUnderlyingRoute() {
        val section = KiraShellNavigation(KiraRoute.Settings).open(KiraRoute.SettingsSectionRoute(SettingsSection.MODELS))
        assertEquals(ShellBackAction.None, section.backAction(section.current, modalOpen = true, keyboardOpen = true))
        assertEquals(ShellBackAction.HideKeyboard, section.backAction(section.current, modalOpen = false, keyboardOpen = true))
        assertEquals(ShellBackAction.Return, section.backAction(section.current, modalOpen = false, keyboardOpen = false))
    }

    @Test
    fun aStaleToolbarOrGestureCallbackCannotPopTheNextDestination() {
        val voice = KiraShellNavigation().open(KiraRoute.Voice)
        val sectionRoute = KiraRoute.SettingsSectionRoute(SettingsSection.VOICE_WEB)
        val settings = voice.open(sectionRoute)
        val back = settings.backFrom(sectionRoute)
        assertEquals(voice, back)
        assertEquals(ShellBackAction.None, back.backAction(sectionRoute, false, false))
        assertSame(back, back.backFrom(sectionRoute))
    }

    @Test
    fun settingsSubscreensReturnToSettingsAndPreserveParentAcrossPeerTabs() {
        val settings = KiraShellNavigation(KiraRoute.Settings)
        val servers = settings.open(KiraRoute.SettingsSectionRoute(SettingsSection.SERVERS))

        val mcp = servers.openSubscreen(KiraRoute.Mcp)
        assertEquals(KiraRoute.Mcp, mcp.current)
        assertEquals(true, mcp.canGoBack)
        assertEquals(true, mcp.hasParent)

        val machines = mcp.switchPeer(KiraRoute.Machines())
        assertEquals(KiraRoute.Machines(), machines.current)
        assertEquals(true, machines.canGoBack)
        assertEquals(servers, machines.backFrom(machines.current))
        assertEquals(settings, servers.backFrom(servers.current))

        val onboarding = settings.openSubscreen(KiraRoute.Onboarding)
        assertEquals(KiraRoute.Onboarding, onboarding.current)
        assertEquals(true, onboarding.canGoBack)
        assertEquals(true, onboarding.hasParent)
        assertEquals(settings, onboarding.backFrom(onboarding.current))

        val gallery = settings.open(KiraRoute.Gallery)
        assertEquals(settings, gallery.backFrom(gallery.current))
    }
}

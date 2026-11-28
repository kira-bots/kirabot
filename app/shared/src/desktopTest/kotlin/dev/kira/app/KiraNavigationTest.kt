package dev.kira.app

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull

class KiraNavigationTest {
    @Test fun deepLinkRouterResolvesKnownAndFallsBackOnUnknown() {
        val mach = DeepLinkRouter.resolve("kira://machines/m1/threads/t9")
        val mr = assertIs<KiraRoute.Machines>(mach.route)
        assertEquals("m1", mr.machineId)
        assertEquals("t9", mr.threadId)
        assertNull(mach.notice)

        val rem = DeepLinkRouter.resolve("kira://reminders/rem-42")
        assertEquals("rem-42", assertIs<KiraRoute.Inbox>(rem.route).reminderId)

        val mem = DeepLinkRouter.resolve("https://links.kirabot.app/memory")
        assertIs<KiraRoute.Memory>(mem.route)

        val unknown = DeepLinkRouter.resolve("kira://does-not-exist")
        assertIs<KiraRoute.Chat>(unknown.route)
        assertNotNull(unknown.notice)
    }
}

package dev.kira.ui.chat

import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * The chat list follows the newest message. Live Android run 46910700613 sent an Arabic question that was answered
 * (relay: HTTP 200), but the new turn stayed below the screen: the user's message and the reply's placeholder
 * arrived together and moved the bottom item to index 2.
 */
class ChatFollowNewestTest {
    @Test fun aTurnTheUserSentIsAlwaysShown() {
        // Two messages arrived together while the list was at the bottom (index 0 -> 2).
        assertTrue(followsNewest(firstVisibleIndex = 2, addedCount = 2, addedFromUser = true))
        // The user had scrolled up to read, then sent: their turn is brought into view.
        assertTrue(followsNewest(firstVisibleIndex = 9, addedCount = 2, addedFromUser = true))
    }

    @Test fun messagesArrivingTogetherAtTheBottomAreFollowed() {
        assertTrue(followsNewest(firstVisibleIndex = 2, addedCount = 2, addedFromUser = false))
        assertTrue(followsNewest(firstVisibleIndex = 1, addedCount = 1, addedFromUser = false))
    }

    @Test fun aReaderScrolledUpIsNotPulledDownByAReply() {
        assertFalse(followsNewest(firstVisibleIndex = 4, addedCount = 1, addedFromUser = false))
        assertFalse(followsNewest(firstVisibleIndex = 6, addedCount = 2, addedFromUser = false))
    }

    @Test fun withNothingNewTheOldRuleHolds() {
        assertTrue(followsNewest(firstVisibleIndex = 1, addedCount = 0, addedFromUser = false))
        assertFalse(followsNewest(firstVisibleIndex = 2, addedCount = 0, addedFromUser = false))
    }
}

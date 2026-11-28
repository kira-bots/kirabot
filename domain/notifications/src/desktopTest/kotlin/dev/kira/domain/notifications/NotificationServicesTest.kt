package dev.kira.domain.notifications

import dev.kira.core.common.KiraClock
import dev.kira.core.database.JvmEncryptedDriverFactory
import dev.kira.core.database.KiraStoreOpener
import dev.kira.core.database.StoreKeyProvider
import dev.kira.core.database.StoreOpenResult
import dev.kira.core.model.Outcome
import dev.kira.core.model.SpaceId
import dev.kira.core.testing.InMemorySecretStore
import dev.kira.domain.memory.MemoryService
import dev.kira.domain.memory.MemoryType
import kotlinx.coroutines.test.runTest
import kotlinx.datetime.TimeZone
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertTrue

/** Reminders, iOS 64-slot refill, quiet hours & redaction, commitment nudges, and Today card (T-R1-NOTIF-01/02, T-R1-TOOL-03). */
class NotificationServicesTest {
    @Test fun reminderReconcile64SlotCapQuietHoursMissedNudgesAndTodayCard() = runTest {
        val dir = Files.createTempDirectory("kira-notif-test").toFile()
        val opener = KiraStoreOpener(JvmEncryptedDriverFactory(dir), StoreKeyProvider(InMemorySecretStore()), "0.1.0-test")
        val store = (opener.open() as StoreOpenResult.Opened).store
        try {
            var nowMs = 1_764_547_200_000L // 2025-12-01T00:00:00Z
            val clock = KiraClock { nowMs }
            val scheduled = mutableListOf<ScheduledOsNotification>()
            val fakeNotifier = object : LocalNotifierPort {
                override val maxPendingSlots = 64
                override suspend fun permissionState() = NotificationPermissionState.GRANTED
                override suspend fun replaceScheduled(items: List<ScheduledOsNotification>): Outcome<Int> {
                    scheduled.clear()
                    scheduled += items
                    return Outcome.Success(items.size)
                }
                override suspend fun cancelAll() { scheduled.clear() }
            }
            val reconciler = NotificationReconciler(store, fakeNotifier, clock)
            val reminders = ReminderService(store, reconciler, clock)
            val spaceId = SpaceId(store.spaces.list().first().id)

            // Create 70 reminders -> OS schedule must cap at 64 (iOS refill limit) & redact titles
            repeat(70) { idx ->
                val day = (idx % 25) + 2
                val hour = (idx / 25) + 9
                val iso = "2025-12-${day.toString().padStart(2, '0')}T${hour.toString().padStart(2, '0')}:00:00"
                assertIs<Outcome.Success<*>>(reminders.create(spaceId, "Private task #$idx", iso, "Africa/Cairo"))
            }
            assertEquals(64, scheduled.size)
            assertTrue(scheduled.all { it.title == "Kira reminder" }, "Lock-screen redaction must hide private title")

            // Quiet hours check (22:00 - 07:00 UTC)
            val quiet = QuietHoursPolicy(enabled = true, startHour = 22, endHour = 7)
            assertTrue(quiet.isQuietAt(1_764_547_200_000L, TimeZone.UTC)) // 00:00 UTC -> quiet
            assertFalse(quiet.isQuietAt(1_764_547_200_000L + 12 * 3_600_000L, TimeZone.UTC)) // 12:00 UTC -> not quiet

            // Advance clock past first reminder -> sweepMissed promotes it to inbox
            nowMs = 1_764_700_000_000L
            assertTrue(reminders.sweepMissed() >= 1)
            assertTrue(store.notifications.listActiveInbox().any { it.kind == "reminder_missed" })

            // Commitment memory -> NudgeService offers opt-in nudge, never auto-schedules a reminder
            val memService = MemoryService(store)
            memService.saveExplicit(spaceId, MemoryType.COMMITMENT, "user", "send", "Q4 report to team", "Send Q4 report to team")
            val reminderCountBefore = store.notifications.listReminders(spaceId.value).size
            assertEquals(1, NudgeService(store, memService).offerCommitmentNudges(spaceId))
            assertEquals(reminderCountBefore, store.notifications.listReminders(spaceId.value).size)

            // Today card merges reminders + calendar + inbox
            val fakeCal = object : CalendarPort {
                override val isSupported = true
                override suspend fun readEvents(fromEpochMillis: Long, toEpochMillis: Long) = Outcome.Success(
                    listOf(CalendarEventDto("e1", "Design Sync", nowMs + 3600_000L, nowMs + 7200_000L, "Zoom", "Work")),
                )
            }
            val today = TodayBuilder(store, fakeCal, clock).build(spaceId)
            assertTrue(today.calendarAvailable)
            assertEquals(1, today.calendarEvents.size)
            assertTrue(today.inboxItems.isNotEmpty())
        } finally {
            store.close()
            dir.deleteRecursively()
        }
    }
}

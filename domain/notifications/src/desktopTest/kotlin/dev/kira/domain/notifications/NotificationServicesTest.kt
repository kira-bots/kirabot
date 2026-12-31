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
    /** #100: reminders that already fired stay `scheduled`; 128 of them took every slot, and new ones were never armed. */
    @Test fun remindersThatAlreadyFiredDoNotKeepNewOnesFromBeingArmed() = runTest {
        val dir = Files.createTempDirectory("kira-notif-backlog").toFile()
        val opener = KiraStoreOpener(JvmEncryptedDriverFactory(dir), StoreKeyProvider(InMemorySecretStore()), "0.1.0-test")
        val store = (opener.open() as StoreOpenResult.Opened).store
        try {
            var nowMs = 1_764_547_200_000L // 2025-12-01T00:00:00Z
            val clock = KiraClock { nowMs }
            val scheduled = mutableListOf<ScheduledOsNotification>()
            val notifier = object : LocalNotifierPort {
                override val maxPendingSlots = 64
                override suspend fun permissionState() = NotificationPermissionState.GRANTED
                override suspend fun replaceScheduled(items: List<ScheduledOsNotification>): Outcome<Int> {
                    scheduled.clear()
                    scheduled += items
                    return Outcome.Success(items.size)
                }
                override suspend fun cancelAll() { scheduled.clear() }
            }
            val reminders = ReminderService(store, NotificationReconciler(store, notifier, clock), clock)
            val spaceId = SpaceId(store.spaces.list().first().id)
            // 130 reminders over the first days of December, all of which then fire (nothing marks them delivered).
            repeat(130) { idx ->
                val iso = "2025-12-0${idx / 24 + 1}T${(idx % 24).toString().padStart(2, '0')}:30:00"
                assertIs<Outcome.Success<*>>(reminders.create(spaceId, "Done #$idx", iso, "UTC", allowPast = true))
            }
            nowMs = 1_765_152_000_000L // 2025-12-08T00:00:00Z: every one of them is in the past
            val next = assertIs<Outcome.Success<dev.kira.core.database.db.Reminder>>(
                reminders.create(spaceId, "Tomorrow", "2025-12-09T09:00:00", "UTC"),
            ).value
            assertEquals(listOf("reminder:${next.id}"), scheduled.map { it.id })
        } finally {
            store.close()
            dir.deleteRecursively()
        }
    }

    @Test fun reminderReconcile64SlotCapQuietHoursMissedNudgesAndTodayCard() = runTest {
        val dir = Files.createTempDirectory("kira-notif-test").toFile()
        val opener = KiraStoreOpener(JvmEncryptedDriverFactory(dir), StoreKeyProvider(InMemorySecretStore()), "0.1.0-test")
        val store = (opener.open() as StoreOpenResult.Opened).store
        try {
            var nowMs = 1_764_547_200_000L // 2025-12-01T00:00:00Z
            val clock = KiraClock { nowMs }
            val scheduled = mutableListOf<ScheduledOsNotification>()
            var permission = NotificationPermissionState.GRANTED
            val fakeNotifier = object : LocalNotifierPort {
                override val maxPendingSlots = 64
                override suspend fun permissionState() = permission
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

            // Create 70 reminders -> OS schedule must cap at 64 (iOS refill limit) & show real details by default
            repeat(70) { idx ->
                val day = (idx % 25) + 2
                val hour = (idx / 25) + 9
                val iso = "2025-12-${day.toString().padStart(2, '0')}T${hour.toString().padStart(2, '0')}:00:00"
                assertIs<Outcome.Success<*>>(reminders.create(spaceId, "Private task #$idx", iso, "Africa/Cairo"))
            }
            assertEquals(64, scheduled.size)
            assertTrue(scheduled.all { it.title.startsWith("Private task #") }, "Default reminders show full title unless redaction is enabled")
            assertTrue(scheduled.all { it.ringtoneSound }, "Default reminders use audible ringtone sound")

            // Explicit lock-screen redaction opt-in hides titles/bodies even when stored as "1"/"0"
            QuietHoursPolicy(redactOnLockScreen = true, reminderSoundStyle = ReminderSoundStyle.STANDARD).saveTo(store)
            assertIs<Outcome.Success<Int>>(reconciler.reconcile())
            assertTrue(scheduled.all { it.title == "Kira reminder" && it.body == "Open Kira to view details" && !it.ringtoneSound })
            assertEquals(30L, QuietHoursPolicy.parseSnoozeMinutes("30"))
            assertEquals(45L, QuietHoursPolicy.parseSnoozeMinutes("45m"))
            assertEquals(120L, QuietHoursPolicy.parseSnoozeMinutes("2h"))
            assertEquals(90L, QuietHoursPolicy.parseSnoozeMinutes("1h 30m"))
            assertEquals(60L, QuietHoursPolicy.parseSnoozeMinutes("ساعة"))
            assertEquals(30L, QuietHoursPolicy.parseSnoozeMinutes("٣٠ د"))

            // Quiet hours check (22:00 - 07:00 UTC)
            val quiet = QuietHoursPolicy(enabled = true, startHour = 22, endHour = 7)
            assertTrue(quiet.isQuietAt(1_764_547_200_000L, TimeZone.UTC)) // 00:00 UTC -> quiet
            assertFalse(quiet.isQuietAt(1_764_547_200_000L + 12 * 3_600_000L, TimeZone.UTC)) // 12:00 UTC -> not quiet

            // Notifications turned off before the first reminders were due: nothing armed can show, so once past the
            // grace window sweepMissed promotes them to the inbox. (With permission they are delivered: see #100 tests.)
            permission = NotificationPermissionState.DENIED
            assertIs<Outcome.Success<Int>>(reconciler.reconcile())
            nowMs = 1_764_700_000_000L
            assertTrue(reminders.sweepMissed() >= 1)
            assertTrue(store.notifications.listActiveInbox().any { it.kind == "reminder_missed" })

            // Issue #30: past reminder time is rejected unless allowPast=true
            val pastResult = reminders.create(spaceId, "Already passed", "2025-11-01T09:00:00", "UTC")
            assertIs<Outcome.Failure>(pastResult)

            // Issue #30: persisted QuietHoursPolicy is respected on every reconcile (including create/snooze)
            QuietHoursPolicy(enabled = true, startHour = 22, endHour = 7, redactOnLockScreen = false).saveTo(store)
            val quietRem = assertIs<Outcome.Success<dev.kira.core.database.db.Reminder>>(
                reminders.create(spaceId, "Late night ping", "2025-12-02T23:30:00", "UTC"),
            ).value
            val quietScheduled = scheduled.firstOrNull { it.id == "reminder:${quietRem.id}" }
            assertTrue(quietScheduled != null && !quietScheduled.highPriority, "Persisted quiet hours must lower priority")
            assertEquals("Late night ping", quietScheduled.title, "Persisted redactOnLockScreen=false must be honored")

            // Issue #30: delivered reminders and reminders inside the grace window are NEVER marked missed
            val freshRem = assertIs<Outcome.Success<dev.kira.core.database.db.Reminder>>(
                reminders.create(spaceId, "Deliver me", "2025-12-02T20:00:00", "UTC"),
            ).value
            val graceRem = assertIs<Outcome.Success<dev.kira.core.database.db.Reminder>>(
                reminders.create(spaceId, "Just fired", "2025-12-02T20:00:00", "UTC"),
            ).value
            assertIs<Outcome.Success<Unit>>(reminders.markDelivered(freshRem.id))
            // Advance 1 minute past due_at (inside 5-minute grace window)
            nowMs = graceRem.due_at + 60_000L
            reminders.sweepMissed()
            assertEquals("delivered", store.notifications.getReminder(freshRem.id)?.state)
            assertEquals("scheduled", store.notifications.getReminder(graceRem.id)?.state)

            // Issue #30: DST/tzdb recomputation updates stale due_at during reconcile
            store.notifications.updateReminderDueAt(graceRem.id, graceRem.due_at - 3_600_000L)
            nowMs = graceRem.due_at - 7_200_000L
            assertIs<Outcome.Success<Int>>(reconciler.reconcile())
            assertEquals(graceRem.due_at, store.notifications.getReminder(graceRem.id)?.due_at)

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

    private class RecordingNotifier(
        var permission: NotificationPermissionState = NotificationPermissionState.GRANTED,
        override val deliversWhileClosed: Boolean = true,
    ) : LocalNotifierPort {
        val scheduled = mutableListOf<ScheduledOsNotification>()
        override val maxPendingSlots = 64
        override suspend fun permissionState() = permission
        override suspend fun replaceScheduled(items: List<ScheduledOsNotification>): Outcome<Int> {
            scheduled.clear()
            scheduled += items
            return Outcome.Success(items.size)
        }
        override suspend fun cancelAll() { scheduled.clear() }
    }

    /**
     * #100: nothing recorded a fired reminder as delivered, so a sweep reported every one of them missed. Each case
     * arms one reminder, lets it come due while Kira is closed, then starts a new process on the same store.
     */
    private fun afterFiringWhileClosed(
        firstProcess: RecordingNotifier,
        nextProcess: RecordingNotifier,
        check: suspend (store: dev.kira.core.database.KiraStore, reminderId: String, swept: Int) -> Unit,
    ) = runTest {
        val dir = Files.createTempDirectory("kira-notif-delivered").toFile()
        val opener = KiraStoreOpener(JvmEncryptedDriverFactory(dir), StoreKeyProvider(InMemorySecretStore()), "0.1.0-test")
        val store = (opener.open() as StoreOpenResult.Opened).store
        try {
            var nowMs = 1_764_547_200_000L // 2025-12-01T00:00:00Z
            val clock = KiraClock { nowMs }
            val spaceId = SpaceId(store.spaces.list().first().id)
            val first = ReminderService(store, NotificationReconciler(store, firstProcess, clock), clock)
            val rem = assertIs<Outcome.Success<dev.kira.core.database.db.Reminder>>(
                first.create(spaceId, "Call the clinic", "2025-12-01T09:00:00", "UTC"),
            ).value
            assertEquals(listOf("reminder:${rem.id}"), firstProcess.scheduled.map { it.id })

            nowMs = rem.due_at + 60L * 60_000L // an hour after it was due, well past the grace window
            val nextReconciler = NotificationReconciler(store, nextProcess, clock)
            val next = ReminderService(store, nextReconciler, clock)
            assertIs<Outcome.Success<Int>>(nextReconciler.reconcile()) // startup order: reconcile, then sweep
            check(store, rem.id, next.sweepMissed())
        } finally {
            store.close()
            dir.deleteRecursively()
        }
    }

    @Test fun reminderTheOsShowedWhileKiraWasClosedIsDeliveredNotMissed() = afterFiringWhileClosed(
        RecordingNotifier(),
        RecordingNotifier(),
    ) { store, id, swept ->
        assertEquals(0, swept)
        assertEquals("delivered", store.notifications.getReminder(id)?.state)
        assertTrue(store.notifications.listActiveInbox().none { it.kind == "reminder_missed" })
    }

    @Test fun reminderArmedWithoutNotificationPermissionIsMissed() = afterFiringWhileClosed(
        RecordingNotifier(permission = NotificationPermissionState.DENIED),
        RecordingNotifier(permission = NotificationPermissionState.DENIED),
    ) { store, id, swept ->
        assertEquals(1, swept)
        assertEquals("missed", store.notifications.getReminder(id)?.state)
        assertTrue(store.notifications.listActiveInbox().any { it.kind == "reminder_missed" && it.deep_link == "kira://reminders/$id" })
    }

    @Test fun reminderArmedOnlyAsAnInProcessTimerIsMissedAfterKiraClosed() = afterFiringWhileClosed(
        RecordingNotifier(deliversWhileClosed = false),
        RecordingNotifier(deliversWhileClosed = false),
    ) { store, id, swept ->
        assertEquals(1, swept)
        assertEquals("missed", store.notifications.getReminder(id)?.state)
    }

    @Test fun inProcessTimerReminderThatCameDueWhileKiraRanIsDelivered() = runTest {
        val dir = Files.createTempDirectory("kira-notif-inprocess").toFile()
        val opener = KiraStoreOpener(JvmEncryptedDriverFactory(dir), StoreKeyProvider(InMemorySecretStore()), "0.1.0-test")
        val store = (opener.open() as StoreOpenResult.Opened).store
        try {
            var nowMs = 1_764_547_200_000L
            val clock = KiraClock { nowMs }
            val reminders = ReminderService(store, NotificationReconciler(store, RecordingNotifier(deliversWhileClosed = false), clock), clock)
            val spaceId = SpaceId(store.spaces.list().first().id)
            val rem = assertIs<Outcome.Success<dev.kira.core.database.db.Reminder>>(
                reminders.create(spaceId, "Stretch", "2025-12-01T09:00:00", "UTC"),
            ).value
            nowMs = rem.due_at + 60L * 60_000L
            assertEquals(0, reminders.sweepMissed())
            assertEquals("delivered", store.notifications.getReminder(rem.id)?.state)
        } finally {
            store.close()
            dir.deleteRecursively()
        }
    }

    @Test fun snoozedReminderIsNotSettledByItsEarlierArmedTime() = runTest {
        val dir = Files.createTempDirectory("kira-notif-snooze").toFile()
        val opener = KiraStoreOpener(JvmEncryptedDriverFactory(dir), StoreKeyProvider(InMemorySecretStore()), "0.1.0-test")
        val store = (opener.open() as StoreOpenResult.Opened).store
        try {
            var nowMs = 1_764_547_200_000L
            val clock = KiraClock { nowMs }
            val notifier = RecordingNotifier()
            val reminders = ReminderService(store, NotificationReconciler(store, notifier, clock), clock)
            val spaceId = SpaceId(store.spaces.list().first().id)
            val rem = assertIs<Outcome.Success<dev.kira.core.database.db.Reminder>>(
                reminders.create(spaceId, "Water plants", "2025-12-01T09:00:00", "UTC"),
            ).value
            // Snoozed for a day before it fires: the old armed time must not mark the new one delivered.
            assertIs<Outcome.Success<*>>(reminders.snooze(rem.id, minutes = 24L * 60L))
            nowMs = rem.due_at + 60L * 60_000L
            assertEquals(0, reminders.sweepMissed())
            assertEquals("snoozed", store.notifications.getReminder(rem.id)?.state)
            assertEquals(listOf("reminder:${rem.id}"), notifier.scheduled.map { it.id })
        } finally {
            store.close()
            dir.deleteRecursively()
        }
    }

    /** PR #149: Today's upcoming count comes from the rows the screen lists, not from a second read of the store. */
    @Test fun todayCountsTheReminderRowsTheCallerRead() = runTest {
        val dir = Files.createTempDirectory("kira-notif-today").toFile()
        val opener = KiraStoreOpener(JvmEncryptedDriverFactory(dir), StoreKeyProvider(InMemorySecretStore()), "0.1.0-test")
        val store = (opener.open() as StoreOpenResult.Opened).store
        try {
            val nowMs = 1_764_547_200_000L
            val clock = KiraClock { nowMs }
            val reminders = ReminderService(store, null, clock)
            val spaceId = SpaceId(store.spaces.list().first().id)
            val rem = assertIs<Outcome.Success<dev.kira.core.database.db.Reminder>>(
                reminders.create(spaceId, "Stretch", "2025-12-01T09:00:00", "UTC"),
            ).value
            val calendar = object : CalendarPort {
                override val isSupported = false
                override suspend fun readEvents(fromEpochMillis: Long, toEpochMillis: Long) = Outcome.Success(emptyList<CalendarEventDto>())
            }
            val rows = store.notifications.listReminders(spaceId.value)
            // Done after the screen read its rows: the card agrees with those rows, and a fresh build sees the change.
            assertIs<Outcome.Success<Unit>>(reminders.markDone(rem.id))
            val builder = TodayBuilder(store, calendar, clock)
            assertEquals(listOf(rem.id), builder.build(spaceId, reminderRows = rows).upcomingReminders.map { it.id })
            assertEquals(emptyList(), builder.build(spaceId).upcomingReminders.map { it.id })
        } finally {
            store.close()
            dir.deleteRecursively()
        }
    }

    @Test fun notificationErrorHumanizerNeverExposesRawJsonParserErrors() {
        val enBody = NotificationErrorHumanizer.failureBody(
            "E2E Offline Trigger Routine",
            "invalid routine steps JSON: unsupported routine step kind 'notify'",
        )
        assertTrue("JSON" !in enBody && "unsupported routine step" !in enBody)
        assertTrue("configuration needs attention" in enBody)

        val arTitle = NotificationErrorHumanizer.failureTitle("سعر البيتكوين")
        val arBody = NotificationErrorHumanizer.failureBody(
            "سعر البيتكوين",
            "invalid routine steps JSON: unsupported routine step kind 'notify'",
        )
        assertTrue("(failed)" !in arTitle && NotificationErrorHumanizer.containsArabic(arTitle))
        assertTrue("JSON" !in arBody && NotificationErrorHumanizer.containsArabic(arBody))
    }
}

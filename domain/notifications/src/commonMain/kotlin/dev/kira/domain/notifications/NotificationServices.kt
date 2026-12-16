package dev.kira.domain.notifications

import dev.kira.core.common.KiraClock
import dev.kira.core.common.SimpleLock
import dev.kira.core.database.KiraStore
import dev.kira.core.database.db.Inbox_item
import dev.kira.core.database.db.Reminder
import dev.kira.core.model.KiraError
import dev.kira.core.model.Outcome
import dev.kira.core.model.SpaceId
import dev.kira.domain.memory.MemoryReader
import dev.kira.domain.memory.MemoryType
import dev.kira.domain.orchestrator.EffectClass
import dev.kira.domain.orchestrator.KiraTool
import dev.kira.domain.orchestrator.ToolContext
import dev.kira.domain.orchestrator.ToolOutcome
import dev.kira.domain.orchestrator.ToolRegistrar
import dev.kira.domain.orchestrator.ToolScope
import dev.kira.domain.tools.effects.EffectRequest
import dev.kira.domain.tools.effects.TaintSource
import kotlinx.datetime.LocalDateTime
import kotlinx.datetime.TimeZone
import kotlinx.datetime.toInstant
import kotlinx.datetime.toLocalDateTime
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put
import kotlin.time.ExperimentalTime
import kotlin.time.Instant

/** Read-only calendar event DTO (T-R1-TOOL-03, product spec N-07). */
data class CalendarEventDto(
    val id: String,
    val title: String,
    val startEpochMillis: Long,
    val endEpochMillis: Long,
    val location: String? = null,
    val calendarName: String = "Default",
    val allDay: Boolean = false,
)

/** Platform read-only calendar SPI implemented by `platform/calendar` (T-R1-TOOL-03). */
interface CalendarPort {
    val isSupported: Boolean
    suspend fun readEvents(fromEpochMillis: Long, toEpochMillis: Long): Outcome<List<CalendarEventDto>>
}

data class ScheduledOsNotification(
    val id: String,
    val category: String,
    val triggerAtMillis: Long,
    val title: String,
    val body: String,
    val deepLink: String,
    val highPriority: Boolean = false,
)

enum class NotificationPermissionState { GRANTED, DENIED, EXACT_ALARM_DENIED, UNAVAILABLE }

/** Platform local notification SPI implemented by `platform/notifications` (T-R1-NOTIF-01). */
interface LocalNotifierPort {
    val maxPendingSlots: Int get() = 64 // iOS UNUserNotificationCenter hard limit

    /**
     * True when an armed notification fires even if Kira is not running (AlarmManager, UNUserNotificationCenter).
     * False for in-process timers (desktop): what they armed fires only while this process lives (#100).
     */
    val deliversWhileClosed: Boolean get() = true
    suspend fun permissionState(): NotificationPermissionState
    suspend fun replaceScheduled(items: List<ScheduledOsNotification>): Outcome<Int>
    suspend fun cancelAll()

    /** Posts an immediate local OS notification (e.g., urgent T3 milestone or routine update). */
    suspend fun postImmediate(notification: ScheduledOsNotification): Outcome<Unit> = Outcome.Success(Unit)
}

enum class BackgroundJobKind { NOTIFICATION_REFILL, T3_POLL, TRASH_PURGE, ATTACHMENT_GC }

/** Platform background scheduler SPI implemented by `platform/background` (T-R1-NOTIF-03). */
interface BackgroundSchedulerPort {
    /** Binds the live runtime handler invoked whenever the OS triggers a scheduled background job. */
    fun registerRunner(runner: suspend (BackgroundJobKind) -> Unit) = Unit
    suspend fun schedulePeriodic(kind: BackgroundJobKind, intervalMinutes: Long): Outcome<Unit>
    suspend fun cancel(kind: BackgroundJobKind)
}

/** Quiet hours and lock-screen redaction policy (T-R1-NOTIF-01, AT-NOTIFY-02). */
data class QuietHoursPolicy(
    val enabled: Boolean = false,
    val startHour: Int = 22,
    val endHour: Int = 7,
    val redactOnLockScreen: Boolean = true,
) {
    @OptIn(ExperimentalTime::class)
    fun isQuietAt(epochMillis: Long, tz: TimeZone): Boolean {
        if (!enabled) return false
        val hour = Instant.fromEpochMilliseconds(epochMillis).toLocalDateTime(tz).hour
        return if (startHour <= endHour) hour in startHour until endHour
        else hour >= startHour || hour < endHour
    }

    fun publicTitle(category: String, fullTitle: String): String =
        if (redactOnLockScreen) {
            when (category) {
                "reminder" -> "Kira reminder"
                "t3_milestone" -> "Kira agent update"
                else -> "Kira notification"
            }
        } else {
            fullTitle
        }

    fun saveTo(store: KiraStore) {
        store.write {
            store.settings.put(KEY_QUIET_ENABLED, enabled.toString())
            store.settings.put(KEY_QUIET_START, startHour.toString())
            store.settings.put(KEY_QUIET_END, endHour.toString())
            store.settings.put(KEY_REDACT_LOCK, redactOnLockScreen.toString())
        }
    }

    companion object {
        const val KEY_QUIET_ENABLED = "notif.quiet.enabled"
        const val KEY_QUIET_START = "notif.quiet.start_hour"
        const val KEY_QUIET_END = "notif.quiet.end_hour"
        const val KEY_REDACT_LOCK = "notif.redact_lock_screen"

        fun loadFrom(store: KiraStore): QuietHoursPolicy = QuietHoursPolicy(
            enabled = store.settings.get(KEY_QUIET_ENABLED)?.toBooleanStrictOrNull() ?: false,
            startHour = (store.settings.get(KEY_QUIET_START)?.toIntOrNull() ?: 22).coerceIn(0, 23),
            endHour = (store.settings.get(KEY_QUIET_END)?.toIntOrNull() ?: 7).coerceIn(0, 23),
            redactOnLockScreen = store.settings.get(KEY_REDACT_LOCK)?.toBooleanStrictOrNull() ?: true,
        )
    }
}

/**
 * Rebuilds the OS notification schedule from authoritative `reminder` rows, respecting persisted quiet hours,
 * lock-screen redaction, DST/tzdb recomputation from `local_iso` + `timezone`, and the iOS 64-notification
 * slot cap (T-R1-NOTIF-01, AT-REMIND-02/03, Issue #30).
 */
class NotificationReconciler(
    private val store: KiraStore,
    private val notifier: LocalNotifierPort,
    private val clock: KiraClock = KiraClock.System,
) {
    private val lock = SimpleLock()

    /** `reminderId@dueAt` keys armed by this process; for an in-process notifier only these can have fired. */
    private val armedThisProcess = mutableSetOf<String>()

    /**
     * Marks `delivered` each still-pending reminder whose armed due time has passed (#100). It was handed to the OS
     * (or to a timer in this process) with notification permission, so it fired; without this it stayed `scheduled`
     * and [ReminderService.sweepMissed] would report it missed. A reminder never armed, armed without permission,
     * or armed by an in-process timer of an earlier process is left for the sweep. Returns the count marked.
     */
    fun settleFired(): Int {
        val now = clock.nowMillis()
        val keys = lock.withLock { armedThisProcess.toSet() } + persistedArmed()
        var settled = 0
        for (key in keys) {
            val (id, due) = parseKey(key) ?: continue
            if (due > now) continue
            val row = store.notifications.getReminder(id) ?: continue
            if (row.state !in PENDING_STATES || row.due_at != due) continue
            store.notifications.setReminderState(id, "delivered")
            settled++
        }
        return settled
    }

    @OptIn(ExperimentalTime::class)
    suspend fun reconcile(policy: QuietHoursPolicy? = null): Outcome<Int> {
        // Settle before re-arming: the new schedule drops reminders that already fired, and with them their keys.
        settleFired()
        val effectivePolicy = policy ?: QuietHoursPolicy.loadFrom(store)
        val now = clock.nowMillis()
        // Only rows that may still be due: a reminder that already fired stays `scheduled`, and with a plain
        // earliest-first fetch 128 of them took every candidate slot, so new reminders were never armed (#100).
        // The margin covers a stored due time that tzdb or a timezone change moves later on recomputation.
        val rawScheduled = store.notifications.listUpcoming(
            afterMillis = now - RECOMPUTE_MARGIN_MILLIS,
            limit = notifier.maxPendingSlots.toLong() * 2L,
        )
        val recomputed = rawScheduled.map { rem ->
            val tz = runCatching { TimeZone.of(rem.timezone) }.getOrDefault(TimeZone.UTC)
            val freshDue = runCatching { LocalDateTime.parse(rem.local_iso).toInstant(tz).toEpochMilliseconds() }
                .getOrDefault(rem.due_at)
            if (freshDue != rem.due_at) {
                store.notifications.updateReminderDueAt(rem.id, freshDue)
            }
            Triple(rem, tz, freshDue)
        }
        val upcoming = recomputed
            .filter { (_, _, dueAt) -> dueAt > now }
            .sortedBy { (_, _, dueAt) -> dueAt }
            .take(notifier.maxPendingSlots)
        val osItems = upcoming.map { (rem, tz, dueAt) ->
            val quiet = effectivePolicy.isQuietAt(dueAt, tz)
            ScheduledOsNotification(
                id = "reminder:${rem.id}",
                category = "reminder",
                triggerAtMillis = dueAt,
                title = effectivePolicy.publicTitle("reminder", rem.title),
                body = if (effectivePolicy.redactOnLockScreen) "Open Kira to view details" else rem.notes,
                deepLink = "kira://reminders/${rem.id}",
                highPriority = !quiet,
            )
        }
        val result = notifier.replaceScheduled(osItems)
        val armedCount = (result as? Outcome.Success)?.value ?: 0
        // Only what the OS can show counts as armed: with notifications denied, a due reminder is missed.
        val delivers = notifier.permissionState() in DELIVERING_STATES
        val armedKeys = if (delivers) upcoming.take(armedCount).map { (rem, _, dueAt) -> key(rem.id, dueAt) } else emptyList()
        lock.withLock {
            armedThisProcess.clear()
            armedThisProcess.addAll(armedKeys)
        }
        store.settings.put(KEY_ARMED, if (notifier.deliversWhileClosed) armedKeys.joinToString(",") else "")
        return result
    }

    private fun persistedArmed(): Set<String> =
        store.settings.get(KEY_ARMED).orEmpty().split(',').filter { it.isNotBlank() }.toSet()

    private companion object {
        /** More than the largest UTC offset change (UTC-12 to UTC+14). */
        const val RECOMPUTE_MARGIN_MILLIS = 27L * 3_600_000L
        const val KEY_ARMED = "notif.reminders.armed"
        val PENDING_STATES = setOf("scheduled", "snoozed")
        val DELIVERING_STATES = setOf(NotificationPermissionState.GRANTED, NotificationPermissionState.EXACT_ALARM_DENIED)

        fun key(id: String, dueAt: Long) = "$id@$dueAt"

        fun parseKey(key: String): Pair<String, Long>? {
            val at = key.lastIndexOf('@')
            if (at <= 0) return null
            return key.substring(0, at) to (key.substring(at + 1).toLongOrNull() ?: return null)
        }
    }
}

/**
 * Reminder lifecycle engine with local-ISO + IANA timezone persistence, DST recomputation, snooze,
 * delivered/done states, past-time rejection, and missed-reminder inbox promotion with grace period
 * (T-R1-NOTIF-02, AT-REMIND-02/03, Issue #30).
 */
@OptIn(ExperimentalTime::class)
class ReminderService(
    private val store: KiraStore,
    private val reconciler: NotificationReconciler? = null,
    private val clock: KiraClock = KiraClock.System,
) {
    suspend fun create(
        spaceId: SpaceId,
        title: String,
        localIso: String,
        timezoneId: String,
        notes: String = "",
        sourceMemoryId: String? = null,
        allowPast: Boolean = false,
    ): Outcome<Reminder> {
        if (title.isBlank()) return Outcome.Failure(KiraError.InvalidRequest("reminder title cannot be blank"))
        val tz = runCatching { TimeZone.of(timezoneId) }.getOrElse {
            return Outcome.Failure(KiraError.InvalidRequest("invalid timezone: $timezoneId"))
        }
        val ldt = runCatching { LocalDateTime.parse(localIso) }.getOrElse {
            return Outcome.Failure(KiraError.InvalidRequest("invalid local ISO datetime: $localIso"))
        }
        val dueAt = ldt.toInstant(tz).toEpochMilliseconds()
        if (!allowPast && dueAt <= clock.nowMillis()) {
            // Name the current local time so a model that guessed the date can correct itself on the next step.
            val nowLocal = Instant.fromEpochMilliseconds(clock.nowMillis()).toLocalDateTime(tz)
            return Outcome.Failure(KiraError.InvalidRequest("reminder time is in the past: it is now $nowLocal in ${tz.id}"))
        }
        val row = store.notifications.createReminder(spaceId.value, title, notes, dueAt, tz.id, localIso, sourceMemoryId)
        reconciler?.reconcile()
        return Outcome.Success(row)
    }

    suspend fun snooze(reminderId: String, minutes: Long = 15L): Outcome<Reminder> {
        val row = store.notifications.getReminder(reminderId)
            ?: return Outcome.Failure(KiraError.InvalidRequest("unknown reminder $reminderId"))
        val tz = runCatching { TimeZone.of(row.timezone) }.getOrDefault(TimeZone.UTC)
        val newDue = maxOf(clock.nowMillis(), row.due_at) + minutes * 60_000L
        val newLocalIso = Instant.fromEpochMilliseconds(newDue).toLocalDateTime(tz).toString()
        store.notifications.snoozeReminder(reminderId, newDue, newLocalIso)
        reconciler?.reconcile()
        return Outcome.Success(store.notifications.getReminder(reminderId)!!)
    }

    /** Marks a reminder delivered by the OS notifier so [sweepMissed] never reports it as missed (Issue #30). */
    suspend fun markDelivered(reminderId: String): Outcome<Unit> {
        store.notifications.setReminderState(reminderId, "delivered")
        reconciler?.reconcile()
        return Outcome.Success(Unit)
    }

    suspend fun markDone(reminderId: String): Outcome<Unit> {
        store.notifications.setReminderState(reminderId, "done")
        reconciler?.reconcile()
        return Outcome.Success(Unit)
    }

    /**
     * Promotes overdue scheduled/snoozed reminders past [graceMillis] to `missed` and posts them to the inbox.
     * Delivered or just-fired reminders within the grace window are never marked missed (Issue #30); reminders the
     * reconciler armed with permission are first settled as delivered (#100).
     */
    fun sweepMissed(graceMillis: Long = MISSED_GRACE_MILLIS): Int {
        // Reminders the OS already showed are delivered, not missed (#100).
        reconciler?.settleFired()
        val cutoff = clock.nowMillis() - graceMillis.coerceAtLeast(0L)
        var missed = 0
        for (rem in store.notifications.listScheduled()) {
            if (rem.due_at <= cutoff) {
                store.notifications.setReminderState(rem.id, "missed")
                store.notifications.postInboxItem(
                    spaceId = rem.space_id,
                    kind = "reminder_missed",
                    title = "Missed reminder: ${rem.title}",
                    body = rem.notes,
                    deepLink = "kira://reminders/${rem.id}",
                    dedupeKey = "missed:${rem.id}:${rem.due_at}",
                    priority = "normal",
                )
                missed++
            }
        }
        return missed
    }

    companion object {
        const val MISSED_GRACE_MILLIS: Long = 5L * 60L * 1000L
    }
}

/**
 * Scans `commitment` memory items and offers opt-in nudge cards in the inbox — NEVER schedules OS
 * reminders automatically without user consent (T-R1-NOTIF-02, product spec N-04).
 */
class NudgeService(
    private val store: KiraStore,
    private val memoryService: MemoryReader,
) {
    suspend fun offerCommitmentNudges(spaceId: SpaceId): Int {
        val commitments = memoryService.listActive(spaceId).filter { it.type == MemoryType.COMMITMENT }
        var offered = 0
        for (item in commitments) {
            val inserted = store.notifications.postInboxItem(
                spaceId = spaceId.value,
                kind = "nudge",
                title = "Want a reminder for this commitment?",
                body = item.displayText,
                deepLink = "kira://reminders/new?memoryId=${item.id}",
                dedupeKey = "nudge:mem:${item.id}",
                priority = "low",
            )
            if (inserted) offered++
        }
        return offered
    }
}

data class TodayCard(
    val generatedAt: Long,
    val upcomingReminders: List<Reminder>,
    val calendarEvents: List<CalendarEventDto>,
    val inboxItems: List<Inbox_item>,
    val calendarAvailable: Boolean,
)

/** Builds the Today card combining reminders, read-only device calendar events, and active inbox items (AT-REMIND-04). */
class TodayBuilder(
    private val store: KiraStore,
    private val calendar: CalendarPort,
    private val clock: KiraClock = KiraClock.System,
) {
    /**
     * [reminderRows]: the space's reminders as the caller already read them. A screen that also lists those rows passes
     * the same read, so its list and its upcoming count cannot disagree when a reminder changes between two reads
     * (RemindersFlowTest on PR #149: a reminder shown as done was still counted as upcoming).
     */
    suspend fun build(
        spaceId: SpaceId,
        horizonMillis: Long = 24L * 60 * 60 * 1000,
        reminderRows: List<Reminder>? = null,
    ): TodayCard {
        val now = clock.nowMillis()
        val end = now + horizonMillis
        val reminders = (reminderRows ?: store.notifications.listReminders(spaceId.value))
            .filter { it.state in setOf("scheduled", "snoozed") && it.due_at in now..end }
        val calRes = if (calendar.isSupported) calendar.readEvents(now, end) else Outcome.Failure(KiraError.Policy("unavailable"))
        val events = (calRes as? Outcome.Success)?.value.orEmpty()
        val inbox = store.notifications.listActiveInbox(limit = 20)
        return TodayCard(
            generatedAt = now,
            upcomingReminders = reminders,
            calendarEvents = events,
            inboxItems = inbox,
            calendarAvailable = calRes is Outcome.Success,
        )
    }
}

/** Read-only device calendar tool (T-R1-TOOL-03, product spec N-07, Issue #17). Always marks results tainted. */
class CalendarReadTool(
    private val calendar: CalendarPort,
    private val clock: KiraClock = KiraClock.System,
) : KiraTool {
    override val name = "calendar_read"
    override val description = "Read upcoming events from the user's device calendars (read-only)."
    override val effectClass = EffectClass.EXTERNAL_READ
    override val scope = ToolScope.CALENDAR
    override val inputSchema = buildJsonObject {
        put("type", "object")
        put("properties", buildJsonObject {
            put("days_ahead", buildJsonObject { put("type", "integer"); put("description", "Days ahead to query (default 7, max 30)") })
        })
    }

    override suspend fun invoke(ctx: ToolContext, args: JsonObject): ToolOutcome {
        if (!calendar.isSupported) {
            return ToolOutcome.Error("calendar_unavailable", "Device calendar is not available on this platform")
        }
        val days = (args["days_ahead"]?.jsonPrimitive?.longOrNull ?: 7L).coerceIn(1L, 30L)
        val from = clock.nowMillis()
        val to = from + days * 86_400_000L
        return when (val res = calendar.readEvents(from, to)) {
            is Outcome.Failure -> ToolOutcome.Error("calendar_denied", res.error.detail ?: "Calendar access denied")
            is Outcome.Success -> ToolOutcome.Result(
                data = buildJsonObject {
                    put("count", res.value.size)
                    put("events", buildJsonArray {
                        res.value.forEach { ev ->
                            add(buildJsonObject {
                                put("id", ev.id)
                                put("title", ev.title)
                                put("start_ms", ev.startEpochMillis)
                                put("end_ms", ev.endEpochMillis)
                                ev.location?.let { put("location", it) }
                                put("calendar", ev.calendarName)
                            })
                        }
                    })
                },
                displayText = if (res.value.isEmpty()) "No events in the next $days days."
                else res.value.joinToString("\n") { "- ${it.title} (${it.calendarName})" },
                tainted = true,
                taintSource = TaintSource.CALENDAR,
            )
        }
    }
}

/** Local reminder creation tool wired to [ReminderService] (T-R1-TOOL-01 & T-R1-NOTIF-02, Issue #17). */
class ReminderCreateTool(private val reminders: ReminderService) : KiraTool {
    override val name = "reminder_create"
    override val description = "Create a local reminder at a specific local date/time and IANA timezone."
    override val effectClass = EffectClass.LOCAL_WRITE
    override val scope = ToolScope.BASE
    override val inputSchema = buildJsonObject {
        put("type", "object")
        put("properties", buildJsonObject {
            put("title", buildJsonObject { put("type", "string") })
            put("local_iso", buildJsonObject { put("type", "string"); put("description", "ISO local datetime e.g. 2026-12-01T09:00:00") })
            put("timezone", buildJsonObject { put("type", "string"); put("description", "IANA timezone e.g. Africa/Cairo") })
            put("notes", buildJsonObject { put("type", "string") })
        })
        put("required", JsonArray(listOf(JsonPrimitive("title"), JsonPrimitive("local_iso"), JsonPrimitive("timezone"))))
    }

    override suspend fun invoke(ctx: ToolContext, args: JsonObject): ToolOutcome {
        val title = args["title"]?.jsonPrimitive?.contentOrNull.orEmpty()
        val localIso = args["local_iso"]?.jsonPrimitive?.contentOrNull.orEmpty()
        val tz = args["timezone"]?.jsonPrimitive?.contentOrNull ?: "UTC"
        val notes = args["notes"]?.jsonPrimitive?.contentOrNull.orEmpty()
        if (ctx.isTainted) {
            return ToolOutcome.ProposedEffect(
                request = EffectRequest(ctx.spaceId, ctx.runId, "local.reminder_create", name, "${ctx.spaceId.value}/$title", args),
                displaySummary = "Create reminder \"$title\" at $localIso ($tz)",
            )
        }
        return when (val created = reminders.create(ctx.spaceId, title, localIso, tz, notes)) {
            is Outcome.Failure -> ToolOutcome.Error("reminder_error", created.error.detail ?: "failed to create reminder")
            is Outcome.Success -> ToolOutcome.Result(
                data = buildJsonObject {
                    put("id", created.value.id)
                    put("due_at", created.value.due_at)
                    put("timezone", created.value.timezone)
                },
                displayText = "Reminder \"${created.value.title}\" set for ${created.value.local_iso} (${created.value.timezone})",
            )
        }
    }
}

fun registerNotificationTools(
    registry: ToolRegistrar,
    reminders: ReminderService,
    calendar: CalendarPort,
    clock: KiraClock = KiraClock.System,
) {
    registry.register(ReminderCreateTool(reminders))
    registry.register(CalendarReadTool(calendar, clock))
}

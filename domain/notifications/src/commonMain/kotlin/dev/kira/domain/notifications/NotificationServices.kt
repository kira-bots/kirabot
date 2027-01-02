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
import kotlinx.serialization.json.booleanOrNull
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

/** Platform calendar SPI implemented by `platform/calendar` (read + write for EventKit & CalendarContract). */
interface CalendarPort {
    val isSupported: Boolean
    suspend fun readEvents(fromEpochMillis: Long, toEpochMillis: Long): Outcome<List<CalendarEventDto>>

    suspend fun createEvent(
        title: String,
        startEpochMillis: Long,
        endEpochMillis: Long,
        allDay: Boolean = false,
        location: String? = null,
        notes: String? = null,
        calendarName: String? = null,
    ): Outcome<CalendarEventDto> = Outcome.Failure(KiraError.Policy("Calendar creation is not supported on this platform"))

    suspend fun updateEvent(
        eventId: String,
        title: String? = null,
        startEpochMillis: Long? = null,
        endEpochMillis: Long? = null,
        allDay: Boolean? = null,
        location: String? = null,
        notes: String? = null,
    ): Outcome<CalendarEventDto> = Outcome.Failure(KiraError.Policy("Calendar updates are not supported on this platform"))

    suspend fun deleteEvent(eventId: String): Outcome<Boolean> =
        Outcome.Failure(KiraError.Policy("Calendar deletion is not supported on this platform"))
}

enum class ReminderSoundStyle(val wire: String) {
    RINGTONE("ringtone"),
    STANDARD("standard"),
    ;

    companion object {
        fun fromWire(raw: String?): ReminderSoundStyle =
            entries.firstOrNull { it.wire.equals(raw?.trim(), ignoreCase = true) } ?: RINGTONE
    }
}

enum class NotificationPriority(val wire: String) {
    HIGH("high"),
    MEDIUM("medium"),
    LOW("low"),
    ;

    companion object {
        fun fromWire(raw: String?): NotificationPriority = when (raw?.trim()?.lowercase()) {
            "high" -> HIGH
            "low" -> LOW
            else -> MEDIUM
        }
    }
}

data class ScheduledOsNotification(
    val id: String,
    val category: String,
    val triggerAtMillis: Long,
    val title: String,
    val body: String,
    val deepLink: String,
    val highPriority: Boolean = false,
    val ringtoneSound: Boolean = true,
    val publicVisibility: Boolean = true,
    val priority: NotificationPriority? = null,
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

    /**
     * Returns canonical event IDs (e.g. `daemon:<nodeId>:<seq>`) currently present in the OS notification
     * center / active notification shade so foreground catch-up can suppress duplicate local alerts.
     */
    suspend fun deliveredEventIds(): Set<String> = emptySet()
}

enum class BackgroundJobKind { NOTIFICATION_REFILL, T3_POLL, TRASH_PURGE, ATTACHMENT_GC }

/** Platform background scheduler SPI implemented by `platform/background` (T-R1-NOTIF-03). */
interface BackgroundSchedulerPort {
    /** Binds the live runtime handler invoked whenever the OS triggers a scheduled background job. */
    fun registerRunner(runner: suspend (BackgroundJobKind) -> Unit) = Unit
    suspend fun schedulePeriodic(kind: BackgroundJobKind, intervalMinutes: Long): Outcome<Unit>
    suspend fun cancel(kind: BackgroundJobKind)
}

/**
 * Maps raw technical/parser/HTTP errors into concise, human-friendly EN/AR notification copy
 * so lock-screen alerts never expose stack traces, JSON errors, or internal field names.
 */
object NotificationErrorHumanizer {
    private val ARABIC_REGEX = Regex("""[\u0600-\u06FF\u0750-\u077F\u08A0-\u08FF]""")

    fun containsArabic(text: String): Boolean = ARABIC_REGEX.containsMatchIn(text)

    fun failureTitle(name: String): String {
        val label = name.trim().ifBlank { "Kira Routine" }
        return if (containsArabic(label)) "$label — تعذر التشغيل" else "$label — Needs attention"
    }

    fun failureBody(contextTitle: String, rawError: String?): String {
        val ar = containsArabic(contextTitle)
        val lower = rawError.orEmpty().lowercase()
        return when {
            "invalid routine steps" in lower ||
                "unsupported routine step" in lower ||
                "invalid cron" in lower ||
                "invalid timezone" in lower ||
                "serde" in lower ||
                "json" in lower ||
                "missing required" in lower ->
                if (ar) {
                    "تحتاج إعدادات هذه الأتمتة إلى مراجعة. افتح كيرا لعرض التفاصيل."
                } else {
                    "This routine's configuration needs attention. Open Kira to view details."
                }

            "401" in lower || "403" in lower || "unauthorized" in lower || "forbidden" in lower ||
                "revoked" in lower || "expired" in lower || "authentication" in lower || "denied" in lower ->
                if (ar) {
                    "انتهت صلاحية الإذن أو تحتاج إعادة موافقة. افتح كيرا للمراجعة."
                } else {
                    "Authorization expired or needs re-approval. Open Kira to review."
                }

            "timed out" in lower || "timeout" in lower || "connection" in lower || "network" in lower ||
                "unreachable" in lower || "502" in lower || "503" in lower || "504" in lower || "429" in lower ->
                if (ar) {
                    "مشكلة اتصال مؤقتة. سيعيد كيرا المحاولة تلقائياً."
                } else {
                    "Temporary connection issue. Kira will retry on the next run."
                }

            else ->
                if (ar) {
                    "تعذر إكمال التشغيل هذه المرة. افتح كيرا لعرض التفاصيل."
                } else {
                    "Couldn't complete this run. Open Kira to view details."
                }
        }
    }
}

/** Quiet hours, reminder sound style, and lock-screen redaction policy (T-R1-NOTIF-01, AT-NOTIFY-02). */
data class QuietHoursPolicy(
    val enabled: Boolean = false,
    val startHour: Int = 22,
    val endHour: Int = 7,
    val redactOnLockScreen: Boolean = false,
    val reminderSoundStyle: ReminderSoundStyle = ReminderSoundStyle.RINGTONE,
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
                "reminder", REMINDER_CATEGORY -> "Kira reminder"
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
            store.settings.put(KEY_REDACT_LOCK, if (redactOnLockScreen) "1" else "0")
            store.settings.put(KEY_REMINDER_SOUND, reminderSoundStyle.wire)
        }
    }

    companion object {
        const val KEY_QUIET_ENABLED = "notif.quiet.enabled"
        const val KEY_QUIET_START = "notif.quiet.start_hour"
        const val KEY_QUIET_END = "notif.quiet.end_hour"
        const val KEY_REDACT_LOCK = "notif.redact_lock_screen"
        const val KEY_REMINDER_SOUND = "notif.reminder_sound"
        const val REMINDER_CATEGORY = "KIRA_REMINDER"
        const val RINGTONE_IOS_SOUND = "kira_chime.caf"

        fun parseBoolFlag(raw: String?, default: Boolean): Boolean = when (raw?.trim()?.lowercase()) {
            "1", "true" -> true
            "0", "false" -> false
            else -> default
        }

        /**
         * Parses human snooze durations typed from lock-screen Custom Snooze (EN + AR),
         * e.g. `"30"`, `"45m"`, `"2h"`, `"1h 30m"`, `"٣٠"`, `"ساعة"`, returning minutes clamped to `1..10080`.
         */
        fun parseSnoozeMinutes(raw: String): Long? {
            val ascii = buildString(raw.length) {
                for (ch in raw.trim()) {
                    when (ch) {
                        in '٠'..'٩' -> append(('0'.code + (ch.code - '٠'.code)).toChar())
                        in '۰'..'۹' -> append(('0'.code + (ch.code - '۰'.code)).toChar())
                        else -> append(ch)
                    }
                }
            }.lowercase()
            if (ascii.isEmpty()) return null
            if (ascii == "ساعة" || ascii == "ساعه" || ascii == "1h" || ascii == "hour") return 60L
            if (ascii == "ساعتين" || ascii == "ساعتان") return 120L
            if (ascii == "نصف ساعة" || ascii == "نص ساعة" || ascii == "نص ساعه") return 30L
            var total = 0.0
            var matched = false
            val unitRegex = Regex("""(\d+(?:\.\d+)?)\s*(d|day|days|يوم|أيام|ايام|h|hr|hrs|hour|hours|س|ساعة|ساعه|ساعات|m|min|mins|minute|minutes|د|دقيقة|دقيقه|دقائق|دقايق)""")
            for (m in unitRegex.findAll(ascii)) {
                val n = m.groupValues[1].toDoubleOrNull() ?: continue
                val unit = m.groupValues[2]
                total += when {
                    unit.startsWith("d") || unit.startsWith("يوم") || unit.startsWith("أيام") || unit.startsWith("ايام") -> n * 1440.0
                    unit.startsWith("h") || unit.startsWith("س") -> n * 60.0
                    else -> n
                }
                matched = true
            }
            if (!matched) {
                val bare = Regex("""\d+(?:\.\d+)?""").find(ascii)?.value?.toDoubleOrNull() ?: return null
                total = bare
            }
            val rounded = kotlin.math.round(total).toLong()
            if (rounded <= 0L) return null
            return rounded.coerceIn(1L, 10_080L)
        }

        fun loadFrom(store: KiraStore): QuietHoursPolicy = QuietHoursPolicy(
            enabled = parseBoolFlag(store.settings.get(KEY_QUIET_ENABLED), default = false),
            startHour = (store.settings.get(KEY_QUIET_START)?.toIntOrNull() ?: 22).coerceIn(0, 23),
            endHour = (store.settings.get(KEY_QUIET_END)?.toIntOrNull() ?: 7).coerceIn(0, 23),
            redactOnLockScreen = parseBoolFlag(store.settings.get(KEY_REDACT_LOCK), default = false),
            reminderSoundStyle = ReminderSoundStyle.fromWire(store.settings.get(KEY_REMINDER_SOUND)),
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
            val fullBody = rem.notes.trim().ifBlank { "Scheduled reminder" }
            ScheduledOsNotification(
                id = "reminder:${rem.id}",
                category = QuietHoursPolicy.REMINDER_CATEGORY,
                triggerAtMillis = dueAt,
                title = effectivePolicy.publicTitle("reminder", rem.title),
                body = if (effectivePolicy.redactOnLockScreen) "Open Kira to view details" else fullBody,
                deepLink = "kira://reminders/${rem.id}",
                highPriority = !quiet,
                ringtoneSound = effectivePolicy.reminderSoundStyle == ReminderSoundStyle.RINGTONE,
                publicVisibility = !effectivePolicy.redactOnLockScreen,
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
        val existing = store.notifications.getReminder(reminderId)
        if (existing != null && store.settings.get(AUTO_DELETE_COMPLETED_SETTING) == "1") {
            store.notifications.deleteReminder(existing.space_id, reminderId)
        } else {
            store.notifications.setReminderState(reminderId, "done")
        }
        reconciler?.reconcile()
        return Outcome.Success(Unit)
    }

    fun listInSpace(spaceId: SpaceId): List<Reminder> = store.notifications.listReminders(spaceId.value)

    suspend fun update(
        spaceId: SpaceId,
        reminderId: String,
        title: String? = null,
        localIso: String? = null,
        timezoneId: String? = null,
        notes: String? = null,
        state: String? = null,
    ): Outcome<Reminder?> {
        val existing = store.notifications.getReminder(reminderId)
            ?: return Outcome.Failure(KiraError.InvalidRequest("reminder $reminderId not found"))
        if (existing.space_id != spaceId.value) {
            return Outcome.Failure(KiraError.Policy("reminder $reminderId does not belong to this space"))
        }
        val cleanState = state?.trim()?.lowercase()?.takeIf { it.isNotEmpty() }
        if (cleanState == "done") {
            markDone(reminderId)
            return Outcome.Success(store.notifications.getReminder(reminderId))
        }
        val nextTitle = title?.trim()?.takeIf { it.isNotEmpty() } ?: existing.title
        val nextNotes = notes ?: existing.notes
        val nextTzId = timezoneId?.trim()?.takeIf { it.isNotEmpty() } ?: existing.timezone
        val nextLocalIso = localIso?.trim()?.takeIf { it.isNotEmpty() } ?: existing.local_iso
        val nextDueAt = if (localIso != null || timezoneId != null) {
            val tz = runCatching { TimeZone.of(nextTzId) }.getOrElse {
                return Outcome.Failure(KiraError.InvalidRequest("invalid timezone: $nextTzId"))
            }
            val ldt = runCatching { LocalDateTime.parse(nextLocalIso) }.getOrElse {
                return Outcome.Failure(KiraError.InvalidRequest("invalid local ISO datetime: $nextLocalIso"))
            }
            ldt.toInstant(tz).toEpochMilliseconds()
        } else {
            existing.due_at
        }
        val updated = store.notifications.updateReminder(spaceId.value, reminderId, nextTitle, nextNotes, nextDueAt, nextTzId, nextLocalIso)
            ?: return Outcome.Failure(KiraError.InvalidRequest("reminder $reminderId not found"))
        if (cleanState != null && cleanState in setOf("scheduled", "snoozed", "cancelled")) {
            store.notifications.setReminderState(reminderId, cleanState)
        }
        reconciler?.reconcile()
        return Outcome.Success(store.notifications.getReminder(reminderId) ?: updated)
    }

    suspend fun delete(spaceId: SpaceId, reminderId: String): Outcome<Boolean> {
        val existing = store.notifications.getReminder(reminderId) ?: return Outcome.Success(false)
        if (existing.space_id != spaceId.value) {
            return Outcome.Failure(KiraError.Policy("reminder $reminderId does not belong to this space"))
        }
        val deleted = store.notifications.deleteReminder(spaceId.value, reminderId)
        if (deleted) reconciler?.reconcile()
        return Outcome.Success(deleted)
    }

    fun listTrashed(spaceId: SpaceId): List<Reminder> =
        store.notifications.listTrashedReminders(spaceId.value)

    suspend fun restore(spaceId: SpaceId, reminderId: String): Outcome<Reminder?> {
        val existing = store.notifications.getReminderIncludingTrashed(reminderId) ?: return Outcome.Success(null)
        if (existing.space_id != spaceId.value) {
            return Outcome.Failure(KiraError.Policy("reminder $reminderId does not belong to this space"))
        }
        val restored = store.notifications.restoreReminder(spaceId.value, reminderId) ?: return Outcome.Success(null)
        if (restored.state in setOf("done", "cancelled") && restored.due_at > clock.nowMillis()) {
            store.notifications.setReminderState(reminderId, "scheduled")
        }
        reconciler?.reconcile()
        return Outcome.Success(store.notifications.getReminder(reminderId) ?: restored)
    }

    suspend fun deletePermanently(spaceId: SpaceId, reminderId: String): Outcome<Boolean> {
        val existing = store.notifications.getReminderIncludingTrashed(reminderId) ?: return Outcome.Success(false)
        if (existing.space_id != spaceId.value) {
            return Outcome.Failure(KiraError.Policy("reminder $reminderId does not belong to this space"))
        }
        val deleted = store.notifications.hardDeleteReminder(spaceId.value, reminderId)
        if (deleted) reconciler?.reconcile()
        return Outcome.Success(deleted)
    }

    fun purgeExpiredTrash(cutoffMillis: Long): Int =
        store.notifications.purgeExpiredTrash(cutoffMillis)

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
        const val AUTO_DELETE_COMPLETED_SETTING: String = "app.auto_delete_completed"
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
        includeCalendar: Boolean = true,
    ): TodayCard {
        val now = clock.nowMillis()
        val end = now + horizonMillis
        val reminders = (reminderRows ?: store.notifications.listReminders(spaceId.value))
            .filter { it.state in setOf("scheduled", "snoozed") && it.due_at in now..end }
        val calRes = if (includeCalendar && calendar.isSupported) {
            calendar.readEvents(now, end)
        } else {
            Outcome.Failure(KiraError.Policy("unavailable"))
        }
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

/** Device calendar creation tool (`calendar_create`, Part B #4). */
class CalendarCreateTool(
    private val calendar: CalendarPort,
) : KiraTool {
    override val name = "calendar_create"
    override val description = "Create a new event on the user's device calendar (iOS EventKit / Android CalendarContract)."
    override val effectClass = EffectClass.LOCAL_WRITE
    override val scope = ToolScope.CALENDAR
    override val inputSchema = buildJsonObject {
        put("type", "object")
        put("properties", buildJsonObject {
            put("title", buildJsonObject { put("type", "string"); put("description", "Event title") })
            put("start_ms", buildJsonObject { put("type", "integer"); put("description", "Start time in Unix epoch milliseconds") })
            put("end_ms", buildJsonObject { put("type", "integer"); put("description", "End time in Unix epoch milliseconds (defaults to start_ms + 1 hour)") })
            put("all_day", buildJsonObject { put("type", "boolean"); put("description", "Whether the event is all-day") })
            put("location", buildJsonObject { put("type", "string"); put("description", "Optional event location") })
            put("notes", buildJsonObject { put("type", "string"); put("description", "Optional event description/notes") })
            put("calendar_name", buildJsonObject { put("type", "string"); put("description", "Optional target calendar display name") })
        })
        put("required", buildJsonArray { add(JsonPrimitive("title")); add(JsonPrimitive("start_ms")) })
    }

    override suspend fun invoke(ctx: ToolContext, args: JsonObject): ToolOutcome {
        if (!calendar.isSupported) return ToolOutcome.Error("calendar_unavailable", "Device calendar is not available on this platform")
        val title = args["title"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
        val startMs = args["start_ms"]?.jsonPrimitive?.longOrNull ?: args["startMs"]?.jsonPrimitive?.longOrNull
        if (title.isEmpty() || startMs == null) return ToolOutcome.Error("invalid_args", "title and start_ms are required")
        if (ctx.isTainted) {
            return ToolOutcome.ProposedEffect(
                request = EffectRequest(
                    spaceId = ctx.spaceId,
                    runId = ctx.runId,
                    kind = "local.calendar_create",
                    tool = name,
                    target = "${ctx.spaceId.value}/$title",
                    args = args,
                    trustedTarget = false,
                    autoApproveTrusted = false,
                ),
                displaySummary = "Create calendar event \"$title\"",
            )
        }
        val endMs = args["end_ms"]?.jsonPrimitive?.longOrNull ?: args["endMs"]?.jsonPrimitive?.longOrNull ?: (startMs + 3_600_000L)
        val allDay = args["all_day"]?.jsonPrimitive?.booleanOrNull ?: args["allDay"]?.jsonPrimitive?.booleanOrNull ?: false
        val location = args["location"]?.jsonPrimitive?.contentOrNull?.trim()?.takeIf { it.isNotEmpty() }
        val notes = (args["notes"] ?: args["description"])?.jsonPrimitive?.contentOrNull?.trim()?.takeIf { it.isNotEmpty() }
        val calName = (args["calendar_name"] ?: args["calendarName"])?.jsonPrimitive?.contentOrNull?.trim()?.takeIf { it.isNotEmpty() }
        return when (val res = calendar.createEvent(title, startMs, endMs, allDay, location, notes, calName)) {
            is Outcome.Failure -> ToolOutcome.Error("calendar_write_failed", res.error.detail ?: "Failed to create calendar event")
            is Outcome.Success -> ToolOutcome.Result(
                data = buildJsonObject {
                    put("ok", true)
                    put("id", res.value.id)
                    put("title", res.value.title)
                    put("start_ms", res.value.startEpochMillis)
                    put("end_ms", res.value.endEpochMillis)
                    put("calendar", res.value.calendarName)
                },
                displayText = "Created calendar event \"${res.value.title}\" (${res.value.id}).",
            )
        }
    }
}

/** Device calendar update tool (`calendar_update`, Part B #4). */
class CalendarUpdateTool(
    private val calendar: CalendarPort,
) : KiraTool {
    override val name = "calendar_update"
    override val description = "Update an existing event on the user's device calendar by event_id."
    override val effectClass = EffectClass.LOCAL_WRITE
    override val scope = ToolScope.CALENDAR
    override val inputSchema = buildJsonObject {
        put("type", "object")
        put("properties", buildJsonObject {
            put("event_id", buildJsonObject { put("type", "string"); put("description", "Calendar event ID returned by calendar_read or calendar_create") })
            put("title", buildJsonObject { put("type", "string"); put("description", "Updated event title") })
            put("start_ms", buildJsonObject { put("type", "integer"); put("description", "Updated start epoch millis") })
            put("end_ms", buildJsonObject { put("type", "integer"); put("description", "Updated end epoch millis") })
            put("all_day", buildJsonObject { put("type", "boolean"); put("description", "Updated all-day flag") })
            put("location", buildJsonObject { put("type", "string"); put("description", "Updated location") })
            put("notes", buildJsonObject { put("type", "string"); put("description", "Updated notes/description") })
        })
        put("required", buildJsonArray { add(JsonPrimitive("event_id")) })
    }

    override suspend fun invoke(ctx: ToolContext, args: JsonObject): ToolOutcome {
        if (!calendar.isSupported) return ToolOutcome.Error("calendar_unavailable", "Device calendar is not available on this platform")
        val eventId = (args["event_id"] ?: args["eventId"] ?: args["id"])?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
        if (eventId.isEmpty()) return ToolOutcome.Error("invalid_args", "event_id is required")
        if (ctx.isTainted) {
            return ToolOutcome.ProposedEffect(
                request = EffectRequest(
                    spaceId = ctx.spaceId,
                    runId = ctx.runId,
                    kind = "local.calendar_update",
                    tool = name,
                    target = "${ctx.spaceId.value}/$eventId",
                    args = args,
                    trustedTarget = false,
                    autoApproveTrusted = false,
                ),
                displaySummary = "Update calendar event $eventId",
            )
        }
        return when (
            val res = calendar.updateEvent(
                eventId = eventId,
                title = args["title"]?.jsonPrimitive?.contentOrNull,
                startEpochMillis = args["start_ms"]?.jsonPrimitive?.longOrNull ?: args["startMs"]?.jsonPrimitive?.longOrNull,
                endEpochMillis = args["end_ms"]?.jsonPrimitive?.longOrNull ?: args["endMs"]?.jsonPrimitive?.longOrNull,
                allDay = args["all_day"]?.jsonPrimitive?.booleanOrNull ?: args["allDay"]?.jsonPrimitive?.booleanOrNull,
                location = args["location"]?.jsonPrimitive?.contentOrNull,
                notes = (args["notes"] ?: args["description"])?.jsonPrimitive?.contentOrNull,
            )
        ) {
            is Outcome.Failure -> ToolOutcome.Error("calendar_update_failed", res.error.detail ?: "Failed to update calendar event")
            is Outcome.Success -> ToolOutcome.Result(
                data = buildJsonObject {
                    put("ok", true)
                    put("id", res.value.id)
                    put("title", res.value.title)
                    put("start_ms", res.value.startEpochMillis)
                    put("end_ms", res.value.endEpochMillis)
                },
                displayText = "Updated calendar event \"${res.value.title}\" (${res.value.id}).",
            )
        }
    }
}

/** Device calendar deletion tool (`calendar_delete`, Part B #4). */
class CalendarDeleteTool(
    private val calendar: CalendarPort,
) : KiraTool {
    override val name = "calendar_delete"
    override val description = "Delete an event from the user's device calendar by event_id."
    override val effectClass = EffectClass.LOCAL_WRITE
    override val scope = ToolScope.CALENDAR
    override val inputSchema = buildJsonObject {
        put("type", "object")
        put("properties", buildJsonObject {
            put("event_id", buildJsonObject { put("type", "string"); put("description", "Calendar event ID to delete") })
        })
        put("required", buildJsonArray { add(JsonPrimitive("event_id")) })
    }

    override suspend fun invoke(ctx: ToolContext, args: JsonObject): ToolOutcome {
        if (!calendar.isSupported) return ToolOutcome.Error("calendar_unavailable", "Device calendar is not available on this platform")
        val eventId = (args["event_id"] ?: args["eventId"] ?: args["id"])?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
        if (eventId.isEmpty()) return ToolOutcome.Error("invalid_args", "event_id is required")
        if (ctx.isTainted) {
            return ToolOutcome.ProposedEffect(
                request = EffectRequest(
                    spaceId = ctx.spaceId,
                    runId = ctx.runId,
                    kind = "local.calendar_delete",
                    tool = name,
                    target = "${ctx.spaceId.value}/$eventId",
                    args = args,
                    trustedTarget = false,
                    autoApproveTrusted = false,
                ),
                displaySummary = "Delete calendar event $eventId",
            )
        }
        return when (val res = calendar.deleteEvent(eventId)) {
            is Outcome.Failure -> ToolOutcome.Error("calendar_delete_failed", res.error.detail ?: "Failed to delete calendar event")
            is Outcome.Success -> ToolOutcome.Result(
                data = buildJsonObject { put("ok", true); put("deleted", res.value); put("event_id", eventId) },
                displayText = if (res.value) "Deleted calendar event $eventId." else "Calendar event $eventId was not found.",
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

/** Lists reminders in the current Space so the model can inspect IDs before updating or deleting. */
class ReminderListTool(private val reminders: ReminderService) : KiraTool {
    override val name = "reminder_list"
    override val description = "List reminders in the current space with their IDs, due times, and states."
    override val effectClass = EffectClass.READ
    override val scope = ToolScope.BASE
    override val inputSchema = buildJsonObject {
        put("type", "object")
        put("properties", buildJsonObject {
            put("include_completed", buildJsonObject { put("type", "boolean"); put("description", "Include done/cancelled reminders (default false)") })
        })
    }

    override suspend fun invoke(ctx: ToolContext, args: JsonObject): ToolOutcome {
        val includeCompleted = args["include_completed"]?.jsonPrimitive?.contentOrNull?.toBooleanStrictOrNull() == true
        val rows = reminders.listInSpace(ctx.spaceId).filter {
            includeCompleted || it.state !in setOf("done", "cancelled")
        }
        return ToolOutcome.Result(
            data = buildJsonObject {
                put("count", rows.size)
                put("reminders", buildJsonArray {
                    rows.forEach { r ->
                        add(buildJsonObject {
                            put("id", r.id)
                            put("title", r.title)
                            put("local_iso", r.local_iso)
                            put("timezone", r.timezone)
                            put("state", r.state)
                            if (r.notes.isNotBlank()) put("notes", r.notes)
                        })
                    }
                })
            },
            displayText = if (rows.isEmpty()) "No reminders in this space."
            else rows.joinToString("\n") { "- [${it.id}] ${it.title} (${it.local_iso} ${it.timezone}, ${it.state})" },
        )
    }
}

/** Updates a reminder's title, schedule, notes, or state (`done`/`cancelled`/`scheduled`). */
class ReminderUpdateTool(private val reminders: ReminderService) : KiraTool {
    override val name = "reminder_update"
    override val description = "Update an existing reminder in the current space (title, time, notes, or mark state='done')."
    override val effectClass = EffectClass.LOCAL_WRITE
    override val scope = ToolScope.BASE
    override val inputSchema = buildJsonObject {
        put("type", "object")
        put("properties", buildJsonObject {
            put("id", buildJsonObject { put("type", "string"); put("description", "Reminder ID from reminder_list or reminder_create") })
            put("title", buildJsonObject { put("type", "string") })
            put("local_iso", buildJsonObject { put("type", "string"); put("description", "New ISO local datetime e.g. 2026-12-20T10:00:00") })
            put("timezone", buildJsonObject { put("type", "string") })
            put("notes", buildJsonObject { put("type", "string") })
            put("state", buildJsonObject { put("type", "string"); put("description", "scheduled | done | cancelled") })
        })
        put("required", JsonArray(listOf(JsonPrimitive("id"))))
    }

    override suspend fun invoke(ctx: ToolContext, args: JsonObject): ToolOutcome {
        val id = args["id"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
        if (id.isEmpty()) return ToolOutcome.Error("invalid_args", "id is required")
        if (ctx.isTainted) {
            return ToolOutcome.ProposedEffect(
                request = EffectRequest(ctx.spaceId, ctx.runId, "local.reminder_update", name, "${ctx.spaceId.value}/$id", args),
                displaySummary = "Update reminder $id",
            )
        }
        return when (
            val res = reminders.update(
                spaceId = ctx.spaceId,
                reminderId = id,
                title = args["title"]?.jsonPrimitive?.contentOrNull,
                localIso = args["local_iso"]?.jsonPrimitive?.contentOrNull,
                timezoneId = args["timezone"]?.jsonPrimitive?.contentOrNull,
                notes = args["notes"]?.jsonPrimitive?.contentOrNull,
                state = args["state"]?.jsonPrimitive?.contentOrNull,
            )
        ) {
            is Outcome.Failure -> ToolOutcome.Error("reminder_error", res.error.detail ?: "failed to update reminder")
            is Outcome.Success -> {
                val updated = res.value
                if (updated == null) {
                    ToolOutcome.Result(
                        data = buildJsonObject { put("id", id); put("status", "auto_deleted") },
                        displayText = "Reminder $id marked done and auto-deleted.",
                    )
                } else {
                    ToolOutcome.Result(
                        data = buildJsonObject {
                            put("id", updated.id)
                            put("title", updated.title)
                            put("local_iso", updated.local_iso)
                            put("state", updated.state)
                        },
                        displayText = "Updated reminder \"${updated.title}\" (${updated.local_iso}, ${updated.state})",
                    )
                }
            }
        }
    }
}

/** Deletes a local reminder by ID (or unique title match in the current space). */
class ReminderDeleteTool(private val reminders: ReminderService) : KiraTool {
    override val name = "reminder_delete"
    override val description = "Delete a local reminder in the current space by ID or exact title."
    override val effectClass = EffectClass.LOCAL_WRITE
    override val scope = ToolScope.BASE
    override val inputSchema = buildJsonObject {
        put("type", "object")
        put("properties", buildJsonObject {
            put("id", buildJsonObject { put("type", "string"); put("description", "Reminder ID") })
            put("title", buildJsonObject { put("type", "string"); put("description", "Reminder title (used if id is omitted)") })
        })
    }

    override suspend fun invoke(ctx: ToolContext, args: JsonObject): ToolOutcome {
        val rawId = args["id"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
        val titleQuery = args["title"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
        val targetId = if (rawId.isNotEmpty()) {
            rawId
        } else if (titleQuery.isNotEmpty()) {
            val all = reminders.listInSpace(ctx.spaceId)
            val exact = all.filter { it.title.equals(titleQuery, ignoreCase = true) }
            val matches = exact.ifEmpty { all.filter { it.title.contains(titleQuery, ignoreCase = true) } }
            when {
                matches.isEmpty() -> return ToolOutcome.Error("not_found", "No reminder matching \"$titleQuery\" in this space.")
                matches.size == 1 -> matches.single().id
                else -> return ToolOutcome.Result(
                    data = buildJsonObject {
                        put("status", "ambiguous")
                        put("candidates", buildJsonArray {
                            matches.forEach { r ->
                                add(buildJsonObject { put("id", r.id); put("title", r.title); put("local_iso", r.local_iso) })
                            }
                        })
                    },
                    displayText = "Multiple reminders match \"$titleQuery\". Call reminder_delete with a specific id:\n" +
                        matches.joinToString("\n") { "- [${it.id}] ${it.title} (${it.local_iso})" },
                )
            }
        } else {
            return ToolOutcome.Error("invalid_args", "Either id or title is required")
        }
        if (ctx.isTainted) {
            return ToolOutcome.ProposedEffect(
                request = EffectRequest(ctx.spaceId, ctx.runId, "local.reminder_delete", name, "${ctx.spaceId.value}/$targetId", buildJsonObject { put("id", targetId) }),
                displaySummary = "Delete reminder $targetId",
            )
        }
        return when (val res = reminders.delete(ctx.spaceId, targetId)) {
            is Outcome.Failure -> ToolOutcome.Error("reminder_error", res.error.detail ?: "failed to delete reminder")
            is Outcome.Success -> if (res.value) {
                ToolOutcome.Result(
                    data = buildJsonObject { put("id", targetId); put("deleted", true) },
                    displayText = "Deleted reminder $targetId.",
                )
            } else {
                ToolOutcome.Error("not_found", "Reminder $targetId not found in this space.")
            }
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
    registry.register(ReminderListTool(reminders))
    registry.register(ReminderUpdateTool(reminders))
    registry.register(ReminderDeleteTool(reminders))
    registry.register(CalendarReadTool(calendar, clock))
    registry.register(CalendarCreateTool(calendar))
    registry.register(CalendarUpdateTool(calendar))
    registry.register(CalendarDeleteTool(calendar))
}

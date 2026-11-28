package dev.kira.platform.calendar

import dev.kira.core.model.KiraError
import dev.kira.core.model.Outcome
import dev.kira.domain.notifications.CalendarEventDto
import dev.kira.domain.notifications.CalendarPort
import platform.EventKit.EKAuthorizationStatusAuthorized
import platform.EventKit.EKAuthorizationStatusFullAccess
import platform.EventKit.EKEntityType
import platform.EventKit.EKEvent
import platform.EventKit.EKEventStore
import platform.Foundation.NSDate
import platform.Foundation.dateWithTimeIntervalSince1970
import platform.Foundation.timeIntervalSince1970

/** Real read-only iOS calendar adapter backed by EventKit [EKEventStore] (T-R1-TOOL-03, Issue #10). */
class IosCalendarPort : CalendarPort {
    override val isSupported: Boolean = true

    override suspend fun readEvents(fromEpochMillis: Long, toEpochMillis: Long): Outcome<List<CalendarEventDto>> {
        val status = EKEventStore.authorizationStatusForEntityType(EKEntityType.EKEntityTypeEvent)
        if (status != EKAuthorizationStatusFullAccess && status != EKAuthorizationStatusAuthorized) {
            return Outcome.Failure(KiraError.Policy("EventKit calendar permission not granted"))
        }
        return try {
            val store = EKEventStore()
            val start = NSDate.dateWithTimeIntervalSince1970(fromEpochMillis / 1000.0)
            val end = NSDate.dateWithTimeIntervalSince1970(toEpochMillis / 1000.0)
            val predicate = store.predicateForEventsWithStartDate(start, endDate = end, calendars = null)
            val raw = store.eventsMatchingPredicate(predicate)
            val mapped = raw.mapNotNull { obj ->
                val ev = obj as? EKEvent ?: return@mapNotNull null
                val startMs = ((ev.startDate?.timeIntervalSince1970 ?: 0.0) * 1000.0).toLong()
                val endMs = ((ev.endDate?.timeIntervalSince1970 ?: 0.0) * 1000.0).toLong()
                CalendarEventDto(
                    id = ev.eventIdentifier ?: "${ev.title}:$startMs",
                    title = ev.title?.takeIf { it.isNotBlank() } ?: "(Untitled event)",
                    startEpochMillis = startMs,
                    endEpochMillis = endMs,
                    location = ev.location?.takeIf { it.isNotBlank() },
                    calendarName = ev.calendar?.title ?: "Default",
                    allDay = ev.allDay,
                )
            }.sortedBy { it.startEpochMillis }
            Outcome.Success(mapped)
        } catch (e: Exception) {
            Outcome.Failure(KiraError.Storage("EventKit query failed: ${e::class.simpleName}"))
        }
    }
}

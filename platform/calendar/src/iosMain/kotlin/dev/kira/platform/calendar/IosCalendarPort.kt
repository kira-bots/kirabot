package dev.kira.platform.calendar

import dev.kira.core.model.KiraError
import dev.kira.core.model.Outcome
import dev.kira.domain.notifications.CalendarEventDto
import dev.kira.domain.notifications.CalendarPort
import kotlinx.cinterop.ExperimentalForeignApi
import platform.EventKit.EKAuthorizationStatusAuthorized
import platform.EventKit.EKAuthorizationStatusFullAccess
import platform.EventKit.EKAuthorizationStatusWriteOnly
import platform.EventKit.EKCalendar
import platform.EventKit.EKEntityType
import platform.EventKit.EKEvent
import platform.EventKit.EKEventStore
import platform.EventKit.EKSpan
import platform.Foundation.NSDate
import platform.Foundation.dateWithTimeIntervalSince1970
import platform.Foundation.timeIntervalSince1970

/** Real read/write iOS calendar adapter backed by EventKit [EKEventStore]. */
@OptIn(ExperimentalForeignApi::class)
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

    override suspend fun createEvent(
        title: String,
        startEpochMillis: Long,
        endEpochMillis: Long,
        allDay: Boolean,
        location: String?,
        notes: String?,
        calendarName: String?,
    ): Outcome<CalendarEventDto> {
        val status = EKEventStore.authorizationStatusForEntityType(EKEntityType.EKEntityTypeEvent)
        if (status != EKAuthorizationStatusFullAccess &&
            status != EKAuthorizationStatusAuthorized &&
            status != EKAuthorizationStatusWriteOnly
        ) {
            return Outcome.Failure(KiraError.Policy("EventKit calendar write permission not granted"))
        }
        return try {
            val store = EKEventStore()
            val event = EKEvent.eventWithEventStore(store)
            event.title = title
            event.startDate = NSDate.dateWithTimeIntervalSince1970(startEpochMillis / 1000.0)
            event.endDate = NSDate.dateWithTimeIntervalSince1970(endEpochMillis / 1000.0)
            event.allDay = allDay
            if (!location.isNullOrBlank()) event.location = location
            if (!notes.isNullOrBlank()) event.notes = notes
            val targetCal = if (!calendarName.isNullOrBlank()) {
                store.calendarsForEntityType(EKEntityType.EKEntityTypeEvent)
                    .mapNotNull { it as? EKCalendar }
                    .firstOrNull { it.allowsContentModifications && it.title.equals(calendarName, ignoreCase = true) }
                    ?: store.defaultCalendarForNewEvents
            } else {
                store.defaultCalendarForNewEvents
            }
            if (targetCal == null) {
                return Outcome.Failure(KiraError.Storage("No writable default EventKit calendar available"))
            }
            event.calendar = targetCal
            val saved = store.saveEvent(event, span = EKSpan.EKSpanThisEvent, commit = true, error = null)
            if (!saved) {
                return Outcome.Failure(KiraError.Storage("EventKit saveEvent failed"))
            }
            Outcome.Success(
                CalendarEventDto(
                    id = event.eventIdentifier ?: "ek_${startEpochMillis}",
                    title = title,
                    startEpochMillis = startEpochMillis,
                    endEpochMillis = endEpochMillis,
                    location = location,
                    calendarName = targetCal.title,
                    allDay = allDay,
                ),
            )
        } catch (e: Exception) {
            Outcome.Failure(KiraError.Storage("EventKit createEvent failed: ${e::class.simpleName}"))
        }
    }

    override suspend fun updateEvent(
        eventId: String,
        title: String?,
        startEpochMillis: Long?,
        endEpochMillis: Long?,
        allDay: Boolean?,
        location: String?,
        notes: String?,
    ): Outcome<CalendarEventDto> {
        val status = EKEventStore.authorizationStatusForEntityType(EKEntityType.EKEntityTypeEvent)
        if (status != EKAuthorizationStatusFullAccess && status != EKAuthorizationStatusAuthorized) {
            return Outcome.Failure(KiraError.Policy("EventKit calendar write permission not granted"))
        }
        return try {
            val store = EKEventStore()
            val event = store.eventWithIdentifier(eventId)
                ?: return Outcome.Failure(KiraError.InvalidRequest("Calendar event '$eventId' not found"))
            if (title != null) event.title = title
            if (startEpochMillis != null) event.startDate = NSDate.dateWithTimeIntervalSince1970(startEpochMillis / 1000.0)
            if (endEpochMillis != null) event.endDate = NSDate.dateWithTimeIntervalSince1970(endEpochMillis / 1000.0)
            if (allDay != null) event.allDay = allDay
            if (location != null) event.location = location
            if (notes != null) event.notes = notes
            val saved = store.saveEvent(event, span = EKSpan.EKSpanThisEvent, commit = true, error = null)
            if (!saved) {
                return Outcome.Failure(KiraError.Storage("EventKit updateEvent save failed"))
            }
            val startMs = ((event.startDate?.timeIntervalSince1970 ?: 0.0) * 1000.0).toLong()
            val endMs = ((event.endDate?.timeIntervalSince1970 ?: 0.0) * 1000.0).toLong()
            Outcome.Success(
                CalendarEventDto(
                    id = event.eventIdentifier ?: eventId,
                    title = event.title.orEmpty(),
                    startEpochMillis = startMs,
                    endEpochMillis = endMs,
                    location = event.location?.takeIf { it.isNotBlank() },
                    calendarName = event.calendar?.title ?: "Default",
                    allDay = event.allDay,
                ),
            )
        } catch (e: Exception) {
            Outcome.Failure(KiraError.Storage("EventKit updateEvent failed: ${e::class.simpleName}"))
        }
    }

    override suspend fun deleteEvent(eventId: String): Outcome<Boolean> {
        val status = EKEventStore.authorizationStatusForEntityType(EKEntityType.EKEntityTypeEvent)
        if (status != EKAuthorizationStatusFullAccess && status != EKAuthorizationStatusAuthorized) {
            return Outcome.Failure(KiraError.Policy("EventKit calendar write permission not granted"))
        }
        return try {
            val store = EKEventStore()
            val event = store.eventWithIdentifier(eventId) ?: return Outcome.Success(false)
            val removed = store.removeEvent(event, span = EKSpan.EKSpanThisEvent, commit = true, error = null)
            Outcome.Success(removed)
        } catch (e: Exception) {
            Outcome.Failure(KiraError.Storage("EventKit deleteEvent failed: ${e::class.simpleName}"))
        }
    }
}

package dev.kira.platform.calendar

import dev.kira.core.model.KiraError
import dev.kira.core.model.Outcome
import dev.kira.domain.notifications.CalendarEventDto
import dev.kira.domain.notifications.CalendarPort

/**
 * Honest desktop [CalendarPort] implementation (Issue #10): desktop R1 does not integrate an OS calendar
 * database, so [isSupported] is `false` and [readEvents] reports unavailability explicitly.
 */
class DesktopCalendarPort : CalendarPort {
    override val isSupported: Boolean = false

    override suspend fun readEvents(fromEpochMillis: Long, toEpochMillis: Long): Outcome<List<CalendarEventDto>> =
        Outcome.Failure(KiraError.Policy("device calendar integration is not supported on desktop"))
}

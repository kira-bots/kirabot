package dev.kira.platform.calendar

import dev.kira.core.model.KiraError
import dev.kira.core.model.Outcome
import dev.kira.domain.notifications.CalendarEventDto
import dev.kira.domain.notifications.CalendarPort

/** Read-only platform calendar adapter (T-R1-TOOL-03). Returns unavailable on headless/unsupported targets. */
class DefaultCalendarPort(
    override val isSupported: Boolean = false,
    private val reader: suspend (Long, Long) -> Outcome<List<CalendarEventDto>> = { _, _ ->
        Outcome.Failure(KiraError.Policy("calendar not available on this platform"))
    },
) : CalendarPort {
    override suspend fun readEvents(fromEpochMillis: Long, toEpochMillis: Long): Outcome<List<CalendarEventDto>> =
        if (!isSupported) Outcome.Failure(KiraError.Policy("calendar not available on this platform"))
        else reader(fromEpochMillis, toEpochMillis)
}

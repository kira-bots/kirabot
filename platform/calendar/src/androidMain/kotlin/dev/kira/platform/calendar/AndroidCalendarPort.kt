package dev.kira.platform.calendar

import android.Manifest
import android.content.ContentUris
import android.content.Context
import android.content.pm.PackageManager
import android.provider.CalendarContract
import dev.kira.core.model.KiraError
import dev.kira.core.model.Outcome
import dev.kira.domain.notifications.CalendarEventDto
import dev.kira.domain.notifications.CalendarPort
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** Real read-only Android calendar adapter querying [CalendarContract.Instances] (T-R1-TOOL-03, Issue #10). */
class AndroidCalendarPort(private val context: Context) : CalendarPort {
    private val appContext = context.applicationContext
    override val isSupported: Boolean = true

    override suspend fun readEvents(fromEpochMillis: Long, toEpochMillis: Long): Outcome<List<CalendarEventDto>> =
        withContext(Dispatchers.IO) {
            if (appContext.checkSelfPermission(Manifest.permission.READ_CALENDAR) != PackageManager.PERMISSION_GRANTED) {
                return@withContext Outcome.Failure(KiraError.Policy("READ_CALENDAR permission not granted"))
            }
            val builder = CalendarContract.Instances.CONTENT_URI.buildUpon()
            ContentUris.appendId(builder, fromEpochMillis)
            ContentUris.appendId(builder, toEpochMillis)
            val projection = arrayOf(
                CalendarContract.Instances.EVENT_ID,
                CalendarContract.Instances.TITLE,
                CalendarContract.Instances.BEGIN,
                CalendarContract.Instances.END,
                CalendarContract.Instances.EVENT_LOCATION,
                CalendarContract.Instances.CALENDAR_DISPLAY_NAME,
                CalendarContract.Instances.ALL_DAY,
            )
            val events = mutableListOf<CalendarEventDto>()
            try {
                appContext.contentResolver.query(
                    builder.build(),
                    projection,
                    null,
                    null,
                    "${CalendarContract.Instances.BEGIN} ASC",
                )?.use { cursor ->
                    while (cursor.moveToNext()) {
                        events += CalendarEventDto(
                            id = cursor.getLong(0).toString(),
                            title = cursor.getString(1).orEmpty().ifBlank { "(Untitled event)" },
                            startEpochMillis = cursor.getLong(2),
                            endEpochMillis = cursor.getLong(3),
                            location = cursor.getString(4)?.takeIf { it.isNotBlank() },
                            calendarName = cursor.getString(5).orEmpty().ifBlank { "Default" },
                            allDay = cursor.getInt(6) != 0,
                        )
                    }
                }
                Outcome.Success(events)
            } catch (e: SecurityException) {
                Outcome.Failure(KiraError.Policy("Calendar access denied: ${e.message}"))
            } catch (e: Exception) {
                Outcome.Failure(KiraError.Storage("Calendar query failed: ${e::class.simpleName}"))
            }
        }
}

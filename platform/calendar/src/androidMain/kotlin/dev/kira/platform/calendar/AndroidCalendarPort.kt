package dev.kira.platform.calendar

import android.Manifest
import android.content.ContentUris
import android.content.ContentValues
import android.content.Context
import android.content.pm.PackageManager
import android.provider.CalendarContract
import dev.kira.core.model.KiraError
import dev.kira.core.model.Outcome
import dev.kira.domain.notifications.CalendarEventDto
import dev.kira.domain.notifications.CalendarPort
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.util.TimeZone

/** Real read/write Android calendar adapter backed by [CalendarContract]. */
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

    private fun resolveWritableCalendarId(preferredName: String?): Pair<Long, String>? {
        val projection = arrayOf(
            CalendarContract.Calendars._ID,
            CalendarContract.Calendars.CALENDAR_DISPLAY_NAME,
            CalendarContract.Calendars.IS_PRIMARY,
        )
        val selection = "${CalendarContract.Calendars.CALENDAR_ACCESS_LEVEL} >= ?"
        val selectionArgs = arrayOf(CalendarContract.Calendars.CAL_ACCESS_CONTRIBUTOR.toString())
        var primary: Pair<Long, String>? = null
        var first: Pair<Long, String>? = null
        appContext.contentResolver.query(
            CalendarContract.Calendars.CONTENT_URI,
            projection,
            selection,
            selectionArgs,
            null,
        )?.use { cursor ->
            while (cursor.moveToNext()) {
                val id = cursor.getLong(0)
                val name = cursor.getString(1).orEmpty().ifBlank { "Default" }
                val isPrimary = cursor.getInt(2) != 0
                if (first == null) first = id to name
                if (isPrimary && primary == null) primary = id to name
                if (!preferredName.isNullOrBlank() && name.equals(preferredName, ignoreCase = true)) {
                    return id to name
                }
            }
        }
        return primary ?: first
    }

    override suspend fun createEvent(
        title: String,
        startEpochMillis: Long,
        endEpochMillis: Long,
        allDay: Boolean,
        location: String?,
        notes: String?,
        calendarName: String?,
    ): Outcome<CalendarEventDto> = withContext(Dispatchers.IO) {
        if (appContext.checkSelfPermission(Manifest.permission.WRITE_CALENDAR) != PackageManager.PERMISSION_GRANTED) {
            return@withContext Outcome.Failure(KiraError.Policy("WRITE_CALENDAR permission not granted"))
        }
        try {
            val (calId, resolvedName) = resolveWritableCalendarId(calendarName)
                ?: return@withContext Outcome.Failure(KiraError.Storage("No writable Android calendar found"))
            val values = ContentValues().apply {
                put(CalendarContract.Events.CALENDAR_ID, calId)
                put(CalendarContract.Events.TITLE, title)
                put(CalendarContract.Events.DTSTART, startEpochMillis)
                put(CalendarContract.Events.DTEND, endEpochMillis)
                put(CalendarContract.Events.ALL_DAY, if (allDay) 1 else 0)
                put(CalendarContract.Events.EVENT_TIMEZONE, TimeZone.getDefault().id)
                if (!location.isNullOrBlank()) put(CalendarContract.Events.EVENT_LOCATION, location)
                if (!notes.isNullOrBlank()) put(CalendarContract.Events.DESCRIPTION, notes)
            }
            val uri = appContext.contentResolver.insert(CalendarContract.Events.CONTENT_URI, values)
                ?: return@withContext Outcome.Failure(KiraError.Storage("CalendarContract insert returned null"))
            val eventId = ContentUris.parseId(uri).toString()
            Outcome.Success(
                CalendarEventDto(
                    id = eventId,
                    title = title,
                    startEpochMillis = startEpochMillis,
                    endEpochMillis = endEpochMillis,
                    location = location,
                    calendarName = resolvedName,
                    allDay = allDay,
                ),
            )
        } catch (e: SecurityException) {
            Outcome.Failure(KiraError.Policy("Calendar write denied: ${e.message}"))
        } catch (e: Exception) {
            Outcome.Failure(KiraError.Storage("Calendar create failed: ${e::class.simpleName}"))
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
    ): Outcome<CalendarEventDto> = withContext(Dispatchers.IO) {
        if (appContext.checkSelfPermission(Manifest.permission.WRITE_CALENDAR) != PackageManager.PERMISSION_GRANTED) {
            return@withContext Outcome.Failure(KiraError.Policy("WRITE_CALENDAR permission not granted"))
        }
        val numericId = eventId.toLongOrNull()
            ?: return@withContext Outcome.Failure(KiraError.InvalidRequest("Invalid Android calendar event_id '$eventId'"))
        try {
            val values = ContentValues().apply {
                if (title != null) put(CalendarContract.Events.TITLE, title)
                if (startEpochMillis != null) put(CalendarContract.Events.DTSTART, startEpochMillis)
                if (endEpochMillis != null) put(CalendarContract.Events.DTEND, endEpochMillis)
                if (allDay != null) put(CalendarContract.Events.ALL_DAY, if (allDay) 1 else 0)
                if (location != null) put(CalendarContract.Events.EVENT_LOCATION, location)
                if (notes != null) put(CalendarContract.Events.DESCRIPTION, notes)
            }
            val uri = ContentUris.withAppendedId(CalendarContract.Events.CONTENT_URI, numericId)
            val rows = appContext.contentResolver.update(uri, values, null, null)
            if (rows <= 0) {
                return@withContext Outcome.Failure(KiraError.InvalidRequest("Calendar event '$eventId' not found"))
            }
            Outcome.Success(
                CalendarEventDto(
                    id = eventId,
                    title = title.orEmpty(),
                    startEpochMillis = startEpochMillis ?: 0L,
                    endEpochMillis = endEpochMillis ?: 0L,
                    location = location,
                    calendarName = "Default",
                    allDay = allDay ?: false,
                ),
            )
        } catch (e: SecurityException) {
            Outcome.Failure(KiraError.Policy("Calendar update denied: ${e.message}"))
        } catch (e: Exception) {
            Outcome.Failure(KiraError.Storage("Calendar update failed: ${e::class.simpleName}"))
        }
    }

    override suspend fun deleteEvent(eventId: String): Outcome<Boolean> = withContext(Dispatchers.IO) {
        if (appContext.checkSelfPermission(Manifest.permission.WRITE_CALENDAR) != PackageManager.PERMISSION_GRANTED) {
            return@withContext Outcome.Failure(KiraError.Policy("WRITE_CALENDAR permission not granted"))
        }
        val numericId = eventId.toLongOrNull() ?: return@withContext Outcome.Success(false)
        try {
            val uri = ContentUris.withAppendedId(CalendarContract.Events.CONTENT_URI, numericId)
            val rows = appContext.contentResolver.delete(uri, null, null)
            Outcome.Success(rows > 0)
        } catch (e: SecurityException) {
            Outcome.Failure(KiraError.Policy("Calendar delete denied: ${e.message}"))
        } catch (e: Exception) {
            Outcome.Failure(KiraError.Storage("Calendar delete failed: ${e::class.simpleName}"))
        }
    }
}

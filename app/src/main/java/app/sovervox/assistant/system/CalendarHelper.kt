package app.sovervox.assistant.system

import android.Manifest
import android.content.ContentUris
import android.content.ContentValues
import android.content.Context
import android.content.pm.PackageManager
import android.provider.CalendarContract
import android.provider.CalendarContract.Calendars as Cal
import android.provider.CalendarContract.Events
import android.provider.CalendarContract.Instances
import androidx.core.content.ContextCompat
import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.ZoneOffset
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter

data class CalendarInfo(
    val id: Long,
    val name: String,
    val account: String,
    val primary: Boolean,
)

data class CalendarEventItem(
    val id: Long,
    val title: String,
    val beginMs: Long,
    val endMs: Long,
    val allDay: Boolean,
    val location: String?,
    val calendarName: String?,
)

/**
 * Direct CalendarContract reader/writer.
 * Works transparently with Nextcloud & Google calendars synced through DAVx5.
 */
object CalendarHelper {
    private val DISPLAY_FMT: DateTimeFormatter = DateTimeFormatter.ofPattern("EEE MMM d, HH:mm")

    fun canRead(ctx: Context): Boolean =
        ContextCompat.checkSelfPermission(ctx, Manifest.permission.READ_CALENDAR) == PackageManager.PERMISSION_GRANTED

    fun canWrite(ctx: Context): Boolean =
        ContextCompat.checkSelfPermission(ctx, Manifest.permission.WRITE_CALENDAR) == PackageManager.PERMISSION_GRANTED

    fun writableCalendars(ctx: Context): List<CalendarInfo> {
        if (!canRead(ctx)) return emptyList()
        val out = mutableListOf<CalendarInfo>()
        val sel = "${Cal.CALENDAR_ACCESS_LEVEL} >= ? AND ${Cal.VISIBLE} = 1"
        runCatching {
            ctx.contentResolver.query(
                Cal.CONTENT_URI,
                arrayOf(Cal._ID, Cal.CALENDAR_DISPLAY_NAME, Cal.ACCOUNT_NAME, Cal.IS_PRIMARY),
                sel,
                arrayOf(Cal.CAL_ACCESS_CONTRIBUTOR.toString()),
                Cal._ID,
            )?.use { c ->
                while (c.moveToNext()) {
                    out += CalendarInfo(
                        id = c.getLong(0),
                        name = c.getString(1)?.takeIf { it.isNotBlank() } ?: c.getString(2).orEmpty().ifBlank { "Calendar" },
                        account = c.getString(2).orEmpty(),
                        primary = !c.isNull(3) && c.getInt(3) == 1,
                    )
                }
            }
        }
        return out
    }

    fun listEvents(ctx: Context, startIso: String, endIso: String): Result<List<CalendarEventItem>> = runCatching {
        require(canRead(ctx)) { "Calendar read permission not granted." }
        val zone = ZoneId.systemDefault()
        val startMs = parseLocalOrZoned(startIso, zone, startOfDay = true).toInstant().toEpochMilli()
        val endMs = parseLocalOrZoned(endIso, zone, startOfDay = false).toInstant().toEpochMilli()
        val uri = Instances.CONTENT_URI.buildUpon().also {
            ContentUris.appendId(it, startMs)
            ContentUris.appendId(it, endMs)
        }.build()
        val sel = "${Instances.VISIBLE} = 1 AND (${Instances.STATUS} IS NULL OR ${Instances.STATUS} != ${Events.STATUS_CANCELED})"
        val out = mutableListOf<CalendarEventItem>()
        ctx.contentResolver.query(
            uri,
            arrayOf(
                Instances.EVENT_ID,
                Instances.TITLE,
                Instances.BEGIN,
                Instances.END,
                Instances.ALL_DAY,
                Instances.EVENT_LOCATION,
                Instances.CALENDAR_DISPLAY_NAME,
            ),
            sel,
            null,
            "${Instances.BEGIN} ASC",
        )?.use { c ->
            while (c.moveToNext()) {
                out += CalendarEventItem(
                    id = c.getLong(0),
                    title = c.getString(1).orEmpty(),
                    beginMs = c.getLong(2),
                    endMs = c.getLong(3),
                    allDay = !c.isNull(4) && c.getInt(4) == 1,
                    location = c.getString(5)?.takeIf { it.isNotBlank() },
                    calendarName = c.getString(6)?.takeIf { it.isNotBlank() },
                )
            }
        }
        out
    }

    fun addEvent(
        ctx: Context,
        title: String,
        startIso: String,
        endIso: String?,
        allDay: Boolean,
        location: String?,
        description: String?,
        calendarName: String?,
        preferredCalendarId: Long?,
        reminderMinutes: Int?,
    ): Result<String> = runCatching {
        require(canRead(ctx) && canWrite(ctx)) { "Calendar read/write permissions not granted." }
        val cals = writableCalendars(ctx)
        require(cals.isNotEmpty()) { "No writable calendars found on device." }

        val targetCal = when {
            !calendarName.isNullOrBlank() ->
                cals.firstOrNull { it.name.equals(calendarName.trim(), ignoreCase = true) }
                    ?: cals.firstOrNull { it.name.contains(calendarName.trim(), ignoreCase = true) }
                    ?: cals.firstOrNull { it.id == preferredCalendarId }
                    ?: cals.firstOrNull { it.primary }
                    ?: cals.first()
            preferredCalendarId != null ->
                cals.firstOrNull { it.id == preferredCalendarId } ?: cals.firstOrNull { it.primary } ?: cals.first()
            else -> cals.firstOrNull { it.primary } ?: cals.first()
        }

        val zone = ZoneId.systemDefault()
        val startZdt = parseLocalOrZoned(startIso, zone, startOfDay = true)
        val endZdt = if (!endIso.isNullOrBlank()) {
            parseLocalOrZoned(endIso, zone, startOfDay = false)
        } else if (allDay) {
            startZdt.plusDays(1)
        } else {
            startZdt.plusHours(1)
        }

        val (dtStart, dtEnd, tzId) = if (allDay) {
            val s = startZdt.toLocalDate().atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli()
            val e = endZdt.toLocalDate().let { if (!it.isAfter(startZdt.toLocalDate())) startZdt.toLocalDate().plusDays(1) else it }
                .atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli()
            Triple(s, e, "UTC")
        } else {
            Triple(startZdt.toInstant().toEpochMilli(), endZdt.toInstant().toEpochMilli(), zone.id)
        }

        val values = ContentValues().apply {
            put(Events.CALENDAR_ID, targetCal.id)
            put(Events.TITLE, title.trim())
            put(Events.DTSTART, dtStart)
            put(Events.DTEND, dtEnd)
            put(Events.ALL_DAY, if (allDay) 1 else 0)
            put(Events.EVENT_TIMEZONE, tzId)
            location?.trim()?.takeIf { it.isNotEmpty() }?.let { put(Events.EVENT_LOCATION, it) }
            description?.trim()?.takeIf { it.isNotEmpty() }?.let { put(Events.DESCRIPTION, it) }
        }
        val uri = ctx.contentResolver.insert(Events.CONTENT_URI, values)
            ?: error("Calendar provider refused to insert event.")
        val eventId = ContentUris.parseId(uri)

        if (reminderMinutes != null && reminderMinutes >= 0) {
            runCatching {
                val rv = ContentValues().apply {
                    put(CalendarContract.Reminders.EVENT_ID, eventId)
                    put(CalendarContract.Reminders.MINUTES, reminderMinutes)
                    put(CalendarContract.Reminders.METHOD, CalendarContract.Reminders.METHOD_ALERT)
                }
                ctx.contentResolver.insert(CalendarContract.Reminders.CONTENT_URI, rv)
            }
        }

        val whenStr = if (allDay) startZdt.toLocalDate().toString() else startZdt.format(DISPLAY_FMT)
        "Added '${title.trim()}' on $whenStr to calendar '${targetCal.name}' (event_id=$eventId)."
    }

    fun deleteEvent(
        ctx: Context,
        eventId: Long?,
        titleQuery: String?,
        startIso: String?,
        endIso: String?,
    ): Result<String> = runCatching {
        require(canRead(ctx) && canWrite(ctx)) { "Calendar read/write permissions not granted." }

        val targetId: Long
        val targetTitle: String
        if (eventId != null && eventId > 0L) {
            targetId = eventId
            targetTitle = titleQuery?.takeIf { it.isNotBlank() } ?: "event #$eventId"
        } else {
            val q = titleQuery?.trim()?.lowercase()?.takeIf { it.isNotEmpty() }
                ?: error("Provide event_id or title to delete a calendar event.")
            val zone = ZoneId.systemDefault()
            val start = startIso?.takeIf { it.isNotBlank() }
                ?: ZonedDateTime.now(zone).minusDays(7).toLocalDate().toString()
            val end = endIso?.takeIf { it.isNotBlank() }
                ?: ZonedDateTime.now(zone).plusDays(90).toLocalDate().toString()
            val events = listEvents(ctx, start, end).getOrThrow()
            val match = events.firstOrNull { it.title.trim().equals(q, ignoreCase = true) }
                ?: events.firstOrNull { it.title.lowercase().contains(q) }
                ?: error("No calendar event matching '$titleQuery' found between $start and $end.")
            targetId = match.id
            targetTitle = match.title
        }

        val uri = ContentUris.withAppendedId(Events.CONTENT_URI, targetId)
        val deleted = ctx.contentResolver.delete(uri, null, null)
        if (deleted > 0) {
            "Deleted calendar event '$targetTitle' (event_id=$targetId)."
        } else {
            // Synced DAVx5 events sometimes require STATUS_CANCELED fallback if delete returns 0
            val cv = ContentValues().apply { put(Events.STATUS, Events.STATUS_CANCELED) }
            val updated = ctx.contentResolver.update(uri, cv, null, null)
            if (updated > 0) "Cancelled calendar event '$targetTitle' (event_id=$targetId)."
            else error("Could not delete calendar event #$targetId.")
        }
    }

    fun updateEvent(
        ctx: Context,
        eventId: Long?,
        titleQuery: String?,
        newTitle: String?,
        newStartIso: String?,
        newEndIso: String?,
        newLocation: String?,
    ): Result<String> = runCatching {
        require(canRead(ctx) && canWrite(ctx)) { "Calendar read/write permissions not granted." }
        val zone = ZoneId.systemDefault()
        val targetId: Long = if (eventId != null && eventId > 0L) {
            eventId
        } else {
            val q = titleQuery?.trim()?.lowercase()?.takeIf { it.isNotEmpty() }
                ?: error("Provide event_id or title to update a calendar event.")
            val start = ZonedDateTime.now(zone).minusDays(7).toLocalDate().toString()
            val end = ZonedDateTime.now(zone).plusDays(90).toLocalDate().toString()
            val events = listEvents(ctx, start, end).getOrThrow()
            val match = events.firstOrNull { it.title.trim().equals(q, ignoreCase = true) }
                ?: events.firstOrNull { it.title.lowercase().contains(q) }
                ?: error("No calendar event matching '$titleQuery' found.")
            match.id
        }

        val cv = ContentValues()
        newTitle?.trim()?.takeIf { it.isNotEmpty() }?.let { cv.put(Events.TITLE, it) }
        newLocation?.trim()?.let { cv.put(Events.EVENT_LOCATION, it) }
        if (!newStartIso.isNullOrBlank()) {
            val s = parseLocalOrZoned(newStartIso, zone, startOfDay = true)
            val e = if (!newEndIso.isNullOrBlank()) parseLocalOrZoned(newEndIso, zone, startOfDay = false) else s.plusHours(1)
            cv.put(Events.DTSTART, s.toInstant().toEpochMilli())
            cv.put(Events.DTEND, e.toInstant().toEpochMilli())
            cv.put(Events.EVENT_TIMEZONE, zone.id)
        } else if (!newEndIso.isNullOrBlank()) {
            val e = parseLocalOrZoned(newEndIso, zone, startOfDay = false)
            cv.put(Events.DTEND, e.toInstant().toEpochMilli())
        }
        require(cv.size() > 0) { "No fields specified to update." }
        val uri = ContentUris.withAppendedId(Events.CONTENT_URI, targetId)
        val rows = ctx.contentResolver.update(uri, cv, null, null)
        if (rows > 0) "Updated calendar event #$targetId." else error("Could not update calendar event #$targetId.")
    }

    fun formatEvent(e: CalendarEventItem): String {
        val zone = ZoneId.systemDefault()
        val timeText = if (e.allDay) {
            Instant.ofEpochMilli(e.beginMs).atZone(ZoneOffset.UTC).toLocalDate().toString() + " (all day)"
        } else {
            val s = Instant.ofEpochMilli(e.beginMs).atZone(zone).format(DISPLAY_FMT)
            val end = Instant.ofEpochMilli(e.endMs).atZone(zone).format(DateTimeFormatter.ofPattern("HH:mm"))
            "$s-$end"
        }
        val loc = e.location?.let { " @ $it" }.orEmpty()
        val cal = e.calendarName?.let { " [$it]" }.orEmpty()
        return "- ${e.title}: $timeText$loc$cal (event_id=${e.id})"
    }

    internal fun parseLocalOrZoned(raw: String, zone: ZoneId, startOfDay: Boolean): ZonedDateTime {
        val s = raw.trim()
        runCatching { return ZonedDateTime.parse(s).withZoneSameInstant(zone) }
        runCatching { return LocalDateTime.parse(s).atZone(zone) }
        runCatching {
            val d = LocalDate.parse(s)
            return if (startOfDay) d.atStartOfDay(zone) else d.atTime(23, 59, 59).atZone(zone)
        }
        error("Could not parse ISO date/time: '$raw'")
    }
}

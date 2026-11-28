package app.voxa.assistant.system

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
        "Added '${title.trim()}' on $whenStr to calendar '${targetCal.name}'."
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
        return "$timeText: ${e.title}$loc$cal"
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

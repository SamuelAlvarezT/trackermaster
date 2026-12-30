package com.trackermaster.app.digitalcontext

import android.Manifest
import android.content.ContentUris
import android.content.Context
import android.content.pm.PackageManager
import android.provider.CalendarContract.Events
import android.provider.CalendarContract.Instances
import androidx.core.content.ContextCompat
import com.trackermaster.core.domain.model.CalendarRange
import com.trackermaster.core.domain.model.CalendarSlot
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZoneOffset

internal data class ContextCalendarEvent(
    val id: Long,
    val title: String,
    val start: Long,
    val end: Long,
    val allDay: Boolean,
    val busy: Boolean,
)

internal data class ContextCalendarBlock(
    val key: String,
    val day: LocalDate,
    val title: String,
    val slot: CalendarSlot,
    val allDay: Boolean,
    val busy: Boolean,
)

internal fun Context.canReadContextCalendar(): Boolean =
    ContextCompat.checkSelfPermission(this, Manifest.permission.READ_CALENDAR) == PackageManager.PERMISSION_GRANTED

internal fun Context.readContextCalendar(from: Long, until: Long, limit: Int = Int.MAX_VALUE): List<ContextCalendarEvent> {
    check(canReadContextCalendar())
    val uri = Instances.CONTENT_URI.buildUpon().also {
        ContentUris.appendId(it, from)
        ContentUris.appendId(it, until)
    }.build()
    val columns = arrayOf(Instances.EVENT_ID, Instances.TITLE, Instances.BEGIN, Instances.END,
        Instances.ALL_DAY, Instances.AVAILABILITY, Instances.STATUS)
    return checkNotNull(contentResolver.query(uri, columns, "${Instances.VISIBLE} = ?", arrayOf("1"), Instances.BEGIN))
        .use { rows ->
            buildList {
                val seen = mutableSetOf<Triple<Long,Long,Long>>()
                while (size < limit && rows.moveToNext()) {
                    if (!rows.isNull(6) && rows.getInt(6) == Events.STATUS_CANCELED) continue
                    val id = rows.getLong(0)
                    val start = rows.getLong(2)
                    val end = rows.getLong(3)
                    if (!seen.add(Triple(id, start, end))) continue
                    add(ContextCalendarEvent(id, rows.getString(1).orEmpty().ifBlank { "Evento" },
                        start, end, rows.getInt(4) == 1, rows.isNull(5) || rows.getInt(5) != Events.AVAILABILITY_FREE))
                }
            }
        }
}

internal fun Context.readContextCalendar(range: CalendarRange, zone: ZoneId): List<ContextCalendarBlock> {
    // The extra day on each edge covers UTC all-day events in time zones on the other side of midnight.
    val from = range.start.minusDays(1).atStartOfDay(zone).toInstant().toEpochMilli()
    val until = range.endExclusive.plusDays(1).atStartOfDay(zone).toInstant().toEpochMilli()
    return readContextCalendar(from, until).flatMap { event ->
        range.days.mapNotNull { day ->
            val eventZone = if (event.allDay) ZoneOffset.UTC else zone
            val startOfDay = day.atStartOfDay(eventZone).toInstant()
            val endOfDay = day.plusDays(1).atStartOfDay(eventZone).toInstant()
            val begin = maxOf(startOfDay, Instant.ofEpochMilli(event.start))
            val end = minOf(endOfDay, Instant.ofEpochMilli(event.end))
            if (begin >= end) return@mapNotNull null
            val start = if (event.allDay || begin == startOfDay) 0 else begin.atZone(zone).toLocalTime().toSecondOfDay() / 60
            val untilMinute = if (event.allDay || end == endOfDay) 1440
                else ((end.atZone(zone).toLocalTime().toNanoOfDay() + 59_999_999_999L) / 60_000_000_000L).toInt()
            val occupiedEnd = if (untilMinute > start) untilMinute else {
                // At a fall DST transition the rendered wall-clock hours can repeat.
                (start + (java.time.Duration.between(begin, end).seconds / 60).toInt().coerceAtLeast(1)).coerceAtMost(1440)
            }
            ContextCalendarBlock("${event.id}-${event.start}-$day", day, event.title,
                CalendarSlot(start, occupiedEnd), event.allDay, event.busy)
        }
    }
}

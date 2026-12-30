package com.trackermaster.core.domain.model

import java.time.DayOfWeek
import java.time.LocalDate
import java.time.temporal.TemporalAdjusters

enum class CalendarView(val label: String) {
    DAY("Día"), WEEK("Semana"), MONTH("Mes");

    fun range(day: LocalDate): CalendarRange {
        val month = day.withDayOfMonth(1)
        val rangeStart = when (this) {
            DAY -> day
            WEEK -> day.with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY))
            MONTH -> month.with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY))
        }
        val rangeEnd = when (this) {
            DAY -> day.plusDays(1)
            WEEK -> rangeStart.plusWeeks(1)
            MONTH -> month.plusMonths(1).with(TemporalAdjusters.nextOrSame(DayOfWeek.MONDAY))
        }
        return CalendarRange(rangeStart, rangeEnd)
    }

    fun move(day: LocalDate, amount: Long) = when (this) {
        DAY -> day.plusDays(amount)
        WEEK -> day.plusWeeks(amount)
        MONTH -> day.plusMonths(amount)
    }
}

data class CalendarRange(val start: LocalDate, val endExclusive: LocalDate) {
    val days get() = generateSequence(start) { it.plusDays(1) }.takeWhile { it < endExclusive }.toList()
    operator fun contains(day: LocalDate): Boolean = day >= start && day < endExclusive
}

enum class CalendarRepeat(val stored: String, val label: String) {
    DAILY("daily", "Cada día"),
    WEEKDAYS("weekdays", "De lunes a viernes"),
    WEEKLY("weekly", "Cada semana"),
    MONTHLY("monthly", "Cada mes");

    fun occurs(day: LocalDate, first: LocalDate, last: LocalDate?, skipped: Set<LocalDate>): Boolean {
        if (day < first || last != null && day > last || day in skipped) return false
        return when (this) {
            DAILY -> true
            WEEKDAYS -> day.dayOfWeek.value <= DayOfWeek.FRIDAY.value
            WEEKLY -> day.dayOfWeek == first.dayOfWeek
            MONTHLY -> day.dayOfMonth == first.dayOfMonth
        }
    }

    companion object {
        fun parse(value: String?) = entries.find { it.stored == value }
    }
}

enum class CalendarCategory(val stored: String, val label: String) {
    GENERAL("general", "General"), STUDY("study", "Estudio"), WORK("work", "Trabajo"), REST("rest", "Descanso");

    companion object {
        fun parse(value: String?) = entries.find { it.stored == value } ?: GENERAL
    }
}

data class CalendarSlot(val start: Int, val end: Int) {
    fun overlaps(other: CalendarSlot) = start < other.end && other.start < end
}

fun calendarFreeSlots(blocks: List<CalendarSlot>, from: Int, until: Int): List<CalendarSlot> {
    if (from !in 0 until until || until > 1440) return emptyList()
    var cursor = from
    return buildList {
        for (block in blocks.filter { it.start < it.end }.sortedBy { it.start }) {
            if (block.start >= until) break
            if (block.start > cursor) add(CalendarSlot(cursor, block.start))
            cursor = maxOf(cursor, minOf(until, block.end))
        }
        if (cursor < until) add(CalendarSlot(cursor, until))
    }
}

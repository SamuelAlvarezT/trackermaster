package com.trackermaster.core.domain

import com.trackermaster.core.domain.model.CalendarRepeat
import com.trackermaster.core.domain.model.CalendarSlot
import com.trackermaster.core.domain.model.CalendarView
import com.trackermaster.core.domain.model.calendarFreeSlots
import java.time.LocalDate
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PlanningCalendarTest {
    @Test fun calendarNavigationUsesMondayAndClampsMonthChanges() {
        val day = LocalDate.parse("2026-01-31")
        val month = CalendarView.MONTH.range(day)
        assertEquals(LocalDate.parse("2025-12-29"), month.start)
        assertEquals(LocalDate.parse("2026-02-02"), month.endExclusive)
        assertEquals(35, month.days.size)
        assertEquals(LocalDate.parse("2026-02-28"), CalendarView.MONTH.move(day, 1))
        assertEquals(LocalDate.parse("2026-02-07"), CalendarView.WEEK.move(day, 1))
    }

    @Test fun seriesRespectExceptionsAndMissingDates() {
        val start = LocalDate.parse("2026-01-31")
        val march = LocalDate.parse("2026-03-31")
        assertFalse(CalendarRepeat.MONTHLY.occurs(LocalDate.parse("2026-02-28"),start,null,emptySet()))
        assertTrue(CalendarRepeat.MONTHLY.occurs(march,start,null,emptySet()))
        assertFalse(CalendarRepeat.MONTHLY.occurs(march,start,null,setOf(march)))
        assertFalse(CalendarRepeat.MONTHLY.occurs(march,start,march.minusDays(1),emptySet()))
        assertTrue(CalendarRepeat.WEEKDAYS.occurs(start.plusDays(2),start,null,emptySet()))
        assertFalse(CalendarRepeat.WEEKDAYS.occurs(start.plusDays(1),start,null,emptySet()))
    }

    @Test fun availableSlotsClipAndMergeWithoutTreatingAdjacentBlocksAsConflicts() {
        assertEquals(listOf(CalendarSlot(540,560),CalendarSlot(590,600)),
            calendarFreeSlots(listOf(CalendarSlot(460,500),CalendarSlot(490,540),CalendarSlot(560,590),
                CalendarSlot(610,650)),480,600))
        assertFalse(CalendarSlot(480,500).overlaps(CalendarSlot(500,520)))
        assertTrue(CalendarSlot(480,501).overlaps(CalendarSlot(500,520)))
    }
}

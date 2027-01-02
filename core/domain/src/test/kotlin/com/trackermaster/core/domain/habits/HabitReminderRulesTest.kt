package com.trackermaster.core.domain.habits

import com.trackermaster.core.domain.model.Habit
import com.trackermaster.core.domain.model.HabitLog
import com.trackermaster.core.domain.model.ProgressType
import com.trackermaster.core.domain.model.ScheduleType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId

class HabitReminderRulesTest {
    private val zone = ZoneId.of("America/Bogota")
    private val saturday = LocalDate.of(2027, 1, 2)

    private fun at(date: LocalDate, hour: Int, minute: Int = 0): Instant =
        date.atTime(hour, minute).atZone(zone).toInstant()

    private fun habit(schedule: ScheduleType = ScheduleType.DAILY, days: Int = 0, hour: Int? = 8) = Habit(
        id = 7, name = "Leer", progressType = ProgressType.CHECKBOX, scheduleType = schedule,
        scheduleDaysBitmask = days, reminderHour = hour, reminderMinute = hour?.let { 30 }, createdEpochDay = 0,
    )

    private fun next(habit: Habit, after: Instant, events: List<HabitEvent> = emptyList()) =
        HabitReminderRules.nextAfter(habit, after, zone, events = events)

    @Test fun dailyReminderIsTodayWhenTheTimeIsAhead() =
        assertEquals(at(saturday, 8, 30), next(habit(), at(saturday, 7)))

    @Test fun dailyReminderMovesToTomorrowOnceItsTimeArrives() =
        assertEquals(at(saturday.plusDays(1), 8, 30), next(habit(), at(saturday, 8, 30)))

    @Test fun specificDaysSkipOtherDays() =
        assertEquals(at(saturday.plusDays(2), 8, 30), next(habit(ScheduleType.SPECIFIC_DAYS, days = 1), at(saturday, 7)))

    @Test fun yearlyReminderIsFound() =
        assertEquals(at(LocalDate.of(2028, 1, 1), 8, 30), next(habit(ScheduleType.YEARLY), at(saturday, 7)))

    @Test fun eventExceptionSkipsThatDay() {
        val trip = HabitEvent(1, "Viaje", setOf(saturday))
        assertEquals(at(saturday.plusDays(1), 8, 30), next(habit(), at(saturday, 7), listOf(trip)))
    }

    @Test fun habitsWithoutAUsableReminderHaveNone() {
        val now = at(saturday, 7)
        assertNull(next(habit(hour = null), now))
        assertNull(next(habit().copy(archived = true), now))
        assertNull(next(habit(ScheduleType.SPECIFIC_DAYS, days = 0), now))
    }

    @Test fun onlyOpenDaysNeedAReminder() {
        val log = HabitLog(habitId = 7, date = saturday)
        assertTrue(HabitReminderRules.needsReminder(null))
        assertTrue(HabitReminderRules.needsReminder(log))
        assertFalse(HabitReminderRules.needsReminder(log.copy(completed = true, value = 1)))
        assertFalse(HabitReminderRules.needsReminder(log.copy(value = -1)))
    }
}

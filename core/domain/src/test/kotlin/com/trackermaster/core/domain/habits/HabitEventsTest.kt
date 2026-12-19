package com.trackermaster.core.domain.habits

import com.trackermaster.core.domain.model.Habit
import com.trackermaster.core.domain.model.ProgressType
import com.trackermaster.core.domain.model.ScheduleType
import org.junit.Assert.*
import org.junit.Test
import java.time.LocalDate
import com.trackermaster.core.domain.model.HabitLog
import com.trackermaster.core.domain.HabitScheduleLogic
import com.trackermaster.core.domain.insights.DateSpan
import com.trackermaster.core.domain.insights.LifeCalculations

class HabitEventsTest {
    @Test fun concreteDatesExclusionsAndOverlaps() {
        val saturday = LocalDate.of(2026, 11, 14)
        val habit = Habit(id=1, name="Test", progressType=ProgressType.CHECKBOX, scheduleType=ScheduleType.WEEKLY,
            scheduleDaysBitmask=1 shl 5, createdEpochDay=saturday.minusDays(1).toEpochDay())
        val first = HabitEvent(1, "Exam", setOf(saturday, saturday.plusDays(1)))
        val excluded = first.copy(excludedDays=setOf(1L to saturday))
        val other = HabitEvent(2, "Trip", setOf(saturday))
        assertTrue(HabitEventRules.applies(first, habit, saturday, emptyList()))
        assertFalse(HabitEventRules.applies(first, habit, saturday.plusWeeks(1), emptyList()))
        assertFalse(HabitEventRules.applies(first, habit, saturday.plusDays(1), emptyList()))
        assertTrue(HabitEventRules.excepted(listOf(excluded, other), habit, saturday, emptyList()))
        assertFalse(HabitEventRules.excepted(listOf(excluded), habit, saturday, emptyList()))
    }
    @Test fun exemptIncompleteDayDoesNotBreakStreakOrCountAgainstStatistics() {
        val start=LocalDate.of(2026,11,16)
        val habit=Habit(id=1,name="Daily",progressType=ProgressType.CHECKBOX,scheduleType=ScheduleType.DAILY,createdEpochDay=start.toEpochDay())
        val logs=listOf(HabitLog(habitId=1,date=start,completed=true),HabitLog(habitId=1,date=start.plusDays(2),completed=true))
        val events=listOf(HabitEvent(1,"One day",setOf(start.plusDays(1))))
        val stats=LifeCalculations.habits(DateSpan(start,start.plusDays(2)),listOf(habit),logs,emptyList(),events)
        assertEquals(2,stats.due);assertEquals(2.0,stats.equivalent,0.0)
        assertEquals(2,HabitScheduleLogic.calculateStreak(habit,logs,start.plusDays(2),setOf(start.plusDays(1))).current)
    }
}

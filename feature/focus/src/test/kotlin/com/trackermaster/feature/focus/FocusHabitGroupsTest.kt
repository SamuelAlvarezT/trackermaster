package com.trackermaster.feature.focus

import com.trackermaster.core.domain.model.*
import org.junit.Assert.assertEquals
import org.junit.Test
import java.time.LocalDate

class FocusHabitGroupsTest {
    @Test fun separatesDuePendingAndCompletedTimeHabitsFromOtherHabits() {
        val day=LocalDate.of(2026,12,7)
        fun habit(id: Long, type: ProgressType = ProgressType.TIMER, schedule: ScheduleType = ScheduleType.DAILY) =
            Habit(id=id,name="H$id",progressType=type,scheduleType=schedule,scheduleDaysBitmask=1 shl 1,targetDurationMs=600_000)
        val rows=listOf(
            habit(1) to emptyList(),
            habit(2) to listOf(HabitLog(habitId=2,date=day,completed=true)),
            habit(3,schedule=ScheduleType.WEEKLY) to emptyList(),
            habit(4,type=ProgressType.CHECKBOX) to emptyList(),
            habit(5,schedule=ScheduleType.WEEKLY) to listOf(HabitLog(habitId=5,date=day,completed=true)),
            habit(6) to listOf(HabitLog(habitId=6,date=day,durationMs=300_000)),
        )
        val (pending, completed)=focusHabitGroups(rows,day)
        assertEquals(setOf(1L,6L),pending)
        assertEquals(setOf(2L,5L),completed)
    }
}

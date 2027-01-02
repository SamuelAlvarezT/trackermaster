package com.trackermaster.core.domain

import org.junit.Assert.assertEquals
import org.junit.Test
import java.time.LocalDate

class JournalStreakTest {
    private val today = LocalDate.of(2027, 1, 2)

    private fun streak(vararg daysAgo: Long) =
        HabitScheduleLogic.journalWritingStreak(daysAgo.map { today.minusDays(it) }, today)

    @Test fun yesterdaysStreakSurvivesUntilTodayIsWritten() = assertEquals(2, streak(1, 2))
    @Test fun writingTodayExtendsTheStreak() = assertEquals(3, streak(0, 1, 2))
    @Test fun aFullMissedDayBreaksTheStreak() = assertEquals(0, streak(2, 3))
    @Test fun severalEntriesOnOneDayCountOnce() = assertEquals(1, streak(0, 0))
    @Test fun noEntriesHaveNoStreak() = assertEquals(0, streak())
}

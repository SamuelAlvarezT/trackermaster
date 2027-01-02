package com.trackermaster.core.domain.habits

import com.trackermaster.core.domain.HabitScheduleLogic
import com.trackermaster.core.domain.model.Habit
import com.trackermaster.core.domain.model.HabitLog
import java.time.Instant
import java.time.ZoneId

object HabitReminderRules {
    /** Yearly habits repeat within 366 days; the margin covers a skipped occurrence. */
    private const val SEARCH_DAYS = 800L

    /** First reminder strictly after [after], on a day the habit is due and not excepted by an event. */
    fun nextAfter(
        habit: Habit,
        after: Instant,
        zone: ZoneId,
        history: List<HabitScheduleVersion> = emptyList(),
        events: List<HabitEvent> = emptyList(),
    ): Instant? {
        if (habit.archived) return null
        val hour = habit.reminderHour?.takeIf { it in 0..23 } ?: return null
        val minute = habit.reminderMinute?.takeIf { it in 0..59 } ?: return null
        val versions = history.filter { it.habitId == habit.id }
        val first = after.atZone(zone).toLocalDate()
        for (offset in 0..SEARCH_DAYS) {
            val date = first.plusDays(offset)
            val candidate = date.atTime(hour, minute).atZone(zone).toInstant()
            if (candidate <= after) continue
            if (!HabitProgressRules.isDue(habit, date, HabitProgressRules.versionOn(habit, date, versions))) continue
            if (HabitEventRules.excepted(events, habit, date, versions)) continue
            return candidate
        }
        return null
    }

    /** A completed day, or one explicitly marked as not done, needs no reminder. */
    fun needsReminder(log: HabitLog?): Boolean =
        log == null || (log.value >= 0 && !HabitScheduleLogic.isLogComplete(log))
}

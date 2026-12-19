package com.trackermaster.core.domain.habits

import com.trackermaster.core.domain.model.Habit
import java.time.LocalDate

/** Events contain concrete dates; they never recur merely because a weekday matches. */
data class HabitEvent(
    val id: Long = 0,
    val name: String,
    val dates: Set<LocalDate>,
    val excludedHabits: Set<Long> = emptySet(),
    val excludedDays: Set<Pair<Long, LocalDate>> = emptySet(),
)

object HabitEventRules {
    fun visible(events: List<HabitEvent>, date: LocalDate) = events.filter { date in it.dates }

    fun applies(event: HabitEvent, habit: Habit, date: LocalDate, history: List<HabitScheduleVersion>): Boolean =
        date in event.dates && habit.id !in event.excludedHabits && (habit.id to date) !in event.excludedDays &&
            (!habit.creationDateKnown || date.toEpochDay() >= habit.createdEpochDay) &&
            HabitProgressRules.isDue(habit, date, HabitProgressRules.versionOn(habit, date, history))

    fun excepted(events: List<HabitEvent>, habit: Habit, date: LocalDate, history: List<HabitScheduleVersion>) =
        events.any { applies(it, habit, date, history) }
}

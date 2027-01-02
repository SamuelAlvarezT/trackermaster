package com.trackermaster.core.domain

import com.trackermaster.core.domain.model.Habit
import com.trackermaster.core.domain.model.HabitLog
import com.trackermaster.core.domain.model.ScheduleType
import com.trackermaster.core.domain.model.StreakInfo
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.temporal.ChronoUnit
import com.trackermaster.core.domain.habits.HabitProgressRules
import com.trackermaster.core.domain.habits.HabitScheduleVersion

object HabitScheduleLogic {

    fun isDueOnDate(habit: Habit, date: LocalDate): Boolean {
        if (habit.archived) return false
        return when (habit.scheduleType) {
            ScheduleType.DAILY -> true
            ScheduleType.WEEKLY -> {
                val bit = 1 shl (date.dayOfWeek.value - 1)
                if (habit.scheduleDaysBitmask != 0) {
                    habit.scheduleDaysBitmask and bit != 0
                } else {
                    date.dayOfWeek == DayOfWeek.MONDAY // Fallback
                }
            }
            ScheduleType.MONTHLY -> date.dayOfMonth == 1
            ScheduleType.YEARLY -> date.dayOfYear == 1
            ScheduleType.SPECIFIC_DAYS -> {
                val bit = 1 shl (date.dayOfWeek.value - 1)
                habit.scheduleDaysBitmask and bit != 0
            }
            ScheduleType.CUSTOM -> true
        }
    }

    fun isLogComplete(log: HabitLog): Boolean {
        if (log.value < 0 || (!log.completed && log.completionSource == "manual_uncomplete")) return false
        if(log.completed) return true
        val type=log.progressTypeAtLog
        if(type==com.trackermaster.core.domain.model.ProgressType.COUNTER)
            return log.targetCountAtLog?.let { it>0 && log.value>=it }==true
        if(type==com.trackermaster.core.domain.model.ProgressType.CHECKLIST)
            return log.checklistSizeAtLog?.let { it>0 && log.checklistState.values.count { checked->checked }>=it }==true
        return (type==null || type==com.trackermaster.core.domain.model.ProgressType.TIMER || type==com.trackermaster.core.domain.model.ProgressType.STOPWATCH) &&
            log.targetDurationMsAtLog?.let { it>0 && log.durationMs>=it }==true
    }

    fun calculateStreak(habit: Habit, logs: List<HabitLog>, today: LocalDate = LocalDate.now(), exemptDays: Set<LocalDate> = emptySet(),
        history: List<HabitScheduleVersion> = emptyList()): StreakInfo {
        val completedDates = logs
            .filter { isLogComplete(it) }
            .map { it.date }
            .toSet()
        val first = if (habit.creationDateKnown) minOf(LocalDate.ofEpochDay(habit.createdEpochDay), logs.minOfOrNull { it.date } ?: today)
            else logs.minOfOrNull { it.date } ?: today
        if (first > today) return StreakInfo(0, 0)
        fun due(day: LocalDate): Boolean = HabitProgressRules.isDue(habit, day, HabitProgressRules.versionOn(habit, day, history))
        var current = 0
        var date = today
        while (date >= first) {
            if (!due(date)) { date = date.minusDays(1); continue }
            if (date in exemptDays && date !in completedDates) { date = date.minusDays(1); continue }
            if (date in completedDates) {
                current++
                date = date.minusDays(1)
            } else if (date == today) {
                date = date.minusDays(1)
            } else break
        }

        var best = 0
        var run = 0
        date = first
        while (date <= today) {
            if (due(date)) {
                when {
                    date in completedDates -> { run++; best = maxOf(best, run) }
                    date !in exemptDays -> run = 0
                }
            }
            date = date.plusDays(1)
        }
        best = maxOf(best, current)
        return StreakInfo(current, best)
    }

    fun defaultMoodLevels(): List<com.trackermaster.core.domain.model.MoodLevel> = listOf(
        com.trackermaster.core.domain.model.MoodLevel(1, "Awful", "😢", 0xFFE53935.toInt()),
        com.trackermaster.core.domain.model.MoodLevel(2, "Bad", "😞", 0xFFEF5350.toInt()),
        com.trackermaster.core.domain.model.MoodLevel(3, "Low", "😕", 0xFFFF7043.toInt()),
        com.trackermaster.core.domain.model.MoodLevel(4, "Meh", "😐", 0xFFFFA726.toInt()),
        com.trackermaster.core.domain.model.MoodLevel(5, "Okay", "🙂", 0xFFFFCA28.toInt()),
        com.trackermaster.core.domain.model.MoodLevel(6, "Fine", "😊", 0xFFDCE775.toInt()),
        com.trackermaster.core.domain.model.MoodLevel(7, "Good", "😄", 0xFFAED581.toInt()),
        com.trackermaster.core.domain.model.MoodLevel(8, "Great", "😁", 0xFF66BB6A.toInt()),
        com.trackermaster.core.domain.model.MoodLevel(9, "Amazing", "🤩", 0xFF26A69A.toInt()),
        com.trackermaster.core.domain.model.MoodLevel(10, "Perfect", "🥳", 0xFF42A5F5.toInt()),
    )

    fun calculateFocusScore(sessions: List<com.trackermaster.core.domain.model.FocusSession>): Int {
        val completed = sessions.filter { it.actualDurationMs > 0 || it.actualSeconds > 0 }
        if (completed.isEmpty()) return 0
        val totalPlanned = completed.sumOf { it.plannedMinutes }
        val totalActual = completed.sumOf { it.actualSeconds } / 60.0
        if (totalPlanned == 0) return 0
        return ((totalActual / totalPlanned) * 100).toInt().coerceIn(0, 100)
    }

    fun journalWritingStreak(dates: List<LocalDate>, today: LocalDate = LocalDate.now()): Int {
        val set = dates.toSet()
        var streak = 0
        // Today still counts as open: yesterday's streak survives until midnight.
        var d = if (today in set) today else today.minusDays(1)
        while (d in set) {
            streak++
            d = d.minusDays(1)
        }
        return streak
    }
}

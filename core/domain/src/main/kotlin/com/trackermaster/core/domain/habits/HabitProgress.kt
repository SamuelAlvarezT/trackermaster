package com.trackermaster.core.domain.habits

import com.trackermaster.core.domain.HabitScheduleLogic
import com.trackermaster.core.domain.model.*
import java.time.LocalDate

data class HabitScheduleVersion(
    val habitId: Long,
    val effectiveFrom: LocalDate,
    val progressType: ProgressType,
    val scheduleType: ScheduleType,
    val scheduleDaysBitmask: Int,
    val targetCount: Int,
    val targetDurationMs: Long,
    val checklistSize: Int,
    val archived: Boolean = false,
)

data class PendingHabit(
    val habit: Habit,
    val equivalentDays: Double,
    val todayDeficit: Double,
    val trackingFrom: LocalDate,
    val creationDateKnown: Boolean,
) {
    val includesProvisionalToday: Boolean get() = todayDeficit > 0.0
}

data class UnrecordedHabitDay(val habit: Habit, val date: LocalDate, val excepted: Boolean = false)

object HabitProgressRules {
    fun version(habit: Habit, from: LocalDate) = HabitScheduleVersion(habit.id, from,
        habit.progressType, habit.scheduleType, habit.scheduleDaysBitmask, habit.targetCount,
        habit.targetDurationMs, habit.checklistItems.size, habit.archived)

    fun versionOn(habit: Habit, date: LocalDate, history: List<HabitScheduleVersion>): HabitScheduleVersion =
        history.filter { it.habitId == habit.id && it.effectiveFrom <= date }.maxByOrNull { it.effectiveFrom }
            ?: version(habit, date)

    fun isDue(habit: Habit, date: LocalDate, version: HabitScheduleVersion): Boolean =
        HabitScheduleLogic.isDueOnDate(habit.copy(archived = version.archived,
            scheduleType = version.scheduleType, scheduleDaysBitmask = version.scheduleDaysBitmask), date)

    fun progress(log: HabitLog?, version: HabitScheduleVersion): Double {
        if (log == null || log.value < 0) return 0.0
        if (log.completed) return 1.0
        if (log.completionSource == "linked_tasks") return (log.value / 3.0).coerceIn(0.0, 1.0)
        val type = log.progressTypeAtLog ?: version.progressType
        val ratio = when (type) {
            ProgressType.TIMER, ProgressType.STOPWATCH -> {
                val target = log.targetDurationMsAtLog ?: version.targetDurationMs
                if (target <= 0) 0.0 else log.durationMs.coerceAtLeast(0).toDouble() / target
            }
            ProgressType.COUNTER -> log.value.coerceAtLeast(0).toDouble() /
                (log.targetCountAtLog ?: version.targetCount).coerceAtLeast(1)
            ProgressType.CHECKLIST -> log.checklistState.values.count { it }.toDouble() /
                (log.checklistSizeAtLog ?: version.checklistSize).coerceAtLeast(1)
            ProgressType.CHECKBOX -> 0.0
        }
        val bounded = ratio.coerceIn(0.0, 1.0)
        return if (log.completionSource == "manual_uncomplete") bounded.coerceAtMost(0.999999) else bounded
    }

    fun unrecordedDays(habits: List<Habit>, logs: List<HabitLog>, history: List<HabitScheduleVersion>, today: LocalDate, events: List<HabitEvent> = emptyList()): List<UnrecordedHabitDay> {
        val logsByHabit = logs.groupBy { it.habitId }
        val historyByHabit = history.groupBy { it.habitId }
        return habits.filterNot { it.archived }.flatMap { habit ->
            val habitLogs = logsByHabit[habit.id].orEmpty()
            val from = if (!habit.creationDateKnown && habit.createdEpochDay == 0L)
                habitLogs.minOfOrNull { it.date } ?: today else LocalDate.ofEpochDay(habit.createdEpochDay)
            val byDate = habitLogs.groupBy { it.date }.mapValues { (_, rows) -> rows.maxBy { it.id } }
            val versions = historyByHabit[habit.id].orEmpty().sortedBy { it.effectiveFrom }
            buildList {
                var date = from
                var nextVersion = 0
                var activeVersion: HabitScheduleVersion? = null
                while (date < today) {
                    while (nextVersion < versions.size && versions[nextVersion].effectiveFrom <= date) {
                        activeVersion = versions[nextVersion++]
                    }
                    val log = byDate[date]
                    val blank = log == null || (!log.completed && log.value == 0 && log.durationMs == 0L && log.checklistState.values.none { it })
                    if (blank && isDue(habit, date, activeVersion ?: version(habit, date))) add(UnrecordedHabitDay(habit, date,
                        HabitEventRules.excepted(events, habit, date, versions)))
                    date = date.plusDays(1)
                }
            }
        }.sortedWith(compareByDescending<UnrecordedHabitDay> { it.date }.thenBy { it.habit.name })
    }

    fun pending(habits: List<Habit>, logs: List<HabitLog>, history: List<HabitScheduleVersion>,
        today: LocalDate, limit: Int = 3, events: List<HabitEvent> = emptyList()): List<PendingHabit> {
        require(limit >= 0)
        val byHabit = logs.groupBy { it.habitId }
        val versions = history.groupBy { it.habitId }
        return habits.asSequence().filterNot { it.archived }.mapNotNull { habit ->
            val from = if(habit.createdEpochDay==0L && !habit.creationDateKnown)
                byHabit[habit.id].orEmpty().minOfOrNull { it.date } ?: today
                else LocalDate.ofEpochDay(habit.createdEpochDay)
            if(from>today) return@mapNotNull null
            val dates = byHabit[habit.id].orEmpty().filter { it.date in from..today }
                .groupBy { it.date }.mapValues { (_, rows) -> rows.maxBy { it.id } }
            val timeline = versions[habit.id].orEmpty().sortedBy { it.effectiveFrom }
            val lastComplete = dates.values.filter { progress(it, versionOn(habit,it.date,timeline)) >= 1.0 }
                .maxOfOrNull { it.date }
            var date = lastComplete?.plusDays(1)?.coerceAtLeast(from) ?: from
            var total = 0.0
            var current = 0.0
            while (date <= today) {
                val v = versionOn(habit,date,timeline)
                if (isDue(habit,date,v)) {
                    val deficit = if (HabitEventRules.excepted(events, habit, date, timeline)) 0.0 else 1.0 - progress(dates[date],v)
                    total += deficit
                    if (date == today) current = deficit
                }
                date = date.plusDays(1)
            }
            if (total <= 1e-9) null else PendingHabit(habit,total,current,from,habit.creationDateKnown)
        }.sortedWith(compareByDescending<PendingHabit> { it.equivalentDays }.thenBy { it.habit.id })
            .take(limit).toList()
    }
}

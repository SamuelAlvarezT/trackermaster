package com.trackermaster.core.data.progress

import androidx.room.withTransaction
import com.trackermaster.core.data.mapper.toDomain
import com.trackermaster.core.data.mapper.toEntity
import com.trackermaster.core.data.mapper.toEpochMilli
import com.trackermaster.core.database.HabitDynamicGoalEntity
import com.trackermaster.core.database.TrackermasterDatabase
import com.trackermaster.core.domain.habits.DynamicDuration
import com.trackermaster.core.domain.habits.HabitProgressRules
import com.trackermaster.core.domain.habits.HabitEventRules
import com.trackermaster.core.data.repository.HabitEventRepository
import com.trackermaster.core.domain.model.Habit
import com.trackermaster.core.domain.model.HabitLog
import com.trackermaster.core.domain.model.ProgressType
import java.time.LocalDate
import javax.inject.Inject
import javax.inject.Singleton

/** Materializes each scheduled target once; already recorded targets are never recalculated. */
@Singleton
class HabitDynamicTargets @Inject constructor(private val db: TrackermasterDatabase) {
    suspend fun ensureAll(day: LocalDate) = db.withTransaction {
        db.habitDao().dynamicHabits().forEach { ensureInTransaction(it.toDomain(), day) }
    }

    /** Re-evaluate only an untouched target for today when an event is added or removed. */
    suspend fun reconcileTodayInTransaction(day: LocalDate) {
        val events = HabitEventRepository(db).all()
        for (entity in db.habitDao().dynamicHabits()) {
            val habit = entity.toDomain()
            val start = habit.dynamicStartEpochDay ?: continue
            val goals = db.habitDynamicGoalDao().forHabit(habit.id).filter { it.epochDay >= start }
            val current = goals.firstOrNull { it.epochDay == day.toEpochDay() } ?: continue
            val previous = goals.lastOrNull { it.epochDay < day.toEpochDay() } ?: continue
            if (current.reason == "EXISTING") continue
            val logEntity = db.habitLogDao().getForDate(habit.id, day.toEpochMilli()) ?: continue
            val log = logEntity.toDomain()
            if (log.completed || log.value != 0 || log.durationMs != 0L || log.checklistState.values.any { it }) continue
            val history = db.progressDao().history(habit.id).map { it.toDomain() }
            val priorDate = LocalDate.ofEpochDay(previous.epochDay)
            val priorLog = db.habitLogDao().getForDate(habit.id, priorDate.toEpochMilli())?.toDomain()
            val priorProgress = priorLog?.durationMs ?: 0L
            val exempt = HabitEventRules.excepted(events, habit, priorDate, history) &&
                HabitProgressRules.progress(priorLog, HabitProgressRules.versionOn(habit, priorDate, history)) < 1.0
            val min = habit.dynamicMinimumMinutes.toLong()
            val max = habit.dynamicMaximumMinutes.toLong()
            if (min < 1 || max < min || habit.dynamicAdjustmentPercent !in 0..200) continue
            val next = DynamicDuration.next(previous.targetMinutes, priorProgress, min, max, !exempt, habit.dynamicAdjustmentPercent)
            val target = next.nextMinutes.coerceIn(min, max)
            db.habitDynamicGoalDao().update(current.copy(targetMinutes=target,
                previousTargetMinutes=previous.targetMinutes, previousProgressMs=priorProgress,
                reason=if (exempt) "EXEMPTED" else next.reason.name))
            db.habitLogDao().update(logEntity.copy(targetDurationMsAtLog=target * 60_000L))
        }
    }

    suspend fun ensureInTransaction(habit: Habit, through: LocalDate) {
        val start = habit.dynamicStartEpochDay?.let(LocalDate::ofEpochDay) ?: return
        if (!habit.dynamicDurationEnabled || habit.archived || through < start ||
            habit.progressType !in listOf(ProgressType.TIMER, ProgressType.STOPWATCH)) return
        val minimum = habit.dynamicMinimumMinutes.toLong()
        val maximum = habit.dynamicMaximumMinutes.toLong()
        if (minimum < 1 || maximum < minimum || habit.dynamicInitialMinutes.toLong() !in minimum..maximum ||
            habit.dynamicAdjustmentPercent !in 0..200) return
        val dao = db.habitDynamicGoalDao()
        val saved = dao.forHabit(habit.id).filter { it.epochDay >= start.toEpochDay() }.associateBy { it.epochDay }
        val logs = db.habitLogDao().getAllForHabit(habit.id).map { it.toDomain() }.groupBy { it.date }
            .mapValues { (_, rows) -> rows.maxBy { it.id } }.toMutableMap()
        val history = db.progressDao().history(habit.id).map { it.toDomain() }
        val events = HabitEventRepository(db).all()
        var previous: HabitDynamicGoalEntity? = null
        var date = start
        while (date <= through) {
            val version = HabitProgressRules.versionOn(habit, date, history)
            if (HabitProgressRules.isDue(habit, date, version)) {
                val existingGoal = saved[date.toEpochDay()]
                if (existingGoal != null) {
                    previous = existingGoal
                } else {
                    val prior = previous
                    val priorProgress = prior?.let { logs[LocalDate.ofEpochDay(it.epochDay)]?.durationMs ?: 0L }
                    val exempt = prior?.let { prev ->
                        val priorDate = LocalDate.ofEpochDay(prev.epochDay)
                        HabitEventRules.excepted(events, habit, priorDate, history) &&
                            HabitProgressRules.progress(logs[priorDate], HabitProgressRules.versionOn(habit, priorDate, history)) < 1.0
                    } ?: false
                    val next = prior?.let { DynamicDuration.next(it.targetMinutes, priorProgress ?: 0L, minimum,
                        maximum, !exempt, habit.dynamicAdjustmentPercent) }
                    val existingLog = logs[date]
                    // A fixed target already recorded for today remains authoritative.
                    val minutes = existingLog?.targetDurationMsAtLog?.takeIf { it > 0 }?.let { (it + 59_999) / 60_000 }
                        ?: next?.nextMinutes?.coerceIn(minimum, maximum) ?: habit.dynamicInitialMinutes.toLong()
                    val goal = HabitDynamicGoalEntity(habit.id, date.toEpochDay(), minutes,
                        prior?.targetMinutes, priorProgress, if (existingLog?.targetDurationMsAtLog != null) "EXISTING" else if (exempt) "EXEMPTED" else next?.reason?.name ?: "INITIAL")
                    dao.insert(goal)
                    val target = minutes * 60_000L
                    if (existingLog == null) {
                        val log = HabitLog(habitId = habit.id, date = date, targetDurationMsAtLog = target,
                            progressTypeAtLog = version.progressType, targetCountAtLog = version.targetCount,
                            checklistSizeAtLog = version.checklistSize)
                        val id = db.habitLogDao().insert(log.toEntity())
                        logs[date] = log.copy(id = id)
                    } else if (existingLog.targetDurationMsAtLog == null) {
                        val log = existingLog.copy(targetDurationMsAtLog = target)
                        db.habitLogDao().update(log.toEntity())
                        logs[date] = log
                    }
                    previous = goal
                }
            }
            date = date.plusDays(1)
        }
    }
}

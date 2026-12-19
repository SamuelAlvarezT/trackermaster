package com.trackermaster.core.data.repository

import com.trackermaster.core.data.mapper.*
import com.trackermaster.core.database.dao.*
import com.trackermaster.core.domain.HabitScheduleLogic
import com.trackermaster.core.domain.model.*
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.YearMonth
import javax.inject.Inject
import javax.inject.Singleton
import android.content.Context
import androidx.room.withTransaction
import dagger.hilt.android.qualifiers.ApplicationContext
import com.trackermaster.core.database.TrackermasterDatabase
import com.trackermaster.core.data.money.MoneyRepository
import com.trackermaster.core.domain.money.*
import com.trackermaster.core.domain.habits.*
import com.trackermaster.core.data.progress.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.onEach

data class HabitDayUndo(val before: com.trackermaster.core.database.entity.HabitLogEntity?, val after: com.trackermaster.core.database.entity.HabitLogEntity)

@Singleton
class HabitRepository @Inject constructor(
    private val habitDao: HabitDao,
    private val habitLogDao: HabitLogDao,
    private val achievementDao: AchievementDao,
    private val database: TrackermasterDatabase,
    private val clock: ProgressClock,
    private val dynamicTargets: HabitDynamicTargets = HabitDynamicTargets(database),
    private val eventRepo: HabitEventRepository = HabitEventRepository(database),
) {
    private val progressDao get() = database.progressDao()
    fun observeDay() = clock.days().onEach { dynamicTargets.ensureAll(it) }
    fun observeActiveFocusHabitId(): Flow<Long?> = progressDao.observeRuntime().map { runtime ->
        runtime?.habitId?.takeIf { runtime.status == "RUNNING" || runtime.status == "PAUSED" }
    }
    fun observeEvents() = eventRepo.observe()
    suspend fun saveEvent(event: HabitEvent) = database.withTransaction {
        val id = eventRepo.save(event)
        dynamicTargets.reconcileTodayInTransaction(clock.today())
        id
    }
    suspend fun deleteEvent(id: Long) = database.withTransaction {
        eventRepo.delete(id)
        dynamicTargets.reconcileTodayInTransaction(clock.today())
    }
    fun observeDynamicGoal(habitId: Long, date: LocalDate): Flow<DynamicGoal?> =
        database.habitDynamicGoalDao().observe(habitId, date.toEpochDay()).map { goal ->
            goal?.let { DynamicGoal(it.targetMinutes, it.previousTargetMinutes, it.previousProgressMs, it.reason) }
        }
    fun observeScheduleHistory() = progressDao.observeHistory().map { rows -> rows.map { it.toDomain() } }
    fun observePendingHabits(): Flow<List<PendingHabit>> = combine(habitDao.observeAll(),
        progressDao.observeAllLogs(),progressDao.observeHistory(),clock.days(),eventRepo.observe()) { habits,logs,history,today,events ->
        HabitProgressRules.pending(habits.map { it.toDomain() },logs.map { it.toDomain() },history.map { it.toDomain() },today,events=events)
    }.flowOn(Dispatchers.Default)
    fun observeUnrecordedDays(): Flow<List<UnrecordedHabitDay>> = combine(habitDao.observeAll(),
        progressDao.observeAllLogs(), progressDao.observeHistory(), clock.days(),eventRepo.observe()) { habits, logs, history, today,events ->
        HabitProgressRules.unrecordedDays(habits.map { it.toDomain() }, logs.map { it.toDomain() }, history.map { it.toDomain() }, today,events)
    }.flowOn(Dispatchers.Default)
    suspend fun recordPastDay(habit: Habit, date: LocalDate, completed: Boolean) {
        require(date < clock.today())
        database.withTransaction {
            val existing = habitLogDao.getForDate(habit.id, date.toEpochMilli())?.toDomain()
            if (existing != null && (existing.completed || existing.value != 0 || existing.durationMs != 0L || existing.checklistState.values.any { it })) return@withTransaction
            val base = existing ?: HabitLog(habitId = habit.id, date = date)
            logHabit(habit, base.copy(completed = completed, value = if (completed) 1 else -1))
        }
    }
    suspend fun getHabit(id: Long): Habit? = habitDao.getById(id)?.toDomain()
    fun observeActiveHabits(): Flow<List<Habit>> =
        habitDao.observeActive().map { list -> list.map { it.toDomain() } }

    fun observeArchivedHabits(): Flow<List<Habit>> =
        habitDao.observeArchived().map { list -> list.map { it.toDomain() } }

    fun observeTodayHabits(date: LocalDate = LocalDate.now()): Flow<List<Pair<Habit, HabitLog?>>> =
        combine(observeActiveHabits(), habitLogDao.observeByDate(date.toEpochMilli())) { habits, logs ->
            habits.filter { HabitScheduleLogic.isDueOnDate(it, date) }.map { h ->
                h to logs.find { it.habitId == h.id }?.toDomain()
            }
        }

    fun observeActiveHabitsWithLogs(since: LocalDate): Flow<List<Pair<Habit, List<HabitLog>>>> =
        combine(observeActiveHabits(), habitLogDao.observeLogsSince(since.toEpochMilli())) { habits, logs ->
            habits.map { habit ->
                val habitLogs = logs.filter { it.habitId == habit.id }.map { it.toDomain() }
                habit to habitLogs
            }
        }

    fun observeArchivedHabitsWithLogs(since: LocalDate): Flow<List<Pair<Habit, List<HabitLog>>>> =
        combine(observeArchivedHabits(), habitLogDao.observeLogsSince(since.toEpochMilli())) { habits, logs ->
            habits.map { habit ->
                val habitLogs = logs.filter { it.habitId == habit.id }.map { it.toDomain() }
                habit to habitLogs
            }
        }

    suspend fun updateHabitsOrder(habits: List<Habit>) = database.withTransaction {
        habits.forEachIndexed { index, habit ->
            habitDao.updateSortOrder(habit.id,index)
        }
    }

    suspend fun archiveHabit(habitId: Long, archive: Boolean) = database.withTransaction {
        habitDao.getById(habitId)?.let { entity ->
            dynamicTargets.ensureInTransaction(entity.toDomain(), clock.today().minusDays(1))
            val changed=entity.copy(archived=archive)
            habitDao.update(changed)
            progressDao.saveHistory(HabitProgressRules.version(changed.toDomain(),clock.today()).toEntity())
            dynamicTargets.ensureInTransaction(changed.toDomain(), clock.today())
        }
    }

    suspend fun deleteHabit(habit: Habit) = database.withTransaction {
        database.habitDynamicGoalDao().deleteForHabit(habit.id)
        habitDao.delete(habit.toEntity())
    }

    fun observeHabitLogs(habitId: Long): Flow<List<HabitLog>> =
        habitLogDao.observeByHabit(habitId).map { logs ->
            logs.map { it.toDomain() }
        }

    fun observeCompletionsCount(habitId: Long): Flow<Int> =
        habitLogDao.observeByHabit(habitId).map { logs ->
            logs.count { it.completed }
        }

    suspend fun saveHabit(habit: Habit): Long = database.withTransaction {
        val old=habitDao.getById(habit.id)
        if (old != null) dynamicTargets.ensureInTransaction(old.toDomain(), clock.today().minusDays(1))
        if (habit.dynamicDurationEnabled) {
            require(habit.progressType in listOf(ProgressType.TIMER, ProgressType.STOPWATCH))
            require(habit.dynamicMinimumMinutes in 1..720 && habit.dynamicMaximumMinutes in habit.dynamicMinimumMinutes..720)
            require(habit.dynamicInitialMinutes in habit.dynamicMinimumMinutes..habit.dynamicMaximumMinutes)
            require(habit.dynamicAdjustmentPercent in 0..200)
        }
        val dynamicStart = if (!habit.dynamicDurationEnabled) null else if (old?.dynamicDurationEnabled == true)
            old.dynamicStartEpochDay ?: clock.today().toEpochDay() else clock.today().toEpochDay()
        val configured = habit.copy(dynamicStartEpochDay = dynamicStart)
        val changed=if (old==null) configured.copy(createdEpochDay=clock.today().toEpochDay(),creationDateKnown=true,
            sortOrder=habitDao.observeAll().first().size) else configured.copy(createdEpochDay=old.createdEpochDay,
            creationDateKnown=old.creationDateKnown,sortOrder=old.sortOrder,archived=old.archived)
        val id=if (old==null) habitDao.insert(changed.toEntity()) else { habitDao.update(changed.toEntity());habit.id }
        val version=HabitProgressRules.version(changed.copy(id=id),clock.today())
        val last=progressDao.history(id).lastOrNull()?.toDomain()
        if (last==null || last.copy(effectiveFrom=version.effectiveFrom)!=version) progressDao.saveHistory(version.toEntity())
        dynamicTargets.ensureInTransaction(changed.copy(id = id), clock.today())
        id
    }

    suspend fun logHabit(habit: Habit, log: HabitLog) {
        database.withTransaction {
            val existing=habitLogDao.getForDate(habit.id,log.date.toEpochMilli())
            val current=habitDao.getById(habit.id)?.toDomain() ?: return@withTransaction
            val history=progressDao.history(habit.id).map { it.toDomain() }
            val version=HabitProgressRules.versionOn(current,log.date,history)
            val targetKnown=log.date==clock.today() || history.any { it.effectiveFrom<=log.date }
            val timed=version.progressType==ProgressType.TIMER || version.progressType==ProgressType.STOPWATCH
            val stamped=log.copy(habitId=habit.id,
                targetDurationMsAtLog=existing?.targetDurationMsAtLog ?: log.targetDurationMsAtLog ?: version.targetDurationMs.takeIf { timed && targetKnown },
                targetCountAtLog=existing?.targetCountAtLog ?: log.targetCountAtLog ?: version.targetCount.takeIf { targetKnown },
                progressTypeAtLog=existing?.progressTypeAtLog?.let { ProgressType.valueOf(it) } ?: log.progressTypeAtLog ?: version.progressType.takeIf { targetKnown },
                checklistSizeAtLog=existing?.checklistSizeAtLog ?: log.checklistSizeAtLog ?: version.checklistSize.takeIf { targetKnown },
                completionSource=if (!log.completed && log.completionSource == "manual_uncomplete") "manual_uncomplete"
                    else if (log.completed && (!timed || log.durationMs<version.targetDurationMs)) "manual" else "measured")
            if (existing==null) habitLogDao.insert(stamped.toEntity()) else habitLogDao.update(stamped.copy(id=existing.id).toEntity())
        }
        checkAchievements(habit.id)
    }

    suspend fun toggleCheckbox(habit: Habit, date: LocalDate = LocalDate.now()) {
        val existing = habitLogDao.getForDate(habit.id, date.toEpochMilli())
        val completed = existing?.completed != true
        logHabit(habit, HabitLog(
            id = existing?.id ?: 0,
            habitId = habit.id,
            date = date,
            completed = completed,
            value = if (completed) 1 else 0,
        ))
    }

    suspend fun toggleHabitDayState(habit: Habit, date: LocalDate) {
        val existing = habitLogDao.getForDate(habit.id, date.toEpochMilli())?.toDomain()
        val base = existing ?: HabitLog(habitId = habit.id, date = date)
        val nextLog = when {
            existing != null && HabitScheduleLogic.isLogComplete(existing) -> base.copy(completed = false, value = 1, completionSource = "manual_uncomplete")
            existing == null || (!existing.completed && existing.value == 0) -> base.copy(completed = true, value = 1)
            existing.value > 0 -> base.copy(completed = false, value = -1)
            else -> base.copy(completed = false, value = 0)
        }
        // Preserve measured Focus / timer progress while changing the manual status.
        logHabit(habit, nextLog)
    }

    /** Capture both versions in the same transaction so undo cannot overwrite later progress. */
    suspend fun completeDayWithUndo(habit: Habit, date: LocalDate): HabitDayUndo? = database.withTransaction {
        val before = habitLogDao.getForDate(habit.id, date.toEpochMilli())
        val previous = before?.toDomain()
        if (previous != null && (previous.completed || previous.value < 0)) return@withTransaction null
        val base = previous ?: HabitLog(habitId = habit.id, date = date)
        logHabit(habit, base.copy(completed = true, value = base.value.coerceAtLeast(1)))
        val after = habitLogDao.getForDate(habit.id, date.toEpochMilli()) ?: return@withTransaction null
        HabitDayUndo(before, after)
    }

    suspend fun undoDayChange(change: HabitDayUndo): Boolean = database.withTransaction {
        val after = change.after
        val current = habitLogDao.getForDate(after.habitId, after.dateEpoch)
        if (current != after) return@withTransaction false
        if (change.before == null) habitLogDao.delete(after) else habitLogDao.update(change.before)
        true
    }

    fun streakFor(habitId: Long): Flow<StreakInfo> =
        combine(habitLogDao.observeByHabit(habitId), eventRepo.observe(), progressDao.observeHistory()) { logs, events, rows ->
            val habit = habitDao.getById(habitId)?.toDomain() ?: return@combine StreakInfo(0, 0)
            val history = rows.map { it.toDomain() }
            val excluded = events.flatMap { it.dates }.filter { HabitEventRules.excepted(events, habit, it, history) }.toSet()
            HabitScheduleLogic.calculateStreak(habit, logs.map { it.toDomain() }, exemptDays = excluded, history = history)
        }

    suspend fun getHeatmapData(habitId: Long, year: Int): Map<LocalDate, Int> {
        val logs = habitLogDao.getAllForHabit(habitId).map { it.toDomain() }
        return logs.filter { it.date.year == year }.associate { it.date to if (HabitScheduleLogic.isLogComplete(it)) 1 else 0 }
    }

    private suspend fun checkAchievements(habitId: Long) {
        val habit = habitDao.getById(habitId)?.toDomain() ?: return
        val logs = habitLogDao.getAllForHabit(habitId).map { it.toDomain() }
        val events = eventRepo.all()
        val history = progressDao.history(habit.id).map { it.toDomain() }
        val excluded = events.flatMap { it.dates }.filter { HabitEventRules.excepted(events, habit, it, history) }.toSet()
        val streak = HabitScheduleLogic.calculateStreak(habit, logs, exemptDays = excluded, history = history)
        listOf(7 to "streak_7", 30 to "streak_30", 100 to "streak_100").forEach { (days, type) ->
            if (streak.best >= days && achievementDao.countByType(type, habitId) == 0) {
                achievementDao.insert(
                    com.trackermaster.core.database.entity.AchievementEntity(
                        type = type,
                        title = "$days day streak!",
                        unlockedAtEpoch = LocalDateTime.now().toEpochMilli(),
                        relatedId = habitId,
                    )
                )
            }
        }
    }

    fun observeAchievements(): Flow<List<Achievement>> =
        achievementDao.observeAll().map { it.map { e -> e.toDomain() } }
}

@Singleton
class MoodRepository @Inject constructor(
    private val moodDao: MoodDao,
    private val habitLogDao: HabitLogDao,
    private val habitDao: HabitDao,
) {
    fun observeEntries(): Flow<List<MoodEntry>> =
        moodDao.observeEntries().map { it.map { e -> e.toDomain() } }

    suspend fun logMood(level: Int, note: String = "", tagIds: List<Long> = emptyList()) {
        moodDao.insertEntry(
            com.trackermaster.core.database.entity.MoodEntryEntity(
                timestampEpoch = LocalDateTime.now().toEpochMilli(),
                level = level,
                note = note,
                tagIdsJson = tagIds.joinToString(","),
            )
        )
    }

    fun calendarForMonth(month: YearMonth): Flow<Map<LocalDate, Int>> =
        observeEntries().map { entries ->
            entries.filter {
                YearMonth.from(it.timestamp) == month
            }.groupBy { it.timestamp.toLocalDate() }
                .mapValues { (_, list) -> list.maxByOrNull { it.timestamp }!!.level }
        }

    suspend fun moodHabitCorrelation(): List<MoodHabitCorrelation> {
        val habits = habitDao.observeActive().first()
        val from = LocalDate.now().minusMonths(3).toEpochMilli()
        val to = LocalDate.now().plusDays(1).toEpochMilli()
        val moods = moodDao.getBetween(from, to).map { it.toDomain() }
        return habits.map { habit ->
            val habitLogs = habitLogDao.getAllForHabit(habit.id).map { it.toDomain() }
            val completedDates = habitLogs.filter { HabitScheduleLogic.isLogComplete(it) }.map { it.date }.toSet()
            val withHabit = moods.filter { m ->
                val d = m.timestamp.toLocalDate()
                d in completedDates || d.minusDays(1) in completedDates || d.plusDays(1) in completedDates
            }
            val without = moods.filter { m ->
                val d = m.timestamp.toLocalDate()
                d !in completedDates && d.minusDays(1) !in completedDates && d.plusDays(1) !in completedDates
            }
            MoodHabitCorrelation(
                habitId = habit.id,
                habitName = habit.name,
                avgMoodWithHabit = if (withHabit.isEmpty()) 0.0 else withHabit.map { it.level }.average(),
                avgMoodWithoutHabit = if (without.isEmpty()) 0.0 else without.map { it.level }.average(),
            )
        }
    }
}

@Singleton
class ExpenseRepository @Inject constructor(
    private val expenseDao: ExpenseDao,
    private val moneyRepository: MoneyRepository,
    private val database: TrackermasterDatabase,
    @ApplicationContext private val context: Context,
) {
    fun observeAccounts(): Flow<List<Account>> = expenseDao.observeAccounts().map { it.map { a -> a.toDomain() } }
    fun observeCategories(): Flow<List<ExpenseCategory>> = expenseDao.observeCategories().map { it.map { it.toDomain() } }
    fun observeTransactions(): Flow<List<Transaction>> = moneyRepository.observeMovements().map { rows ->
        rows.filter { it.transferId == null }.map {
            Transaction(it.id, it.accountId, it.amount.decimal.toDouble(), TransactionType.valueOf(it.direction.name),
                it.categoryId ?: 0, it.date, it.note, it.attachmentPath)
        }
    }
    fun observeBudgets(): Flow<List<Budget>> = expenseDao.observeBudgets().map { it.map { it.toDomain() } }

    fun balancesByCurrency(): Flow<List<Money>> = moneyRepository.observeSnapshot().map { it.currencies }

    /** Compatibility for the unchanged lock-screen UI: a single COP balance, never mixed currencies. */
    fun totalBalance(currencyCode: String = "COP"): Flow<Double> = balancesByCurrency().map { amounts ->
        amounts.firstOrNull { it.currencyCode == currencyCode }?.decimal?.toDouble() ?: 0.0
    }

    suspend fun addAccount(account: Account): Long {
        val initial = Money.fromDecimal(java.math.BigDecimal.valueOf(account.initialBalance), account.currencyCode)
        return if (account.id == 0L) moneyRepository.createAccount(account.name, account.type, initial, 2) else {
            moneyRepository.updateAccountDetails(account.id, account.name, account.type, initial)
            account.id
        }
    }
    suspend fun addTransaction(tx: Transaction): Long = database.withTransaction {
        val account = requireNotNull(database.moneyDao().account(tx.accountId))
        moneyRepository.record(MoneyMovement(id = tx.id, accountId = tx.accountId,
            amount = Money.fromDecimal(java.math.BigDecimal.valueOf(tx.amount), account.currencyCode),
            direction = MoneyDirection.valueOf(tx.type.name), date = tx.date, spaceId = account.spaceId,
            categoryId = tx.categoryId, note = tx.note, attachmentPath = tx.imageUri))
    }

    suspend fun seedDefaultCategories() = database.withTransaction {
        if (expenseDao.observeCategories().first().isEmpty()) {
            listOf(com.trackermaster.core.data.R.string.money_category_food,
                com.trackermaster.core.data.R.string.money_category_transport,
                com.trackermaster.core.data.R.string.money_category_shopping,
                com.trackermaster.core.data.R.string.money_category_bills,
                com.trackermaster.core.data.R.string.money_category_salary).forEachIndexed { i, resource ->
                expenseDao.insertCategory(
                    com.trackermaster.core.database.entity.ExpenseCategoryEntity(
                        name = context.getString(resource),
                        isIncome = i == 4,
                        colorArgb = listOf(0xFFE57373, 0xFF64B5F6, 0xFF81C784, 0xFFFFB74D, 0xFF4DB6AC)[i].toInt(),
                    )
                )
            }
        }
        if (expenseDao.observeAccounts().first().isEmpty()) {
            moneyRepository.createAccount(context.getString(com.trackermaster.core.data.R.string.money_default_account),
                AccountType.CHECKING, Money(0, "COP"), 2)
        }
    }
}

private fun ExpenseCategory.toEntity() = com.trackermaster.core.database.entity.ExpenseCategoryEntity(
    id, name, isIncome, colorArgb
)

private fun Budget.toEntity() = com.trackermaster.core.database.entity.BudgetEntity(
    id, categoryId, limitAmount, period, alertThresholdPercent
)

@Singleton
class FocusRepository @Inject constructor(
    private val focusDao: FocusDao,
) {
    fun observeSessions(): Flow<List<FocusSession>> =
        focusDao.observeSessions().map { it.map { s -> s.toDomain() } }

    suspend fun startSession(category: FocusCategoryType, plannedMinutes: Int): Long =
        focusDao.insert(
            com.trackermaster.core.database.entity.FocusSessionEntity(
                category = category.name,
                plannedMinutes = plannedMinutes,
                startedAtEpoch = System.currentTimeMillis(),
            )
        )

    suspend fun completeSession(id: Long, actualSeconds: Int) {
        val sessions = focusDao.observeSessions().first()
        val s = sessions.find { it.id == id } ?: return
        focusDao.update(
            s.copy(
                actualSeconds = actualSeconds,
                actualDurationMs = actualSeconds.coerceAtLeast(0)*1000L,
                completed = true,
                completedAtEpoch = LocalDateTime.now().toEpochMilli(),
            )
        )
    }

    suspend fun stopSession(id: Long, actualSeconds: Int, completed: Boolean = false) {
        val sessions = focusDao.observeSessions().first()
        val s = sessions.find { it.id == id } ?: return
        focusDao.update(
            s.copy(
                actualSeconds = actualSeconds,
                actualDurationMs = actualSeconds.coerceAtLeast(0)*1000L,
                completed = completed,
                completedAtEpoch = LocalDateTime.now().toEpochMilli(),
            )
        )
    }

    fun weeklyFocusScore(): Flow<Int> = observeSessions().map { sessions ->
        val weekAgo = LocalDateTime.now().minusDays(7)
        HabitScheduleLogic.calculateFocusScore(
            sessions.filter { (it.completedAt ?: it.startedAt)?.isAfter(weekAgo) == true }
        )
    }
}

@Singleton
class DashboardRepository @Inject constructor(
    private val habitRepository: HabitRepository,
    private val moodRepository: MoodRepository,
    private val expenseRepository: ExpenseRepository,
    private val focusRepository: FocusRepository,
    private val journalRepository: JournalRepository,
) {
    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    fun observeSummary(): Flow<DashboardSummary> = habitRepository.observeDay().flatMapLatest { today ->
        combine(
            habitRepository.observeTodayHabits(today),
            moodRepository.observeEntries(),
            expenseRepository.balancesByCurrency(),
            focusRepository.weeklyFocusScore(),
            journalRepository.writingStreak(),
        ) { todayHabits, moods, balance, focusScore, journalStreak ->
            DashboardSummary(
                habitTime = com.trackermaster.core.domain.habits.habitTimeSummary(todayHabits),
                habitsDueToday = todayHabits.size,
                habitsCompletedToday = todayHabits.count { (_, log) -> log != null && HabitScheduleLogic.isLogComplete(log) },
                latestMoodLevel = moods.firstOrNull()?.level,
                totalBalance = balance.firstOrNull { it.currencyCode == "COP" }?.decimal?.toDouble() ?: 0.0,
                balancesByCurrency = balance,
                focusScoreWeek = focusScore,
                journalStreak = journalStreak,
            )
        }
    }
}

@Singleton
class TaskRepository @Inject constructor(
    private val taskDao: TaskDao,
    private val database: TrackermasterDatabase,
) {
    fun observeTasks(): Flow<List<Task>> =
        observeAllTasks().map { tasks -> tasks.filterNot { it.archived } }

    fun observeAllTasks(): Flow<List<Task>> =
        taskDao.observeTasks().map { list -> list.map { it.toDomain() } }

    suspend fun insertTask(task: Task): Long =
        taskDao.insert(task.toEntity())

    suspend fun toggleTask(task: Task) =
        taskDao.setCompletion(task.id,!task.completed,if (!task.completed) System.currentTimeMillis() else null)

    suspend fun updateTask(task: Task) =
        taskDao.update(task.toEntity())

    suspend fun updateDetails(task: Task) =
        taskDao.updateDetails(task.id,task.title,task.priority,task.project,task.area,task.estimatedMinutes)

    suspend fun setArchived(id: Long,archived: Boolean) = taskDao.setArchived(id,archived)

    suspend fun editSubtasks(id: Long,edit: (List<SubTask>) -> List<SubTask>) = database.withTransaction {
        val task = taskDao.taskById(id)?.toDomain() ?: return@withTransaction
        val updated = edit(task.subtasks)
        if (updated != task.subtasks) taskDao.update(task.copy(subtasks=updated).toEntity())
    }

    suspend fun setPlannedDate(id: Long, day: String?) = taskDao.setPlannedDate(id, day)
    suspend fun setPlannedTime(id: Long, minutes: Int?) {
        require(minutes == null || minutes in 0..1439)
        taskDao.setPlannedTime(id, minutes)
    }

    suspend fun deleteTask(task: Task) =
        taskDao.delete(task.toEntity())
}


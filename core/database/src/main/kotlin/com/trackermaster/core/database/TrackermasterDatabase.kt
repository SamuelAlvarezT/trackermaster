package com.trackermaster.core.database

import androidx.room.Database
import androidx.room.RoomDatabase
import com.trackermaster.core.database.dao.*
import com.trackermaster.core.database.entity.*

@Database(
    entities = [
        ReadingBook::class, ReadingNote::class, ReadingSession::class, ReadingHabit::class,
        ReadingBookState::class, ReadingBookmark::class,
        LifeGoalEntity::class, LifeGoalVersionEntity::class, LifeReviewEntity::class, JournalVersionEntity::class, JournalContributionEntity::class,
        AssistantCommandReceipt::class,
        CloudRecordVersion::class,
        CloudSyncOperation::class,
        CloudSyncState::class,
        HabitScheduleEntity::class,
        FocusRuntimeEntity::class,
        FocusHabitContributionEntity::class,
        HabitEntity::class, HabitDetailStep::class, HabitDetailMark::class, HabitDetailNote::class, HabitTaskLink::class,
        HabitDynamicGoalEntity::class,
        HabitEventEntity::class, HabitEventDateEntity::class, HabitEventExclusionEntity::class,
        JournalTemplateEntity::class, JournalTemplateEntryEntity::class,
        HabitLogEntity::class,
        MoodEntryEntity::class,
        MoodTagEntity::class,
        AccountEntity::class,
        ExpenseCategoryEntity::class,
        TransactionEntity::class,
        BudgetEntity::class,
        ExchangeRateEntity::class,
        FocusSessionEntity::class,
        JournalEntryEntity::class,
        AttachmentEntity::class,
        AchievementEntity::class,
        TaskEntity::class,
        MoneySpaceEntity::class,
        MoneyPocketEntity::class,
        MoneyTransferEntity::class,
        MoneyReceiptEntity::class,
        MoneyGroupEntity::class, MoneyGroupMemberEntity::class,
        MoneyPlanEntity::class,
        MoneyPlanOccurrenceEntity::class,
        MoneyPlanningAlertEntity::class,
        MoneyDebtEntity::class,
        DebtPaymentEntity::class,
        SavingsGoalEntity::class,
        MoneyInvestmentEntity::class,
        MoneyInvestmentEventEntity::class,
    ],
    version = 23,
    exportSchema = true,
)
abstract class TrackermasterDatabase : RoomDatabase() {
    abstract fun habitDetailDao(): HabitDetailDao
    abstract fun readingDao(): ReadingDao
    abstract fun journalEventsDao(): JournalEventsDao
    abstract fun habitDynamicGoalDao(): HabitDynamicGoalDao
    abstract fun lifeDao(): LifeDao
    abstract fun progressDao(): ProgressDao
    abstract fun habitDao(): HabitDao
    abstract fun habitLogDao(): HabitLogDao
    abstract fun moodDao(): MoodDao
    abstract fun expenseDao(): ExpenseDao
    abstract fun focusDao(): FocusDao
    abstract fun journalDao(): JournalDao
    abstract fun achievementDao(): AchievementDao
    abstract fun taskDao(): TaskDao
    abstract fun moneyDao(): MoneyDao
    abstract fun moneyReceiptDao(): MoneyReceiptDao
    abstract fun moneyGroupDao(): MoneyGroupDao
    abstract fun moneyPlanningDao(): MoneyPlanningDao
    abstract fun moneyCommitmentDao(): MoneyCommitmentDao
    abstract fun moneyInvestmentDao(): MoneyInvestmentDao
}

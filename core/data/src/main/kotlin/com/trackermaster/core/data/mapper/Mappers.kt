package com.trackermaster.core.data.mapper

import com.trackermaster.core.database.entity.*
import com.trackermaster.core.domain.model.*
import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId

private fun encodeList(items: List<String>) = items.joinToString("\u001E")
private fun decodeList(raw: String): List<String> = if (raw.isBlank()) emptyList() else raw.split("\u001E")
private const val SUBTASK_SEP = "\u001E"
private const val SUBTASK_FIELD_SEP = "\u001F"
private fun encodeSubtasks(items: List<SubTask>): String =
    items.joinToString(SUBTASK_SEP) {
        val base = "${it.title.replace(SUBTASK_SEP, " ").replace(SUBTASK_FIELD_SEP, " ")}$SUBTASK_FIELD_SEP${it.completed}"
        listOf(base, if (it.generated) "ai" else "", it.stableId,
            it.completedAtEpoch?.toString().orEmpty(), it.estimatedMinutes?.toString().orEmpty())
            .joinToString(SUBTASK_FIELD_SEP)
    }
private fun decodeSubtasks(raw: String): List<SubTask> = if (raw.isBlank()) emptyList() else raw.split(SUBTASK_SEP).mapIndexedNotNull { index, rawItem ->
    val parts = rawItem.split(SUBTASK_FIELD_SEP)
    parts.firstOrNull()?.takeIf { title -> title.isNotBlank() }?.let { title ->
        SubTask(title, parts.getOrNull(1).toBoolean(), parts.getOrNull(2) == "ai",
            parts.getOrNull(3)?.takeIf { it.isNotBlank() } ?: "legacy-$index", parts.getOrNull(4)?.toLongOrNull(),
            parts.getOrNull(5)?.toIntOrNull()?.takeIf { it in 1..1440 })
    }
}
private fun decodeLongList(raw: String): List<Long> = if (raw.isBlank()) emptyList() else raw.split(",").mapNotNull { it.toLongOrNull() }
private fun encodeMap(map: Map<String, Boolean>) = map.entries.joinToString("\u001E") { "${it.key}=${it.value}" }
private fun decodeMap(raw: String): Map<String, Boolean> = if (raw.isBlank()) emptyMap() else raw.split("\u001E").mapNotNull {
    val p = it.split("="); if (p.size == 2) p[0] to p[1].toBoolean() else null
}.toMap()

fun Long.toLocalDate(): LocalDate =
    Instant.ofEpochMilli(this).atZone(ZoneId.systemDefault()).toLocalDate()

fun LocalDate.toEpochMilli(): Long =
    atStartOfDay(ZoneId.systemDefault()).toInstant().toEpochMilli()

fun Long.toLocalDateTime(): LocalDateTime =
    Instant.ofEpochMilli(this).atZone(ZoneId.systemDefault()).toLocalDateTime()

fun LocalDateTime.toEpochMilli(): Long =
    atZone(ZoneId.systemDefault()).toInstant().toEpochMilli()

fun HabitEntity.toDomain(): Habit = Habit(
    id = id,
    name = name,
    progressType = ProgressType.valueOf(progressType),
    scheduleType = ScheduleType.valueOf(scheduleType),
    scheduleDaysBitmask = scheduleDaysBitmask,
    targetCount = targetCount,
    targetDurationMs = targetDurationMs,
    checklistItems = decodeList(checklistItemsJson),
    colorArgb = colorArgb,
    reminderHour = reminderHour,
    reminderMinute = reminderMinute,
    archived = archived,
    description = description,
    sortOrder = sortOrder,
    createdEpochDay = createdEpochDay,
    creationDateKnown = creationDateKnown,
    dynamicDurationEnabled = dynamicDurationEnabled,
    dynamicInitialMinutes = dynamicInitialMinutes,
    dynamicMinimumMinutes = dynamicMinimumMinutes,
    dynamicMaximumMinutes = dynamicMaximumMinutes,
    dynamicAdjustmentPercent = dynamicAdjustmentPercent,
    dynamicStartEpochDay = dynamicStartEpochDay,
)

fun Habit.toEntity(): HabitEntity = HabitEntity(
    id = id,
    name = name,
    progressType = progressType.name,
    scheduleType = scheduleType.name,
    scheduleDaysBitmask = scheduleDaysBitmask,
    targetCount = targetCount,
    targetDurationMs = targetDurationMs,
    checklistItemsJson = encodeList(checklistItems),
    colorArgb = colorArgb,
    reminderHour = reminderHour,
    reminderMinute = reminderMinute,
    archived = archived,
    description = description,
    sortOrder = sortOrder,
    createdEpochDay = createdEpochDay,
    creationDateKnown = creationDateKnown,
    dynamicDurationEnabled = dynamicDurationEnabled,
    dynamicInitialMinutes = dynamicInitialMinutes,
    dynamicMinimumMinutes = dynamicMinimumMinutes,
    dynamicMaximumMinutes = dynamicMaximumMinutes,
    dynamicAdjustmentPercent = dynamicAdjustmentPercent,
    dynamicStartEpochDay = dynamicStartEpochDay,
)

fun HabitLogEntity.toDomain(): HabitLog = HabitLog(
    id = id,
    habitId = habitId,
    date = dateEpoch.toLocalDate(),
    value = value,
    durationMs = durationMs,
    checklistState = decodeMap(checklistStateJson),
    completed = completed,
    targetDurationMsAtLog = targetDurationMsAtLog,
    completionSource = completionSource,
    progressTypeAtLog = progressTypeAtLog?.let { ProgressType.valueOf(it) },
    targetCountAtLog = targetCountAtLog,
    checklistSizeAtLog = checklistSizeAtLog,
)

fun HabitLog.toEntity(): HabitLogEntity = HabitLogEntity(
    id = id,
    habitId = habitId,
    dateEpoch = date.toEpochMilli(),
    value = value,
    durationMs = durationMs,
    checklistStateJson = encodeMap(checklistState),
    completed = completed,
    targetDurationMsAtLog = targetDurationMsAtLog,
    completionSource = completionSource,
    progressTypeAtLog = progressTypeAtLog?.name,
    targetCountAtLog = targetCountAtLog,
    checklistSizeAtLog = checklistSizeAtLog,
)

fun MoodEntryEntity.toDomain(): MoodEntry = MoodEntry(
    id = id,
    timestamp = timestampEpoch.toLocalDateTime(),
    level = level,
    note = note,
    tagIds = decodeLongList(tagIdsJson),
)

fun MoodTagEntity.toDomain(): MoodTag = MoodTag(id, name, colorArgb)

fun AccountEntity.toDomain(): Account = Account(id, name, AccountType.valueOf(type), currencyCode,
    com.trackermaster.core.domain.money.Money(initialBalanceMinor, currencyCode.uppercase(java.util.Locale.ROOT)).decimal.toDouble())

fun ExpenseCategoryEntity.toDomain(): ExpenseCategory = ExpenseCategory(id, name, isIncome, colorArgb)

fun TransactionEntity.toDomain(currencyCode: String): Transaction = Transaction(
    id, accountId, com.trackermaster.core.domain.money.Money(amountMinor, currencyCode).decimal.toDouble(), TransactionType.valueOf(type),
    categoryId, LocalDate.ofEpochDay(dateEpochDay), note, imageUri
)

fun BudgetEntity.toDomain(): Budget = Budget(id, categoryId, limitAmount, period, alertThresholdPercent)

fun FocusSessionEntity.toDomain(): FocusSession = FocusSession(
    id, FocusCategoryType.valueOf(category), plannedMinutes, actualSeconds,
    completedAtEpoch?.toLocalDateTime(), completed, habitId, actualDurationMs, startedAtEpoch?.toLocalDateTime(), habitName,
    activityKey?.let { key ->
        val day = agendaDay?.let { runCatching { LocalDate.parse(it) }.getOrNull() } ?: return@let null
        val title = activityTitle ?: return@let null
        val estimate = activityEstimate ?: return@let null
        val reserved = activityReserved ?: return@let null
        FocusActivity(key, title, day, estimate, reserved)
    },
)

fun JournalEntryEntity.toDomain(): JournalEntry = JournalEntry(
    id, title, richTextHtml, createdAtEpoch.toLocalDateTime(), updatedAtEpoch.toLocalDateTime(), moodLevel,
    kind=kind, contentDate=contentEpochDay?.let { LocalDate.ofEpochDay(it) } ?: createdAtEpoch.toLocalDate(),
    tags=tags, emotions=emotions, lucid=lucid, habitId=habitId, contribution=contribution, deletedAt=deletedAt
)

fun AttachmentEntity.toDomain(): Attachment = Attachment(id, entryId, path, mimeType)

fun Attachment.toEntity(): AttachmentEntity = AttachmentEntity(id, entryId, path, mimeType)

fun AchievementEntity.toDomain(): Achievement = Achievement(
    id, type, title, unlockedAtEpoch.toLocalDateTime(), relatedId
)

fun TaskEntity.toDomain(): Task = Task(
    id = id,
    title = title,
    completed = completed,
    createdAt = createdAtEpoch.toLocalDateTime(),
    subtasks = decodeSubtasks(subtasksJson),
    plannedDate = plannedDate,
    completedAtEpoch = completedAtEpoch,
    cancelledAtEpoch = cancelledAtEpoch,
    archived = archived,
    plannedTimeMinutes = plannedTimeMinutes,
    priority = priority, project = project, area = area, estimatedMinutes = estimatedMinutes, impact = impact, importance = importance,
    prerequisiteIds = TaskDependencies.decode(prerequisiteIds),
)

fun Task.toEntity(): TaskEntity = TaskEntity(
    id = id,
    title = title,
    completed = completed,
    createdAtEpoch = createdAt.toEpochMilli(),
    subtasksJson = encodeSubtasks(subtasks),
    plannedDate = plannedDate,
    completedAtEpoch = completedAtEpoch,
    cancelledAtEpoch = cancelledAtEpoch,
    archived = archived,
    plannedTimeMinutes = plannedTimeMinutes,
    priority = priority, project = project, area = area, estimatedMinutes = estimatedMinutes, impact = impact, importance = importance,
    prerequisiteIds = prerequisiteIds.takeIf { it.isNotEmpty() }?.joinToString(","),
)


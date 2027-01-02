package com.trackermaster.feature.habits

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.trackermaster.core.domain.model.Habit
import com.trackermaster.core.domain.model.HabitLog
import com.trackermaster.core.domain.model.ProgressType
import com.trackermaster.core.domain.model.ScheduleType
import com.trackermaster.core.domain.habits.HabitEvent
import com.trackermaster.core.domain.habits.HabitEventRules
import com.trackermaster.core.domain.habits.HabitScheduleVersion
import com.trackermaster.feature.habits.R
import java.time.LocalDate

class DragDropState(
    val lazyListState: LazyListState,
    private val onSwap: (Int, Int) -> Unit,
    private val onDragEnd: () -> Unit
) {
    var draggedIndex by mutableStateOf<Int?>(null)
    var dragOffset by mutableStateOf(0f)

    fun onDragStart(offset: Offset) {
        lazyListState.layoutInfo.visibleItemsInfo
            .firstOrNull { item ->
                offset.y.toInt() in item.offset..(item.offset + item.size)
            }?.let { item ->
                draggedIndex = item.index
                dragOffset = 0f
            }
    }

    fun onDrag(change: Offset) {
        val index = draggedIndex ?: return
        dragOffset += change.y

        val draggedItemInfo = lazyListState.layoutInfo.visibleItemsInfo.firstOrNull { it.index == index } ?: return
        val currentOffset = draggedItemInfo.offset + dragOffset

        val targetItem = lazyListState.layoutInfo.visibleItemsInfo
            .firstOrNull { item ->
                item.index != index && currentOffset.toInt() in item.offset..(item.offset + item.size)
            }

        if (targetItem != null) {
            onSwap(index, targetItem.index)
            draggedIndex = targetItem.index
            dragOffset = 0f
        }
    }

    fun onDragEnd() {
        if (draggedIndex != null) {
            draggedIndex = null
            dragOffset = 0f
            onDragEnd()
        }
    }
}

@Composable
fun rememberDragDropState(
    lazyListState: LazyListState,
    onSwap: (Int, Int) -> Unit,
    onDragEnd: () -> Unit
): DragDropState {
    return remember(lazyListState, onSwap, onDragEnd) {
        DragDropState(lazyListState, onSwap, onDragEnd)
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun CustomTimePickerDialog(
    initialHour: Int?,
    initialMinute: Int?,
    onDismiss: () -> Unit,
    onConfirm: (Int, Int) -> Unit,
    onClear: () -> Unit
) {
    val state = rememberTimePickerState(
        initialHour = initialHour ?: 12,
        initialMinute = initialMinute ?: 0,
        is24Hour = true
    )
    val context = androidx.compose.ui.platform.LocalContext.current
    var exact by remember { mutableStateOf(true) }
    // Checked again on return from the system permission screen.
    androidx.lifecycle.compose.LifecycleResumeEffect(Unit) {
        exact = android.os.Build.VERSION.SDK_INT < 31 ||
            context.getSystemService(android.app.AlarmManager::class.java).canScheduleExactAlarms()
        onPauseOrDispose { }
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.habit_reminder_title)) },
        text = {
            Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()), horizontalAlignment = Alignment.CenterHorizontally) {
                TimePicker(state = state)
                if (!exact && android.os.Build.VERSION.SDK_INT >= 31) {
                    Text(stringResource(R.string.habit_reminder_inexact), style = MaterialTheme.typography.bodySmall)
                    TextButton(onClick = {
                        runCatching {
                            context.startActivity(android.content.Intent(android.provider.Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM,
                                android.net.Uri.fromParts("package", context.packageName, null)))
                        }
                    }) { Text(stringResource(R.string.habit_reminder_allow_exact)) }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = { onConfirm(state.hour, state.minute) }) {
                Text(stringResource(R.string.habit_save))
            }
        },
        dismissButton = {
            Row(horizontalArrangement = Arrangement.End, modifier = Modifier.fillMaxWidth()) {
                TextButton(onClick = onClear) {
                    Text(stringResource(R.string.habit_delete_btn), color = MaterialTheme.colorScheme.error)
                }
                Spacer(modifier = Modifier.width(8.dp))
                TextButton(onClick = onDismiss) {
                    Text(stringResource(R.string.habit_cancel))
                }
            }
        }
    )
}

@Composable
fun AddDescriptionDialog(
    initialDescription: String,
    onDismiss: () -> Unit,
    onConfirm: (String) -> Unit
) {
    var text by remember { mutableStateOf(initialDescription) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.habit_description_title)) },
        text = {
            OutlinedTextField(
                value = text,
                onValueChange = { text = it },
                label = { Text(stringResource(R.string.habit_description_label)) },
                modifier = Modifier.fillMaxWidth(),
                maxLines = 4
            )
        },
        confirmButton = {
            TextButton(onClick = { onConfirm(text) }) {
                Text(stringResource(R.string.habit_save))
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text(stringResource(R.string.habit_cancel))
            }
        }
    )
}

@Composable
@OptIn(ExperimentalFoundationApi::class)
fun CalendarMonthGrid(
    yearMonth: java.time.YearMonth,
    habit: Habit,
    logs: List<HabitLog>,
    isDueOnDate: (LocalDate) -> Boolean,
    onDayClick: (LocalDate) -> Unit,
    highlightPending: Boolean = false,
    events: List<HabitEvent> = emptyList(),
    history: List<HabitScheduleVersion> = emptyList(),
    onShowEvents: (LocalDate) -> Unit = {},
    onManageEvents: (LocalDate) -> Unit = {},
) {
    val today = LocalDate.now()
    val byDate = remember(logs) { logs.groupBy { it.date }.mapValues { (_, rows) -> rows.maxBy { it.id } } }
    val daysInMonth = yearMonth.lengthOfMonth()
    val firstDayOfMonth = yearMonth.atDay(1)
    val firstDayOfWeek = firstDayOfMonth.dayOfWeek.value
    val offset = firstDayOfWeek - 1

    val totalSlots = offset + daysInMonth
    val rows = (totalSlots + 6) / 7

    Column(Modifier.fillMaxWidth().padding(8.dp)) {
        Text(
            text = yearMonth.month.getDisplayName(java.time.format.TextStyle.FULL, java.util.Locale.getDefault()).replaceFirstChar { it.uppercase() } + " " + yearMonth.year,
            style = MaterialTheme.typography.titleMedium,
            fontWeight = FontWeight.Bold,
            modifier = Modifier.padding(vertical = 8.dp)
        )
        
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            val weekdayLabels = listOf("Lu", "Ma", "Mi", "Ju", "Vi", "Sá", "Do")
            weekdayLabels.forEach { label ->
                Text(
                    text = label,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.5f),
                    modifier = Modifier.weight(1f),
                    textAlign = TextAlign.Center
                )
            }
        }
        Spacer(modifier = Modifier.height(4.dp))

        for (r in 0 until rows) {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                for (c in 0..6) {
                    val slotIndex = r * 7 + c
                    val dayNumber = slotIndex - offset + 1
                    
                    if (dayNumber in 1..daysInMonth) {
                        val date = yearMonth.atDay(dayNumber)
                        val isToday = date == today
                        val log = byDate[date]
                        val isDue = isDueOnDate(date)
                        val dayEvents = HabitEventRules.visible(events, date)
                        val exempt = HabitEventRules.excepted(dayEvents, habit, date, history)
                        val blank = log == null || (!log.completed && log.value == 0 && log.durationMs == 0L && log.checklistState.values.none { it })
                        val pending = isDue && date < today && blank && !exempt
                        val blue = if (MaterialTheme.colorScheme.background.luminance() < 0.5f) Color(0xFF91B7FF) else Color(0xFF225AB0)

                        val (backgroundColor, textColor) = when {
                            log?.let { com.trackermaster.core.domain.HabitScheduleLogic.isLogComplete(it) } == true -> Color.Green to Color.Black
                            log != null && log.value < 0 -> Color.Red to Color.White
                            log != null && (log.value > 0 || log.durationMs > 0 || log.checklistState.values.any { it }) -> Color(0xFFFF9800) to Color.Black
                            !isDue -> Color.LightGray.copy(alpha = 0.3f) to MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.5f)
                            exempt && blank -> blue to if (blue.luminance() > 0.5f) Color.Black else Color.White
                            isToday -> Color.Yellow to Color.Black
                            else -> Color.White to Color.Black
                        }

                        Box(
                            modifier = Modifier
                                .weight(1f)
                                .aspectRatio(1f)
                                .padding(2.dp)
                                .then(if (highlightPending && pending) Modifier.border(3.dp, MaterialTheme.colorScheme.tertiary, CircleShape) else Modifier)
                                .background(backgroundColor, CircleShape)
                                .semantics { contentDescription = "$date${if (log?.value == -1) ", No realizado" else ""}${if (exempt && blank) ", exceptuado por evento" else if (dayEvents.isNotEmpty()) ", con evento" else ""}" }
                                .combinedClickable(onClick = { if (isDue || !blank) onDayClick(date) else if (dayEvents.isNotEmpty()) onShowEvents(date) },
                                    onLongClick = { onManageEvents(date) }),
                            contentAlignment = Alignment.Center
                        ) {
                            Text(
                                text = dayNumber.toString(),
                                style = MaterialTheme.typography.bodySmall,
                                color = textColor
                            )
                            if (dayEvents.isNotEmpty()) Box(Modifier.align(Alignment.TopEnd).size(24.dp)
                                .semantics { contentDescription = "Eventos del día $date" }
                                .clickable { onShowEvents(date) }, contentAlignment = Alignment.Center) {
                                Box(Modifier.size(10.dp).background(blue, CircleShape)
                                    .border(1.dp, if (exempt && blank) textColor else MaterialTheme.colorScheme.background, CircleShape))
                            }
                        }
                    } else {
                        Spacer(modifier = Modifier.weight(1f).aspectRatio(1f).padding(2.dp))
                    }
                }
            }
        }
    }
}

@Composable
fun FullScreenCalendarDialog(
    habit: Habit,
    logs: List<HabitLog>,
    isDueOnDate: (LocalDate) -> Boolean,
    onDismiss: () -> Unit,
    onDayClick: (LocalDate) -> Unit,
    initialDate: LocalDate? = null,
    events: List<HabitEvent> = emptyList(),
    history: List<HabitScheduleVersion> = emptyList(),
    onManageEvents: (LocalDate?) -> Unit = {},
    pendingUndo: Boolean = false,
    undoEnabled: Boolean = false,
    onUndo: () -> Unit = {},
) {
    val currentMonth = remember { java.time.YearMonth.now() }
    var pendingDate by remember { mutableStateOf<LocalDate?>(null) }
    var eventDate by remember { mutableStateOf<LocalDate?>(null) }
    val firstMonth = remember(habit.createdEpochDay, logs, currentMonth) {
        val creation = java.time.YearMonth.from(LocalDate.ofEpochDay(habit.createdEpochDay))
        val oldestLog = logs.minOfOrNull { it.date }?.let { java.time.YearMonth.from(it) }
        minOf(creation, oldestLog ?: creation, currentMonth)
    }
    val monthCount = java.time.temporal.ChronoUnit.MONTHS.between(firstMonth, currentMonth).toInt() + 1
    val calendarState = remember(firstMonth, currentMonth, initialDate) {
        val target = initialDate?.let { java.time.YearMonth.from(it) } ?: currentMonth
        val index = java.time.temporal.ChronoUnit.MONTHS.between(firstMonth, target).toInt().coerceIn(0, monthCount - 1)
        LazyListState(firstVisibleItemIndex = index)
    }
    var highlighting by remember(initialDate) { mutableStateOf(initialDate != null) }
    LaunchedEffect(initialDate) { if (initialDate != null) { kotlinx.coroutines.delay(5_000); highlighting = false } }

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false)
    ) {
        Surface(
            modifier = Modifier.fillMaxSize(),
            color = MaterialTheme.colorScheme.background
        ) {
            Column(modifier = Modifier.fillMaxSize().padding(16.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = stringResource(R.string.habit_calendar_title, habit.name),
                        style = MaterialTheme.typography.headlineSmall,
                        fontWeight = FontWeight.Bold,
                        color = MaterialTheme.colorScheme.onBackground
                    )
                    IconButton(onClick = onDismiss) {
                        Icon(imageVector = Icons.Default.Close, contentDescription = "Close")
                    }
                }
                TextButton(onClick = { onManageEvents(null) }) { Text("Eventos") }
                if (initialDate != null && history.none { it.habitId == habit.id && it.effectiveFrom <= initialDate })
                    Text("En fechas sin historial de programación se muestra la programación actual como referencia.", style = MaterialTheme.typography.bodySmall)
                if (pendingUndo) Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(stringResource(R.string.habit_just_completed), Modifier.weight(1f))
                    TextButton(enabled = undoEnabled, onClick = onUndo) { Text(stringResource(R.string.habit_undo)) }
                }
                
                Spacer(modifier = Modifier.height(16.dp))
                
                LazyColumn(
                    modifier = Modifier.weight(1f),
                    state = calendarState,
                    verticalArrangement = Arrangement.spacedBy(16.dp)
                ) {
                    items(monthCount, key = { it }) { index ->
                        val month = firstMonth.plusMonths(index.toLong())
                        CalendarMonthGrid(yearMonth = month, habit = habit, logs = logs, isDueOnDate = isDueOnDate, highlightPending = highlighting,
                            events = events, history = history, onShowEvents = { eventDate = it }, onManageEvents = { onManageEvents(it) }, onDayClick = { date ->
                            if (java.time.YearMonth.from(date) < currentMonth) pendingDate = date else onDayClick(date)
                        })
                    }
                }
            }
        }
    }
    eventDate?.let { date -> AlertDialog(onDismissRequest = { eventDate = null }, title = { Text("Eventos · $date") },
        text = { Column { HabitEventRules.visible(events, date).forEach { event ->
            Text("${event.name} · ${if (HabitEventRules.applies(event, habit, date, history)) "aplicado" else "no aplicado"}")
        } } },
        confirmButton = { TextButton(onClick = { eventDate = null; onManageEvents(date) }) { Text("Gestionar") } },
        dismissButton = { TextButton(onClick = { eventDate = null }) { Text("Cerrar") } }) }
    pendingDate?.let { date ->
        val log = logs.filter { it.date == date }.maxByOrNull { it.id }
        val current = when {
            log == null || (!log.completed && log.value == 0 && log.durationMs == 0L && log.checklistState.values.none { it }) -> "Sin estado"
            log.completed -> "Completado"
            log.value > 0 || log.durationMs > 0 || log.checklistState.values.any { it } -> "En progreso"
            else -> "No completado"
        }
        val next = when (current) {
            "Sin estado" -> "Completado"
            "Completado" -> "En progreso"
            "En progreso" -> "No completado"
            else -> "Sin estado"
        }
        AlertDialog(onDismissRequest = { pendingDate = null },
            title = { Text(habit.name) },
            text = { Text("${date.format(java.time.format.DateTimeFormatter.ofLocalizedDate(java.time.format.FormatStyle.LONG))}\n$current → $next") },
            confirmButton = { TextButton(onClick = { pendingDate = null; onDayClick(date) }) { Text("Confirmar") } },
            dismissButton = { TextButton(onClick = { pendingDate = null }) { Text(stringResource(R.string.habit_cancel)) } })
    }
}

@Composable
fun HabitEditorDialog(
    onDismiss: () -> Unit,
    initialHabit: Habit? = null,
    onSave: (Habit) -> Unit
) {
    var name by remember { mutableStateOf(initialHabit?.name ?: "") }
    var progressType by remember { mutableStateOf(initialHabit?.progressType ?: ProgressType.CHECKBOX) }
    var scheduleType by remember { mutableStateOf(if (initialHabit?.scheduleType == ScheduleType.SPECIFIC_DAYS) ScheduleType.CUSTOM else initialHabit?.scheduleType ?: ScheduleType.DAILY) }
    var targetCountStr by remember { mutableStateOf(initialHabit?.targetCount?.toString() ?: "1") }
    var targetDurationMinutesStr by remember { mutableStateOf((initialHabit?.targetDurationMs?.div(60000L))?.toString() ?: "10") }
    val initialMinutes = ((initialHabit?.targetDurationMs ?: 600_000L) / 60_000).toInt().coerceIn(1, 720)
    var dynamicEnabled by remember { mutableStateOf(initialHabit?.dynamicDurationEnabled ?: false) }
    var dynamicInitial by remember { mutableStateOf((initialHabit?.dynamicInitialMinutes ?: initialMinutes).toString()) }
    var dynamicMaximum by remember { mutableStateOf((initialHabit?.dynamicMaximumMinutes ?: initialMinutes).toString()) }
    var dynamicMinimum by remember { mutableStateOf((initialHabit?.dynamicMinimumMinutes ?: minOf(25, initialMinutes)).toString()) }
    var minimumEdited by remember { mutableStateOf(initialHabit != null) }
    var dynamicAdjustment by remember { mutableStateOf((initialHabit?.dynamicAdjustmentPercent ?: 100).toString()) }
    val timed = progressType == ProgressType.TIMER || progressType == ProgressType.STOPWATCH
    val minimum = dynamicMinimum.toIntOrNull()
    val maximum = dynamicMaximum.toIntOrNull()
    val initial = dynamicInitial.toIntOrNull()
    val adjustment = dynamicAdjustment.toIntOrNull()
    val dynamicValid = minimum != null && maximum != null && initial != null && adjustment != null &&
        minimum in 1..720 && maximum in minimum..720 && initial in minimum..maximum && adjustment in 0..200
    var scheduleDaysBitmask by remember { mutableStateOf(initialHabit?.scheduleDaysBitmask ?: 1) }
    var scheduleEdited by remember { mutableStateOf(false) }
    
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(if (initialHabit == null) R.string.habit_new_title else R.string.habit_edit_title)) },
        text = {
            Column(modifier = Modifier.verticalScroll(rememberScrollState()).imePadding(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(name, { name = it }, label = { Text(stringResource(R.string.habit_name_label)) }, singleLine = true)
                Text(stringResource(R.string.habit_progress_label, progressType.name))
                ProgressType.entries.filter { it != ProgressType.CHECKLIST }.chunked(2).forEach { choices ->
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                        choices.forEach { type ->
                            FilterChip(progressType == type, { progressType = type }, { Text(type.name, maxLines = 1) }, modifier = Modifier.weight(1f))
                        }
                        if (choices.size == 1) Spacer(Modifier.weight(1f))
                    }
                }
                if (progressType == ProgressType.COUNTER) {
                    OutlinedTextField(targetCountStr, { targetCountStr = it }, label = { Text("Target Count") }, singleLine = true)
                } else if (progressType == ProgressType.TIMER || progressType == ProgressType.STOPWATCH) {
                    OutlinedTextField(targetDurationMinutesStr, { targetDurationMinutesStr = it }, label = { Text("Target Minutes") }, singleLine = true)
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        Text(stringResource(R.string.dynamic_enabled), modifier = Modifier.weight(1f))
                        Switch(checked = dynamicEnabled, onCheckedChange = { dynamicEnabled = it })
                    }
                    if (dynamicEnabled) {
                        Text(stringResource(R.string.dynamic_minimum_help), style = MaterialTheme.typography.bodySmall)
                        OutlinedTextField(dynamicInitial, { dynamicInitial = it }, label = { Text(stringResource(R.string.dynamic_initial)) }, singleLine = true)
                        OutlinedTextField(dynamicMinimum, { dynamicMinimum = it; minimumEdited = true }, label = { Text(stringResource(R.string.dynamic_minimum)) }, singleLine = true)
                        OutlinedTextField(dynamicMaximum, {
                            dynamicMaximum = it
                            if (!minimumEdited) it.toIntOrNull()?.takeIf { value -> value > 0 }?.let { value -> dynamicMinimum = minOf(25, value).toString() }
                        }, label = { Text(stringResource(R.string.dynamic_maximum)) }, singleLine = true)
                        OutlinedTextField(dynamicAdjustment, { dynamicAdjustment = it }, label = { Text(stringResource(R.string.dynamic_adjustment)) }, singleLine = true)
                        if (!dynamicValid) Text(stringResource(R.string.dynamic_invalid), color = MaterialTheme.colorScheme.error)
                    }
                }

                Text(stringResource(R.string.habit_schedule_label, scheduleType.name))
                ScheduleType.entries.take(4).chunked(2).forEach { choices ->
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                        choices.forEach { choice ->
                            FilterChip(scheduleType == choice, { scheduleType = choice; scheduleEdited = true },
                                { Text(choice.name, maxLines = 1) }, modifier = Modifier.weight(1f))
                        }
                    }
                }
                if (scheduleType == ScheduleType.WEEKLY || scheduleType == ScheduleType.SPECIFIC_DAYS || scheduleType == ScheduleType.CUSTOM) {
                    val locale = androidx.compose.ui.platform.LocalConfiguration.current.locales[0]
                    val days = remember(locale) { java.time.DayOfWeek.values().map { it.getDisplayName(java.time.format.TextStyle.FULL, locale) } }
                    days.chunked(4).forEachIndexed { row, labels ->
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                            labels.forEachIndexed { column, day ->
                                val bit = 1 shl (row * 4 + column)
                                val selected = scheduleDaysBitmask and bit != 0
                                Surface(
                                    modifier = Modifier.weight(1f).heightIn(min = 48.dp).toggleable(value = selected, role = androidx.compose.ui.semantics.Role.Checkbox, onValueChange = {
                                        scheduleEdited = true
                                        scheduleDaysBitmask = if (selected) scheduleDaysBitmask and bit.inv() else scheduleDaysBitmask or bit
                                    }),
                                    shape = CircleShape,
                                    color = if (selected) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surfaceVariant
                                ) {
                                    Box(contentAlignment = Alignment.Center) { Text(day.take(2), maxLines = 1) }
                                }
                            }
                            repeat(4 - labels.size) { Spacer(Modifier.weight(1f)) }
                        }
                    }
                    Text(days.filterIndexed { index, _ -> scheduleDaysBitmask and (1 shl index) != 0 }.joinToString(", "),
                        style = MaterialTheme.typography.bodySmall)
                }
            }
        },
        confirmButton = {
            // Chosen weekdays with none selected would never be due.
            val needsDays = scheduleType == ScheduleType.WEEKLY || scheduleType == ScheduleType.SPECIFIC_DAYS ||
                (scheduleType == ScheduleType.CUSTOM && (initialHabit?.scheduleType != ScheduleType.CUSTOM || scheduleEdited))
            TextButton(enabled = name.isNotBlank() && (!needsDays || scheduleDaysBitmask != 0) && (!timed || !dynamicEnabled || dynamicValid), onClick = {
                if (name.isNotBlank()) {
                    val count = targetCountStr.toIntOrNull() ?: 1
                    val mins = (targetDurationMinutesStr.toLongOrNull() ?: 10L).coerceIn(1L, 720L)
                    onSave(
                        initialHabit?.copy(
                            name = name,
                            progressType = progressType,
                            scheduleType = if (scheduleType == ScheduleType.CUSTOM && (initialHabit?.scheduleType != ScheduleType.CUSTOM || scheduleEdited)) ScheduleType.SPECIFIC_DAYS else scheduleType,
                            scheduleDaysBitmask = scheduleDaysBitmask,
                            targetCount = count,
                            targetDurationMs = mins * 60000L,
                            dynamicDurationEnabled = timed && dynamicEnabled,
                            dynamicInitialMinutes = initial ?: initialMinutes,
                            dynamicMinimumMinutes = minimum ?: minOf(25, initialMinutes),
                            dynamicMaximumMinutes = maximum ?: initialMinutes,
                            dynamicAdjustmentPercent = adjustment ?: 100
                        ) ?: Habit(
                            name = name,
                            progressType = progressType,
                            scheduleType = if (scheduleType == ScheduleType.CUSTOM && (initialHabit?.scheduleType != ScheduleType.CUSTOM || scheduleEdited)) ScheduleType.SPECIFIC_DAYS else scheduleType,
                            scheduleDaysBitmask = scheduleDaysBitmask,
                            targetCount = count,
                            targetDurationMs = mins * 60000L,
                            dynamicDurationEnabled = timed && dynamicEnabled,
                            dynamicInitialMinutes = initial ?: initialMinutes,
                            dynamicMinimumMinutes = minimum ?: minOf(25, initialMinutes),
                            dynamicMaximumMinutes = maximum ?: initialMinutes,
                            dynamicAdjustmentPercent = adjustment ?: 100,
                            colorArgb = 0xFF6750A4.toInt() // Can be updated to use theme dynamically later
                        )
                    )
                }
            }) { Text(stringResource(R.string.habit_save)) }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.habit_cancel)) } },
    )
}

package com.trackermaster.feature.habits

import android.content.Intent
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.detectDragGesturesAfterLongPress
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Archive
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.Menu
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Notifications
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.DateRange
import androidx.compose.material.icons.filled.Share
import androidx.compose.material.icons.filled.Tune
import com.trackermaster.core.domain.HabitScheduleLogic
import com.trackermaster.core.domain.habits.habitTimeSummary
import com.trackermaster.core.domain.habits.formatHabitMinutes
import com.trackermaster.core.domain.habits.HabitProgressRules
import com.trackermaster.core.domain.habits.HabitEventRules
import com.trackermaster.core.domain.habits.HabitEvent
import com.trackermaster.core.domain.habits.HabitScheduleVersion
import com.trackermaster.core.domain.habits.DynamicGoal
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.zIndex
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.trackermaster.core.domain.model.*
import com.trackermaster.core.ui.components.EmptyState
import com.trackermaster.core.ui.components.SectionHeader
import java.time.LocalDate

@Composable
@Suppress("UNUSED_VALUE")
@OptIn(ExperimentalMaterial3Api::class)
fun HabitsScreen(viewModel: HabitsViewModel = hiltViewModel(), openHabitId: Long? = null,
    initialCalendarDate: LocalDate? = null, onRead: ((Long) -> Unit)? = null) {
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    val pendingMoves by viewModel.pendingMoves.collectAsStateWithLifecycle()
    val undoReady by viewModel.undoReady.collectAsStateWithLifecycle()
    val undoConflict by viewModel.undoConflict.collectAsStateWithLifecycle()
    val events by viewModel.events.collectAsStateWithLifecycle()
    val activeFocusHabitId by viewModel.activeFocusHabitId.collectAsStateWithLifecycle()
    
    LaunchedEffect(Unit) { viewModel.resetDate() }
    var datePickerOpen by remember { mutableStateOf(false) }
    var showEditor by remember { mutableStateOf(false) }
    var editHabitData by remember { mutableStateOf<Habit?>(null) }
    var deleteHabitData by remember { mutableStateOf<Habit?>(null) }
    var reminderHabitData by remember { mutableStateOf<Habit?>(null) }
    var descriptionHabitData by remember { mutableStateOf<Habit?>(null) }
    var calendarHabitData by remember { mutableStateOf<Habit?>(null) }
    var calendarOpeningDate by remember { mutableStateOf<LocalDate?>(null) }
    var showEvents by remember { mutableStateOf(false) }
    var eventOpeningDate by remember { mutableStateOf<LocalDate?>(null) }
    var eventInfo by remember { mutableStateOf<Pair<Habit, LocalDate>?>(null) }
    var pendingDay by remember { mutableStateOf<Pair<Habit, LocalDate>?>(null) }
    var selectedHabitForMenu by remember { mutableStateOf<Habit?>(null) }

    var handledHabitId by remember { mutableStateOf<Long?>(null) }
    LaunchedEffect(openHabitId,uiState.activeHabits) {
        openHabitId?.takeUnless { it==handledHabitId }?.let { id ->
            uiState.activeHabits.firstOrNull { it.first.id==id }?.first?.let {
                viewModel.selectTab(0)
                if (initialCalendarDate != null) { calendarOpeningDate = initialCalendarDate; calendarHabitData = it } else selectedHabitForMenu = it
                handledHabitId=id
            }
        }
    }
    // This is intentionally local state: each entry into Habits starts with Today.
    var showAll by remember { mutableStateOf(false) }
    var viewMenuOpen by remember { mutableStateOf(false) }
    var pendingExpanded by remember { mutableStateOf(true) }
    var completedExpanded by remember { mutableStateOf(false) }
    fun group(pair: Pair<Habit, List<HabitLog>>): Int {
        val (habit, logs) = pair
        val due = habitDue(habit, uiState.today, uiState.actualToday, uiState.history)
        val log = logs.filter { it.date == uiState.today }.maxByOrNull { it.id }
        val complete = log?.let { it.completed || (habit.id != activeFocusHabitId && HabitScheduleLogic.isLogComplete(it)) } == true
        if (!due && !(showAll && complete)) return 2
        return if (habit.id !in pendingMoves && complete) 1 else 0
    }
    fun excepted(pair: Pair<Habit, List<HabitLog>>): Boolean =
        HabitEventRules.excepted(events, pair.first, uiState.today, uiState.history)
    val currentRawList = if (uiState.selectedTab != 0) uiState.archivedHabits
        else if (uiState.isReorderMode) uiState.activeHabits
        else if (showAll) uiState.activeHabits.sortedWith(compareBy({ group(it) }, { if (group(it) == 0 && excepted(it)) 1 else 0 }))
        else uiState.activeHabits.filter { group(it) != 2 && (group(it) == 1 || !excepted(it) || it.first.id in pendingMoves) }.sortedBy { group(it) }
    
    // We keep local list strictly for drag-drop fluidity but sync it to uiState
    var localList by remember(currentRawList) { mutableStateOf(currentRawList) }
    LaunchedEffect(currentRawList) { localList = currentRawList }

    val lazyListState = rememberLazyListState()
    val today = uiState.today
    val missingHistory = today < uiState.actualToday && uiState.activeHabits.any { (habit, _) ->
        (!habit.creationDateKnown || habit.createdEpochDay <= today.toEpochDay()) &&
            uiState.history.none { it.habitId == habit.id && it.effectiveFrom <= today }
    }
    val last7Days = remember(today) { (0..6).map { today.minusDays(it.toLong()) }.reversed() }
    val locale=LocalConfiguration.current.locales[0]
    val weekdayHeaders = remember(last7Days,locale) { last7Days.map { it.dayOfWeek.getDisplayName(java.time.format.TextStyle.SHORT, locale).take(3) } }
    val onSwap = { from: Int, to: Int ->
        if (from in localList.indices && to in localList.indices) {
            val newList = localList.toMutableList()
            val item = newList.removeAt(from)
            newList.add(to, item)
            localList = newList
        }
    }
    
    var reorderError by remember { mutableStateOf(false) }
    var savingOrder by remember { mutableStateOf(false) }
    val onDragEnd = { Unit }

    val dragDropState = rememberDragDropState(lazyListState, onSwap, onDragEnd)
    val context = LocalContext.current
    if (undoConflict) AlertDialog(onDismissRequest = viewModel::clearUndoConflict,
        title = { Text("No se pudo deshacer") }, text = { Text("El progreso cambió después de marcar el hábito. Se conservaron los datos más recientes.") },
        confirmButton = { TextButton(onClick = viewModel::clearUndoConflict) { Text("Aceptar") } })

    Scaffold(
        contentWindowInsets = WindowInsets(0, 0, 0, 0),
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                if (uiState.selectedTab == 0 && !uiState.isReorderMode) {
                    IconButton(onClick = { showEditor = true }, modifier = Modifier.testTag("habit_add")) {
                        Icon(Icons.Default.Add, contentDescription = stringResource(R.string.habit_new_title))
                    }
                } else {
                    Spacer(modifier = Modifier.width(48.dp))
                }

                Row(
                    modifier = Modifier
                        .weight(1f)
                        .background(
                            MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f),
                            RoundedCornerShape(24.dp)
                        )
                        .padding(4.dp),
                    horizontalArrangement = Arrangement.Center
                ) {
                    val tabs = listOf(stringResource(R.string.habit_tab_active), stringResource(R.string.habit_tab_archived))
                    tabs.forEachIndexed { index, title ->
                        val isSelected = uiState.selectedTab == index
                        val bgColor = if (isSelected) MaterialTheme.colorScheme.primary else Color.Transparent
                        val txtColor = if (isSelected) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.onSurfaceVariant
                        
                        Box(
                            modifier = Modifier
                                .weight(1f)
                                .background(bgColor, RoundedCornerShape(20.dp))
                                .clickable { viewModel.selectTab(index) }
                                .padding(vertical = 8.dp),
                            contentAlignment = Alignment.Center
                        ) {
                            Text(
                                text = title,
                                style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.Bold),
                                color = txtColor
                            )
                        }
                    }
                }

                if (uiState.isReorderMode) {
                    TextButton(onClick = { localList = uiState.activeHabits; viewModel.toggleReorderMode() }, enabled = !savingOrder) {
                        Text(stringResource(R.string.habit_cancel))
                    }
                }
                IconButton(enabled = uiState.selectedTab == 0 && !savingOrder, onClick = {
                    if (uiState.isReorderMode) {
                        savingOrder = true
                        viewModel.updateHabitsOrder(localList.map { it.first }) { success ->
                            savingOrder = false
                            reorderError = !success
                        }
                    } else viewModel.toggleReorderMode()
                }) {
                    Icon(
                        imageVector = if (uiState.isReorderMode) Icons.Default.Check else Icons.Default.Menu,
                        contentDescription = "Reorder",
                        tint = if (uiState.isReorderMode) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onBackground
                    )
                }
            }

            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            TextButton(onClick = { eventOpeningDate = null; showEvents = true }) { Text("Eventos") }
            TextButton(onClick = { datePickerOpen = true }, modifier = Modifier.weight(1f).testTag("habit_date_selector")) {
                Icon(Icons.Default.DateRange, contentDescription = null); Spacer(Modifier.width(8.dp))
                Text(uiState.today.format(java.time.format.DateTimeFormatter.ofLocalizedDate(java.time.format.FormatStyle.MEDIUM).withLocale(locale)))
            }
            if (uiState.selectedTab == 0 && !uiState.isReorderMode) {
                Box {
                    TextButton(onClick = { viewMenuOpen = true }, modifier = Modifier.testTag("habit_view_selector")) {
                        Icon(Icons.Default.Tune, contentDescription = null)
                        Spacer(Modifier.width(8.dp))
                        Text(stringResource(if (showAll) R.string.habit_view_all else R.string.habit_view_today))
                    }
                    DropdownMenu(expanded = viewMenuOpen, onDismissRequest = { viewMenuOpen = false }) {
                        DropdownMenuItem(text = { Text(stringResource(R.string.habit_view_today)) },
                            onClick = { showAll = false; viewMenuOpen = false },
                            trailingIcon = { if (!showAll) Icon(Icons.Default.Check, null) })
                        DropdownMenuItem(text = { Text(stringResource(R.string.habit_view_all)) },
                            onClick = { showAll = true; viewMenuOpen = false },
                            trailingIcon = { if (showAll) Icon(Icons.Default.Check, null) })
                    }
                }
            }
            }
            if (reorderError) {
                Text("No se pudo guardar el orden. Inténtalo de nuevo.", color = MaterialTheme.colorScheme.error,
                    modifier = Modifier.padding(horizontal = 16.dp))
            }
            if (missingHistory) {
                Text(stringResource(R.string.habit_history_unavailable), Modifier.padding(horizontal = 16.dp), style = MaterialTheme.typography.bodySmall)
            }
            if (localList.isEmpty() && !showEditor) {
                if (uiState.selectedTab == 0 && !missingHistory) Text(stringResource(R.string.habit_time_summary_habits, formatHabitMinutes(0), formatHabitMinutes(0)),
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp), style = MaterialTheme.typography.bodySmall)
                if (uiState.selectedTab == 0 && !uiState.isReorderMode) TextButton(onClick = { completedExpanded = !completedExpanded }) {
                    Text(stringResource(R.string.habit_completed_group, 0))
                }
                EmptyState(stringResource(if (uiState.selectedTab == 0 && !showAll && uiState.activeHabits.isNotEmpty())
                    R.string.habit_no_pending_today else R.string.habit_no_habits), Modifier.weight(1f))
            } else {
                HabitWeekGrid(Modifier.padding(horizontal = HabitListHorizontalPadding + HabitCardContentPadding,
                    vertical = 4.dp)) { index ->
                    Text(weekdayHeaders[index],modifier=Modifier.testTag("habit_weekday:$index"),style=MaterialTheme.typography.labelSmall,
                        color=MaterialTheme.colorScheme.onSurfaceVariant)
                }
                if (uiState.selectedTab == 0 && !missingHistory) {
                    val time = habitTimeSummary(uiState.activeHabits.filter { habitDue(it.first, today, uiState.actualToday, uiState.history) && (!excepted(it) || group(it) == 1) }
                        .map { (habit, logs) ->
                            val v = HabitProgressRules.versionOn(habit, today, uiState.history)
                            habit.copy(progressType=v.progressType, targetDurationMs=v.targetDurationMs) to logs.filter { it.date == today }.maxByOrNull { it.id }
                        })
                    Text(stringResource(R.string.habit_time_summary_habits, formatHabitMinutes(time.plannedMs), formatHabitMinutes(time.remainingMs)),
                        modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp), style = MaterialTheme.typography.bodySmall)
                }
                LazyColumn(
                    state = lazyListState,
                    modifier = if (uiState.isReorderMode) {
                        Modifier
                            .weight(1f)
                            .pointerInput(dragDropState) {
                                detectDragGesturesAfterLongPress(
                                    onDragStart = { offset -> dragDropState.onDragStart(offset) },
                                    onDrag = { change, dragAmount ->
                                        change.consume()
                                        dragDropState.onDrag(dragAmount)
                                    },
                                    onDragEnd = { dragDropState.onDragEnd() },
                                    onDragCancel = { dragDropState.onDragEnd() }
                                )
                            }
                    } else {
                        Modifier.weight(1f)
                    },
                    contentPadding = PaddingValues(start = HabitListHorizontalPadding, end = HabitListHorizontalPadding, top = 4.dp, bottom = 20.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    itemsIndexed(localList, key = { _, pair -> pair.first.id }) { index, (habit, logs) ->
                        val habitHistory = remember(habit.id, uiState.history) { uiState.history.filter { it.habitId == habit.id } }
                        val due = habitDue(habit, today, uiState.actualToday, habitHistory)
                        val section = if (uiState.selectedTab == 0 && !uiState.isReorderMode) group(habit to logs) else -1
                        if (index == 0 && section > 0 && showAll) TextButton(onClick = { pendingExpanded = !pendingExpanded }) {
                            Text(stringResource(R.string.habit_pending_group, 0))
                        }
                        if (section >= 0 && (index == 0 || section != group(localList[index - 1]))) {
                            when (section) {
                                0 -> if (showAll) TextButton(onClick = { pendingExpanded = !pendingExpanded }) {
                                    Text(stringResource(R.string.habit_pending_group, localList.count { group(it) == 0 && !excepted(it) }))
                                }
                                1 -> TextButton(onClick = { completedExpanded = !completedExpanded }) {
                                    Text(stringResource(R.string.habit_completed_group, localList.count { group(it) == 1 }))
                                }
                                2 -> {
                                    if (localList.none { group(it) == 1 }) TextButton(onClick = { completedExpanded = !completedExpanded }) {
                                        Text(stringResource(R.string.habit_completed_group, 0))
                                    }
                                    Text(stringResource(R.string.habit_not_today), style = MaterialTheme.typography.titleSmall)
                                }
                            }
                        }
                        if (showAll && pendingExpanded && section == 0 && excepted(habit to logs) &&
                            (index == 0 || group(localList[index - 1]) != 0 || !excepted(localList[index - 1]))) {
                            Text(stringResource(R.string.habit_event_group), style = MaterialTheme.typography.titleSmall)
                        }
                        val sectionVisible = section < 0 || section == 2 || (section == 0 && (!showAll || pendingExpanded)) || (section == 1 && completedExpanded)
                        val isDragged = index == dragDropState.draggedIndex
                        val translationY = if (isDragged) dragDropState.dragOffset else 0f

                        if (sectionVisible) Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .graphicsLayer {
                                    this.translationY = translationY
                                    shadowElevation = if (isDragged) 12.dp.toPx() else 0f
                                    scaleX = if (isDragged) 1.03f else 1f
                                    scaleY = if (isDragged) 1.03f else 1f
                                }
                                .zIndex(if (isDragged) 1f else 0f)
                        ) {
                            Column {
                            HabitRow(
                                habit = habit,
                                logs = logs,
                                today = today,
                                todayTargetMs = if (today == uiState.actualToday && due) {
                                    val version = HabitProgressRules.versionOn(habit, today, habitHistory)
                                    val log = logs.filter { it.date == today }.maxByOrNull { it.id }
                                    if ((log?.progressTypeAtLog ?: version.progressType) in listOf(ProgressType.TIMER, ProgressType.STOPWATCH))
                                        log?.targetDurationMsAtLog ?: version.targetDurationMs else null
                                } else null,
                                readOnly = uiState.selectedTab == 0 && showAll && !due && !uiState.isReorderMode,
                                isDueOnDate = { date -> habitDue(habit, date, uiState.actualToday, habitHistory) },
                                isReorderMode = uiState.isReorderMode,
                                activeFocus = habit.id == activeFocusHabitId,
                                exceptionToday = excepted(habit to logs) && section != 1,
                                events = events,
                                eventHistory = habitHistory,
                                onEventInfo = { eventInfo = habit to it },
                                onDayClick = { date ->
                                    pendingDay = habit to date
                                },
                                onMenuClick = { selectedHabitForMenu = habit }
                            )
                            if (habit.id in pendingMoves) Row(verticalAlignment = Alignment.CenterVertically) {
                                Text(stringResource(R.string.habit_just_completed), Modifier.weight(1f), style = MaterialTheme.typography.bodySmall)
                                TextButton(enabled = habit.id in undoReady, onClick = { viewModel.undoCompletion(habit.id) }) { Text(stringResource(R.string.habit_undo)) }
                            }
                            }
                        }
                    }
                    if (uiState.selectedTab == 0 && !uiState.isReorderMode && localList.none { group(it) == 1 || group(it) == 2 }) {
                        item { TextButton(onClick = { completedExpanded = !completedExpanded }) { Text(stringResource(R.string.habit_completed_group, 0)) } }
                    }
                }
            }

        }
    }

    pendingDay?.let { (habit, date) ->
        val linked = habit.name.trim().equals("Avanzar en tasks",true)
        AlertDialog(onDismissRequest = { pendingDay = null }, title = { Text(habit.name) },
            text = { Column {
                Text(date.toString())
                if (linked) Text("El progreso se calcula con las tareas vinculadas.")
                else listOf(2 to "Completado", 1 to "Parcial", -1 to (if(date==uiState.actualToday) "No realizado hoy" else "No realizado"), 0 to "Sin estado").forEach { (state,label) ->
                    TextButton(onClick = {
                        pendingDay=null
                        if(state==2 && date==uiState.actualToday) {
                            val old=uiState.activeHabits.firstOrNull { it.first.id==habit.id }?.second?.firstOrNull { it.date==date }
                            if(old?.completed!=true) viewModel.toggleToday(habit,date,true)
                        } else viewModel.setDay(habit,date,state)
                    }) { Text(label,color=when(state){2->Color(0xFF228844);1->Color(0xFFB66A00);-1->MaterialTheme.colorScheme.error;else->MaterialTheme.colorScheme.onSurface}) }
                }
            } }, confirmButton = { TextButton(onClick = { pendingDay=null }) { Text("Cerrar") } })
    }

    if (datePickerOpen) {
        val selectable = remember(uiState.actualToday) { object : SelectableDates {
            override fun isSelectableDate(utcTimeMillis: Long): Boolean =
                java.time.Instant.ofEpochMilli(utcTimeMillis).atZone(java.time.ZoneOffset.UTC).toLocalDate() <= uiState.actualToday
        } }
        val picker = rememberDatePickerState(initialSelectedDateMillis = uiState.today.atStartOfDay(java.time.ZoneOffset.UTC).toInstant().toEpochMilli(), selectableDates = selectable)
        DatePickerDialog(onDismissRequest = { datePickerOpen = false }, confirmButton = {
            TextButton(onClick = {
                picker.selectedDateMillis?.let { millis ->
                    val day = java.time.Instant.ofEpochMilli(millis).atZone(java.time.ZoneOffset.UTC).toLocalDate()
                    if (day <= uiState.actualToday) viewModel.selectDate(day)
                }
                datePickerOpen = false
            }) { Text(stringResource(R.string.habit_save)) }
        }, dismissButton = { TextButton(onClick = { datePickerOpen = false }) { Text(stringResource(R.string.habit_cancel)) } }) {
            DatePicker(state = picker)
        }
    }

    if (showEditor) {
        HabitEditorDialog(onDismiss = { showEditor = false }) { habit ->
            viewModel.saveHabit(habit)
            showEditor = false
        }
    }

    if (editHabitData != null) {
        HabitEditorDialog(
            onDismiss = { editHabitData = null },
            initialHabit = editHabitData
        ) { updated ->
            viewModel.saveHabit(updated)
            editHabitData = null
        }
    }

    if (deleteHabitData != null) {
        AlertDialog(
            onDismissRequest = { deleteHabitData = null },
            title = { Text(stringResource(R.string.habit_delete_title)) },
            text = { Text(stringResource(R.string.habit_delete_confirm)) },
            confirmButton = {
                TextButton(
                    onClick = {
                        deleteHabitData?.let { viewModel.deleteHabit(it) }
                        deleteHabitData = null
                    }
                ) {
                    Text(stringResource(R.string.habit_delete_btn), color = MaterialTheme.colorScheme.error)
                }
            },
            dismissButton = {
                TextButton(onClick = { deleteHabitData = null }) {
                    Text(stringResource(R.string.habit_cancel))
                }
            }
        )
    }

    val reminderContext = LocalContext.current
    val notificationPermission = androidx.activity.compose.rememberLauncherForActivityResult(
        androidx.activity.result.contract.ActivityResultContracts.RequestPermission()) { }
    if (reminderHabitData != null) {
        CustomTimePickerDialog(
            initialHour = reminderHabitData?.reminderHour,
            initialMinute = reminderHabitData?.reminderMinute,
            onDismiss = { reminderHabitData = null },
            onConfirm = { hour, minute ->
                reminderHabitData?.let { viewModel.saveHabit(it.copy(reminderHour = hour, reminderMinute = minute)) }
                if (android.os.Build.VERSION.SDK_INT >= 33 && reminderContext.checkSelfPermission(
                        android.Manifest.permission.POST_NOTIFICATIONS) != android.content.pm.PackageManager.PERMISSION_GRANTED)
                    notificationPermission.launch(android.Manifest.permission.POST_NOTIFICATIONS)
                reminderHabitData = null
            },
            onClear = {
                reminderHabitData?.let { viewModel.saveHabit(it.copy(reminderHour = null, reminderMinute = null)) }
                reminderHabitData = null
            }
        )
    }

    if (descriptionHabitData != null) {
        AddDescriptionDialog(
            initialDescription = descriptionHabitData?.description ?: "",
            onDismiss = { descriptionHabitData = null },
            onConfirm = { desc ->
                descriptionHabitData?.let { viewModel.saveHabit(it.copy(description = desc)) }
                descriptionHabitData = null
            }
        )
    }

    if (calendarHabitData != null) {
        val calendarLogs by viewModel.observeHabitLogs(calendarHabitData!!.id).collectAsStateWithLifecycle(initialValue = emptyList())
        val calendarHabit = calendarHabitData!!
        val calendarDue: (LocalDate) -> Boolean = { date ->
            habitDue(calendarHabit, date, uiState.actualToday, uiState.history) ||
                (calendarOpeningDate != null && date < uiState.actualToday &&
                    (!calendarHabit.creationDateKnown || date.toEpochDay() >= calendarHabit.createdEpochDay) &&
                    uiState.history.none { it.habitId == calendarHabit.id && it.effectiveFrom <= date } &&
                    HabitProgressRules.isDue(calendarHabit, date, HabitProgressRules.version(calendarHabit, date)))
        }
        FullScreenCalendarDialog(
            habit = calendarHabitData!!,
            logs = calendarLogs,
            initialDate = calendarOpeningDate,
            events = events,
            history = uiState.history,
            onManageEvents = { date -> eventOpeningDate = date; showEvents = true },
            pendingUndo = calendarHabitData!!.id in pendingMoves,
            undoEnabled = calendarHabitData!!.id in undoReady,
            onUndo = { calendarHabitData?.id?.let(viewModel::undoCompletion) },
            isDueOnDate = calendarDue,
            onDismiss = { calendarHabitData = null; calendarOpeningDate = null },
            onDayClick = { date -> calendarHabitData?.let {
                val recorded = calendarLogs.any { row -> row.date == date && (row.completed || row.value != 0 || row.durationMs != 0L || row.checklistState.values.any { checked -> checked }) }
                if (calendarDue(date) || recorded) {
                    calendarHabitData = null; pendingDay = it to date
                }
            } }
        )
    }

    if (showEvents) HabitEventsDialog(events = eventOpeningDate?.let { day -> events.filter { day in it.dates } } ?: events,
        habits = uiState.activeHabits.map { it.first }, affectedHabits = (uiState.activeHabits + uiState.archivedHabits).map { it.first },
        history = uiState.history, initialDate = eventOpeningDate,
        onDismiss = { showEvents = false; eventOpeningDate = null }, onSave = { viewModel.saveEvent(it) }, onDelete = { viewModel.deleteEvent(it) })
    eventInfo?.let { (habit, date) -> AlertDialog(onDismissRequest = { eventInfo = null }, title = { Text("Eventos · $date") },
        text = { Column { HabitEventRules.visible(events, date).forEach { event ->
            Text("${event.name} · ${if (HabitEventRules.applies(event, habit, date, uiState.history)) "aplicado" else "no aplicado"}")
        } } }, confirmButton = { TextButton(onClick = { eventInfo = null; eventOpeningDate = date; showEvents = true }) { Text("Gestionar") } },
        dismissButton = { TextButton(onClick = { eventInfo = null }) { Text("Cerrar") } }) }

    selectedHabitForMenu?.let { habit ->
        val streakInfo by viewModel.observeStreak(habit.id).collectAsStateWithLifecycle(initialValue = StreakInfo(0, 0))
        val completionsCount by viewModel.observeCompletionsCount(habit.id).collectAsStateWithLifecycle(initialValue = 0)
        val goalFlow = remember(habit.id, uiState.today) { viewModel.observeDynamicGoal(habit.id, uiState.today) }
        val dynamicGoal by goalFlow.collectAsStateWithLifecycle(initialValue = null)
        
        val shareText = stringResource(R.string.habit_share_text, habit.name, streakInfo.current, streakInfo.best)

        HabitBottomSheet(
            habit = habit,
            streakInfo = streakInfo,
            completionsCount = completionsCount,
            onReadClick = onRead?.takeIf { !habit.archived && habit.progressType in listOf(ProgressType.TIMER, ProgressType.STOPWATCH) }?.let { open ->
                { selectedHabitForMenu = null; open(habit.id) }
            },
            dynamicGoal = dynamicGoal,
            detailContent = { HabitDetailContent(habit, uiState.today, habitDue(habit,uiState.today,uiState.actualToday,uiState.history)) },
            onDismissRequest = { selectedHabitForMenu = null },
            onReminderClick = {
                reminderHabitData = habit
                selectedHabitForMenu = null
            },
            onDescriptionClick = {
                descriptionHabitData = habit
                selectedHabitForMenu = null
            },
            onCalendarClick = {
                calendarOpeningDate = null
                calendarHabitData = habit
                selectedHabitForMenu = null
            },
            onShareClick = {
                val intent = Intent(Intent.ACTION_SEND).apply {
                    type = "text/plain"
                    putExtra(Intent.EXTRA_TEXT, shareText)
                }
                context.startActivity(Intent.createChooser(intent, "Compartir Progreso"))
                selectedHabitForMenu = null
            },
            onEditClick = {
                editHabitData = habit
                selectedHabitForMenu = null
            },
            onDeleteClick = {
                deleteHabitData = habit
                selectedHabitForMenu = null
            },
            onArchiveToggleClick = {
                viewModel.toggleArchive(habit)
                selectedHabitForMenu = null
            }
        )
    }
}

internal fun habitDue(habit: Habit, day: LocalDate, actualToday: LocalDate, history: List<HabitScheduleVersion>): Boolean {
    if (habit.archived || (habit.creationDateKnown && day.toEpochDay() < habit.createdEpochDay)) return false
    val version = history.filter { it.habitId == habit.id && it.effectiveFrom <= day }.maxByOrNull { it.effectiveFrom }
    if (version == null && day < actualToday) return false
    return HabitProgressRules.isDue(habit, day, version ?: HabitProgressRules.version(habit, day))
}

@Composable
@OptIn(ExperimentalFoundationApi::class)
fun HabitRow(
    habit: Habit,
    logs: List<HabitLog>,
    isReorderMode: Boolean,
    onDayClick: (LocalDate) -> Unit,
    onMenuClick: () -> Unit,
    today: LocalDate = LocalDate.now(),
    todayTargetMs: Long? = null,
    readOnly: Boolean = false,
    activeFocus: Boolean = false,
    exceptionToday: Boolean = false,
    events: List<HabitEvent> = emptyList(),
    eventHistory: List<HabitScheduleVersion> = emptyList(),
    onEventInfo: (LocalDate) -> Unit = {},
    isDueOnDate: (LocalDate) -> Boolean = { HabitScheduleLogic.isDueOnDate(habit, it) },
) {
    val last7Days = remember(today) { (0..6).map { today.minusDays(it.toLong()) }.reversed() }

    Card(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = if (readOnly) 0.8f else 0.5f)
        )
    ) {
        Column(Modifier.padding(HabitCardContentPadding)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = habit.name,
                        style = MaterialTheme.typography.titleLarge,
                        fontWeight = FontWeight.Bold
                    )
                    if (logs.any { it.date==today && it.value<0 }) Text("No realizado",color=MaterialTheme.colorScheme.error,style=MaterialTheme.typography.labelMedium)
                    if (habit.name.trim().equals("Avanzar en tasks",true)) Text("${(logs.firstOrNull { it.date==today && it.completionSource=="linked_tasks" }?.value ?: 0).coerceIn(0,3)} de 3",style=MaterialTheme.typography.labelMedium)
                    if (exceptionToday) Text(stringResource(R.string.habit_event_exempted),
                        style = MaterialTheme.typography.labelMedium, color = if (MaterialTheme.colorScheme.background.luminance() < 0.5f) Color(0xFF91B7FF) else Color(0xFF225AB0))
                    if (todayTargetMs != null && todayTargetMs > 0) {
                        val done = logs.filter { it.date == today }.maxByOrNull { it.id }?.durationMs?.coerceAtLeast(0) ?: 0L
                        val number = java.text.NumberFormat.getNumberInstance(LocalConfiguration.current.locales[0]).apply { maximumFractionDigits = 2 }
                        Text(stringResource(R.string.habit_today_progress, "${number.format(todayTargetMs / 60_000.0)} min", "${number.format(done / 60_000.0)} min"),
                            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        LinearProgressIndicator(progress = { (done.toFloat() / todayTargetMs).coerceIn(0f, 1f) },
                            modifier = Modifier.fillMaxWidth().padding(top = 4.dp))
                    }
                    if (habit.description.isNotBlank()) {
                        Spacer(modifier = Modifier.height(2.dp))
                        Text(
                            text = habit.description,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.8f),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }
                
                if (isReorderMode) {
                    Icon(
                        imageVector = Icons.Default.Menu,
                        contentDescription = "Drag Handle",
                        tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.6f),
                        modifier = Modifier.padding(8.dp)
                    )
                } else {
                    IconButton(onClick = onMenuClick) {
                        Icon(imageVector = Icons.Default.MoreVert, contentDescription = "Actions")
                    }
                }
            }
            
            if (!isReorderMode) {
                if (readOnly) {
                    val next = (1L..366L).asSequence().map { today.plusDays(it) }.firstOrNull { isDueOnDate(it) }
                    Text(if (next == null) stringResource(R.string.habit_no_next) else
                        stringResource(R.string.habit_next, next.format(java.time.format.DateTimeFormatter.ofLocalizedDate(java.time.format.FormatStyle.MEDIUM).withLocale(LocalConfiguration.current.locales[0]))),
                        style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                Spacer(modifier = Modifier.height(4.dp))
                Text(
                    text = stringResource(R.string.habit_frequency, habit.scheduleType.name),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.7f)
                )
                Spacer(modifier = Modifier.height(8.dp))
                HabitWeekGrid { index ->
                        val date = last7Days[index]
                        val isToday = date == today
                        val log = logs.filter { it.date == date }.maxByOrNull { it.id }
                        val isDue = isDueOnDate(date)
                        val dayEvents = HabitEventRules.visible(events, date)
                        val exempt = HabitEventRules.excepted(dayEvents, habit, date, eventHistory)
                        val blank = log == null || (!log.completed && log.value == 0 && log.durationMs == 0L && log.checklistState.values.none { it })
                        val eventBlue = if (MaterialTheme.colorScheme.background.luminance() < 0.5f) Color(0xFF91B7FF) else Color(0xFF225AB0)

                        val (backgroundColor, textColor) = when {
                            log?.let { com.trackermaster.core.domain.HabitScheduleLogic.isLogComplete(it) && !(activeFocus && date == today && !it.completed) } == true -> Color.Green to Color.Black
                            log != null && log.value < 0 -> Color.Red to Color.White
                            log != null && (log.value > 0 || log.durationMs > 0 || log.checklistState.values.any { it }) -> Color(0xFFFF9800) to Color.Black
                            !isDue -> Color.LightGray.copy(alpha = 0.3f) to MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.5f)
                            exempt && blank -> eventBlue to if (eventBlue.luminance() > 0.5f) Color.Black else Color.White
                            isToday -> Color.Yellow to Color.Black
                            else -> Color.White to Color.Black
                        }

                        Column(
                            verticalArrangement = Arrangement.Center,
                            horizontalAlignment = Alignment.CenterHorizontally,
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(min = 48.dp)
                                .semantics { contentDescription = "$date${if (log?.value == -1) ", No realizado" else ""}${if (exempt && blank) ", exceptuado por evento" else if (dayEvents.isNotEmpty()) ", con evento" else ""}" }
                                .then(if ((isDue && !readOnly) || dayEvents.isNotEmpty()) Modifier.combinedClickable(
                                    onClick = { if (isDue && !readOnly) onDayClick(date) else if (dayEvents.isNotEmpty()) onEventInfo(date) },
                                    onLongClick = { if (dayEvents.isNotEmpty()) onEventInfo(date) }) else Modifier)
                                .padding(vertical = 2.dp)
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(28.dp)
                                    .testTag("habit_circle:${habit.id}:$index")
                                    .background(backgroundColor, CircleShape),
                                contentAlignment = Alignment.Center
                            ) {
                                Text(
                                    text = date.dayOfMonth.toString(),
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = textColor
                                )
                                if (dayEvents.isNotEmpty()) Box(Modifier.align(Alignment.TopEnd).size(10.dp)
                                    .background(eventBlue, CircleShape).border(1.dp, textColor, CircleShape)
                                    .clickable { onEventInfo(date) })
                            }
                        }
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun HabitBottomSheet(
    habit: Habit,
    streakInfo: StreakInfo?,
    completionsCount: Int,
    dynamicGoal: DynamicGoal? = null,
    detailContent: @Composable () -> Unit = {},
    onDismissRequest: () -> Unit,
    onReminderClick: () -> Unit,
    onDescriptionClick: () -> Unit,
    onCalendarClick: () -> Unit,
    onReadClick: (() -> Unit)? = null,
    onShareClick: () -> Unit,
    onEditClick: () -> Unit,
    onDeleteClick: () -> Unit,
    onArchiveToggleClick: () -> Unit
) {
    ModalBottomSheet(
        onDismissRequest = onDismissRequest,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = false),
        containerColor = MaterialTheme.colorScheme.surface
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .navigationBarsPadding()
                .padding(horizontal = 24.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp)
        ) {
            Column {
                Text(
                    text = habit.name,
                    style = MaterialTheme.typography.titleLarge,
                    fontWeight = FontWeight.Bold
                )
                if (habit.description.isNotBlank()) {
                    Spacer(modifier = Modifier.height(4.dp))
                    Text(
                        text = habit.description,
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                dynamicGoal?.let { goal ->
                    val reason = when (goal.reason) {
                        "NO_PROGRESS" -> stringResource(R.string.dynamic_reason_no_progress)
                        "PARTIAL" -> stringResource(R.string.dynamic_reason_partial)
                        "COMPLETE" -> stringResource(R.string.dynamic_reason_complete)
                        "EXEMPTED" -> stringResource(R.string.dynamic_reason_exempted)
                        else -> ""
                    }
                    val message = when {
                        goal.reason == "EXISTING" -> stringResource(R.string.dynamic_existing_reason, goal.targetMinutes)
                        goal.previousTargetMinutes == null -> stringResource(R.string.dynamic_initial_reason, goal.targetMinutes)
                        else -> stringResource(R.string.dynamic_change_reason, goal.targetMinutes, goal.previousTargetMinutes ?: 0L,
                            java.text.NumberFormat.getNumberInstance(LocalConfiguration.current.locales[0]).apply { maximumFractionDigits = 2 }
                                .format((goal.previousProgressMs ?: 0L) / 60_000.0), reason)
                    }
                    Text(message, style = MaterialTheme.typography.bodySmall)
                }
            }

            Card(
                colors = CardDefaults.cardColors(
                    containerColor = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.4f)
                ),
                modifier = Modifier.fillMaxWidth()
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth().padding(16.dp),
                    horizontalArrangement = Arrangement.SpaceEvenly
                ) {
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        Text(
                            text = "${streakInfo?.current ?: 0}d",
                            style = MaterialTheme.typography.titleLarge,
                            fontWeight = FontWeight.Bold,
                            color = MaterialTheme.colorScheme.primary
                        )
                        Text(
                            text = stringResource(R.string.habit_streak_current),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onPrimaryContainer
                        )
                    }
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        Text(
                            text = "${streakInfo?.best ?: 0}d",
                            style = MaterialTheme.typography.titleLarge,
                            fontWeight = FontWeight.Bold,
                            color = MaterialTheme.colorScheme.secondary
                        )
                        Text(
                            text = stringResource(R.string.habit_streak_best),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onPrimaryContainer
                        )
                    }
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        Text(
                            text = completionsCount.toString(),
                            style = MaterialTheme.typography.titleLarge,
                            fontWeight = FontWeight.Bold,
                            color = MaterialTheme.colorScheme.tertiary
                        )
                        Text(
                            text = stringResource(R.string.habit_completions),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onPrimaryContainer
                        )
                    }
                }
            }

            HorizontalDivider()

            LazyColumn(verticalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                item { detailContent() }
                item {
                    val reminderText = if (habit.reminderHour != null && habit.reminderMinute != null) {
                        stringResource(R.string.habit_reminder_set, String.format(java.util.Locale.getDefault(), "%02d:%02d", habit.reminderHour, habit.reminderMinute))
                    } else stringResource(R.string.habit_reminder_add)
                    BottomSheetActionRow(icon = Icons.Default.Notifications, title = reminderText, onClick = onReminderClick)
                }
                item {
                    val descText = if (habit.description.isNotBlank()) stringResource(R.string.habit_desc_modify) else stringResource(R.string.habit_desc_add)
                    BottomSheetActionRow(icon = Icons.Default.Info, title = descText, onClick = onDescriptionClick)
                }
                item {
                    BottomSheetActionRow(icon = Icons.Default.DateRange, title = stringResource(R.string.habit_calendar_historic), onClick = onCalendarClick)
                    if (onReadClick != null) BottomSheetActionRow(icon = Icons.Default.DateRange,
                        title = "Abrir biblioteca con este hábito", onClick = onReadClick)
                }
                item {
                    BottomSheetActionRow(icon = Icons.Default.Share, title = stringResource(R.string.habit_share_progress), onClick = onShareClick)
                }
                item {
                    BottomSheetActionRow(icon = Icons.Default.Edit, title = stringResource(R.string.habit_edit_title), onClick = onEditClick)
                }
                item {
                    val archiveText = if (habit.archived) stringResource(R.string.habit_restore) else stringResource(R.string.habit_archive)
                    BottomSheetActionRow(icon = if (habit.archived) Icons.Default.Refresh else Icons.Default.Archive, title = archiveText, onClick = onArchiveToggleClick)
                }
                item {
                    BottomSheetActionRow(icon = Icons.Default.Delete, title = stringResource(R.string.habit_delete_title), iconColor = MaterialTheme.colorScheme.error, textColor = MaterialTheme.colorScheme.error, onClick = onDeleteClick)
                }
            }
            Spacer(modifier = Modifier.height(16.dp))
        }
    }
}

@Composable
fun BottomSheetActionRow(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    title: String,
    iconColor: Color = MaterialTheme.colorScheme.onSurfaceVariant,
    textColor: Color = MaterialTheme.colorScheme.onSurface,
    onClick: () -> Unit
) {
    Row(
        modifier = Modifier.fillMaxWidth().clickable(onClick = onClick).padding(vertical = 12.dp, horizontal = 8.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Icon(imageVector = icon, contentDescription = title, tint = iconColor, modifier = Modifier.size(24.dp))
        Spacer(modifier = Modifier.width(16.dp))
        Text(text = title, style = MaterialTheme.typography.bodyLarge, color = textColor)
    }
}

@Composable
fun AchievementsScreen(viewModel: HabitsViewModel = hiltViewModel()) {
    val achievements by viewModel.achievements.collectAsStateWithLifecycle()
    LazyColumn(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        items(achievements) { a ->
            Card(Modifier.fillMaxWidth()) {
                Row(Modifier.padding(16.dp), horizontalArrangement = Arrangement.SpaceBetween) {
                    Text(a.title, style = MaterialTheme.typography.titleMedium)
                    Text(a.type, style = MaterialTheme.typography.labelSmall)
                }
            }
        }
    }
}

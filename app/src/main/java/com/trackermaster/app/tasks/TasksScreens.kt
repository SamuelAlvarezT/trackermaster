package com.trackermaster.app.tasks

import androidx.compose.animation.*
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.FilterList
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Archive
import androidx.compose.material.icons.filled.Unarchive
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import com.trackermaster.core.data.repository.TaskRepository
import com.trackermaster.core.domain.model.SubTask
import com.trackermaster.core.domain.model.Task
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import java.time.LocalDateTime
import java.time.LocalDate
import java.time.Instant
import java.time.ZoneOffset
import java.time.temporal.ChronoUnit
import javax.inject.Inject

@HiltViewModel
class TasksViewModel @Inject constructor(
    private val repo: TaskRepository,
    val planner: com.trackermaster.core.data.sync.PlannerRepository,
    val cloud: com.trackermaster.core.data.sync.CloudSyncManager,
    val habits: com.trackermaster.core.data.repository.HabitRepository,
    val assistant: com.trackermaster.core.data.insights.TaskAssistant,
) : ViewModel() {
    val tasks = repo.observeAllTasks().stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5000),
        initialValue = emptyList()
    )

    fun addTask(title: String, date: LocalDate? = null, timeMinutes: Int? = null) {
        if (title.isBlank()) return
        viewModelScope.launch {
            repo.insertTask(Task(title = title, plannedDate = date?.toString(), plannedTimeMinutes = timeMinutes))
        }
    }

    fun toggleTask(task: Task) {
        viewModelScope.launch {
            repo.toggleTask(task)
        }
    }

    fun deleteTask(task: Task) {
        viewModelScope.launch {
            repo.deleteTask(task)
        }
    }

    fun archiveTask(task: Task) {
        viewModelScope.launch { repo.setArchived(task.id,!task.archived) }
    }

    fun planTask(task: Task, day: String?) {
        if (day != null && runCatching { java.time.LocalDate.parse(day) }.isFailure) return
        viewModelScope.launch { repo.setPlannedDate(task.id, day) }
    }

    fun setTime(task: Task, minutes: Int?) = viewModelScope.launch { repo.setPlannedTime(task.id, minutes) }

    fun updateDetails(task: Task) = viewModelScope.launch { repo.updateDetails(task) }

    fun toggleSubtask(task: Task, index: Int) {
        viewModelScope.launch {
            repo.editSubtasks(task.id) { steps -> steps.mapIndexed { i, subtask ->
                if (i == index && task.subtasks.getOrNull(i) == subtask) subtask.copy(completed = !subtask.completed) else subtask
            } }
        }
    }

    fun addSubtask(task: Task, title: String) {
        if (title.isBlank()) return
        viewModelScope.launch {
            repo.editSubtasks(task.id) { it + SubTask(title.trim()) }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun TasksScreen(
    modifier: Modifier = Modifier,
    initialTaskId: Long? = null,
    vm: TasksViewModel = hiltViewModel(),
    onFocus: () -> Unit = {},
) {
    val tasks by vm.tasks.collectAsStateWithLifecycle()
    var showAgenda by androidx.compose.runtime.saveable.rememberSaveable { mutableStateOf(false) }
    if (showAgenda) {
        androidx.activity.compose.BackHandler { showAgenda = false }
        PlannerScreen(tasks, vm, { showAgenda = false }, onFocus)
        return
    }
    var newTaskText by remember { mutableStateOf("") }
    var newTaskDate by remember { mutableStateOf<LocalDate?>(null) }
    var newTaskTime by remember { mutableStateOf<Int?>(null) }
    var choosingNewDate by remember { mutableStateOf(false) }
    var choosingNewTime by remember { mutableStateOf(false) }

    var search by remember {mutableStateOf(false)}
    var query by remember {mutableStateOf("")}
    var filtering by remember {mutableStateOf(false)}
    var filter by remember {mutableStateOf("Pendientes")}
    var order by remember {mutableStateOf("Recientes")}
    var category by remember { mutableStateOf<Pair<String,String>?>(null) }
    val assistantStatus by vm.assistant.status.collectAsStateWithLifecycle()
    var details by remember { mutableStateOf<Task?>(null) }
    var promptFor by remember { mutableStateOf<Task?>(null) }
    details?.let { task ->
        TaskDetailsDialog(task,{details=null}) { updated -> vm.updateDetails(updated); details=null }
    }
    promptFor?.let { task -> TaskPromptDialog(task,vm.assistant) { promptFor=null } }
    fun categoryValue(task: Task, name: String) = when(name) {
        "Área" -> task.area
        "Proyecto" -> task.project
        else -> task.priority
    }
    val visible=tasks.filter { task -> category?.let { (name,value) -> categoryValue(task,name)==value } != false }.filter {
        listOf(it.title,it.project,it.area,it.priority,it.estimatedMinutes?.toString().orEmpty()).any { field -> field.contains(query,true) } && when(filter) {
        "Pendientes" -> !it.archived && !it.completed;"Completadas" -> !it.archived && it.completed
        "Archivadas" -> it.archived
        "Vencidas" -> !it.archived && !it.completed && it.plannedDate?.let { d ->runCatching {java.time.LocalDate.parse(d)<java.time.LocalDate.now()}.getOrDefault(false)}==true
        else -> !it.archived
    }}.let { list ->when(order) {
        "Título" -> list.sortedBy {it.title.lowercase()}
        "Vencimiento" -> list.sortedBy {it.plannedDate ?: "9999"}
        "Prioridad" -> list.sortedBy { listOf("Alta","Media","Baja","").indexOf(it.priority) }
        "Proyecto" -> list.sortedBy {it.project.lowercase()}
        "Área" -> list.sortedBy {it.area.lowercase()}
        "Estimación" -> list.sortedBy {it.estimatedMinutes ?: Int.MAX_VALUE}
        else ->list
    } }
    val listState = rememberLazyListState()
    if (choosingNewDate) TaskDatePicker(newTaskDate, onDismiss = { choosingNewDate = false }, onSelect = {
        newTaskDate = it; choosingNewDate = false
    })
    if (choosingNewTime) TaskTimePicker(newTaskTime, onDismiss = { choosingNewTime = false }, onSelect = {
        newTaskTime = it; choosingNewTime = false
    })
    LaunchedEffect(initialTaskId, visible.map { it.id }) {
        val index = visible.indexOfFirst { it.id == initialTaskId }
        if (initialTaskId != null && index >= 0) listState.scrollToItem(index)
    }
    Scaffold(
        contentWindowInsets=WindowInsets(0,0,0,0),
        topBar = {
            TopAppBar(
                title = { Text("Tasks") },actions={
                    TextButton({ showAgenda = true }) { Text("Agenda") }
                    IconButton({search=!search}) {Icon(Icons.Default.Search,"Buscar tareas")}
                    Box {IconButton({filtering=true}) {Icon(Icons.Default.FilterList,"Filtrar y ordenar")}
                        DropdownMenu(filtering,{filtering=false}) {
                            listOf("Todas","Pendientes","Completadas","Archivadas","Vencidas").forEach {f ->DropdownMenuItem(text={Text(f)},onClick={filter=f;filtering=false})}
                            listOf("Recientes","Título","Vencimiento","Prioridad","Proyecto","Área","Estimación").forEach {o ->DropdownMenuItem(text={Text("Ordenar: $o")},onClick={order=o;filtering=false})}
                            if (category != null) DropdownMenuItem(text={Text("Quitar filtro de clasificación")},onClick={category=null;filtering=false})
                            listOf("Prioridad","Proyecto","Área").forEach { name ->
                                tasks.map { categoryValue(it,name) }.filter(String::isNotBlank).distinct().sorted().forEach { value ->
                                    DropdownMenuItem(text={Text("$name · $value")},onClick={category=name to value;filtering=false})
                                }
                            }
                        }
                    }
                }
            )
        },
        modifier = modifier
    ) { paddingValues ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(paddingValues)
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp)
        ) {
            Text("Filtro: $filter" + (category?.let { " · ${it.second}" } ?: ""), style = MaterialTheme.typography.labelLarge)
            assistantStatus?.let { Text(it, style = MaterialTheme.typography.labelSmall) }
            if(search) OutlinedTextField(query,{query=it},label={Text("Buscar tareas")},modifier=Modifier.fillMaxWidth())
            // Task input row
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                OutlinedTextField(
                    value = newTaskText,
                    onValueChange = { newTaskText = it },
                    label = { Text("New task...") },
                    modifier = Modifier.weight(1f),
                    singleLine = true
                )
                IconButton(
                    onClick = {
                        vm.addTask(newTaskText, newTaskDate, newTaskTime)
                        newTaskText = ""
                        newTaskDate = null
                        newTaskTime = null
                    },
                    modifier = Modifier
                        .size(56.dp)
                        .background(MaterialTheme.colorScheme.primaryContainer, RoundedCornerShape(12.dp))
                ) {
                    Icon(
                        imageVector = Icons.Default.Add,
                        contentDescription = "Add task",
                        tint = MaterialTheme.colorScheme.onPrimaryContainer
                    )
                }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                TextButton(onClick = { choosingNewDate = true }) { Text(newTaskDate?.toString() ?: "Sin fecha") }
                TextButton(onClick = { choosingNewTime = true }) { Text(taskTimeLabel(newTaskTime)) }
            }

            // Task list
            if (visible.isEmpty()) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .weight(1f),
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        text = "No tasks yet. Create one!",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            } else {
                LazyColumn(
                    state = listState,
                    modifier = Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    items(visible, key = { it.id }) { task ->
                        TaskRow(
                            task = task,
                            initiallyExpanded = task.id == initialTaskId,
                            onToggle = { vm.toggleTask(task) },
                            onDelete = { vm.deleteTask(task) },
                            onArchive = { vm.archiveTask(task) },
                            onToggleSubtask = { index -> vm.toggleSubtask(task, index) },
                            onAddSubtask = { title -> vm.addSubtask(task, title) },
                            onPlan = { day -> vm.planTask(task, day) },
                            onTime = { minutes -> vm.setTime(task, minutes) },
                            onDetails = { details=task },
                            onPrompt = { promptFor=task },
                        )
                    }
                }
            }
        }
    }
}

@Composable
fun TaskRow(
    task: Task,
    onToggle: () -> Unit,
    onDelete: () -> Unit,
    onArchive: () -> Unit = {},
    onToggleSubtask: (Int) -> Unit,
    onAddSubtask: (String) -> Unit,
    onPlan: (String?) -> Unit = {},
    onTime: (Int?) -> Unit = {},
    initiallyExpanded: Boolean = false,
    onDetails: (() -> Unit)? = null,
    onPrompt: (() -> Unit)? = null,
) {
    var expanded by remember(task.id, initiallyExpanded) { mutableStateOf(initiallyExpanded) }
    var subtaskText by remember { mutableStateOf("") }
    var choosingDate by remember(task.id) { mutableStateOf(false) }
    var choosingTime by remember(task.id) { mutableStateOf(false) }
    val plannedDay = task.plannedDate?.let { runCatching { LocalDate.parse(it) }.getOrNull() }
    if (choosingDate) TaskDatePicker(plannedDay, onDismiss = { choosingDate = false }, onSelect = {
        onPlan(it?.toString()); choosingDate = false
    })
    if (choosingTime) TaskTimePicker(task.plannedTimeMinutes, onDismiss = { choosingTime = false }, onSelect = {
        onTime(it); choosingTime = false
    })
    val completedSubtasks = task.subtasks.count { it.completed }
    val progress = if (task.subtasks.isEmpty()) 0f else completedSubtasks.toFloat() / task.subtasks.size
    Card(
        modifier = Modifier
            .fillMaxWidth(),
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f)
        )
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            if (expanded) {
                Row {
                    onDetails?.let { TextButton(it) { Text("Editar") } }
                    onPrompt?.let { TextButton(it) { Text("Prompt") } }
                }
                TextButton(onClick = { choosingDate = true }) { Text("Fecha: ${plannedDay ?: "Sin fecha"}") }
                TextButton(onClick = { choosingTime = true }) { Text(taskTimeLabel(task.plannedTimeMinutes)) }
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                Checkbox(
                    checked = task.completed,
                    onCheckedChange = { onToggle() }
                )
                Spacer(modifier = Modifier.width(8.dp))
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = task.title,
                        style = MaterialTheme.typography.bodyLarge,
                        textDecoration = if (task.completed) TextDecoration.LineThrough else null,
                        color = if (task.completed) MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.6f) else MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Text(
                        text = if (task.completed) "Completed" else pendingLabel(task.createdAt),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.72f),
                    )
                    if (task.plannedDate != null || task.plannedTimeMinutes != null) {
                        Text(listOfNotNull(task.plannedDate, task.plannedTimeMinutes?.let(::taskTimeLabel)).joinToString(" · "),
                            style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    val details = listOfNotNull(task.priority,task.area,task.project,task.estimatedMinutes?.let { "$it min" })
                        .filter { it.isNotBlank() }
                    if (details.isNotEmpty()) Text(details.joinToString(" · "),style=MaterialTheme.typography.labelSmall)
                }
                IconButton(onClick = { expanded = !expanded }) {
                    Icon(
                        imageVector = if (expanded) Icons.Default.ExpandLess else Icons.Default.ExpandMore,
                        contentDescription = "Subtasks"
                    )
                }
                IconButton(onClick = onArchive) {
                    Icon(if (task.archived) Icons.Default.Unarchive else Icons.Default.Archive,
                        contentDescription = if (task.archived) "Desarchivar tarea" else "Archivar tarea")
                }
                IconButton(onClick = onDelete) {
                    Icon(
                        imageVector = Icons.Default.Delete,
                        contentDescription = "Delete task",
                        tint = MaterialTheme.colorScheme.error
                    )
                }
            }
            if (task.subtasks.isNotEmpty()) {
                LinearProgressIndicator(progress = { progress }, modifier = Modifier.fillMaxWidth())
                Text(
                    text = "$completedSubtasks/${task.subtasks.size} subtasks",
                    style = MaterialTheme.typography.labelSmall,
                )
            }
            AnimatedVisibility(expanded) {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    task.subtasks.forEachIndexed { index, subtask ->
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Checkbox(checked = subtask.completed, onCheckedChange = { onToggleSubtask(index) })
                            Text(
                                text = if (subtask.generated) "${subtask.title} · IA" else subtask.title,
                                textDecoration = if (subtask.completed) TextDecoration.LineThrough else null,
                                modifier = Modifier.weight(1f),
                            )
                        }
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                        OutlinedTextField(
                            value = subtaskText,
                            onValueChange = { subtaskText = it },
                            label = { Text("New subtask") },
                            singleLine = true,
                            modifier = Modifier.weight(1f),
                        )
                        IconButton(onClick = {
                            onAddSubtask(subtaskText)
                            subtaskText = ""
                        }) {
                            Icon(Icons.Default.Add, contentDescription = "Add subtask")
                        }
                    }
                }
            }
        }
    }
}

private fun taskTimeLabel(minutes: Int?): String = if (minutes == null || minutes !in 0..1439) "Sin hora"
    else "Hora: %02d:%02d".format(minutes / 60, minutes % 60)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun TaskTimePicker(initial: Int?, onDismiss: () -> Unit, onSelect: (Int?) -> Unit) {
    val safe = initial?.takeIf { it in 0..1439 }
    val state = rememberTimePickerState(initialHour = safe?.div(60) ?: 12, initialMinute = safe?.rem(60) ?: 0, is24Hour = true)
    AlertDialog(onDismissRequest = onDismiss, title = { Text("Hora de la tarea") },
        text = { TimePicker(state) }, confirmButton = { TextButton(onClick = { onSelect(state.hour * 60 + state.minute) }) { Text("Guardar") } },
        dismissButton = { Row { TextButton(onClick = { onSelect(null) }) { Text("Sin hora") }; TextButton(onClick = onDismiss) { Text("Cancelar") } } })
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun TaskDatePicker(selected: LocalDate?, onDismiss: () -> Unit, onSelect: (LocalDate?) -> Unit) {
    val picker = rememberDatePickerState(initialSelectedDateMillis = selected?.atStartOfDay(ZoneOffset.UTC)?.toInstant()?.toEpochMilli())
    DatePickerDialog(onDismissRequest = onDismiss,
        confirmButton = { TextButton(onClick = {
            picker.selectedDateMillis?.let { onSelect(Instant.ofEpochMilli(it).atZone(ZoneOffset.UTC).toLocalDate()) }
        }, enabled = picker.selectedDateMillis != null) { Text("Confirmar") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancelar") } }) {
        Column {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceEvenly) {
                TextButton(onClick = { onSelect(LocalDate.now()) }) { Text("Hoy") }
                TextButton(onClick = { onSelect(LocalDate.now().plusDays(1)) }) { Text("Mañana") }
                TextButton(onClick = { onSelect(null) }) { Text("Sin fecha") }
            }
            DatePicker(state = picker)
        }
    }
}

private fun pendingLabel(createdAt: LocalDateTime): String {
    if (createdAt.atZone(java.time.ZoneId.systemDefault()).toInstant().toEpochMilli() == 0L) {
        return "Creation date unavailable"
    }
    val days = ChronoUnit.DAYS.between(createdAt.toLocalDate(), LocalDateTime.now().toLocalDate())
    return when {
        days <= 0 -> "Pending today"
        days == 1L -> "Pending for 1 day"
        else -> "Pending for $days days"
    }
}

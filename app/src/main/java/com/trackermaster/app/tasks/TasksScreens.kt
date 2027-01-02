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
import com.trackermaster.core.domain.model.TaskOrdering
import com.trackermaster.core.domain.model.TaskPriorityRules
import com.trackermaster.core.domain.model.TaskHorizon
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.repeatOnLifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import kotlinx.coroutines.delay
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
    val decisionClient: com.trackermaster.core.data.insights.TaskDecisionClient,
    val transcribeClient: com.trackermaster.core.data.insights.TaskTranscribeClient,
    val life: com.trackermaster.core.data.insights.LifeRepository,
    focus: com.trackermaster.core.data.repository.FocusRepository,
    val digitalUsage: com.trackermaster.core.data.insights.DigitalUsageHistory,
) : ViewModel() {
    val focusSessions = focus.observeSessions()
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
        val step = task.subtasks.getOrNull(index) ?: return
        viewModelScope.launch {
            repo.editSubtasks(task.id) { steps -> steps.map { subtask ->
                if (subtask.stableId == step.stableId && subtask.completed == step.completed) {
                    subtask.copy(completed = !subtask.completed)
                } else subtask
            } }
        }
    }

    fun estimateStep(taskId: Long, stepId: String, minutes: Int?) = viewModelScope.launch {
        repo.editSubtasks(taskId) { steps ->
            steps.map { if (it.stableId == stepId) it.copy(estimatedMinutes = minutes) else it }
        }
    }

    suspend fun savePrerequisites(task: Task, selected: List<Long>) =
        repo.savePrerequisites(task.id, task.prerequisiteIds, selected)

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
    onFocus: (com.trackermaster.core.domain.model.FocusActivity) -> Unit = {},
    onPlanningReview: () -> Unit = {},
) {
    val tasks by vm.tasks.collectAsStateWithLifecycle()
    var showAgenda by androidx.compose.runtime.saveable.rememberSaveable { mutableStateOf(false) }
    if (showAgenda) {
        androidx.activity.compose.BackHandler { showAgenda = false }
        PlannerScreen(tasks, vm, { showAgenda = false }, onFocus, onPlanningReview)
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
    var horizon by remember { mutableStateOf<TaskHorizon?>(null) }
    var order by remember {mutableStateOf("Recomendada")}
    val autoDecision by vm.decisionClient.automatic.collectAsStateWithLifecycle()
    val fallbackDecision by vm.decisionClient.fallback.collectAsStateWithLifecycle()
    val decisionConfigured by vm.decisionClient.configured.collectAsStateWithLifecycle()
    var confirmAuto by remember { mutableStateOf(false) }
    var confirmFallback by remember { mutableStateOf(false) }
    var rankings by remember { mutableStateOf<Map<Task,TaskOrdering>>(emptyMap()) }
    var decisionBusy by remember { mutableStateOf(false) }
    var decisionStatus by remember { mutableStateOf(vm.decisionClient.summary()) }
    var today by remember { mutableStateOf(LocalDate.now(java.time.ZoneId.of("America/Bogota"))) }
    val lifecycle=LocalLifecycleOwner.current.lifecycle
    LaunchedEffect(lifecycle) {
        lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            while(true) { today=LocalDate.now(java.time.ZoneId.of("America/Bogota")); delay(60_000) }
        }
    }
    LaunchedEffect(tasks,today,autoDecision,fallbackDecision,decisionConfigured,lifecycle) {
        rankings=emptyMap()
        if(!autoDecision || !decisionConfigured)return@LaunchedEffect
        lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            delay(800)
            while(true) {
                decisionBusy=true
                try {
                    for(task in TaskPriorityRules.ordered(tasks,today).filter { !it.completed && !it.archived && it.cancelledAtEpoch==null }) {
                        val result=vm.decisionClient.order(task,today)
                        if(result!=null) rankings=rankings+(task to result)
                        decisionStatus=vm.decisionClient.summary()
                    }
                } finally { decisionBusy=false }
                // Refresh after a quota day rolls over or a temporary error clears.
                delay(15*60*1000L)
            }
        }
    }
    if(confirmAuto) AlertDialog(onDismissRequest={confirmAuto=false},title={Text("Decision 2 automático")},
        text={Text("Google Gemini recibirá títulos de tareas y subtareas pendientes, fecha relativa, prioridad, estimación y progreso. No se envían notas, diario, finanzas, identificadores ni fechas exactas. Solo se reorganiza la vista, sin modificar registros. Hasta 24 consultas diarias en este teléfono. Confirma Free Tier y cuota antes de activar. Evita incluir información confidencial en títulos.")},
        confirmButton={TextButton({vm.decisionClient.setAutomatic(true);order="Recomendada";confirmAuto=false}){Text("Activar y autorizar")}},
        dismissButton={TextButton({confirmAuto=false}){Text("Cancelar")}})
    if(confirmFallback) AlertDialog(onDismissRequest={confirmFallback=false},title={Text("Respaldo con Decision 1")},
        text={Text("Si Decision 2 no está disponible, Gemini Decision 1 podrá recibir la misma información autorizada: títulos de tareas y subtareas pendientes, fecha relativa, prioridad, estimación y progreso. No recibe notas, diario, finanzas, identificadores ni fechas exactas. Ambas versiones comparten el límite diario del teléfono. Confirma Free Tier antes de activar.")},
        confirmButton={TextButton({vm.decisionClient.setFallback(true);confirmFallback=false}){Text("Autorizar respaldo")}},
        dismissButton={TextButton({confirmFallback=false}){Text("Cancelar")}})
    var category by remember { mutableStateOf<Pair<String,String>?>(null) }
    val assistantStatus by vm.assistant.status.collectAsStateWithLifecycle()
    var matrixOpen by remember { mutableStateOf(false) }
    var details by remember { mutableStateOf<Task?>(null) }
    var dependenciesFor by remember { mutableStateOf<Task?>(null) }
    var goalsFor by remember { mutableStateOf<Task?>(null) }
    var estimating by remember { mutableStateOf<Pair<Long, SubTask>?>(null) }
    if (matrixOpen) TaskImpactDialog(tasks, { matrixOpen = false }) { task -> matrixOpen = false; details = task }
    var promptFor by remember { mutableStateOf<Task?>(null) }
    details?.let { task ->
        val current = tasks.find { it.id == task.id } ?: task
        TaskDetailsDialog(current, tasks, vm.decisionClient, { details = null },
            { dependenciesFor = current }, { goalsFor = current }) { updated ->
            vm.updateDetails(updated)
            details = null
        }
    }
    dependenciesFor?.let { task ->
        TaskDependenciesDialog(task, tasks, { dependenciesFor = null }) { selected -> vm.savePrerequisites(task, selected) }
    }
    goalsFor?.let { task -> TaskGoalsDialog(task, vm.life) { goalsFor = null } }
    estimating?.let { (taskId, step) ->
        StepEstimateDialog(step, { estimating = null }) { minutes ->
            vm.estimateStep(taskId, step.stableId, minutes)
            estimating = null
        }
    }
    promptFor?.let { task -> TaskPromptDialog(task,vm.assistant) { promptFor=null } }
    fun categoryValue(task: Task, name: String) = when(name) {
        "Área" -> task.area
        "Proyecto" -> task.project
        else -> task.priority
    }
    val byId = tasks.associateBy { it.id }
    val visible=tasks.filter { task -> category?.let { (name,value) -> categoryValue(task,name)==value } != false }.filter {
        (horizon == null || TaskHorizon.of(it.plannedDate, today) == horizon) &&
        (listOf(it.title,it.project,it.area,it.priority,it.estimatedMinutes?.toString().orEmpty()).any { field -> field.contains(query,true) } ||
            it.subtasks.any { step -> step.title.contains(query, true) }) && when(filter) {
        "Pendientes" -> !it.archived && !it.completed;"Completadas" -> !it.archived && it.completed
        "Archivadas" -> it.archived
        "Vencidas" -> !it.archived && !it.completed && it.plannedDate?.let { d ->runCatching {java.time.LocalDate.parse(d)<java.time.LocalDate.now()}.getOrDefault(false)}==true
        else -> !it.archived
    }}.let { list ->when(order) {
        "Título" -> list.sortedBy {it.title.lowercase()}
        "Vencimiento" -> list.sortedBy {it.plannedDate ?: "9999"}
        "Prioridad" -> list.sortedBy { listOf("Alta","Media","Baja","").indexOf(it.priority) }
        "Recomendada" -> TaskPriorityRules.ordered(list,today,if(autoDecision) rankings else emptyMap())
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
                    TextButton({ matrixOpen = true }) { Text("Matriz") }
                    IconButton({search=!search}) {Icon(Icons.Default.Search,"Buscar tareas")}
                    Box {IconButton({filtering=true}) {Icon(Icons.Default.FilterList,"Filtrar y ordenar")}
                        DropdownMenu(filtering,{filtering=false}) {
                            listOf("Todas","Pendientes","Completadas","Archivadas","Vencidas").forEach {f ->DropdownMenuItem(text={Text(f)},onClick={filter=f;filtering=false})}
                            DropdownMenuItem(text = { Text("Cualquier fecha de entrega") }, onClick = { horizon = null; filtering = false })
                            TaskHorizon.entries.forEach { option ->
                                DropdownMenuItem(text = { Text("Entrega · ${option.label}") }, onClick = { horizon = option; filtering = false })
                            }
                            listOf("Recientes","Título","Vencimiento","Prioridad","Recomendada","Proyecto","Área","Estimación").forEach {o ->DropdownMenuItem(text={Text("Ordenar: $o")},onClick={order=o;filtering=false})}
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
            Text(listOfNotNull(filter, horizon?.label, category?.second).joinToString(" · "), style = MaterialTheme.typography.labelLarge)
            assistantStatus?.let { Text(it, style = MaterialTheme.typography.labelSmall) }
            Row(verticalAlignment=Alignment.CenterVertically, modifier=Modifier.fillMaxWidth()) {
                Column(Modifier.weight(1f)) {
                    Text("Orden automático · Decision 2",style=MaterialTheme.typography.labelLarge)
                    Text(if(!decisionConfigured) "Configura Gemini en Ajustes" else if(!autoDecision) "Orden local por fecha y prioridad" else if(decisionBusy) "Organizando tareas y subtareas…" else "$decisionStatus · ${rankings.size} tareas con decisión",style=MaterialTheme.typography.bodySmall)
                }
                Switch(checked=autoDecision,onCheckedChange={enabled -> if(enabled) confirmAuto=true else vm.decisionClient.setAutomatic(false)},enabled=decisionConfigured || autoDecision)
            }
            if(autoDecision) Row(verticalAlignment=Alignment.CenterVertically, modifier=Modifier.fillMaxWidth()) {
                Column(Modifier.weight(1f)) {
                    Text("Respaldo · Decision 1",style=MaterialTheme.typography.labelLarge)
                    Text("Solo cuando Decision 2 no está disponible",style=MaterialTheme.typography.bodySmall)
                }
                Switch(checked=fallbackDecision,onCheckedChange={enabled -> if(enabled) confirmFallback=true else vm.decisionClient.setFallback(false)},enabled=decisionConfigured || fallbackDecision)
            }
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
                VoiceTitleButton(vm.transcribeClient, enabled = newTaskText.isBlank()) { newTaskText = it }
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
                            transcribeClient = vm.transcribeClient,
                            ordering = if(autoDecision && order=="Recomendada") rankings[task] else null,
                            initiallyExpanded = task.id == initialTaskId,
                            onToggle = { vm.toggleTask(task) },
                            onDelete = { vm.deleteTask(task) },
                            onArchive = { vm.archiveTask(task) },
                            onToggleSubtask = { index -> vm.toggleSubtask(task, index) },
                            onAddSubtask = { title -> vm.addSubtask(task, title) },
                            onPlan = { day -> vm.planTask(task, day) },
                            onTime = { minutes -> vm.setTime(task, minutes) },
                            onDetails = { details=task },
                            onEstimateStep = { step -> estimating = task.id to step },
                            pendingDependencies = task.prerequisiteIds.count { byId[it]?.completed != true },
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
    ordering: TaskOrdering? = null,
    transcribeClient: com.trackermaster.core.data.insights.TaskTranscribeClient? = null,
    onEstimateStep: ((SubTask) -> Unit)? = null,
    pendingDependencies: Int = 0,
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
                    val details = listOfNotNull(task.priority,task.area,task.project,task.estimatedMinutes?.let { "$it min" },task.impact?.let { "Impacto $it/5" },task.importance?.let { "Importancia $it/5" })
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
            if (!task.completed && pendingDependencies > 0) {
                Text("Dependencias pendientes · $pendingDependencies", style = MaterialTheme.typography.labelSmall)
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
                    TaskPriorityRules.orderedSteps(task,ordering).forEach { index ->
                        val subtask=task.subtasks[index]
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Checkbox(checked = subtask.completed, onCheckedChange = { onToggleSubtask(index) })
                            Text(
                                text = if (subtask.generated) "${subtask.title} · IA" else subtask.title,
                                textDecoration = if (subtask.completed) TextDecoration.LineThrough else null,
                                modifier = Modifier.weight(1f),
                            )
                            if (onEstimateStep != null) {
                                TextButton({ onEstimateStep(subtask) }) {
                                    Text(subtask.estimatedMinutes?.let { "$it min" } ?: "Estimar")
                                }
                            }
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
                        if (transcribeClient != null) VoiceTitleButton(transcribeClient, enabled = subtaskText.isBlank()) { subtaskText = it }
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

package com.trackermaster.app.tasks

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.trackermaster.core.data.sync.PlanEntry
import com.trackermaster.core.domain.model.Task
import com.trackermaster.core.domain.model.ProgressType
import com.trackermaster.core.domain.HabitScheduleLogic
import com.trackermaster.core.domain.habits.HabitEventRules
import kotlinx.coroutines.flow.combine
import java.time.LocalDate
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

private fun clock(minutes: Int) = "%02d:%02d".format(minutes / 60, minutes % 60)

@Composable
internal fun PlannerScreen(tasks: List<Task>, vm: TasksViewModel, back: () -> Unit, focus: () -> Unit) {
    val cloud by vm.cloud.status.collectAsStateWithLifecycle()
    var day by remember { mutableStateOf(LocalDate.now()) }
    var picking by remember { mutableStateOf(false) }
    var edit by remember { mutableStateOf<PlanEntry?>(null) }
    var entries by remember(day, cloud.signedIn) { mutableStateOf<List<PlanEntry>?>(null) }
    var message by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var retry by remember { mutableIntStateOf(0) }
    val scope = rememberCoroutineScope()
    val ready = cloud.signedIn && cloud.lastCompletedAt > 0
    val activities = remember(tasks) {
        buildMap {
            tasks.filter { !it.archived && it.cancelledAtEpoch == null }.forEach { task ->
                put(task.id.toString(), task.title to task.completed)
                task.subtasks.forEachIndexed { index, step ->
                    put("${task.id}_$index", "${task.title} · ${step.title}" to step.completed)
                }
            }
        }
    }
    LaunchedEffect(day, ready, retry) {
        entries = null
        message = ""
        if (ready) try {
            vm.planner.observe(day).collect { entries = it }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            message = "No se pudo abrir la agenda. Comprueba la conexión y los permisos de Firebase."
        }
    }
    fun save(item: PlanEntry, remove: Boolean = false) {
        if (busy) return
        busy = true
        message = ""
        scope.launch {
            try {
                vm.planner.save(item, remove)
                edit = null
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                message = "No se guardó el cambio. Revisa la conexión o vuelve a abrir el registro actualizado."
            } finally { busy = false }
        }
    }
    if (picking) TaskDatePicker(day, { picking = false }) { day = it ?: day; picking = false }
    edit?.let { item ->
        var draft by remember(item) { mutableStateOf(item) }
        var minutes by remember(item) { mutableStateOf(item.minutes.toString()) }
        var timePicker by remember { mutableStateOf(false) }
        var datePicker by remember { mutableStateOf(false) }
        val duration = minutes.toIntOrNull() ?: 0
        if (timePicker) TaskTimePicker(draft.start, { timePicker = false }) {
            draft = draft.copy(start = it ?: draft.start)
            timePicker = false
        }
        if (datePicker) TaskDatePicker(LocalDate.parse(draft.day), { datePicker = false }) {
            if (it != null) draft = draft.copy(day = it.toString())
            datePicker = false
        }
        AlertDialog(onDismissRequest = { if (!busy) edit = null },
            title = { Text(activities[item.activity]?.first ?: "Compromiso") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (item.activity.isEmpty()) OutlinedTextField(draft.title, {
                        if (it.length <= 250) draft = draft.copy(title = it)
                    }, label = { Text("Nombre") })
                    if (!item.choice) Row {
                        TextButton({ datePicker = true }) { Text(draft.day) }
                        TextButton({ timePicker = true }) { Text(clock(draft.start)) }
                    }
                    OutlinedTextField(minutes, { minutes = it.filter(Char::isDigit).take(4) },
                        label = { Text("Minutos") }, singleLine = true)
                    if (draft.start + duration > 1440) Text("El bloque debe terminar en el mismo día.")
                    if (message.isNotEmpty()) Text(message, color = MaterialTheme.colorScheme.error)
                }
            },
            confirmButton = {
                TextButton({ save(draft.copy(minutes = duration, title = draft.title.trim())) },
                    enabled = !busy && duration in 1..1440 && draft.start + duration <= 1440 &&
                        (draft.activity.isNotEmpty() || draft.title.isNotBlank())) { Text("Guardar") }
            },
            dismissButton = { TextButton({ edit = null }, enabled = !busy) { Text("Cancelar") } })
    }
    val choices = entries.orEmpty().filter { it.choice }
    val blocks = entries.orEmpty().filterNot { it.choice }.sortedBy { it.start }
    val habitFlow = remember(day) {
        combine(vm.habits.observeTodayHabits(day), vm.habits.observeEvents(),
            vm.habits.observeScheduleHistory()) { habits, events, history ->
            habits.filter { (habit, log) ->
                (log == null || !HabitScheduleLogic.isLogComplete(log)) &&
                    !HabitEventRules.excepted(events, habit, day, history)
            }
        }
    }
    val habits by habitFlow.collectAsStateWithLifecycle(initialValue = emptyList())
    LazyColumn(Modifier.fillMaxSize().padding(horizontal = 16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        item {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                TextButton(back) { Text("‹ Tareas") }
                Text("Agenda", Modifier.weight(1f), style = MaterialTheme.typography.titleLarge)
                TextButton({ day = LocalDate.now() }) { Text("Hoy") }
            }
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                TextButton({ day = day.minusDays(1) }) { Text("Anterior") }
                TextButton({ picking = true }) { Text(day.toString()) }
                TextButton({ day = day.plusDays(1) }) { Text("Siguiente") }
            }
            if (!ready) Text("Conecta tu cuenta y completa el primer envío desde Ajustes para compartir la agenda.")
            else if (message.isNotEmpty()) {
                Text(message, color = MaterialTheme.colorScheme.error)
                TextButton({ retry++ }) { Text("Reintentar") }
            } else if (entries == null || busy) LinearProgressIndicator()
        }
        if (day == LocalDate.now() && habits.isNotEmpty()) {
            item { Text("Hábitos pendientes", style = MaterialTheme.typography.titleMedium) }
            items(habits, key = { "habit-${it.first.id}" }) { (habit, log) ->
                val type = log?.progressTypeAtLog ?: habit.progressType
                val timed = type == ProgressType.TIMER || type == ProgressType.STOPWATCH
                val minutes = if (timed) {
                    val goal by remember(habit.id, day) {
                        vm.habits.observeDynamicGoal(habit.id, day)
                    }.collectAsStateWithLifecycle(initialValue = null)
                    val target = log?.targetDurationMsAtLog ?: goal?.targetMinutes?.times(60_000L) ?: habit.targetDurationMs
                    ((target - (log?.durationMs ?: 0L)).coerceAtLeast(0L) + 59_999L) / 60_000L
                } else null
                Text(habit.name + (minutes?.let { " · $it min" } ?: ""))
            }
        }
        if (!ready || entries == null) return@LazyColumn
        item {
            Text("Calendario", style = MaterialTheme.typography.titleMedium)
            TextButton({ edit = PlanEntry(day.toString(), start = 540, minutes = 60) }) { Text("+ Compromiso") }
        }
        items(blocks, key = { it.key }) { block ->
            Card(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(12.dp)) {
                    Text("${clock(block.start)} – ${clock(block.start + block.minutes)}")
                    Text(block.title.ifBlank { activities[block.activity]?.first ?: "Actividad no disponible" })
                    Row {
                        TextButton({ edit = block }) { Text("Editar") }
                        TextButton({ save(block, true) }, enabled = !busy) { Text("Quitar") }
                    }
                }
            }
        }
        item {
            val pending = choices.filter { activities[it.activity]?.second == false }
            Text("Elegidas · ${pending.sumOf { it.minutes }} min pendientes", style = MaterialTheme.typography.titleMedium)
        }
        items(choices, key = { it.key }) { item ->
            val activity = activities[item.activity]
            Text(activity?.first ?: "Actividad no disponible")
            Row(verticalAlignment = Alignment.CenterVertically) {
                TextButton({ edit = item }) { Text("${item.minutes} min") }
                if (activity?.second == false) TextButton(focus) { Text("Focus") }
                if (activity?.second == true) Text("Hecha")
            }
            Row {
                TextButton({ edit = PlanEntry(day.toString(), item.activity, start = 540, minutes = item.minutes) }) { Text("Reservar") }
                TextButton({ save(item, true) }, enabled = !busy) { Text("Quitar") }
                val task = tasks.find { it.id.toString() == item.activity.substringBefore('_') }
                if (task != null && activity != null) TextButton({
                    val index = item.activity.substringAfter('_', "").toIntOrNull()
                    if (index == null) vm.toggleTask(task) else vm.toggleSubtask(task, index)
                }) { Text(if (activity.second) "Reabrir" else "Completar") }
            }
        }
        item { Text("Lista maestra", style = MaterialTheme.typography.titleMedium) }
        items(activities.keys.filter { key -> activities[key]?.second == false && choices.none { it.activity == key } }) { key ->
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(activities.getValue(key).first, Modifier.weight(1f))
                TextButton({ edit = PlanEntry(day.toString(), key) }) { Text("Elegir") }
            }
        }
    }
}

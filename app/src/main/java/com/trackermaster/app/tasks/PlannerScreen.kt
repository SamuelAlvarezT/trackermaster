package com.trackermaster.app.tasks

import android.Manifest
import android.content.Context
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import com.trackermaster.app.digitalcontext.ContextCalendarBlock
import com.trackermaster.app.digitalcontext.canReadContextCalendar
import com.trackermaster.app.digitalcontext.readContextCalendar
import com.trackermaster.core.data.sync.PlanEntry
import com.trackermaster.core.data.sync.PlanDay
import com.trackermaster.core.data.sync.PlanReview
import com.trackermaster.core.data.sync.PlanLocalState
import com.trackermaster.core.data.sync.PlanSeries
import com.trackermaster.core.domain.model.AgendaBlock
import com.trackermaster.core.domain.model.AgendaChoice
import com.trackermaster.core.domain.model.DailyAgenda
import com.trackermaster.core.domain.model.CalendarRange
import com.trackermaster.core.domain.model.CalendarSlot
import com.trackermaster.core.domain.model.CalendarView
import com.trackermaster.core.domain.model.calendarFreeSlots
import com.trackermaster.core.domain.model.Task
import com.trackermaster.core.domain.model.TaskStepIdentity
import com.trackermaster.core.domain.model.FocusActivity
import com.trackermaster.core.domain.model.focusTotals
import kotlinx.coroutines.flow.flowOf
import java.time.LocalDate
import java.time.ZoneId
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private fun clock(minutes: Int) = "%02d:%02d".format(minutes / 60, minutes % 60)

private data class PlannerActivity(
    val key: String,
    val legacyKey: String,
    val title: String,
    val done: Boolean,
    val minutes: Int?,
    val task: Task,
    val stepIndex: Int? = null,
) {
    val stepId get() = stepIndex?.let { task.subtasks[it].stableId }
}

@Composable
internal fun PlannerScreen(tasks: List<Task>, vm: TasksViewModel, back: () -> Unit,
    focus: (FocusActivity) -> Unit, openReviews: () -> Unit) {
    val cloud by vm.cloud.status.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val calendarPrefs = remember(context) { context.getSharedPreferences("planner_calendar", Context.MODE_PRIVATE) }
    var day by remember { mutableStateOf(LocalDate.now()) }
    var view by remember { mutableStateOf(CalendarView.DAY) }
    val range = view.range(day)
    var calendarBlocks by remember(range) { mutableStateOf<List<PlanEntry>>(emptyList()) }
    var series by remember { mutableStateOf<List<PlanSeries>?>(null) }
    var calendarEdit by remember { mutableStateOf<PlannerBlockEdit?>(null) }
    var external by remember { mutableStateOf(calendarPrefs.getBoolean("external",false)) }
    var externalBlocks by remember(range) { mutableStateOf<List<ContextCalendarBlock>>(emptyList()) }
    var externalMessage by remember { mutableStateOf("") }
    var externalGeneration by remember { mutableIntStateOf(0) }
    var window by remember {
        val saved = CalendarSlot(calendarPrefs.getInt("start",480),calendarPrefs.getInt("end",1080))
        mutableStateOf(saved.takeIf { it.start in 0 until it.end && it.end <= 1440 } ?: CalendarSlot(480,1080))
    }
    var chooseWindowStart by remember { mutableStateOf<Boolean?>(null) }
    var picking by remember { mutableStateOf(false) }
    var edit by remember { mutableStateOf<PlanEntry?>(null) }
    var replan by remember(day) { mutableStateOf<PlanEntry?>(null) }
    var reviewOpen by remember(day) { mutableStateOf(false) }
    var statisticsOpen by remember { mutableStateOf(false) }
    val sessions by vm.focusSessions.collectAsStateWithLifecycle(emptyList())
    val dayFocus = remember(sessions, day) { focusTotals(sessions, day, day.plusDays(1)).associateBy { it.activity.key } }
    var entries by remember(day, cloud.signedIn) { mutableStateOf<List<PlanEntry>?>(null) }
    var dailyPlan by remember(day, cloud.signedIn) { mutableStateOf<PlanDay?>(null) }
    var message by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var retry by remember { mutableIntStateOf(0) }
    val scope = rememberCoroutineScope()
    val ready = cloud.signedIn && cloud.lastCompletedAt > 0
    val externalPermission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        external = granted
        calendarPrefs.edit().putBoolean("external", granted).apply()
        externalGeneration++
    }
    DisposableEffect(lifecycle) {
        val observer = LifecycleEventObserver { _, event -> if (event == Lifecycle.Event.ON_RESUME) externalGeneration++ }
        lifecycle.addObserver(observer)
        onDispose { lifecycle.removeObserver(observer) }
    }
    LaunchedEffect(range, external, externalGeneration) {
        externalBlocks = emptyList()
        externalMessage = ""
        if (external) {
            if (!context.canReadContextCalendar()) externalMessage = "Permite la lectura para mostrar la agenda del dispositivo."
            else try {
                externalBlocks = withContext(Dispatchers.IO) { context.readContextCalendar(range, ZoneId.systemDefault()) }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                externalMessage = "No se pudo consultar la agenda del dispositivo."
            }
        }
    }
    LaunchedEffect(ready, retry) {
        series = null
        if (ready) try {
            vm.planner.observeSeries().collect { series = it }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            series = null
        }
    }
    LaunchedEffect(range, ready, retry) {
        if (ready && range.days.size > 1) try {
            vm.planner.observeCalendar(range).collect { calendarBlocks = it }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            message = "No se pudieron consultar todos los bloques de este período."
        }
    }
    val activities = remember(tasks) {
        buildList {
            tasks.filter { !it.archived && it.cancelledAtEpoch == null }.forEach { task ->
                val taskId = task.id.toString()
                add(PlannerActivity(taskId, taskId, task.title, task.completed, task.estimatedMinutes, task))
                task.subtasks.forEachIndexed { index, step ->
                    add(PlannerActivity(TaskStepIdentity.activity(task.id, step.stableId), "${task.id}_$index",
                        "${task.title} · ${step.title}", step.completed, step.estimatedMinutes, task, index))
                }
            }
        }
    }
    val lookup = remember(activities) {
        buildMap { activities.forEach { put(it.legacyKey, it); put(it.key, it) } }
    }
    fun resolve(entry: PlanEntry): PlannerActivity? = lookup[
        entry.stepId?.let { entry.activity.substringBefore('_') + "_s" + it } ?: entry.activity
    ]
    fun titled(entry: PlanEntry) = entry.title.ifBlank { resolve(entry)?.title ?: "Actividad no disponible" }
    fun calendarItems(
        visible: List<LocalDate>,
        ordinary: List<PlanEntry>,
        device: List<ContextCalendarBlock>,
    ): List<PlannerCalendarItem> = buildList {
        for (block in ordinary) {
            val date = runCatching { LocalDate.parse(block.day) }.getOrNull() ?: continue
            add(PlannerCalendarItem(block.id, date, titled(block), CalendarSlot(block.start, block.start + block.minutes), entry = block))
        }
        for (date in visible) for (definition in series.orEmpty()) {
            if (!definition.occurs(date)) continue
            val block = definition.block.copy(day = date.toString())
            add(PlannerCalendarItem("${block.id}@$date", date, titled(block),
                CalendarSlot(block.start, block.start + block.minutes), entry = block, series = definition))
        }
        for (event in device) add(PlannerCalendarItem("external-${event.key}", event.day, event.title, event.slot,
            allDay = event.allDay, busy = event.busy))
    }.sortedWith(compareBy<PlannerCalendarItem> { it.day }.thenBy { it.slot.start }.thenBy { it.id })
    val visibleBlocks = calendarItems(range.days,
        calendarBlocks.filter { it.day != day.toString() } + entries.orEmpty().filterNot { it.choice }, externalBlocks)
    val selectedBlocks = visibleBlocks.filter { it.day == day }
    fun focusTarget(entry: PlanEntry, activity: PlannerActivity): FocusActivity {
        val slots = selectedBlocks.filter { it.entry?.let(::resolve)?.key == activity.key }.map { it.slot }
        val unreserved = calendarFreeSlots(slots, 0, 1440).sumOf { it.end - it.start }
        return FocusActivity(activity.key, activity.title, day, entry.minutes, 1440 - unreserved)
    }

    fun saveCalendar(next: LocalDate?, action: suspend () -> Unit) {
        if (busy) return
        busy = true
        message = ""
        scope.launch {
            try {
                action()
                calendarEdit = null
                if (next != null) day = next
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                message = "No se guardó el bloque. Comprueba la conexión y vuelve a abrir su versión actual."
            } finally { busy = false }
        }
    }

    fun createBlock(entry: PlanEntry = PlanEntry(day.toString(), start = 540, minutes = 60)) {
        message = ""
        calendarEdit = PlannerBlockEdit(entry)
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
    LaunchedEffect(day, ready, retry) {
        dailyPlan = null
        if (ready) try {
            vm.planner.observeDay(day).collect { dailyPlan = it }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            dailyPlan = null
        }
    }
    fun saveDay(updated: PlanDay) {
        if (busy) return
        busy = true
        message = ""
        scope.launch {
            try {
                vm.planner.saveDay(updated)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                message = "No se guardó el orden o la importancia del día. Revisa la agenda actualizada."
            } finally {
                busy = false
            }
        }
    }
    fun save(item: PlanEntry, remove: Boolean = false) {
        if (busy) return
        busy = true
        message = ""
        scope.launch {
            try {
                val entry = item.copy(stepId = item.stepId ?: resolve(item)?.stepId)
                when {
                    remove && entry.localState != null -> vm.planner.discardChoice(entry)
                    !remove && entry.choice && entry.revision == 0L -> vm.planner.enqueueChoice(entry)
                    else -> vm.planner.save(entry, remove)
                }
                edit = null
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                message = "No se guardó el cambio. Revisa la conexión o vuelve a abrir el registro actualizado."
            } finally { busy = false }
        }
    }
    if (picking) TaskDatePicker(day, { picking = false }) { day = it ?: day; picking = false }
    chooseWindowStart?.let { start ->
        TaskTimePicker(if (start) window.start else window.end, { chooseWindowStart = null }) { time ->
            if (time != null) {
                val updated = if (start) window.copy(start = time) else window.copy(end = time)
                if (updated.start in 0 until updated.end) {
                    window = updated
                    calendarPrefs.edit().putInt("start",updated.start).putInt("end",updated.end).apply()
                } else message = "El inicio de la jornada debe ser anterior al final."
            }
            chooseWindowStart = null
        }
    }
    calendarEdit?.let { item ->
        PlannerBlockEditor(item, series != null, loadBlocks = { target ->
            if (target in range) visibleBlocks.filter { it.day == target }
            else {
                val oneDay = CalendarView.DAY.range(target)
                val planned = try {
                    vm.planner.loadCalendarDay(target)
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                    null
                }
                val device = if (external && context.canReadContextCalendar()) {
                    withContext(Dispatchers.IO) { runCatching { context.readContextCalendar(oneDay, ZoneId.systemDefault()) }.getOrDefault(emptyList()) }
                } else emptyList()
                planned?.let { calendarItems(listOf(target),it,device) }
            }
        }, label = resolve(item.entry)?.title, window = window, busy = busy, message = message,
            dismiss = { calendarEdit = null; message = "" },
            editSeries = { definition -> calendarEdit = PlannerBlockEdit(definition.block, definition) },
            save = { block, repeat, end ->
                saveCalendar(LocalDate.parse(block.day)) {
                    val entry = block.copy(stepId = block.stepId ?: resolve(block)?.stepId)
                    when {
                        item.series != null && item.occurrence != null -> vm.planner.changeOccurrence(item.series, item.occurrence, entry)
                        repeat != null -> {
                            val original = item.entry.takeIf { item.series == null && it.revision > 0 }
                            val definition = PlanSeries(entry.copy(revision = if (original != null) 0 else entry.revision),
                                repeat, end, item.series?.skipped.orEmpty())
                            vm.planner.saveSeries(definition, original)
                        }
                        else -> vm.planner.save(entry, remove = false)
                    }
                }
            },
            remove = {
                saveCalendar(null) {
                    if (item.series != null && item.occurrence != null) vm.planner.changeOccurrence(item.series, item.occurrence, null)
                    else vm.planner.save(item.entry, remove = true)
                }
            },
            endSeries = {
                saveCalendar(null) { vm.planner.endSeries(requireNotNull(item.series), requireNotNull(item.occurrence)) }
            },
        )
    }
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
            title = { Text(resolve(item)?.title ?: "Compromiso") },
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
    val dayOrder = dailyPlan?.order.orEmpty().withIndex().associate { it.value to it.index }
    val choices = entries.orEmpty().filter { it.choice }
        .sortedWith(compareBy<PlanEntry> { dayOrder[it.key] ?: Int.MAX_VALUE }.thenBy { it.key })
    val choiceKeys = choices.map { it.key }
    val important = dailyPlan?.important.orEmpty().filter { it in choiceKeys }
    val habitFlow = remember(day) {
        if (day == LocalDate.now()) vm.habits.observeAgendaHabits(day) else flowOf(emptyList())
    }
    val habits by habitFlow.collectAsStateWithLifecycle(initialValue = emptyList())
    val savedReview = dailyPlan?.review
    val closed = savedReview != null
    val review = savedReview ?: PlanReview(
        completed = choices.count { resolve(it)?.done == true },
        pending = choices.count { resolve(it)?.done == false },
        unavailable = choices.count { resolve(it) == null },
        plannedMinutes = choices.sumOf { it.minutes },
        pendingMinutes = choices.filter { resolve(it)?.done == false }.sumOf { it.minutes },
    )
    val capacity = DailyAgenda.capacity(
        choices.filter { resolve(it)?.done != true }.map { AgendaChoice(resolve(it)?.key ?: it.activity, it.minutes) } +
            habits.mapNotNull { habit -> habit.remainingMinutes?.let { AgendaChoice("habit-${habit.id}", it) } },
        selectedBlocks.filter { it.busy }.map {
            AgendaBlock(it.entry?.let { entry -> resolve(entry)?.key ?: entry.activity }.orEmpty(),
                it.slot.start, it.slot.end - it.slot.start)
        },
        from = window.start,
        until = window.end,
    )
    if (statisticsOpen) PlanningDashboard(
        vm, tasks, day, sessions, capacity,
        choices.filter { it.key in important }.firstNotNullOfOrNull { resolve(it)?.takeUnless { row -> row.done }?.title }
            ?: choices.firstNotNullOfOrNull { resolve(it)?.takeIf { row -> !row.done && (row.task.impact ?: 0) >= 4 }?.title },
        { statisticsOpen = false }, openReviews,
    )
    fun moveChoice(key: String, delta: Int) {
        val plan = dailyPlan ?: return
        val index = choiceKeys.indexOf(key)
        val target = index + delta
        if (index < 0 || target !in choiceKeys.indices) return
        val order = choiceKeys.toMutableList()
        order[index] = choiceKeys[target]
        order[target] = key
        saveDay(plan.copy(order = order, important = important))
    }
    fun changeReview(summary: PlanReview?) {
        val current = dailyPlan ?: return
        if (busy) return
        busy = true
        message = ""
        scope.launch {
            try {
                vm.planner.saveReview(current, choices, summary)
                reviewOpen = false
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                message = "No se pudo guardar la revisión. Revisa la última versión de la agenda."
            } finally {
                busy = false
            }
        }
    }
    if (reviewOpen) AlertDialog(
        onDismissRequest = { if (!busy) reviewOpen = false },
        title = { Text(if (closed) "Revisión del día" else "Revisar y cerrar el día") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("${review.completed} hechas · ${review.pending} pendientes")
                if (review.unavailable > 0) Text("${review.unavailable} actividades sin datos de estado")
                Text("${review.plannedMinutes} min previstos · ${review.pendingMinutes} min pendientes")
                if (!closed && review.pending > 0) Text("Puedes reprogramar las pendientes antes de cerrar.")
                if (message.isNotEmpty()) Text(message, color = MaterialTheme.colorScheme.error)
            }
        },
        confirmButton = {
                TextButton({ changeReview(if (closed) null else review.copy(overloadMinutes = capacity?.excess)) },
                    enabled = !busy && (closed || choices.none { it.localState != null })) {
                Text(if (closed) "Reabrir día" else "Cerrar día")
            }
        },
        dismissButton = { TextButton({ reviewOpen = false }, enabled = !busy) { Text("Volver") } },
    )
    replan?.let { choice ->
        var target by remember(choice.key) { mutableStateOf(day.plusDays(1)) }
        var choosing by remember(choice.key) { mutableStateOf(false) }
        if (choosing) TaskDatePicker(target, { choosing = false }) {
            if (it != null) target = it
            choosing = false
        }
        val activity = resolve(choice)
        val due = activity?.task?.plannedDate?.let { runCatching { LocalDate.parse(it) }.getOrNull() }
        AlertDialog(
            onDismissRequest = { if (!busy) replan = null },
            title = { Text("Reprogramar elección") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(activity?.title ?: "Actividad elegida")
                    TextButton({ choosing = true }, enabled = !busy) { Text("Día nuevo · $target") }
                    Text("${choice.minutes} min · Las reservas conservan su horario.")
                    if (due != null && target > due) Text("La entrega es el $due.", color = MaterialTheme.colorScheme.error)
                    if (message.isNotEmpty()) Text(message, color = MaterialTheme.colorScheme.error)
                }
            },
            confirmButton = {
                TextButton({
                    busy = true
                    message = ""
                    scope.launch {
                        try {
                            vm.planner.moveChoice(choice.copy(stepId = choice.stepId ?: activity?.stepId), target)
                            day = target
                            replan = null
                        } catch (cancelled: CancellationException) {
                            throw cancelled
                        } catch (_: Exception) {
                            message = "La elección cambió, ya existe en el día nuevo o la agenda de ese día está cerrada."
                        } finally {
                            busy = false
                        }
                    }
                }, enabled = !busy && target != day) { Text("Mover elección") }
            },
            dismissButton = { TextButton({ replan = null }, enabled = !busy) { Text("Cancelar") } },
        )
    }
    LazyColumn(Modifier.fillMaxSize().padding(horizontal = 16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        item {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                TextButton(back) { Text("‹ Tareas") }
                Text("Agenda", Modifier.weight(1f), style = MaterialTheme.typography.titleLarge)
                TextButton({ statisticsOpen = true }) { Text("Balance") }
                TextButton({ day = LocalDate.now() }) { Text("Hoy") }
            }
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                TextButton({ day = view.move(day,-1) }) { Text("Anterior") }
                TextButton({ picking = true }) { Text(day.toString()) }
                TextButton({ day = view.move(day,1) }) { Text("Siguiente") }
            }
            if (!ready) Text("Conecta tu cuenta y completa el primer envío desde Ajustes para compartir la agenda.")
            else if (message.isNotEmpty()) {
                Text(message, color = MaterialTheme.colorScheme.error)
                TextButton({ retry++ }) { Text("Reintentar") }
            } else if (entries == null || busy) LinearProgressIndicator()
        }
        if (day == LocalDate.now() && habits.isNotEmpty()) {
            item { Text("Hábitos pendientes", style = MaterialTheme.typography.titleMedium) }
            items(habits, key = { "habit-${it.id}" }) { habit ->
                Text(habit.name + (habit.remainingMinutes?.let { " · $it min" } ?: ""))
            }
        }
        if (!ready || entries == null) return@LazyColumn
        item {
            Text("Calendario", style = MaterialTheme.typography.titleMedium)
            CalendarOverview(day, view, range, visibleBlocks, { day = it }, { view = it })
            Row {
                TextButton({ createBlock() }) { Text("+ Compromiso") }
                TextButton({
                    if (!context.canReadContextCalendar()) externalPermission.launch(Manifest.permission.READ_CALENDAR)
                    else {
                        external = !external
                        calendarPrefs.edit().putBoolean("external",external).apply()
                    }
                }) { Text(if (external) "Ocultar agenda externa" else "Agenda del dispositivo") }
            }
            if (externalMessage.isNotEmpty()) Text(externalMessage, style = MaterialTheme.typography.bodySmall)
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("Jornada")
                TextButton({ chooseWindowStart = true }) { Text(calendarClock(window.start)) }
                Text("–")
                TextButton({ chooseWindowStart = false }) { Text(calendarClock(window.end)) }
            }
            val free = calendarFreeSlots(selectedBlocks.filter { it.busy }.map { it.slot }, window.start, window.end)
            Text(free.joinToString(" · ") { "${calendarClock(it.start)}–${calendarClock(it.end)}" }
                .ifBlank { "Jornada ocupada" }, style = MaterialTheme.typography.bodySmall)
        }
        items(selectedBlocks, key = { it.id }) { block ->
            Card(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(12.dp)) {
                    Text(if (block.allDay) "Todo el día" else "${calendarClock(block.slot.start)} – ${calendarClock(block.slot.end)}")
                    Text(block.title)
                    val entry = block.entry
                    if (entry == null) Text("Calendario externo", style = MaterialTheme.typography.labelSmall)
                    else {
                        val tags = listOfNotNull(if (entry.isFlexible) "Flexible" else "Fijo",
                            entry.category?.label, block.series?.repeat?.label)
                        Text(tags.joinToString(" · "), style = MaterialTheme.typography.labelSmall)
                        TextButton({
                            message = ""
                            calendarEdit = PlannerBlockEdit(entry,block.series,block.day.takeIf { block.series != null })
                        }, enabled = !busy) { Text("Editar o mover") }
                    }
                    if (block.busy && selectedBlocks.any { it.id != block.id && it.busy && it.slot.overlaps(block.slot) }) {
                        Text("Coincide con otro bloque", color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.labelSmall)
                    }
                }
            }
        }
        item {
            val pending = choices.filter { resolve(it)?.done == false }
            Text("Elegidas · ${pending.sumOf { it.minutes }} min pendientes", style = MaterialTheme.typography.titleMedium)
            if (capacity != null) {
                Text("Jornada ${calendarClock(window.start)}–${calendarClock(window.end)} · ${capacity.occupied} min ocupados · ${capacity.unreserved} min sin reservar")
                if (capacity.excess > 0) {
                    Text("Sobrecarga de ${capacity.excess} min", color = MaterialTheme.colorScheme.error)
                } else Text("${capacity.free} min disponibles")
            }
            if (important.isNotEmpty()) Text("${important.size} importantes para este día")
            if (dailyPlan != null) TextButton({ message = ""; reviewOpen = true }, enabled = !busy) {
                Text(if (closed) "Día cerrado · Ver revisión" else "Revisar y cerrar")
            }
        }
        items(choices, key = { it.key }) { item ->
            val activity = resolve(item)
            Text(activity?.title ?: "Actividad no disponible")
            val localState = item.localState
            if (localState != null) {
                Text(if (localState == PlanLocalState.PENDING) "Elección pendiente de sincronizar"
                    else "La cuenta tiene otra versión de esta elección.")
                if (localState == PlanLocalState.PENDING && activity?.done == false)
                    TextButton({ focus(focusTarget(item, activity)) }) { Text("Focus") }
                TextButton({ save(item, true) }, enabled = !busy) { Text("Quitar copia local") }
                return@items
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                TextButton({ edit = item }, enabled = !closed) { Text("${item.minutes} min") }
                if (activity?.done == false) TextButton({ focus(focusTarget(item, activity)) }) { Text("Focus") }
                if (activity?.done == true) Text("Hecha")
            }
            activity?.let { selected -> dayFocus[selected.key] }?.let { total ->
                Text("${total.sessionCount} sesiones · ${total.effectiveMs / 60_000} min efectivos · ${total.activity.reservedMinutes} min reservados")
                if (!closed && activity?.done == false && total.remainingMinutes > 0L &&
                    total.remainingMinutes != item.minutes.toLong()) TextButton({
                    edit = item.copy(minutes = total.remainingMinutes.toInt())
                }, enabled = !busy) { Text("Ajustar restante · ${total.remainingMinutes} min") }
            }
            if (dailyPlan != null && !closed) {
                Row {
                    val index = choiceKeys.indexOf(item.key)
                    TextButton({ moveChoice(item.key, -1) }, enabled = !busy && index > 0) { Text("Subir") }
                    TextButton({ moveChoice(item.key, 1) }, enabled = !busy && index < choices.lastIndex) { Text("Bajar") }
                    TextButton({
                        dailyPlan?.let { plan ->
                            val updated = if (item.key in important) important - item.key else important + item.key
                            saveDay(plan.copy(order = choiceKeys, important = updated))
                        }
                    }, enabled = !busy) { Text(if (item.key in important) "Quitar marca" else "Importante") }
                }
                if (activity?.done != true) TextButton({ message = ""; replan = item }, enabled = !busy) {
                    Text("Reprogramar")
                }
            }
            Row {
                TextButton({
                    createBlock(PlanEntry(day.toString(), activity?.legacyKey ?: item.activity, start = 540,
                        minutes = item.minutes, stepId = item.stepId ?: activity?.stepId))
                }) { Text("Reservar") }
                TextButton({ save(item, true) }, enabled = !busy && !closed) { Text("Quitar") }
                if (activity != null) TextButton({
                    val index = activity.stepIndex
                    if (index == null) vm.toggleTask(activity.task) else vm.toggleSubtask(activity.task, index)
                }) { Text(if (activity.done) "Reabrir" else "Completar") }
            }
        }
        val chosen = choices.mapNotNull { resolve(it)?.key }.toSet()
        val tasksById = tasks.associateBy { it.id }
        val plannedRoots = (choices + selectedBlocks.mapNotNull { it.entry }).mapNotNull { resolve(it)?.task?.id }.toSet()
        val ranked = activities.filter {
            !it.done && it.task.id !in plannedRoots &&
                it.minutes?.let { minutes -> minutes <= (capacity?.free ?: 0) } == true &&
                it.task.prerequisiteIds.all { id -> tasksById[id]?.completed == true }
        }.sortedWith(compareBy<PlannerActivity> {
            val due = it.task.plannedDate
            when {
                due.isNullOrBlank() -> 3
                due < day.toString() -> 0
                due == day.toString() -> 1
                else -> 2
            }
        }.thenByDescending { it.task.impact }.thenByDescending { it.task.importance }
            .thenBy { listOf("Alta", "Media", "Baja", "").indexOf(it.task.priority).takeIf { rank -> rank >= 0 } ?: 3 }
            .thenBy { it.task.plannedDate.orEmpty() }.thenBy { it.minutes })
        var available = capacity?.free ?: 0
        val suggestedRoots = mutableSetOf<Long>()
        val candidates = ranked.asSequence().filter { activity ->
            val minutes = requireNotNull(activity.minutes)
            if (minutes > available || !suggestedRoots.add(activity.task.id)) false
            else {
                available -= minutes
                true
            }
        }.take(if (closed) 0 else 3).toList()
        if (candidates.isNotEmpty()) item { Text("Sugerencias para el día", style = MaterialTheme.typography.titleMedium) }
        items(candidates, key = { "suggested-${it.key}" }) { activity ->
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("${activity.title} · ${activity.minutes} min", Modifier.weight(1f))
                TextButton({
                    edit = PlanEntry(day.toString(), activity.legacyKey, minutes = requireNotNull(activity.minutes),
                        stepId = activity.stepId)
                }) { Text("Revisar sugerencia") }
            }
        }
        item { Text("Lista maestra", style = MaterialTheme.typography.titleMedium) }
        items(activities.filter { !it.done && it.key !in chosen }, key = { it.key }) { activity ->
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(activity.title, Modifier.weight(1f))
                TextButton({ edit = PlanEntry(day.toString(), activity.legacyKey, minutes = activity.minutes ?: 25, stepId = activity.stepId) },
                    enabled = !closed) {
                    Text("Elegir")
                }
            }
        }
    }
}

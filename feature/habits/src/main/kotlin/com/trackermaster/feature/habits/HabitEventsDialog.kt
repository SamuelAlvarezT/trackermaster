package com.trackermaster.feature.habits

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.trackermaster.core.domain.habits.HabitEvent
import com.trackermaster.core.domain.habits.HabitEventRules
import com.trackermaster.core.domain.habits.HabitScheduleVersion
import com.trackermaster.core.domain.model.Habit
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneOffset

@Composable
fun HabitEventsDialog(events: List<HabitEvent>, habits: List<Habit>, history: List<HabitScheduleVersion>,
    initialDate: LocalDate? = null, affectedHabits: List<Habit> = habits,
    onDismiss: () -> Unit, onSave: (HabitEvent) -> Unit, onDelete: (Long) -> Unit) {
    var editing by remember { mutableStateOf<HabitEvent?>(null) }
    var deleting by remember { mutableStateOf<HabitEvent?>(null) }
    AlertDialog(onDismissRequest = onDismiss, title = { Text("Eventos") }, text = {
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("Fechas concretas, sin repetición automática. Cada evento se aplica solo a los días programados de cada hábito.", style = MaterialTheme.typography.bodySmall)
            Button(onClick = { editing = HabitEvent(name = "", dates = initialDate?.let { setOf(it) } ?: emptySet()) }) { Text("Crear evento") }
            LazyColumn(Modifier.heightIn(max = 380.dp)) {
                items(events, key = { it.id }) { event ->
                    Column {
                        Text(event.name, style = MaterialTheme.typography.titleSmall)
                        Text(event.dates.sorted().joinToString(), style = MaterialTheme.typography.bodySmall)
                        Row { TextButton(onClick = { editing = event }) { Text("Editar") }
                            TextButton(onClick = { deleting = event }) { Text("Eliminar") } }
                    }
                }
                if (events.isEmpty()) item { Text("No hay eventos.") }
            }
        }
    }, confirmButton = { TextButton(onClick = onDismiss) { Text("Cerrar") } })
    editing?.let { event -> HabitEventEditor(event, habits, onDismiss = { editing = null }, onSave = { onSave(it); editing = null }) }
    deleting?.let { event ->
        val count = affectedHabits.sumOf { habit -> event.dates.count { day -> HabitEventRules.applies(event, habit, day, history) } }
        AlertDialog(onDismissRequest = { deleting = null }, title = { Text("¿Eliminar ${event.name}?") },
            text = { Text("Se quitará la relación del evento con $count combinaciones de hábito y fecha. El progreso guardado se conserva; otros eventos seguirán aplicándose.") },
            confirmButton = { TextButton(onClick = { onDelete(event.id); deleting = null }) { Text("Eliminar") } },
            dismissButton = { TextButton(onClick = { deleting = null }) { Text("Cancelar") } })
    }
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
private fun HabitEventEditor(initial: HabitEvent, habits: List<Habit>, onDismiss: () -> Unit, onSave: (HabitEvent) -> Unit) {
    var name by remember(initial.id) { mutableStateOf(initial.name) }
    var dates by remember(initial.id) { mutableStateOf(initial.dates) }
    var excluded by remember(initial.id) { mutableStateOf(initial.excludedHabits) }
    var excludedDays by remember(initial.id) { mutableStateOf(initial.excludedDays) }
    var rangeStart by remember(initial.id) { mutableStateOf(initial.dates.minOrNull() ?: LocalDate.now()) }
    var rangeEnd by remember(initial.id) { mutableStateOf(initial.dates.maxOrNull() ?: LocalDate.now()) }
    var pickerMode by remember { mutableStateOf<String?>(null) }
    var selectedHabit by remember { mutableStateOf<Long?>(null) }
    AlertDialog(onDismissRequest = onDismiss, title = { Text(if (initial.id == 0L) "Crear evento" else "Editar evento") },
        text = {
            LazyColumn(verticalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.heightIn(max = 560.dp)) {
                item { OutlinedTextField(name, { name = it }, label = { Text("Nombre") }, singleLine = true) }
                item { Text("Fechas elegidas: ${dates.sorted().joinToString()}") }
                item { TextButton(onClick = { pickerMode = "single" }) { Text("Añadir fecha concreta") } }
                items(dates.sorted(), key = { it.toEpochDay() }) { date ->
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                        Text(date.toString()); TextButton(onClick = { dates = dates - date }) { Text("Quitar") }
                    }
                }
                item { Row { TextButton(onClick = { pickerMode = "start" }) { Text("Desde: $rangeStart") }
                    TextButton(onClick = { pickerMode = "end" }) { Text("Hasta: $rangeEnd") } } }
                item { TextButton(enabled = rangeStart <= rangeEnd,
                    onClick = { dates = dates + generateSequence(rangeStart) { it.plusDays(1).takeIf { next -> next <= rangeEnd } }.toSet() }) { Text("Añadir rango") } }
                item { Text("Hábitos incluidos", style = MaterialTheme.typography.titleSmall) }
                items(habits, key = { "habit:${it.id}" }) { habit ->
                    Column {
                        Row { Checkbox(checked = habit.id !in excluded, onCheckedChange = { included ->
                            excluded = if (included) excluded - habit.id else excluded + habit.id
                        }); TextButton(onClick = { selectedHabit = if (selectedHabit == habit.id) null else habit.id }) { Text(habit.name) } }
                        if (selectedHabit == habit.id && habit.id !in excluded) {
                            Text("Quitar días concretos:", style = MaterialTheme.typography.bodySmall)
                            FlowRow(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                                dates.sorted().forEach { date ->
                                    val key = habit.id to date
                                    FilterChip(selected = key in excludedDays,
                                        onClick = { excludedDays = if (key in excludedDays) excludedDays - key else excludedDays + key },
                                        label = { Text(date.toString()) })
                                }
                            }
                        }
                    }
                }
            }
        },
        confirmButton = { TextButton(enabled = name.isNotBlank() && dates.isNotEmpty(), onClick = {
            onSave(initial.copy(name = name.trim(), dates = dates, excludedHabits = excluded, excludedDays = excludedDays.filter { it.second in dates }.toSet()))
        }) { Text("Guardar") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancelar") } })
    pickerMode?.let { mode ->
        val initialDay = when (mode) { "start" -> rangeStart; "end" -> rangeEnd; else -> dates.maxOrNull() ?: LocalDate.now() }
        val picker = rememberDatePickerState(initialSelectedDateMillis = initialDay.atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli())
        DatePickerDialog(onDismissRequest = { pickerMode = null }, confirmButton = {
            TextButton(onClick = {
                val day = picker.selectedDateMillis?.let { Instant.ofEpochMilli(it).atZone(ZoneOffset.UTC).toLocalDate() }
                if (day != null) when (mode) { "start" -> rangeStart = day; "end" -> rangeEnd = day; else -> dates = dates + day }
                pickerMode = null
            }) { Text("Confirmar") }
        }, dismissButton = { TextButton(onClick = { pickerMode = null }) { Text("Cancelar") } }) { DatePicker(picker) }
    }
}

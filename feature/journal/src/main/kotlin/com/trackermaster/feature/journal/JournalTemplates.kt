package com.trackermaster.feature.journal

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.trackermaster.core.data.repository.JournalTemplate
import com.trackermaster.core.data.repository.JournalTemplateDraft
import com.trackermaster.core.domain.model.Habit
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneOffset

@Composable
internal fun JournalTemplatePicker(templates: List<JournalTemplate>, onDismiss: () -> Unit, onChoose: (Long, LocalDate) -> Unit) {
    var date by remember { mutableStateOf(LocalDate.now()) }
    var choosingDate by remember { mutableStateOf(false) }
    AlertDialog(onDismissRequest = onDismiss, title = { Text("Crear desde plantilla") }, text = {
        Column {
            TextButton(onClick = { choosingDate = true }) { Text("Fecha: $date") }
            LazyColumn(Modifier.heightIn(max = 400.dp)) {
                items(templates, key = { it.id }) { template ->
                    TextButton(onClick = { onChoose(template.id, date) }, modifier = Modifier.fillMaxWidth()) { Text(template.name) }
                }
                if (templates.isEmpty()) item { Text("No hay plantillas.") }
            }
        }
    }, confirmButton = { TextButton(onClick = onDismiss) { Text("Cancelar") } })
    if (choosingDate) JournalTemplateDatePicker(date, { choosingDate = false }) { date = it; choosingDate = false }
}

@Composable
internal fun JournalTemplateManager(templates: List<JournalTemplate>, habits: List<Habit>, onDismiss: () -> Unit,
    onSave: (JournalTemplate) -> Unit, onDelete: (Long) -> Unit) {
    var editing by remember { mutableStateOf<JournalTemplate?>(null) }
    var deleting by remember { mutableStateOf<JournalTemplate?>(null) }
    AlertDialog(onDismissRequest = onDismiss, title = { Text("Administrar plantillas") }, text = {
        Column {
            Button(onClick = { editing = JournalTemplate(name = "", fields = listOf("")) }) { Text("Nueva plantilla") }
            LazyColumn(Modifier.heightIn(max = 400.dp)) {
                items(templates, key = { it.id }) { template ->
                    Column { Text(template.name, style = MaterialTheme.typography.titleSmall)
                        Text("${template.fields.size} campos · ${habits.firstOrNull { it.id == template.habitId }?.name ?: "Sin hábito"}")
                        Row { TextButton(onClick = { editing = template }) { Text("Editar") }
                            TextButton(onClick = { deleting = template }) { Text("Eliminar") } }
                    }
                }
            }
        }
    }, confirmButton = { TextButton(onClick = onDismiss) { Text("Cerrar") } })
    editing?.let { template -> JournalTemplateDefinitionEditor(template, habits, onDismiss = { editing = null }, onSave = { onSave(it); editing = null }) }
    deleting?.let { template -> AlertDialog(onDismissRequest = { deleting = null }, title = { Text("¿Eliminar ${template.name}?") },
        text = { Text("Las entradas creadas con esta plantilla se conservarán.") },
        confirmButton = { TextButton(onClick = { onDelete(template.id); deleting = null }) { Text("Eliminar") } },
        dismissButton = { TextButton(onClick = { deleting = null }) { Text("Cancelar") } }) }
}

@Composable
private fun JournalTemplateDefinitionEditor(initial: JournalTemplate, habits: List<Habit>, onDismiss: () -> Unit, onSave: (JournalTemplate) -> Unit) {
    var name by remember(initial.id) { mutableStateOf(initial.name) }
    var lines by remember(initial.id) { mutableStateOf(initial.fields.joinToString("\n")) }
    var habitId by remember(initial.id) { mutableStateOf(initial.habitId) }
    var habitMenu by remember { mutableStateOf(false) }
    val fields = lines.lines().map { it.trim() }.filter { it.isNotEmpty() }
    AlertDialog(onDismissRequest = onDismiss, title = { Text("Plantilla") }, text = {
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedTextField(name, { name = it }, label = { Text("Nombre") }, singleLine = true)
            OutlinedTextField(lines, { lines = it }, label = { Text("Campos: uno por línea") }, minLines = 4)
            Box { OutlinedButton(onClick = { habitMenu = true }) { Text("Hábito: ${habits.firstOrNull { it.id == habitId }?.name ?: "Ninguno"}") }
                DropdownMenu(expanded = habitMenu, onDismissRequest = { habitMenu = false }) {
                    DropdownMenuItem(text = { Text("Sin vínculo") }, onClick = { habitId = null; habitMenu = false })
                    habits.forEach { habit -> DropdownMenuItem(text = { Text(habit.name) }, onClick = { habitId = habit.id; habitMenu = false }) }
                }
            }
        }
    }, confirmButton = { TextButton(enabled = name.isNotBlank() && fields.isNotEmpty(), onClick = {
        onSave(initial.copy(name = name.trim(), fields = fields, habitId = habitId))
    }) { Text("Guardar") } }, dismissButton = { TextButton(onClick = onDismiss) { Text("Cancelar") } })
}

@Composable
internal fun JournalTemplateEditor(initial: JournalTemplateDraft, habits: List<Habit>, busy: Boolean,
    onDismiss: () -> Unit, onSave: (JournalTemplateDraft) -> Unit) {
    val answers = remember(initial.templateId, initial.entry.id) { mutableStateListOf(*initial.fields.indices.map { initial.answers.getOrElse(it) { "" } }.toTypedArray()) }
    var date by remember(initial.templateId, initial.entry.id) { mutableStateOf(initial.entry.contentDate) }
    var choosingDate by remember { mutableStateOf(false) }
    var habitId by remember { mutableStateOf(initial.entry.habitId) }
    var habitMenu by remember { mutableStateOf(false) }
    AlertDialog(onDismissRequest = { if (!busy) onDismiss() }, title = { Text(initial.entry.title) }, text = {
        LazyColumn(Modifier.heightIn(max = 560.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            item { TextButton(onClick = { choosingDate = true }) { Text("Fecha: $date") } }
            items(initial.fields.indices.toList()) { index ->
                OutlinedTextField(value = answers[index], onValueChange = { answers[index] = it },
                    label = { Text(initial.fields[index]) }, modifier = Modifier.fillMaxWidth(), minLines = 2)
            }
            item { Box { OutlinedButton(onClick = { habitMenu = true }) {
                Text("Hábito: ${habits.firstOrNull { it.id == habitId }?.name ?: if (habitId == null) "Ninguno" else "No disponible"}")
            }; DropdownMenu(expanded = habitMenu, onDismissRequest = { habitMenu = false }) {
                DropdownMenuItem(text = { Text("Sin vínculo") }, onClick = { habitId = null; habitMenu = false })
                habits.forEach { habit -> DropdownMenuItem(text = { Text(habit.name) }, onClick = { habitId = habit.id; habitMenu = false }) }
            } } }
        }
    }, confirmButton = { TextButton(enabled = !busy && date <= LocalDate.now(), onClick = {
        onSave(initial.copy(answers = answers.toList(), entry = initial.entry.copy(contentDate = date, habitId = habitId)))
    }) { Text("Guardar") } }, dismissButton = { TextButton(enabled = !busy, onClick = onDismiss) { Text("Cancelar") } })
    if (choosingDate) JournalTemplateDatePicker(date, { choosingDate = false }) { date = it; choosingDate = false }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun JournalTemplateDatePicker(initial: LocalDate, onDismiss: () -> Unit, onSelect: (LocalDate) -> Unit) {
    val picker = rememberDatePickerState(initialSelectedDateMillis = initial.atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli())
    val day = picker.selectedDateMillis?.let { Instant.ofEpochMilli(it).atZone(ZoneOffset.UTC).toLocalDate() }
    DatePickerDialog(onDismissRequest = onDismiss, confirmButton = { TextButton(enabled = day != null && day <= LocalDate.now(), onClick = { day?.let(onSelect) }) { Text("Confirmar") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancelar") } }) { DatePicker(picker) }
}

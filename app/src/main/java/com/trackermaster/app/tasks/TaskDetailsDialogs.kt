package com.trackermaster.app.tasks

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import com.trackermaster.core.data.insights.TaskAssistant
import com.trackermaster.core.domain.model.Task

@Composable
internal fun TaskDetailsDialog(task: Task, dismiss: () -> Unit, save: (Task) -> Unit) {
    var title by remember { mutableStateOf(task.title) }
    var priority by remember { mutableStateOf(task.priority) }
    var area by remember { mutableStateOf(task.area) }
    var project by remember { mutableStateOf(task.project) }
    var estimate by remember { mutableStateOf(task.estimatedMinutes?.toString().orEmpty()) }
    var menu by remember { mutableStateOf(false) }
    val valid = title.isNotBlank() && (estimate.isBlank() || estimate.toIntOrNull()?.let { it in 1..1440 } == true)
    AlertDialog(onDismissRequest=dismiss,title={Text("Editar tarea")},text={
        Column(Modifier.verticalScroll(rememberScrollState())) {
            OutlinedTextField(title,{title=it.take(250)},label={Text("Título")},singleLine=true)
            TextButton({menu=true}) { Text("Prioridad · ${priority.ifBlank { "Sin prioridad" }}") }
            DropdownMenu(menu,{menu=false}) {
                listOf("","Alta","Media","Baja").forEach { value ->
                    DropdownMenuItem(text={Text(value.ifBlank { "Sin prioridad" })},onClick={priority=value;menu=false})
                }
            }
            OutlinedTextField(project,{project=it.take(80)},label={Text("Proyecto")},singleLine=true)
            OutlinedTextField(area,{area=it.take(80)},label={Text("Área")},singleLine=true)
            OutlinedTextField(estimate,{estimate=it.filter(Char::isDigit).take(4)},label={Text("Estimación en minutos")},singleLine=true,
                keyboardOptions=androidx.compose.foundation.text.KeyboardOptions(keyboardType=androidx.compose.ui.text.input.KeyboardType.Number))
        }
    },confirmButton={TextButton({
        save(task.copy(title=title.trim(),priority=priority,project=project.trim(),area=area.trim(),estimatedMinutes=estimate.toIntOrNull()))
    },enabled=valid) {Text("Guardar")}},dismissButton={TextButton(dismiss) {Text("Cancelar")}})
}

@Composable
internal fun TaskPromptDialog(task: Task, assistant: TaskAssistant, dismiss: () -> Unit) {
    var prompt by remember { mutableStateOf(assistant.prompt(task)) }
    AlertDialog(onDismissRequest=dismiss,
        properties=androidx.compose.ui.window.DialogProperties(securePolicy=androidx.compose.ui.window.SecureFlagPolicy.SecureOn),
        title={Text("Prompt")},text={
        Column(Modifier.verticalScroll(rememberScrollState())) {
            OutlinedTextField(prompt,{prompt=it.take(2000)},label={Text("Instrucciones de esta tarea")},modifier=Modifier.fillMaxWidth())
            Text("Gemini usa la configuración de Ajustes. Los cambios se revisan en la siguiente apertura diaria.")
        }
    },confirmButton={TextButton({assistant.savePrompt(task,prompt);dismiss()}) {Text("Guardar")}},
        dismissButton={TextButton(dismiss) {Text("Cancelar")}})
}

package com.trackermaster.app.tasks

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.Alignment
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.trackermaster.core.data.insights.TaskAssistant
import com.trackermaster.core.data.insights.TaskDecisionClient
import com.trackermaster.core.domain.model.Task
import com.trackermaster.core.domain.model.TaskPriorityRules
import kotlinx.coroutines.launch
import java.time.LocalDate
import java.time.ZoneId

@Composable
internal fun TaskDetailsDialog(
    task: Task,
    tasks: List<Task>,
    decisionClient: TaskDecisionClient,
    dismiss: () -> Unit,
    showDependencies: () -> Unit,
    showGoals: () -> Unit,
    save: (Task) -> Unit,
) {
    var title by remember { mutableStateOf(task.title) }
    var priority by remember { mutableStateOf(task.priority) }
    var area by remember { mutableStateOf(task.area) }
    var project by remember { mutableStateOf(task.project) }
    var estimate by remember { mutableStateOf(task.estimatedMinutes?.toString().orEmpty()) }
    var impact by remember { mutableStateOf(task.impact?.toString().orEmpty()) }
    var importance by remember { mutableStateOf(task.importance?.toString().orEmpty()) }
    var menu by remember { mutableStateOf(false) }
    val configured by decisionClient.configured.collectAsStateWithLifecycle()
    val scope=rememberCoroutineScope()
    val facts=TaskPriorityRules.facts(task,LocalDate.now(ZoneId.of("America/Bogota")))
    var consent by remember(task.id) { mutableStateOf(false) }
    var busy by remember(task.id) { mutableStateOf(false) }
    var result by remember(task.id) { mutableStateOf<String?>(null) }
    val valid = (impact.isEmpty() || impact.toIntOrNull()?.let { it in 1..5 } == true) && (importance.isEmpty() || importance.toIntOrNull()?.let { it in 1..5 } == true) && title.isNotBlank() && (estimate.isBlank() || estimate.toIntOrNull()?.let { it in 1..1440 } == true)
    AlertDialog(onDismissRequest={if(!busy)dismiss()},title={Text("Editar tarea")},text={
        Column(Modifier.verticalScroll(rememberScrollState())) {
            OutlinedTextField(title,{title=it.take(250)},label={Text("Título")},singleLine=true)
            TextButton({menu=true}) { Text("Prioridad · ${priority.ifBlank { "Sin prioridad" }}") }
            DropdownMenu(menu,{menu=false}) {
                listOf("","Alta","Media","Baja").forEach { value ->
                    DropdownMenuItem(text={Text(value.ifBlank { "Sin prioridad" })},onClick={priority=value;menu=false})
                }
            }
            TaskCategoryField("Proyecto", project, tasks.map { it.project }) { project = it }
            TaskCategoryField("Área", area, tasks.map { it.area }) { area = it }
            OutlinedTextField(estimate,{estimate=it.filter(Char::isDigit).take(4)},label={Text("Estimación en minutos")},singleLine=true,
                keyboardOptions=androidx.compose.foundation.text.KeyboardOptions(keyboardType=androidx.compose.ui.text.input.KeyboardType.Number))
            OutlinedTextField(impact,{impact=it.filter(Char::isDigit).take(1)},label={Text("Impacto (1–5)")},singleLine=true)
            OutlinedTextField(importance,{importance=it.filter(Char::isDigit).take(1)},label={Text("Importancia (1–5)")},singleLine=true)
            Text("Vacío = sin valorar; la urgencia depende de la entrega.",style=MaterialTheme.typography.bodySmall)
            TextButton(showDependencies, enabled = !busy) {
                Text("Dependencias (${task.prerequisiteIds.size})")
            }
            TextButton(showGoals, enabled = !busy) { Text("Vincular objetivos") }
            HorizontalDivider(Modifier.padding(vertical=12.dp))
            Text("Estado temporal: ${TaskPriorityRules.classify(facts).label}",style=MaterialTheme.typography.titleSmall)
            Text("${facts.timing.label} · Clasificación local. No cambia tu prioridad guardada.",style=MaterialTheme.typography.bodySmall)
            if(!task.completed&&!task.archived&&task.cancelledAtEpoch==null){
                Text("Decision 2 · ${decisionClient.summary()}",style=MaterialTheme.typography.labelMedium)
                if(!configured)Text("Añade tu clave en Ajustes → Gemini para verificar la clasificación.",style=MaterialTheme.typography.bodySmall)
                else if(!decisionClient.ready())Text("Cupo manual no disponible. Se mantiene la clasificación local.",style=MaterialTheme.typography.bodySmall)
                else {
                    Text("Solo envía si la tarea está completada y la categoría temporal; no envía el título, la fecha exacta ni datos personales.",style=MaterialTheme.typography.bodySmall)
                    Row(verticalAlignment=Alignment.CenterVertically){Checkbox(consent,{consent=it},enabled=!busy);Text("Confirmo Free Tier y cuota disponible también en el PC",style=MaterialTheme.typography.bodySmall)}
                    OutlinedButton(onClick={busy=true;scope.launch {try{result=decisionClient.verify(facts,consent)}finally{busy=false;consent=false}}},enabled=consent&&!busy){Text(if(busy)"Verificando…" else "Verificar con Decision 2")}
                }
                result?.let {Text(it,style=MaterialTheme.typography.bodySmall)}
            }
        }
    },confirmButton={TextButton({
        save(task.copy(title=title.trim(),priority=priority,project=project.trim(),area=area.trim(),estimatedMinutes=estimate.toIntOrNull(),impact=impact.toIntOrNull(),importance=importance.toIntOrNull()))
    },enabled=valid&&!busy) {Text("Guardar")}},dismissButton={TextButton(dismiss,enabled=!busy) {Text("Cancelar")}})
}

@Composable
private fun TaskCategoryField(label: String, value: String, existing: List<String>, change: (String) -> Unit) {
    val options = existing.filter(String::isNotBlank).distinct().sorted()
    var open by remember { mutableStateOf(false) }
    OutlinedTextField(value, { change(it.take(80)) }, label = { Text(label) }, singleLine = true,
        trailingIcon = if (options.isEmpty()) null else ({ TextButton({ open = true }) { Text("Elegir") } }))
    DropdownMenu(open, { open = false }) {
        options.forEach { option ->
            DropdownMenuItem(text = { Text(option) }, onClick = { change(option); open = false })
        }
    }
}

@Composable
internal fun StepEstimateDialog(step: com.trackermaster.core.domain.model.SubTask, dismiss: () -> Unit, save: (Int?) -> Unit) {
    var input by remember(step.stableId) { mutableStateOf(step.estimatedMinutes?.toString().orEmpty()) }
    val minutes = input.toIntOrNull()
    AlertDialog(onDismissRequest = dismiss, title = { Text(step.title) }, text = {
        OutlinedTextField(input, { input = it.filter(Char::isDigit).take(4) },
            label = { Text("Estimación en minutos") }, singleLine = true,
            keyboardOptions = androidx.compose.foundation.text.KeyboardOptions(
                keyboardType = androidx.compose.ui.text.input.KeyboardType.Number))
    }, confirmButton = {
        TextButton({ save(minutes) }, enabled = input.isBlank() || minutes != null && minutes in 1..1440) { Text("Guardar") }
    }, dismissButton = { TextButton(dismiss) { Text("Cancelar") } })
}

@Composable
internal fun TaskDependenciesDialog(task: Task, tasks: List<Task>, dismiss: () -> Unit, save: suspend (List<Long>) -> Boolean) {
    val scope = rememberCoroutineScope()
    var selected by remember(task.id) { mutableStateOf(task.prerequisiteIds) }
    var busy by remember { mutableStateOf(false) }
    var failed by remember { mutableStateOf(false) }
    val rule = com.trackermaster.core.domain.model.TaskDependencies
    val graph = tasks.associate { it.id to it.prerequisiteIds }
    val valid = rule.canSet(task.id, selected, graph)
    AlertDialog(onDismissRequest = { if (!busy) dismiss() }, title = { Text("Depende de") }, text = {
        Column(Modifier.verticalScroll(rememberScrollState())) {
            val available = tasks.filter { it.id != task.id && (it.id in selected || !it.archived && it.cancelledAtEpoch == null) }
            if (available.isEmpty()) Text("No hay otras tareas disponibles.")
            available.forEach { candidate ->
                val checked = candidate.id in selected
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Checkbox(checked, { selected = if (it) selected + candidate.id else selected - candidate.id },
                        enabled = !busy && (checked || rule.canSet(task.id, selected + candidate.id, graph)))
                    Text(candidate.title)
                }
            }
            (selected - graph.keys).forEach { id ->
                TextButton({ selected = selected - id }, enabled = !busy) { Text("Quitar vínculo de tarea eliminada") }
            }
            if (failed) Text("La lista cambió. Vuelve a abrir la tarea y revisa los vínculos.")
        }
    }, confirmButton = {
        TextButton({
            scope.launch {
                busy = true
                try { if (save(selected)) dismiss() else failed = true } finally { busy = false }
            }
        }, enabled = !busy && valid) { Text("Guardar") }
    }, dismissButton = { TextButton(dismiss, enabled = !busy) { Text("Cancelar") } })
}

@Composable
internal fun TaskGoalsDialog(task: Task, life: com.trackermaster.core.data.insights.LifeRepository, dismiss: () -> Unit) {
    val goals by remember(life) { life.goals() }.collectAsStateWithLifecycle(emptyList())
    val candidates = goals.filter { it.source == com.trackermaster.core.domain.insights.GoalSource.TASK }
    val scope = rememberCoroutineScope()
    val taskId = task.id.toString()
    var busy by remember { mutableStateOf(false) }
    var failed by remember { mutableStateOf(false) }
    AlertDialog(onDismissRequest = { if (!busy) dismiss() }, title = { Text("Objetivos vinculados") }, text = {
        Column(Modifier.verticalScroll(rememberScrollState())) {
            if (candidates.isEmpty()) Text("Crea un objetivo de tareas completadas en Insights.")
            candidates.forEach { goal ->
                val checked = taskId in goal.linkedIds
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Checkbox(checked, { linked ->
                        scope.launch {
                            busy = true
                            try { failed = !life.setTaskGoalLink(goal.id, task.id, linked) } finally { busy = false }
                        }
                    }, enabled = !busy && (!checked || goal.linkedIds.size > 1))
                    Text(goal.title)
                }
            }
            if (failed) Text("No se pudo actualizar el objetivo. Revisa sus vínculos en Insights.")
        }
    }, confirmButton = { TextButton(dismiss, enabled = !busy) { Text("Cerrar") } })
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

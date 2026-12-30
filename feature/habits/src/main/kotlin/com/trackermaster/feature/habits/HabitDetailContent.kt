package com.trackermaster.feature.habits

import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.trackermaster.core.data.repository.*
import com.trackermaster.core.data.mapper.toLocalDate
import com.trackermaster.core.database.*
import com.trackermaster.core.domain.model.Habit
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.launch
import java.time.LocalDate
import javax.inject.Inject

@HiltViewModel
class HabitDetailViewModel @Inject constructor(val repo:HabitDetailRepository):ViewModel() {
 fun change(action:suspend HabitDetailRepository.()->Unit) { viewModelScope.launch { repo.action() } }
}

@Composable
fun HabitDetailContent(habit:Habit,date:LocalDate,due:Boolean,vm:HabitDetailViewModel=hiltViewModel()) {
 val allSteps by remember(habit.id) { vm.repo.steps(habit.id) }.collectAsStateWithLifecycle(emptyList())
 val steps=allSteps.filter { date.toEpochDay()<(it.retiredDay ?: Long.MAX_VALUE) }
 val marks by remember(date) { vm.repo.marks(date) }.collectAsStateWithLifecycle(emptyList())
 val note by remember(habit.id) { vm.repo.note(habit.id) }.collectAsStateWithLifecycle(null)
 var editStep by remember { mutableStateOf<HabitDetailStep?>(null) }
 var notesOpen by remember { mutableStateOf(false) }
 Column(verticalArrangement=Arrangement.spacedBy(4.dp)) {
    Text("Pasos diarios",style=MaterialTheme.typography.titleMedium)
    Text("${steps.count { s -> marks.any { it.stepId==s.id } }} de ${steps.size} pasos · $date")
    steps.forEachIndexed { index,step ->
       Column {
          Row(verticalAlignment=Alignment.CenterVertically) {
             Checkbox(checked=marks.any { it.stepId==step.id },onCheckedChange={ checked -> vm.change { mark(step.id,date,checked) } },enabled=due)
             Text(step.title,Modifier.weight(1f))
             TextButton(onClick={editStep=step}) { Text("Editar") }
          }
          Row {
             TextButton(enabled=index>0,onClick={vm.change { reorder(steps.toMutableList().apply { add(index-1,removeAt(index)) }) }}) { Text("↑") }
             TextButton(enabled=index<steps.lastIndex,onClick={vm.change { reorder(steps.toMutableList().apply { add(index+1,removeAt(index)) }) }}) { Text("↓") }
             TextButton(onClick={vm.change { deleteStep(step) }}) { Text("Eliminar") }
          }
       }
    }
    OutlinedButton(onClick={editStep=HabitDetailStep(java.util.UUID.randomUUID().toString(),habit.id,"",(steps.maxOfOrNull { it.position } ?: -1)+1)}) { Text("Añadir paso") }
    HorizontalDivider()
    Text("Notas permanentes",style=MaterialTheme.typography.titleMedium)
    if(!note?.text.isNullOrBlank()) Text(note!!.text)
    TextButton(onClick={notesOpen=true}) { Text("Editar notas") }
    if(habit.name.trim().equals("Avanzar en tasks",true)) {
       val links by remember(habit.id) { vm.repo.links(habit.id) }.collectAsStateWithLifecycle(emptyList())
       val tasks by remember { vm.repo.tasks() }.collectAsStateWithLifecycle(emptyList())
       var expanded by remember { mutableStateOf(false) }
       val count=links.count { link -> tasks.firstOrNull { it.id==link.taskId }?.linkedCompletion(link.subId)?.toLocalDate()==date }
       HorizontalDivider()
       Text("Tareas vinculadas · ${count.coerceAtMost(3)} de 3",style=MaterialTheme.typography.titleMedium)
       links.forEach { link ->
          val task=tasks.firstOrNull { it.id==link.taskId }
          val name=if(link.subId.isEmpty()) task?.title else task?.subtasks?.firstOrNull { it.stableId==link.subId }?.title
          Row(verticalAlignment=Alignment.CenterVertically) {
             Text((name ?: "Elemento no disponible") + if(task?.linkedCompletion(link.subId)?.toLocalDate()==date) " · Aporta 1" else " · Sin aporte",Modifier.weight(1f))
             TextButton(onClick={ vm.change { link(link,false,LocalDate.now()) } }) { Text("Quitar") }
          }
       }
       OutlinedButton(onClick={expanded=!expanded}) { Text(if(expanded) "Cerrar selección" else "Vincular tareas o subtareas") }
       if(expanded) tasks.forEach { task ->
          val options=listOf("" to task.title)+task.subtasks.map { it.stableId to "↳ ${it.title}" }
          options.forEach { (sub,title) ->
             val item=HabitTaskLink(habit.id,task.id,sub)
             Row(verticalAlignment=Alignment.CenterVertically) {
                Checkbox(checked=item in links,onCheckedChange={checked->vm.change { link(item,checked,LocalDate.now()) }})
                Text(title)
             }
          }
       }
    }
 }
 editStep?.let { step ->
    var value by remember(step.id) { mutableStateOf(step.title) }
    AlertDialog(onDismissRequest={editStep=null},title={Text("Paso diario")},text={OutlinedTextField(value,{value=it},label={Text("Nombre")})},
       confirmButton={TextButton(enabled=value.isNotBlank(),onClick={vm.change { saveStep(step.copy(title=value.trim())) };editStep=null}) { Text("Guardar") }},
       dismissButton={TextButton(onClick={editStep=null}) { Text("Cancelar") }})
 }
 if(notesOpen) {
    var value by remember { mutableStateOf(note?.text.orEmpty()) }
    AlertDialog(onDismissRequest={notesOpen=false},title={Text("Notas permanentes")},text={OutlinedTextField(value,{value=it},minLines=3)},
       confirmButton={TextButton(onClick={vm.change { note(habit.id,value) };notesOpen=false}) { Text("Guardar") }},
       dismissButton={TextButton(onClick={notesOpen=false}) { Text("Cancelar") }})
 }
}

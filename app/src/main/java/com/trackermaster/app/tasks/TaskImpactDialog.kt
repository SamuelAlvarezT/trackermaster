package com.trackermaster.app.tasks

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.trackermaster.core.domain.model.*

@Composable
internal fun TaskImpactDialog(tasks: List<Task>, dismiss: () -> Unit, edit: (Task) -> Unit) {
    var selected by remember { mutableStateOf<ImpactQuadrant?>(null) }
    val pending = tasks.filter { !it.completed && !it.archived && it.cancelledAtEpoch == null }
    val groups = pending.groupBy { TaskImpactMatrix.quadrant(it.impact, it.estimatedMinutes) }
    AlertDialog(onDismissRequest = dismiss, title = { Text("Impacto y esfuerzo") }, text = {
        Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text("Impacto alto: 4–5. Esfuerzo bajo: hasta 60 min. Pulsa un cuadrante.")
            ImpactQuadrant.entries.toList().chunked(2).forEach { row ->
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    row.forEach { quadrant ->
                        OutlinedButton(onClick = { selected = if (selected == quadrant) null else quadrant }, modifier = Modifier.weight(1f)) {
                            Text("${quadrant.label} (${groups[quadrant].orEmpty().size})")
                        }
                    }
                }
            }
            selected?.let { quadrant ->
                groups[quadrant].orEmpty().forEach { task ->
                    TextButton(onClick = { edit(task) }) { Text(task.title) }
                }
            }
        }
    }, confirmButton = { TextButton(dismiss) { Text("Cerrar") } })
}

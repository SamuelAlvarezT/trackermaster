package com.trackermaster.feature.settings

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.SecureFlagPolicy
import androidx.lifecycle.compose.collectAsStateWithLifecycle

@Composable
internal fun GeminiSettingsSection(vm: SettingsViewModel) {
    val configured by vm.geminiConfigured.collectAsStateWithLifecycle()
    val tasksEnabled by vm.geminiTasks.collectAsStateWithLifecycle()
    val privacy by vm.geminiReportPrivacy.collectAsStateWithLifecycle()
    val error by vm.geminiError.collectAsStateWithLifecycle()
    var editing by remember { mutableStateOf(false) }
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement=Arrangement.spacedBy(8.dp)) {
            Text("Gemini", style=MaterialTheme.typography.titleMedium)
            Text(if (configured) "Clave guardada en este dispositivo" else "Añade una clave para activar la revisión semanal y el asistente de tareas.")
            Text("Datos en informes", style = MaterialTheme.typography.titleSmall)
            Text("Activar una categoría permite enviar sus cifras agregadas en informes manuales y semanales. El texto del Diario permanece en el dispositivo.")
            ReportPrivacySwitch("Dinero", privacy.money) { vm.shareGeminiReportMoney(it) }
            ReportPrivacySwitch("Diario", privacy.journal) { vm.shareGeminiReportJournal(it) }
            if (configured) Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically) {
                Text("Enviar tareas e instrucciones a Gemini para generar subtareas y objetivos", Modifier.weight(1f))
                Switch(tasksEnabled,vm::enableGeminiTasks)
            }
            Row {
                TextButton({ editing=true }) { Text(if (configured) "Cambiar clave" else "Añadir clave API") }
                if (configured) TextButton({ vm.saveGemini("",false) }) { Text("Quitar clave") }
            }
            if (error) Text("No se pudo guardar la configuración de Gemini.",color=MaterialTheme.colorScheme.error)
        }
    }
    if (editing) {
        var key by remember { mutableStateOf("") }
        var allowTasks by remember { mutableStateOf(if (configured) tasksEnabled else false) }
        AlertDialog(
            onDismissRequest = { editing=false },
            properties = DialogProperties(securePolicy = SecureFlagPolicy.SecureOn),
            title = { Text("Clave API de Gemini") },
            text = {
                Column(Modifier.verticalScroll(rememberScrollState()),verticalArrangement=Arrangement.spacedBy(12.dp)) {
                    Text("La misma clave se usa para las revisiones, subtareas y objetivos. Se cifra en el celular y queda fuera de las copias de seguridad.")
                    OutlinedTextField(key,{key=it},label={Text("Clave API")},singleLine=true,
                        visualTransformation=PasswordVisualTransformation(),
                        keyboardOptions=KeyboardOptions(keyboardType=KeyboardType.Password))
                    Row(verticalAlignment=Alignment.CenterVertically) {
                        Checkbox(allowTasks,{allowTasks=it})
                        Text("Permitir títulos, prompts y contexto de lectura para generar subtareas y objetivos. Las anotaciones se eligen en cada libro.")
                    }
                }
            },
            confirmButton = { TextButton({vm.saveGemini(key,allowTasks); editing=false},enabled=key.isNotBlank()) {Text("Guardar")} },
            dismissButton = { TextButton({editing=false}) {Text("Cancelar")} },
        )
    }
}

@Composable
private fun ReportPrivacySwitch(label: String, enabled: Boolean, onChange: (Boolean) -> Unit) {
    Row(
        Modifier.fillMaxWidth().heightIn(min = 48.dp).toggleable(enabled, role = Role.Switch, onValueChange = onChange),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(label, Modifier.weight(1f))
        Switch(checked = enabled, onCheckedChange = null)
    }
}

package com.trackermaster.app.ui

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleResumeEffect
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.File

@Composable
internal fun StudentBenefits(cloud: com.trackermaster.core.data.sync.CloudSyncManager) {
    val context = LocalContext.current
    val uri = LocalUriHandler.current
    val prefs = remember { context.getSharedPreferences("benefits", 0) }
    var seen by remember { mutableStateOf(prefs.getString("seen", "")) }
    var open by remember { mutableStateOf(false) }
    var refresh by remember { mutableIntStateOf(0) }
    LifecycleResumeEffect(Unit) {
        refresh++
        onPauseOrDispose { }
    }
    val data by produceState<JSONObject?>(null, refresh, cloud) {
        value = withContext(Dispatchers.IO) {
            val file = File(context.filesDir, "beneficios.json")
            fun valid(raw: String) = runCatching {
                JSONObject(raw).also { obj ->
                    obj.getString("date")
                    val rows = obj.getJSONArray("offers")
                    require(rows.length() > 0)
                    repeat(rows.length()) { i -> repeat(4) { rows.getJSONArray(i).getString(it) } }
                    val reports = obj.getJSONArray("reports")
                    repeat(reports.length()) { i ->
                        val report = reports.getJSONObject(i)
                        report.getString("month")
                        for (key in listOf("plus","minus")) {
                            val list = report.getJSONArray(key)
                            repeat(list.length()) { list.getString(it) }
                        }
                    }
                }
            }.getOrNull()
            val bundled = runCatching {
                context.assets.open("beneficios.json").bufferedReader().use { valid(it.readText()) }
            }.getOrNull()
            val local = runCatching { valid(file.readText()) }.getOrNull()
                ?.takeIf { it.getString("date") >= bundled?.optString("date").orEmpty() } ?: bundled
            value = local
            val remote = try { cloud.studentBenefits()?.let { valid(it) } }
                catch (cancel: kotlinx.coroutines.CancellationException) { throw cancel }
                catch (_: Exception) { null }
            if (remote != null && remote.getString("date") > local?.optString("date").orEmpty()) {
                runCatching { File(context.filesDir,"beneficios.cloud").apply { writeText(remote.toString()) }.renameTo(file) }
                remote
            } else local
        }
    }
    val info = data ?: return
    val offers = info.getJSONArray("offers")
    val reports = info.getJSONArray("reports")
    val latest = reports.optJSONObject(0)?.optString("month").orEmpty()
    val unread = latest.isNotEmpty() && latest != seen
    LaunchedEffect(open, latest) {
        if (open && unread) {
            seen = latest
            prefs.edit().putString("seen", latest).apply()
        }
    }
    OutlinedCard(onClick = { open = true }, modifier = Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp)) {
            Text("Beneficios estudiantiles", style = MaterialTheme.typography.titleMedium)
            Text(if (unread) "Nuevo informe · $latest" else "Colombia · Revisión ${info.getString("date")}",
                color = MaterialTheme.colorScheme.primary)
        }
    }
    if (open) AlertDialog(onDismissRequest = { open = false },
        title = { Text("Beneficios estudiantiles") },
        text = {
            LazyColumn(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                item { Text("Colombia · ${info.getString("date")} · ${offers.length()} recursos") }
                items(reports.length()) { index ->
                    val report = reports.getJSONObject(index)
                    Column {
                        Text("Cambios · ${report.getString("month")}", style = MaterialTheme.typography.titleMedium)
                        for ((key, label) in listOf("plus" to "Mejora", "minus" to "Limitación")) {
                            val changes = report.getJSONArray(key)
                            repeat(changes.length()) { i -> Text("$label · ${changes.getString(i)}") }
                        }
                    }
                }
                items(offers.length()) { index ->
                    val row = offers.getJSONArray(index)
                    Column {
                        HorizontalDivider()
                        Text(row.getString(0), color = MaterialTheme.colorScheme.primary)
                        Text(row.getString(1), style = MaterialTheme.typography.titleMedium)
                        Text(row.getString(2))
                        val url = row.getString(3)
                        if (url.startsWith("https://")) TextButton(onClick = {
                            runCatching { uri.openUri(url) }.onFailure {
                                android.widget.Toast.makeText(context, url, android.widget.Toast.LENGTH_LONG).show()
                            }
                        }) { Text("Consultar fuente ↗") }
                    }
                }
            }
        }, confirmButton = { TextButton(onClick = { open = false }) { Text("Cerrar") } })
}

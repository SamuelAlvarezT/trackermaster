package com.trackermaster.app.digitalcontext

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.trackermaster.core.data.insights.DigitalUsageDay
import com.trackermaster.core.data.insights.DigitalUsageHistory
import com.trackermaster.core.data.insights.LifeRepository
import com.trackermaster.core.data.insights.UsageCategory
import com.trackermaster.core.domain.insights.LifePeriod
import dagger.hilt.android.lifecycle.HiltViewModel
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import javax.inject.Inject
import kotlinx.coroutines.CancellationException

@HiltViewModel
class WellbeingUsageModel @Inject constructor(
    val usage: DigitalUsageHistory,
    private val life: LifeRepository,
) : ViewModel() {
    fun week(ending: LocalDate) = life.report(LifePeriod.LAST_SEVEN, ending)
}

@Composable
internal fun UsageHistoryContent(
    generation: Int,
    usageAllowed: Boolean,
    vm: WellbeingUsageModel = hiltViewModel(),
    todayContent: @Composable () -> Unit,
) {
    val enabled by vm.usage.enabled.collectAsStateWithLifecycle()
    val days by vm.usage.days.collectAsStateWithLifecycle()
    val categories by vm.usage.categories.collectAsStateWithLifecycle()
    var dayKey by rememberSaveable { mutableStateOf(LocalDate.now().toString()) }
    val day = LocalDate.parse(dayKey)
    val today = LocalDate.now()
    var error by remember { mutableStateOf(false) }
    var report by rememberSaveable { mutableStateOf(false) }
    LaunchedEffect(generation, enabled, usageAllowed) {
        error = false
        if (enabled && usageAllowed) try {
            vm.usage.refresh()
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: RuntimeException) {
            error = true
        }
    }

    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Text("Guardar historial de uso", Modifier.weight(1f))
        Switch(checked = enabled, onCheckedChange = vm.usage::setEnabled)
    }
    Text("El historial de uso y Focus se guarda en este teléfono.", style = MaterialTheme.typography.bodySmall)
    if (!usageAllowed || !enabled) todayContent()
    if (error) Text("No se pudo actualizar el historial de uso.", color = MaterialTheme.colorScheme.error)

    if (days.isNotEmpty() || (enabled && usageAllowed)) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween) {
            val earliest = days.keys.minOrNull() ?: today
            TextButton({ dayKey = day.minusDays(1).toString() }, enabled = day > earliest) { Text("Anterior") }
            Text(if (day == today) "Hoy" else day.format(DateTimeFormatter.ofPattern("dd/MM/yyyy")))
            TextButton({ dayKey = day.plusDays(1).toString() }, enabled = day < today) { Text("Siguiente") }
        }
        val record = days[day]
        if (record == null) Text("Sin actividad registrada para este día.")
        else {
            val productive = record.apps.totalFor(categories, UsageCategory.PRODUCTIVE)
            val distractions = record.apps.totalFor(categories, UsageCategory.DISTRACTING)
            val focusDistractions = record.focusApps.totalFor(categories, UsageCategory.DISTRACTING)
            val openings = record.focusOpenings.filterKeys { categories[it] == UsageCategory.DISTRACTING }.values.sum()
            Text("${usageTime(record.usageMs)} de uso · ${record.unlocks?.let { "$it desbloqueos" } ?: "Desbloqueos no disponibles"}")
            if (!record.complete) Text("Datos parciales del día", style = MaterialTheme.typography.bodySmall)
            Text("Productivas ${usageTime(productive)} · Distractoras ${usageTime(distractions)}")
            Text("Hora previa al sueño: ${record.beforeSleepMs?.let(::usageTime) ?: "Sin datos suficientes"}")
            if (record.focusMs > 0) Text(
                "Durante Focus: ${usageTime(focusDistractions)} en apps distractoras · $openings aperturas",
            )
            record.apps.entries.sortedByDescending { it.value }.forEach { (pkg, duration) ->
                val name = remember(pkg) { vm.usage.appLabel(pkg) }
                var expanded by remember(pkg) { mutableStateOf(false) }
                val category = categories[pkg] ?: UsageCategory.UNCLASSIFIED
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Text("$name · ${usageTime(duration)}", Modifier.weight(1f))
                    Box {
                        TextButton({ expanded = true }) { Text(category.label) }
                        DropdownMenu(expanded, onDismissRequest = { expanded = false }) {
                            UsageCategory.entries.forEach { value ->
                                DropdownMenuItem(text = { Text(value.label) }, onClick = {
                                    vm.usage.categorize(pkg, value)
                                    expanded = false
                                })
                            }
                        }
                    }
                }
            }
        }
        TextButton({ report = !report }) { Text(if (report) "Ocultar informe semanal" else "Ver informe semanal") }
        if (report) WeeklyWellbeing(today, days, categories, vm)
    }
}

private fun Map<String, Long>.totalFor(categories: Map<String, UsageCategory>, category: UsageCategory): Long =
    filterKeys { categories[it] == category }.values.sum()

private fun usageTime(ms: Long): String {
    val minutes = ms / 60_000L
    return if (minutes < 60) "$minutes min" else "${minutes / 60} h ${minutes % 60} min"
}

@Composable
private fun WeeklyWellbeing(
    today: LocalDate,
    days: Map<LocalDate, DigitalUsageDay>,
    categories: Map<String, UsageCategory>,
    vm: WellbeingUsageModel,
) {
    val end = today.minusDays(1)
    val current by remember(end) { vm.week(end) }.collectAsStateWithLifecycle(null)
    val previous by remember(end) { vm.week(end.minusDays(7)) }.collectAsStateWithLifecycle(null)
    val recentUsage = days.filter { (date, value) -> date in end.minusDays(6)..end && value.complete }
    val olderUsage = days.filter { (date, value) -> date in end.minusDays(13)..end.minusDays(7) && value.complete }
    Text("Informe semanal de bienestar digital", style = MaterialTheme.typography.titleSmall)
    Text("${end.minusDays(6)} — $end · ${recentUsage.size} de 7 días completos")
    if (recentUsage.isEmpty()) {
        Text("El informe se completa a medida que se registran días de uso.")
        return
    }
    val average = recentUsage.values.map { it.usageMs }.average().toLong()
    val distractorMs = recentUsage.values.sumOf { it.focusApps.totalFor(categories, UsageCategory.DISTRACTING) }
    val bedtime = recentUsage.values.mapNotNull { it.beforeSleepMs }
    Text("Uso medio diario: ${usageTime(average)} · Distracciones en Focus: ${usageTime(distractorMs)}")
    if (bedtime.isNotEmpty()) Text("Uso medio antes de dormir: ${usageTime(bedtime.average().toLong())} · ${bedtime.size} noches")
    val recent = current?.let { r -> recentUsage.keys.filter { it in r.habitDaily && it in r.sleepDaily } }.orEmpty()
    val older = previous?.let { r -> olderUsage.keys.filter { it in r.habitDaily && it in r.sleepDaily } }.orEmpty()
    if (recent.size < 4 || older.size < 4) {
        Text("La comparación necesita cuatro días por semana con datos de sueño, hábitos y uso del teléfono.")
        return
    }
    val r = requireNotNull(current)
    val p = requireNotNull(previous)
    fun compare(label: String, now: String, before: String) = "$label · $now frente a $before"
    Text("Días comparables: ${recent.size} esta semana y ${older.size} la anterior.")
    Text(compare("Uso medio",
        usageTime(recent.map { recentUsage.getValue(it).usageMs }.average().toLong()),
        usageTime(older.map { olderUsage.getValue(it).usageMs }.average().toLong())))
    Text(compare("Sueño medio",
        usageTime((recent.map { r.sleepDaily.getValue(it) }.average() * 3_600_000L).toLong()),
        usageTime((older.map { p.sleepDaily.getValue(it) }.average() * 3_600_000L).toLong())))
    val decimal = java.text.NumberFormat.getNumberInstance().apply { maximumFractionDigits = 1 }
    Text(compare("Hábitos equivalentes por día",
        decimal.format(recent.map { r.habitDaily.getValue(it) }.average()),
        decimal.format(older.map { p.habitDaily.getValue(it) }.average())))
}

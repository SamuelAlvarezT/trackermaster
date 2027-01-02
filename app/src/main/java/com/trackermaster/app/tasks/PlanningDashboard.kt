package com.trackermaster.app.tasks

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.FilterChip
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.trackermaster.core.data.insights.UsageCategory
import com.trackermaster.core.data.sync.PlanReview
import com.trackermaster.core.domain.insights.GoalRules
import com.trackermaster.core.domain.insights.LifePeriod
import com.trackermaster.core.domain.model.*
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import kotlinx.coroutines.flow.catch

@Composable
internal fun PlanningReviewButton(vm: TasksViewModel = hiltViewModel()) {
    var open by remember { mutableStateOf(false) }
    TextButton({ open = true }) { Text("Balance de planificación") }
    if (open) {
        val tasks by vm.tasks.collectAsStateWithLifecycle()
        val sessions by vm.focusSessions.collectAsStateWithLifecycle(emptyList())
        PlanningDashboard(vm, tasks, LocalDate.now(), sessions, null, null, { open = false })
    }
}

@Composable
internal fun PlanningDashboard(vm: TasksViewModel, tasks: List<Task>, day: LocalDate, sessions: List<FocusSession>,
    capacity: AgendaCapacity?, topPriority: String?, dismiss: () -> Unit, openReviews: (() -> Unit)? = null) {
    val cloud by vm.cloud.status.collectAsStateWithLifecycle()
    val ready = cloud.signedIn && cloud.lastCompletedAt > 0
    var monthly by remember(day) { mutableStateOf(false) }
    val first = day.withDayOfMonth(1)
    val period = if (monthly) CalendarRange(first, first.plusMonths(1)) else CalendarView.WEEK.range(day)
    val previousStart = if (monthly) first.minusMonths(1) else period.start.minusWeeks(1)
    var reviews by remember(period, ready) { mutableStateOf<List<PlanReview>?>(null) }
    var moves by remember(period, ready) { mutableStateOf<Int?>(null) }
    var selectedReview by remember(day, ready) { mutableStateOf<PlanReview?>(null) }
    LaunchedEffect(day, ready) {
        if (ready) vm.planner.observeDay(day).catch { selectedReview = null }.collect { selectedReview = it.review }
    }
    LaunchedEffect(period, ready) {
        if (ready) vm.planner.observeReviews(period).catch { reviews = null }.collect { reviews = it }
    }
    LaunchedEffect(period, ready) {
        if (ready) vm.planner.observeReschedules(period).catch { moves = null }.collect { moves = it }
    }
    val report by remember(day, monthly) { vm.life.report(if (monthly) LifePeriod.MONTH else LifePeriod.WEEK, day) }
        .collectAsStateWithLifecycle(null)
    val usage by vm.digitalUsage.days.collectAsStateWithLifecycle()
    val usageEnabled by vm.digitalUsage.enabled.collectAsStateWithLifecycle()
    val categories by vm.digitalUsage.categories.collectAsStateWithLifecycle()
    val measured = if (usageEnabled && vm.digitalUsage.hasAccess() && UsageCategory.DISTRACTING in categories.values)
        usage.filterKeys { it in period }.values.filter { it.focusMs > 0 } else emptyList()
    val distractors = categories.filterValues { it == UsageCategory.DISTRACTING }.keys
    val work = remember(sessions, period) { focusTotals(sessions, period.start, period.endExclusive) }
    val previous = remember(sessions, period) { focusTotals(sessions, previousStart, period.start) }
    val impacts = tasks.associate { it.id.toString() to it.impact }
    fun completedInPeriod(epoch: Long?) =
        epoch?.let { Instant.ofEpochMilli(it).atZone(ZoneId.systemDefault()).toLocalDate() in period } == true
    val completed = tasks.filter { it.cancelledAtEpoch == null && (it.impact ?: 0) >= 4 }.sumOf { task ->
        (if (task.completed && completedInPeriod(task.completedAtEpoch)) 1 else 0) +
            task.subtasks.count { it.completed && completedInPeriod(it.completedAtEpoch) }
    }
    val currentReviews = reviews.orEmpty()
    val done = currentReviews.sumOf { it.completed }
    val known = done + currentReviews.sumOf { it.pending }
    val overloaded = currentReviews.count { (it.overloadMinutes ?: 0) > 0 }
    val measuredLoad = currentReviews.count { it.overloadMinutes != null }
    AlertDialog(onDismissRequest = dismiss, title = { Text("Balance de planificación") }, text = {
        Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                FilterChip(!monthly, { monthly = false }, label = { Text("Semana") })
                FilterChip(monthly, { monthly = true }, label = { Text("Mes") })
            }
            Text("${period.start} a ${period.endExclusive.minusDays(1)}")
            selectedReview?.let { Text("Cierre del $day · ${it.completed} hechas · ${it.pending} pendientes") }
            Text(when {
                reviews == null -> "Cierres sin verificar."
                known > 0 -> "Agenda cerrada: $done de $known actividades evaluables completadas"
                else -> "Sin cierres con actividades evaluables en el período."
            })
            Text("$completed tareas o pasos de alto impacto completados")
            Text(moves?.let { "$it reprogramaciones registradas" } ?: "Reprogramaciones sin verificar")
            if (measuredLoad > 0) Text("Sobrecarga en $overloaded de $measuredLoad cierres con medición")
            if (work.isEmpty()) Text("Sin sesiones de Focus vinculadas en el período.")
            else Text("Focus vinculado · ${work.sumOf { it.activity.estimateMinutes }} min estimados · " +
                "${work.sumOf { it.activity.reservedMinutes }} min reservados · ${work.sumOf { it.effectiveMs } / 60_000} min efectivos")
            if (previous.isNotEmpty()) {
                Text("Período anterior · ${previous.sumOf { it.effectiveMs } / 60_000} min efectivos")
            }
            work.groupBy { impacts[it.activity.key.substringBefore('_')] }.entries.sortedBy { it.key ?: 6 }
                .forEach { (impact, rows) ->
                    Text("${impact?.let { "Impacto $it" } ?: "Sin impacto registrado"} · ${rows.sumOf { it.effectiveMs } / 60_000} min efectivos")
                }
            work.groupBy { it.activity.key }.values.forEach { runs ->
                Text("${runs.last().activity.title} · ${runs.sumOf { it.sessionCount }} sesiones · ${runs.sumOf { it.effectiveMs } / 60_000} min efectivos")
            }
            if (measured.isNotEmpty()) {
                val ms = measured.sumOf { sample -> sample.focusApps.filterKeys { it in distractors }.values.sum() }
                val openings = measured.sumOf { sample -> sample.focusOpenings.filterKeys { it in distractors }.values.sum() }
                Text("Durante Focus · ${ms / 60_000} min de distracción · $openings aperturas en ${measured.size} días observados")
            }
            report?.goals.orEmpty().forEach { (goal, value) ->
                Text("${goal.title} · ${(GoalRules.ratio(value, goal.target) * 100).toInt()} %")
            }
            report?.let { summary ->
                val matched = period.days.filter { it in summary.sleepDaily && it in summary.habitDaily && it in summary.focusDaily }
                if (matched.isNotEmpty()) {
                    val sleepHours = matched.map { summary.sleepDaily.getValue(it) }.average()
                    val habits = matched.map { summary.habitDaily.getValue(it) }.average()
                    val focus = matched.sumOf { summary.focusDaily.getValue(it) }
                    Text("En ${matched.size} días con datos de sueño, hábitos y concentración: " +
                        "${"%.1f".format(sleepHours)} h de sueño medio · ${"%.1f".format(habits)} hábitos equivalentes completados de media · " +
                        "${"%.1f".format(focus)} min de Focus")
                }
            }
            planningAdvice(capacity?.excess, capacity?.free, topPriority, moves ?: 0).forEach { Text(it) }
            if (overloaded > 0) Text("Revisa la carga de los días cerrados antes de repetir la misma planificación.")
        }
    }, confirmButton = { TextButton(dismiss) { Text("Cerrar") } },
        dismissButton = { if (openReviews != null) TextButton({ dismiss(); openReviews() }) { Text("Abrir revisiones") } })
}

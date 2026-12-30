package com.trackermaster.app.tasks

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.trackermaster.core.data.sync.PlanEntry
import com.trackermaster.core.data.sync.PlanSeries
import com.trackermaster.core.domain.model.CalendarCategory
import com.trackermaster.core.domain.model.CalendarRange
import com.trackermaster.core.domain.model.CalendarRepeat
import com.trackermaster.core.domain.model.CalendarSlot
import com.trackermaster.core.domain.model.CalendarView
import com.trackermaster.core.domain.model.calendarFreeSlots
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.time.format.TextStyle
import java.util.Locale

internal data class PlannerCalendarItem(
    val id: String,
    val day: LocalDate,
    val title: String,
    val slot: CalendarSlot,
    val entry: PlanEntry? = null,
    val series: PlanSeries? = null,
    val allDay: Boolean = false,
    val busy: Boolean = true,
)

internal data class PlannerBlockEdit(
    val entry: PlanEntry,
    val series: PlanSeries? = null,
    val occurrence: LocalDate? = null,
)

internal fun calendarClock(minutes: Int) = "%02d:%02d".format(minutes / 60, minutes % 60)

@Composable
internal fun CalendarOverview(
    day: LocalDate,
    view: CalendarView,
    range: CalendarRange,
    items: List<PlannerCalendarItem>,
    select: (LocalDate) -> Unit,
    changeView: (CalendarView) -> Unit,
) {
    val locale = Locale.forLanguageTag("es")
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            CalendarView.entries.forEach { option ->
                FilterChip(selected = view == option, onClick = { changeView(option) }, label = { Text(option.label) })
            }
        }
        when (view) {
            CalendarView.DAY -> Unit
            CalendarView.WEEK -> for (date in range.days) {
                val blocks = items.filter { it.day == date }
                TextButton(onClick = { select(date) }, modifier = Modifier.fillMaxWidth(),
                    contentPadding = PaddingValues(horizontal = 4.dp, vertical = 5.dp)) {
                    Text(date.format(DateTimeFormatter.ofPattern("EEE d", locale)), modifier = Modifier.weight(0.24f))
                    Text(blocks.take(2).joinToString(" · ") { it.title }.ifBlank { "Sin bloques" } +
                        if (blocks.size > 2) " +${blocks.size - 2}" else "",
                        modifier = Modifier.weight(0.76f), maxLines = 2, overflow = TextOverflow.Ellipsis)
                }
            }
            CalendarView.MONTH -> {
                Text(day.month.getDisplayName(TextStyle.FULL, locale).replaceFirstChar { it.uppercase(locale) } +
                    " " + day.year, style = MaterialTheme.typography.titleSmall)
                Row(Modifier.fillMaxWidth()) {
                    listOf("L", "M", "X", "J", "V", "S", "D").forEach { Text(it, Modifier.weight(1f)) }
                }
                for (week in range.days.chunked(7)) {
                    Row(Modifier.fillMaxWidth()) {
                        week.forEach { date ->
                            val count = items.count { it.day == date }
                            TextButton(onClick = { select(date) }, modifier = Modifier.weight(1f),
                                contentPadding = PaddingValues(horizontal = 0.dp, vertical = 2.dp)) {
                                Column {
                                    Text(date.dayOfMonth.toString(), color = when {
                                        date == day -> MaterialTheme.colorScheme.primary
                                        date.month != day.month -> MaterialTheme.colorScheme.outline
                                        else -> MaterialTheme.colorScheme.onSurface
                                    })
                                    if (count > 0) Text(count.toString(), style = MaterialTheme.typography.labelSmall)
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
internal fun PlannerBlockEditor(
    item: PlannerBlockEdit,
    canUseSeries: Boolean,
    loadBlocks: suspend (LocalDate) -> List<PlannerCalendarItem>?,
    label: String?,
    window: CalendarSlot,
    busy: Boolean,
    message: String,
    dismiss: () -> Unit,
    editSeries: (PlanSeries) -> Unit,
    save: (PlanEntry, CalendarRepeat?, LocalDate?) -> Unit,
    remove: () -> Unit,
    endSeries: () -> Unit,
) {
    val initial = item.entry
    var draft by remember(item) { mutableStateOf(initial) }
    var minutes by remember(item) { mutableStateOf(initial.minutes.toString()) }
    var repeat by remember(item) { mutableStateOf(item.series?.repeat.takeIf { item.occurrence == null }) }
    var until by remember(item) { mutableStateOf(item.series?.until.takeIf { item.occurrence == null }) }
    var chooseDay by remember(item) { mutableStateOf(false) }
    var chooseTime by remember(item) { mutableStateOf(false) }
    var chooseUntil by remember(item) { mutableStateOf(false) }
    var reference by remember(item) { mutableStateOf<List<PlannerCalendarItem>?>(null) }
    var consulting by remember(item) { mutableStateOf(true) }
    var ending by remember(item) { mutableStateOf(false) }
    val day = LocalDate.parse(draft.day)
    LaunchedEffect(day, item) {
        reference = null
        consulting = true
        reference = loadBlocks(day)
        consulting = false
    }
    val duration = minutes.toIntOrNull() ?: 0
    val current = CalendarSlot(draft.start, draft.start + duration)
    val other = reference.orEmpty().filterNot {
        if (item.series == null) it.entry?.id == initial.id
        else it.series?.block?.id == item.series.block.id &&
            (item.occurrence == null || it.day == item.occurrence)
    }.filter { it.busy }
    val free = if (reference == null) null else
        calendarFreeSlots(other.map { it.slot }, window.start, window.end).firstOrNull { it.end - it.start >= duration }
    if (chooseDay) TaskDatePicker(day, { chooseDay = false }) {
        if (it != null) draft = draft.copy(day = it.toString())
        chooseDay = false
    }
    if (chooseTime) TaskTimePicker(draft.start, { chooseTime = false }) {
        if (it != null) draft = draft.copy(start = it)
        chooseTime = false
    }
    if (chooseUntil) TaskDatePicker(until ?: day, { chooseUntil = false }) { until = it; chooseUntil = false }
    if (ending) AlertDialog(onDismissRequest = { ending = false }, title = { Text("Terminar la serie") },
        text = { Text("Se retiran las ocurrencias desde ${item.occurrence}.") },
        confirmButton = { TextButton({ ending = false; endSeries() }, enabled = !busy) { Text("Terminar serie") } },
        dismissButton = { TextButton({ ending = false }) { Text("Volver") } })

    AlertDialog(
        onDismissRequest = { if (!busy) dismiss() },
        title = { Text(label ?: if (item.occurrence != null) "Editar esta fecha" else if (item.series != null) "Editar serie" else "Compromiso") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                if (draft.activity.isEmpty()) OutlinedTextField(draft.title, { draft = draft.copy(title = it.take(250)) },
                    label = { Text("Nombre") }, singleLine = true)
                Row {
                    TextButton({ chooseDay = true }) { Text(draft.day) }
                    TextButton({ chooseTime = true }) { Text(calendarClock(draft.start)) }
                }
                OutlinedTextField(minutes, { minutes = it.filter(Char::isDigit).take(4) },
                    label = { Text("Minutos") }, singleLine = true)
                if (canUseSeries || item.series != null) {
                    Row {
                        SelectCalendarValue("Tipo", draft.isFlexible, listOf(false,true), { if (it) "Flexible" else "Fijo" }) {
                            draft = draft.copy(flexible = it)
                        }
                        SelectCalendarValue("Categoría", draft.category ?: CalendarCategory.GENERAL, CalendarCategory.entries,
                            { it.label }) { draft = draft.copy(category = it) }
                    }
                    if (item.occurrence == null) {
                        val options = if (item.series != null) CalendarRepeat.entries else listOf(null) + CalendarRepeat.entries
                        SelectCalendarValue("Repetir", repeat, options, { it?.label ?: "Una vez" }) { repeat = it }
                        if (repeat != null) TextButton({ chooseUntil = true }) { Text("Hasta · ${until ?: "Sin fin"}") }
                    } else if (item.series != null) {
                        Text("Cambios para ${item.occurrence}.")
                        TextButton({ editSeries(item.series) }, enabled = !busy) { Text("Editar serie") }
                        TextButton({ ending = true }, enabled = !busy) { Text("Terminar desde esta fecha") }
                    }
                }
                if (reference == null) {
                    Text(if (consulting) "Consultando disponibilidad…" else "Disponibilidad del día sin verificar.",
                        style = MaterialTheme.typography.bodySmall)
                }
                if (duration > 0) {
                    other.filter { it.slot.overlaps(current) }.forEach {
                        Text("Coincide con ${it.title} · ${calendarClock(it.slot.start)}–${calendarClock(it.slot.end)}",
                            color = MaterialTheme.colorScheme.error)
                    }
                    if (draft.isFlexible && free != null && free.start != draft.start) {
                        TextButton({ draft = draft.copy(start = free.start) }) { Text("Usar hueco de las ${calendarClock(free.start)}") }
                    }
                }
                if (current.end > 1440) Text("El bloque debe terminar el mismo día.")
                if (repeat != null && until != null && until!! < day) Text("La serie debe terminar después del inicio.")
                if (message.isNotEmpty()) Text(message, color = MaterialTheme.colorScheme.error)
            }
        },
        confirmButton = {
            TextButton({ save(draft.copy(minutes = duration, title = draft.title.trim()), repeat, until) },
                enabled = !busy && duration in 1..1440 && current.end <= 1440 &&
                    (draft.activity.isNotEmpty() || draft.title.isNotBlank()) && (repeat == null || until?.let { it >= day } != false)) {
                Text("Guardar")
            }
        },
        dismissButton = {
            Row {
                if (item.occurrence != null || initial.revision > 0 && item.series == null) {
                    TextButton(remove, enabled = !busy) { Text(if (item.occurrence != null) "Omitir fecha" else "Eliminar bloque") }
                }
                TextButton(dismiss, enabled = !busy) { Text("Cancelar") }
            }
        },
    )
}

@Composable
private fun <T> SelectCalendarValue(label: String, current: T, values: List<T>, name: (T) -> String, select: (T) -> Unit) {
    var expanded by remember { mutableStateOf(false) }
    androidx.compose.foundation.layout.Box {
        TextButton({ expanded = true }) { Text("$label · ${name(current)}") }
        DropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
            for (value in values) DropdownMenuItem(text = { Text(name(value)) }, onClick = { select(value); expanded = false })
        }
    }
}

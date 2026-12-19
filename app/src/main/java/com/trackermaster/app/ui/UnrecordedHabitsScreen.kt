package com.trackermaster.app.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.res.stringResource
import com.trackermaster.app.R
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import com.trackermaster.core.data.repository.HabitRepository
import com.trackermaster.core.domain.habits.UnrecordedHabitDay
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import javax.inject.Inject

@HiltViewModel
class UnrecordedHabitsViewModel @Inject constructor(private val repo: HabitRepository): ViewModel() {
    val days = repo.observeUnrecordedDays().stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), null)
    fun record(day: UnrecordedHabitDay, completed: Boolean) = viewModelScope.launch { repo.recordPastDay(day.habit, day.date, completed) }
}

@Composable
fun UnrecordedHabitsScreen(onFocus: (Long) -> Unit, onBack: () -> Unit, onHistory: (Long, Long) -> Unit, vm: UnrecordedHabitsViewModel = hiltViewModel()) {
    val days by vm.days.collectAsStateWithLifecycle()
    Column(Modifier.fillMaxSize().padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            Text(stringResource(R.string.unrecorded_title), style = MaterialTheme.typography.headlineSmall, modifier = Modifier.weight(1f))
            TextButton(onClick = onBack) { Text(stringResource(R.string.unrecorded_home)) }
        }
        when (val rows = days) {
            null -> CircularProgressIndicator()
            else -> if (rows.isEmpty()) Text(stringResource(R.string.unrecorded_empty)) else LazyColumn(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                items(rows, key = { "${it.habit.id}:${it.date}" }) { row ->
                    Card(Modifier.fillMaxWidth().clickable { onHistory(row.habit.id, row.date.toEpochDay()) }) {
                        Row(Modifier.fillMaxWidth().padding(16.dp), horizontalArrangement = Arrangement.SpaceBetween) {
                            Column(Modifier.weight(1f)) {
                                Text(row.habit.name, style = MaterialTheme.typography.titleMedium)
                                Text(row.date.toString())
                                if (row.excepted) Text("Exceptuado por evento", color = if (MaterialTheme.colorScheme.background.luminance() < 0.5f) Color(0xFF91B7FF) else Color(0xFF225AB0),
                                    style = MaterialTheme.typography.labelMedium)
                            }
                            TextButton(onClick = { onFocus(row.habit.id) }) { Text("Focus") }
                        }
                    }
                }
            }
        }
    }
}

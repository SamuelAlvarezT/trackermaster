package com.trackermaster.feature.habits

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.trackermaster.core.data.repository.HabitRepository
import com.trackermaster.core.domain.model.Habit
import com.trackermaster.core.domain.model.HabitLog
import com.trackermaster.core.domain.model.StreakInfo
import com.trackermaster.core.domain.habits.HabitScheduleVersion
import com.trackermaster.core.domain.habits.HabitEvent
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.launch
import kotlinx.coroutines.delay
import kotlinx.coroutines.Job
import com.trackermaster.core.data.repository.HabitDayUndo
import java.time.LocalDate
import javax.inject.Inject

data class HabitsUiState(
    val activeHabits: List<Pair<Habit, List<HabitLog>>> = emptyList(),
    val archivedHabits: List<Pair<Habit, List<HabitLog>>> = emptyList(),
    val selectedTab: Int = 0,
    val today: LocalDate = LocalDate.now(),
    val actualToday: LocalDate = LocalDate.now(),
    val history: List<HabitScheduleVersion> = emptyList(),
    val isReorderMode: Boolean = false
)

@HiltViewModel
class HabitsViewModel @Inject constructor(private val repo: HabitRepository) : ViewModel() {
    
    val allHabits = repo.observeActiveHabits().stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())
    val achievements = repo.observeAchievements().stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())
    val events = repo.observeEvents().stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())
    val activeFocusHabitId = repo.observeActiveFocusHabitId().stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), null)
    fun saveEvent(event: HabitEvent) = viewModelScope.launch { repo.saveEvent(event) }
    fun deleteEvent(id: Long) = viewModelScope.launch { repo.deleteEvent(id) }

    private val _selectedTab = MutableStateFlow(0)
    private val _isReorderMode = MutableStateFlow(false)
    private val _selectedDate = MutableStateFlow<LocalDate?>(null)
    private val _pendingMoves = MutableStateFlow<Set<Long>>(emptySet())
    val pendingMoves: StateFlow<Set<Long>> = _pendingMoves.asStateFlow()
    private val _undoReady = MutableStateFlow<Set<Long>>(emptySet())
    val undoReady: StateFlow<Set<Long>> = _undoReady.asStateFlow()
    private val _undoConflict = MutableStateFlow(false)
    val undoConflict: StateFlow<Boolean> = _undoConflict.asStateFlow()
    fun clearUndoConflict() { _undoConflict.value = false }
    private val undoChanges = mutableMapOf<Long, HabitDayUndo>()
    private val undoJobs = mutableMapOf<Long, Job>()
    private val undoTokens = mutableMapOf<Long, Any>()

    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    val uiState: StateFlow<HabitsUiState> = combine(repo.observeDay(), _selectedDate) { today, selected ->
        today to (selected ?: today)
    }.flatMapLatest { (actualToday, selected) ->
        combine(repo.observeActiveHabitsWithLogs(selected.minusDays(6)),
            repo.observeArchivedHabitsWithLogs(selected.minusDays(6)), repo.observeScheduleHistory(),
            _selectedTab, _isReorderMode) { active, archived, history, tab, reorder ->
            HabitsUiState(activeHabits=active, archivedHabits=archived, selectedTab=tab,
                isReorderMode=reorder, today=selected, actualToday=actualToday, history=history)
        }
    }.stateIn(viewModelScope,SharingStarted.WhileSubscribed(5000),HabitsUiState())

    fun selectDate(date: LocalDate) { _selectedDate.value = date }
    fun resetDate() { _selectedDate.value = null; _selectedTab.value = 0; _isReorderMode.value = false }

    fun selectTab(tab: Int) {
        _selectedTab.value = tab
        _isReorderMode.value = false
    }

    fun toggleReorderMode() {
        _isReorderMode.value = !_isReorderMode.value
    }

    fun toggle(habit: Habit) = viewModelScope.launch { repo.toggleCheckbox(habit) }

    fun setDay(habit: Habit,date: LocalDate,state:Int) = viewModelScope.launch { repo.setDayState(habit,date,state) }

    fun toggleDay(habit: Habit, date: LocalDate) = viewModelScope.launch {
        repo.toggleHabitDayState(habit, date)
    }

    fun toggleToday(habit: Habit, date: LocalDate, willComplete: Boolean) {
        if (habit.id in _pendingMoves.value) {
            undoJobs.remove(habit.id)?.cancel()
            undoTokens.remove(habit.id)
            undoChanges.remove(habit.id)
            _undoReady.value = _undoReady.value - habit.id
            _pendingMoves.value = _pendingMoves.value - habit.id
            toggleDay(habit, date)
            return
        }
        if (!willComplete) { toggleDay(habit, date); return }
        _pendingMoves.value = _pendingMoves.value + habit.id
        val token = Any()
        undoTokens[habit.id] = token
        undoJobs[habit.id] = viewModelScope.launch {
            try {
                val change = repo.completeDayWithUndo(habit, date) ?: return@launch
                undoChanges[habit.id] = change; _undoReady.value = _undoReady.value + habit.id
                delay(5_000)
            } finally {
                if (undoTokens[habit.id] === token) {
                    _pendingMoves.value = _pendingMoves.value - habit.id
                    _undoReady.value = _undoReady.value - habit.id
                    undoChanges.remove(habit.id)
                    undoJobs.remove(habit.id)
                    undoTokens.remove(habit.id)
                }
            }
        }
    }

    fun undoCompletion(habitId: Long) {
        val change = undoChanges[habitId] ?: return
        undoJobs.remove(habitId)?.cancel()
        undoTokens.remove(habitId)
        _pendingMoves.value = _pendingMoves.value - habitId
        _undoReady.value = _undoReady.value - habitId
        undoChanges.remove(habitId)
        viewModelScope.launch { if (!repo.undoDayChange(change)) _undoConflict.value = true }
    }

    fun saveHabit(habit: Habit) = viewModelScope.launch { repo.saveHabit(habit) }

    fun updateHabitsOrder(habits: List<Habit>, onResult: (Boolean) -> Unit) = viewModelScope.launch {
        try {
            repo.updateHabitsOrder(habits)
            _isReorderMode.value = false
            onResult(true)
        } catch (cancelled: kotlinx.coroutines.CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            onResult(false)
        }
    }

    fun toggleArchive(habit: Habit) = viewModelScope.launch {
        repo.archiveHabit(habit.id, !habit.archived)
    }

    fun deleteHabit(habit: Habit) = viewModelScope.launch {
        repo.deleteHabit(habit)
    }

    fun observeHabitLogs(habitId: Long): Flow<List<HabitLog>> = repo.observeHabitLogs(habitId)

    fun observeDynamicGoal(habitId: Long, date: LocalDate) = repo.observeDynamicGoal(habitId, date)

    fun observeStreak(habitId: Long): Flow<StreakInfo> = repo.streakFor(habitId)

    fun observeCompletionsCount(habitId: Long): Flow<Int> = repo.observeCompletionsCount(habitId)

    fun logCounter(habit: Habit, value: Int) = viewModelScope.launch {
        repo.logHabit(habit, HabitLog(habitId = habit.id, date = LocalDate.now(), value = value, completed = value >= habit.targetCount))
    }

    private val _heatmap = MutableStateFlow<Map<LocalDate, Int>>(emptyMap())
    val heatmap: StateFlow<Map<LocalDate, Int>> = _heatmap

    fun loadHeatmap(habitId: Long) = viewModelScope.launch {
        _heatmap.value = repo.getHeatmapData(habitId, LocalDate.now().year)
    }
}

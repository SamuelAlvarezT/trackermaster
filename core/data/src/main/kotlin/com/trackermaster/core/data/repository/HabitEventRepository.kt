package com.trackermaster.core.data.repository

import androidx.room.withTransaction
import com.trackermaster.core.database.*
import com.trackermaster.core.domain.habits.HabitEvent
import kotlinx.coroutines.flow.combine
import java.time.LocalDate
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class HabitEventRepository @Inject constructor(private val db: TrackermasterDatabase) {
    private val dao get() = db.journalEventsDao()
    private fun build(events: List<HabitEventEntity>, dates: List<HabitEventDateEntity>, exclusions: List<HabitEventExclusionEntity>): List<HabitEvent> =
        events.map { event ->
            val except = exclusions.filter { it.eventId == event.id }
            HabitEvent(event.id, event.name, dates.filter { it.eventId == event.id }.map { LocalDate.ofEpochDay(it.epochDay) }.toSet(),
                except.filter { it.epochDay == Long.MIN_VALUE }.map { it.habitId }.toSet(),
                except.filter { it.epochDay != Long.MIN_VALUE }.map { it.habitId to LocalDate.ofEpochDay(it.epochDay) }.toSet())
        }
    fun observe() = combine(dao.observeEvents(), dao.observeDates(), dao.observeExclusions(), ::build)
    suspend fun all(): List<HabitEvent> = build(dao.events(), dao.dates(), dao.exclusions())

    suspend fun save(event: HabitEvent): Long = db.withTransaction {
        require(event.name.isNotBlank() && event.dates.isNotEmpty())
        val id = dao.saveEvent(HabitEventEntity(event.id, event.name.trim()))
        val actual = if (event.id == 0L) id else event.id
        dao.deleteDates(actual)
        dao.deleteExclusions(actual)
        dao.saveDates(event.dates.map { HabitEventDateEntity(actual, it.toEpochDay()) })
        dao.saveExclusions(event.excludedHabits.map { HabitEventExclusionEntity(actual, it, Long.MIN_VALUE) } +
            event.excludedDays.filter { it.second in event.dates }.map { HabitEventExclusionEntity(actual, it.first, it.second.toEpochDay()) })
        actual
    }
    suspend fun delete(id: Long) = db.withTransaction { dao.deleteDates(id); dao.deleteExclusions(id); dao.deleteEvent(id) }
}

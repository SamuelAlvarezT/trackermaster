package com.trackermaster.core.domain.model

import java.time.LocalDate
import java.time.YearMonth

enum class TaskHorizon(val label: String) {
    OVERDUE("Vencidas"),
    TODAY("Ese día"),
    NEXT_WEEK("Próximos 7 días"),
    THIS_MONTH("Resto del mes"),
    LATER("Más adelante"),
    UNDATED("Sin fecha");

    companion object {
        fun of(due: String?, day: LocalDate): TaskHorizon {
            val date = due?.let { runCatching { LocalDate.parse(it) }.getOrNull() } ?: return UNDATED
            return when {
                date < day -> OVERDUE
                date == day -> TODAY
                date <= day.plusDays(7) -> NEXT_WEEK
                YearMonth.from(date) == YearMonth.from(day) -> THIS_MONTH
                else -> LATER
            }
        }
    }
}

object TaskDependencies {
    const val LIMIT = 30

    fun decode(raw: String?): List<Long> =
        raw.orEmpty().split(',').mapNotNull { it.toLongOrNull()?.takeIf { id -> id > 0 } }

    fun canSet(taskId: Long, prerequisites: List<Long>, graph: Map<Long, List<Long>>): Boolean {
        if (taskId !in graph || prerequisites.size > LIMIT ||
            prerequisites.distinct().size != prerequisites.size || prerequisites.any { it !in graph }) return false
        val pending = ArrayDeque(prerequisites)
        val visited = mutableSetOf<Long>()
        while (pending.isNotEmpty()) {
            val id = pending.removeFirst()
            if (id == taskId) return false
            if (visited.add(id)) pending.addAll(graph[id].orEmpty())
        }
        return true
    }
}

object TaskStepIdentity {
    const val RECORD_SEPARATOR = '\u001e'
    const val FIELD_SEPARATOR = '\u001f'
    private val shareableId = Regex("[A-Za-z0-9-]{1,48}")

    fun canShare(id: String): Boolean = shareableId.matches(id)

    fun persistMissingIds(raw: String): String =
        raw.split(RECORD_SEPARATOR).mapIndexed { index, record ->
            val fields = record.split(FIELD_SEPARATOR).toMutableList()
            if (fields[0].isBlank() || !fields.getOrNull(3).isNullOrBlank()) return@mapIndexed record
            while (fields.size < 4) fields.add("")
            // Existing habit links can already point at this fallback ID.
            fields[3] = "legacy-$index"
            fields.joinToString(FIELD_SEPARATOR.toString())
        }.joinToString(RECORD_SEPARATOR.toString())

    fun activity(taskId: Long, stableId: String): String = "${taskId}_s$stableId"
}

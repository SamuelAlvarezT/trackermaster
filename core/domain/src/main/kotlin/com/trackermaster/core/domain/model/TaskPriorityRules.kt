package com.trackermaster.core.domain.model

import java.time.LocalDate

enum class TaskTiming(val wire: String, val label: String, val rank: Int) {
    OVERDUE("overdue", "Vencida", 0), TODAY("today", "Entrega hoy", 1),
    FUTURE("future", "Entrega futura", 2), UNSCHEDULED("unscheduled", "Sin fecha", 3),
    UNKNOWN("unknown", "Fecha no verificable", 4)
}
enum class TaskDecision(val wire: String, val label: String) {
    URGENT("urgent", "Urgente"), SCHEDULED("scheduled", "Programada"), COMPLETED("completed", "Completada"),
    UNPLANNED("unplanned", "Por planificar"), UNKNOWN("unknown", "No evaluable")
}
data class TaskDecisionFacts(val done: Boolean, val timing: TaskTiming)
data class TaskOrdering(val focus: Int, val steps: List<Int>)

object TaskPriorityRules {
    fun facts(task: Task, today: LocalDate): TaskDecisionFacts {
        val raw = task.plannedDate
        val date = raw?.let { runCatching { LocalDate.parse(it) }.getOrNull() }
        val timing = when {
            raw.isNullOrEmpty() -> TaskTiming.UNSCHEDULED
            date == null -> TaskTiming.UNKNOWN
            date < today -> TaskTiming.OVERDUE
            date == today -> TaskTiming.TODAY
            else -> TaskTiming.FUTURE
        }
        return TaskDecisionFacts(task.completed, timing)
    }
    fun classify(facts: TaskDecisionFacts): TaskDecision = if (facts.done) TaskDecision.COMPLETED else when (facts.timing) {
        TaskTiming.OVERDUE, TaskTiming.TODAY -> TaskDecision.URGENT
        TaskTiming.FUTURE -> TaskDecision.SCHEDULED
        TaskTiming.UNSCHEDULED -> TaskDecision.UNPLANNED
        TaskTiming.UNKNOWN -> TaskDecision.UNKNOWN
    }
    fun isConfirmed(facts: TaskDecisionFacts, choice: String?, confidence: Double): Boolean =
        confidence.isFinite() && confidence in 0.8..1.0 && choice == classify(facts).wire

    fun ordered(tasks: List<Task>, today: LocalDate, decisions: Map<Task, TaskOrdering> = emptyMap()): List<Task> = tasks.sortedWith(
        compareBy<Task> { it.completed || it.archived || it.cancelledAtEpoch != null }
            .thenBy { facts(it, today).timing.rank }
            .thenBy { when (it.priority) { "Alta" -> 0; "Media" -> 1; "Baja" -> 2; else -> 3 } }
            .thenBy { it.plannedDate.orEmpty() }
            .thenBy { decisions[it]?.focus ?: 1 }.thenBy { it.id }
    )

    // Display indices, not edited objects: callbacks keep the original database index.
    fun orderedSteps(task: Task, decision: TaskOrdering?): List<Int> {
        val pending = task.subtasks.indices.filter { !task.subtasks[it].completed }
        val suggested = decision?.steps.orEmpty()
        val safe = suggested.takeIf { it.distinct().size == it.size && it.all { index -> index in pending } }.orEmpty()
        return safe + pending.filterNot { it in safe } + task.subtasks.indices.filter { task.subtasks[it].completed }
    }
}

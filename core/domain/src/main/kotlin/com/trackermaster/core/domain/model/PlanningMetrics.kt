package com.trackermaster.core.domain.model

import java.time.LocalDate

data class ActivityFocusTotal(
    val activity: FocusActivity,
    val sessionCount: Int,
    val effectiveMs: Long,
) {
    val remainingMinutes get() =
        ((activity.estimateMinutes * 60_000L - effectiveMs).coerceAtLeast(0) + 59_999) / 60_000
}

/** Use the first session's plan once per activity and day, even when Focus is split into several runs. */
fun focusTotals(sessions: List<FocusSession>, start: LocalDate, endExclusive: LocalDate): List<ActivityFocusTotal> =
    sessions.filter { session ->
        val day = session.activity?.day
        day != null && day >= start && day < endExclusive && session.completedAt != null && session.actualDurationMs > 0
    }.sortedWith(compareBy<FocusSession> { it.startedAt ?: it.completedAt }.thenBy { it.id })
        .groupBy { session -> checkNotNull(session.activity).let { it.day to it.key } }
        .values.map { runs ->
            ActivityFocusTotal(checkNotNull(runs.first().activity), runs.size, runs.sumOf { it.actualDurationMs })
        }

fun planningAdvice(excess: Int?, available: Int?, priority: String?, reschedules: Int): List<String> = buildList {
    if (excess != null && excess > 0) add("Libera o reprograma $excess min para que la agenda quepa en tu jornada.")
    if (available != null && priority != null) add("Prioriza «$priority». Quedan $available min disponibles en la jornada.")
    if (reschedules > 0) add("Revisa las $reschedules reprogramaciones del período antes de volver a mover actividades.")
}

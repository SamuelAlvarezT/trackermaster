package com.trackermaster.core.data.insights

private const val MINUTE = 60_000L
private const val HOUR = 60 * MINUTE

enum class SleepSource(val label: String) {
    LEGACY("Estimación antigua por uso del teléfono"),
    PHONE("Inactividad estimada del teléfono (no verifica el sueño)"),
    GOOGLE("Estimación por sensores de Google"),
    HEALTH_CONNECT("Health Connect"),
    MANUAL("Registrado manualmente"),
}

data class SleepEstimate(
    val lastScreenOff: Long,
    val firstUnlock: Long,
    val interruptionsMillis: Long = 0,
    val source: SleepSource = SleepSource.LEGACY,
) {
    val durationMillis: Long get() = (firstUnlock - lastScreenOff - interruptionsMillis).coerceAtLeast(0)
    val hours: Double get() = durationMillis / 3_600_000.0
}

internal enum class ScreenSignal { OFF, ACTIVE }

// Never guess the end of an open interval. Only bounded inactivity counts.
// Join short phone interactions, then select the longest supported overnight interval.
internal fun estimateSleep(events: Sequence<Pair<Long, ScreenSignal>>, midnight: Long,
                           nextMidnight: Long, latestStart: Long): SleepEstimate? {
    val spans = mutableListOf<SleepEstimate>()
    var off: Long? = null
    for ((at, signal) in events.sortedBy { it.first }) {
        when (signal) {
            ScreenSignal.OFF -> if (off == null) off = at
            ScreenSignal.ACTIVE -> {
                off?.let { if (at > it) spans.add(SleepEstimate(it, at, source = SleepSource.PHONE)) }
                off = null
            }
        }
    }
    val groups = mutableListOf<SleepEstimate>()
    for (span in spans) {
        val prior = groups.lastOrNull()
        if (prior != null && span.lastScreenOff - prior.firstUnlock in 0..(20 * MINUTE) &&
            span.firstUnlock - prior.lastScreenOff <= 16 * HOUR) {
            groups[groups.lastIndex] = prior.copy(firstUnlock = span.firstUnlock,
                interruptionsMillis = prior.interruptionsMillis + span.lastScreenOff - prior.firstUnlock)
        } else groups.add(span)
    }
    return groups.filter { it.firstUnlock in midnight until nextMidnight &&
        it.lastScreenOff < latestStart && it.durationMillis >= 2 * HOUR &&
        it.firstUnlock - it.lastScreenOff <= 16 * HOUR }
        .maxByOrNull { it.durationMillis }
}

internal fun preferredSleep(current: SleepEstimate?, candidate: SleepEstimate): SleepEstimate {
    // Manual edits cannot be overwritten. A sensor estimate outranks phone inactivity.
    if (current == null) return candidate
    return if (current.source.ordinal > candidate.source.ordinal) current else candidate
}

internal fun consolidateSleep(
    candidates: List<Pair<java.time.LocalDate, SleepEstimate>>,
): Map<java.time.LocalDate, List<SleepEstimate>> {
    val selected = java.util.TreeMap<Long, Pair<java.time.LocalDate, SleepEstimate>>()
    val ordered = candidates.sortedWith(compareByDescending<Pair<java.time.LocalDate, SleepEstimate>> { it.second.source }
        .thenByDescending { it.second.durationMillis }.thenBy { it.second.lastScreenOff }.thenBy { it.first })
    for (candidate in ordered) {
        val estimate = candidate.second
        if (estimate.durationMillis <= 0L) continue
        val previous = selected.floorEntry(estimate.lastScreenOff)?.value?.second
        val next = selected.ceilingEntry(estimate.lastScreenOff)?.value?.second
        if (previous != null && previous.firstUnlock > estimate.lastScreenOff) continue
        if (next != null && next.lastScreenOff < estimate.firstUnlock) continue
        selected[estimate.lastScreenOff] = candidate
    }
    return selected.values.groupBy({ it.first }, { it.second })
}

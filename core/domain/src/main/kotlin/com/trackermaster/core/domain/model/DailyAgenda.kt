package com.trackermaster.core.domain.model

data class AgendaChoice(val activity: String, val minutes: Int)
data class AgendaBlock(val activity: String, val start: Int, val minutes: Int)

data class AgendaCapacity(val occupied: Int, val unreserved: Int, val free: Int, val excess: Int)

object DailyAgenda {
    fun capacity(
        choices: List<AgendaChoice>,
        blocks: List<AgendaBlock>,
        from: Int = 480,
        until: Int = 1080,
    ): AgendaCapacity? {
        if (from !in 0 until until || until > 1440) return null
        val booked = BooleanArray(until - from)
        val reservedFor = arrayOfNulls<String>(booked.size)
        for (block in blocks) {
            if (block.start !in 0..1439 || block.minutes !in 1..1440) continue
            for (minute in maxOf(from, block.start) until minOf(until, block.start + block.minutes)) {
                val index = minute - from
                if (!booked[index]) reservedFor[index] = block.activity.takeIf(String::isNotEmpty)
                else if (reservedFor[index] != block.activity) reservedFor[index] = null
                booked[index] = true
            }
        }
        val coverage = reservedFor.filterNotNull().groupingBy { it }.eachCount()
        val unreserved = choices.groupingBy { it.activity }.fold(0) { minutes, choice ->
            minutes + choice.minutes.coerceIn(0, 1440)
        }.entries.sumOf { (activity, minutes) -> (minutes - coverage.getOrDefault(activity, 0)).coerceAtLeast(0) }
        val occupied = booked.count { it }
        val balance = booked.size - occupied - unreserved
        return AgendaCapacity(occupied, unreserved, balance.coerceAtLeast(0), (-balance).coerceAtLeast(0))
    }
}

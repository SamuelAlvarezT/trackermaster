package com.trackermaster.core.domain

import com.trackermaster.core.domain.model.AgendaBlock
import com.trackermaster.core.domain.model.AgendaCapacity
import com.trackermaster.core.domain.model.AgendaChoice
import com.trackermaster.core.domain.model.DailyAgenda
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class DailyAgendaTest {
    @Test fun clipsCoverageAndLeavesConflictingMinutesUnreserved() {
        val result = DailyAgenda.capacity(
            choices = listOf(AgendaChoice("step", 45)),
            blocks = listOf(
                AgendaBlock("step", 470, 40),
                AgendaBlock("step", 500, 10),
                AgendaBlock("", 500, 30),
            ),
            from = 480,
            until = 540,
        )
        assertEquals(AgendaCapacity(50, 25, 0, 15), result)
        assertNull(DailyAgenda.capacity(emptyList(), emptyList(), 600, 480))
    }
}

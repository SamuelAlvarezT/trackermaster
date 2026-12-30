package com.trackermaster.core.data.sync

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28])
class PlannerLocalTest {
    @get:Rule val folder = TemporaryFolder()

    @Test fun queuedChoicesSurviveReopeningAndStayInTheirDataset() {
        val directory = folder.newFolder()
        val entry = PlanEntry(day = "2026-12-29", activity = "7_0", minutes = 37, stepId = "legacy-0",
            localState = PlanLocalState.PENDING)
        PlannerLocal(directory).save("users/owner/plans/original/entries", "outbox", listOf(entry))
        val reopened = PlannerLocal(directory)
        assertEquals(listOf(entry), reopened.read("users/owner/plans/original/entries", "outbox"))
        assertNull(reopened.read("users/owner/plans/restored/entries", "outbox"))
        reopened.save("users/owner/plans/original/entries", "outbox", listOf(entry.copy(localState = PlanLocalState.CONFLICT)))
        assertEquals(PlanLocalState.CONFLICT,
            PlannerLocal(directory).read("users/owner/plans/original/entries", "outbox")!!.single().localState)
    }
}

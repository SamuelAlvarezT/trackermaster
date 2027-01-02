package com.trackermaster.core.data.sync

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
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

    @Test fun removedChoiceAndQueuedCreationKeepTheirRevisionsAfterReopening() {
        val directory = folder.newFolder()
        val scope = "users/owner/plans/dataset/entries"
        val removed = PlanEntry(day = "2027-01-04", activity = "7_0", revision = 2, removed = true)
        val queued = removed.copy(revision = 0, removed = false, baseRevision = removed.revision,
            localState = PlanLocalState.PENDING)
        val local = PlannerLocal(directory)
        local.save(scope, "day-${removed.day}", listOf(removed))
        local.save(scope, "outbox", listOf(queued))

        val reopened = PlannerLocal(directory)
        assertEquals(listOf(removed), reopened.read(scope, "day-${removed.day}"))
        assertEquals(listOf(queued), reopened.read(scope, "outbox"))
    }

    @Test fun removingAChoiceAdvancesItsRevisionAndInvalidatesTheOldDraft() {
        val draft = PlanEntry(day = "2027-01-04", activity = "7_0", revision = 1)
        assertEquals(mapOf("kind" to "removed_choice", "day" to draft.day, "revision" to 2L),
            draft.removalFields())
        assertFalse(draft.matchesStoredVersion("removed_choice", 2L))
        assertFalse(draft.matchesStoredVersion("choice", 3L))
        assertTrue(draft.copy(revision = 3).matchesStoredVersion("choice", 3L))
    }
}

package com.trackermaster.core.domain

import com.trackermaster.core.domain.model.*
import java.time.LocalDate
import org.junit.Assert.*
import org.junit.Test

class TaskPriorityRulesTest {
    private val today=LocalDate.of(2026,12,26)
    private fun task(id:Long,date:String?,priority:String="Media",done:Boolean=false)=Task(id=id,title="Private task",plannedDate=date,priority=priority,completed=done)
    @Test fun classifiesCalendarFactsWithoutGuessing() {
        assertEquals(TaskDecision.URGENT,TaskPriorityRules.classify(TaskPriorityRules.facts(task(1,"2026-12-25"),today)))
        assertEquals(TaskDecision.URGENT,TaskPriorityRules.classify(TaskPriorityRules.facts(task(2,"2026-12-26"),today)))
        assertEquals(TaskDecision.SCHEDULED,TaskPriorityRules.classify(TaskPriorityRules.facts(task(3,"2027-01-01"),today)))
        assertEquals(TaskDecision.UNPLANNED,TaskPriorityRules.classify(TaskPriorityRules.facts(task(4,null),today)))
        assertEquals(TaskDecision.UNKNOWN,TaskPriorityRules.classify(TaskPriorityRules.facts(task(5,"2026-02-31"),today)))
        assertEquals(TaskDecision.COMPLETED,TaskPriorityRules.classify(TaskPriorityRules.facts(task(6,"2026-12-25",done=true),today)))
    }
    @Test fun recommendationsOrderDeadlineAndManualPriorityWithoutChangingTasks() {
        val tasks=listOf(task(1,"2026-12-27","Alta"),task(2,"2026-12-25","Baja"),task(3,"2026-12-26","Alta"),task(4,"2026-12-26","Baja"),task(5,"2026-12-25",done=true))
        assertEquals(listOf(2L,3L,4L,1L,5L),TaskPriorityRules.ordered(tasks,today).map{it.id})
        assertEquals(listOf(1L,2L,3L,4L,5L),tasks.map{it.id})
    }
    @Test fun modelNeverOverridesCalendarAndRequiresConfidence() {
        val facts=TaskDecisionFacts(false,TaskTiming.OVERDUE)
        assertTrue(TaskPriorityRules.isConfirmed(facts,"urgent",.9))
        assertFalse(TaskPriorityRules.isConfirmed(facts,"scheduled",.99))
        assertFalse(TaskPriorityRules.isConfirmed(facts,"urgent",.79))
        assertFalse(TaskPriorityRules.isConfirmed(facts,"urgent",Double.NaN))
    }
    @Test fun automaticOrderingPreservesDeadlinesAndOriginalSubtaskIndices() {
        val one=task(1,"2026-12-26")
        val two=task(2,"2026-12-26")
        val earlier=task(3,"2026-12-25")
        assertEquals(listOf(3L,2L,1L),TaskPriorityRules.ordered(listOf(one,two,earlier),today,mapOf(one to TaskOrdering(2,emptyList()),two to TaskOrdering(0,emptyList()))).map{it.id})
        val parent=one.copy(subtasks=listOf(SubTask("a"),SubTask("b",completed=true),SubTask("c"),SubTask("d")))
        assertEquals(listOf(2,0,3,1),TaskPriorityRules.orderedSteps(parent,TaskOrdering(1,listOf(2,0))))
        assertEquals(listOf(0,2,3,1),TaskPriorityRules.orderedSteps(parent,TaskOrdering(1,listOf(2,2))))
        assertEquals(listOf(0,2,3,1),TaskPriorityRules.orderedSteps(parent,TaskOrdering(1,listOf(1,9))))
        assertEquals(listOf("a","b","c","d"),parent.subtasks.map{it.title})
    }
}

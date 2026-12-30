package com.trackermaster.core.data.insights

import com.trackermaster.core.domain.model.*
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.time.LocalDate

@RunWith(RobolectricTestRunner::class) @Config(sdk=[28])
class TaskDecisionContractTest {
    @Test fun payloadOnlyContainsTwoEnumeratedFacts() {
        val task=Task(id=987654,title="PRIVATE-TITLE",plannedDate="2026-12-25",project="PRIVATE-PROJECT",area="PRIVATE-AREA",estimatedMinutes=120)
        val body=TaskDecisionContract.body(TaskPriorityRules.facts(task,LocalDate.of(2026,12,26)))
        val input=JSONObject(body.getString("input"))
        assertEquals(2,input.length());assertFalse(input.getBoolean("done"));assertEquals("overdue",input.getString("timing"))
        assertFalse(body.toString().contains("PRIVATE"));assertFalse(body.toString().contains("987654"));assertFalse(body.toString().contains("2026-12-25"))
        assertEquals("gemini-decision-2",body.getString("model"))
    }
    @Test fun verifiesOnlyValidMatchingResponses() {
        val facts=TaskDecisionFacts(false,TaskTiming.TODAY)
        fun response(choice:String,confidence:Any)=JSONObject().put("answers",JSONObject().put("priority",JSONObject().put("type","choice").put("choice",choice).put("confidence",confidence)))
        assertTrue(TaskDecisionContract.confirms(facts,response("urgent",0.95)))
        assertFalse(TaskDecisionContract.confirms(facts,response("scheduled",0.99)))
        assertFalse(TaskDecisionContract.confirms(facts,response("urgent","0.99")))
        assertFalse(TaskDecisionContract.confirms(facts,response("urgent",0.1)))
        assertFalse(TaskDecisionContract.confirms(facts,JSONObject()))
    }
    @Test fun automaticPayloadAllowsTitlesButNeverIdsDatesOrPrivateMetadata() {
        val task=Task(id=987654,title="TASK-TITLE",plannedDate="2026-12-25",project="PRIVATE-PROJECT",area="PRIVATE-AREA",
            subtasks=listOf(SubTask("STEP-ONE",stableId="PRIVATE-ID"),SubTask("PRIVATE-DONE",completed=true),SubTask("STEP-TWO")))
        val body=TaskOrderingContract.body(task,LocalDate.of(2026,12,26))
        val wire=body.toString()
        assertTrue(wire.contains("TASK-TITLE"));assertTrue(wire.contains("STEP-ONE"));assertTrue(wire.contains("STEP-TWO"))
        assertFalse(wire.contains("PRIVATE"));assertFalse(wire.contains("987654"));assertFalse(wire.contains("2026-12-25"))
        val input=JSONObject(body.getString("input"))
        assertEquals(2,input.getJSONArray("steps").length())
        assertEquals("overdue",input.getString("timing"))
    }
    @Test fun automaticOrderingAcceptsOnlyUniqueConfidentPermutation() {
        val task=Task(title="test",subtasks=listOf(SubTask("a"),SubTask("done",completed=true),SubTask("b")))
        fun choice(value:String,confidence:Double=.95)=JSONObject().put("type","choice").put("choice",value).put("confidence",confidence)
        fun response(first:String,second:String,confidence:Double=.95)=JSONObject().put("answers",JSONObject().put("focus",choice("first")).put("rank1",choice(first,confidence)).put("rank2",choice(second)))
        assertEquals(TaskOrdering(0,listOf(2,0)),TaskOrderingContract.parse(task,response("s2","s1")))
        assertEquals(TaskOrdering(0,emptyList()),TaskOrderingContract.parse(task,response("s2","s2")))
        assertEquals(TaskOrdering(0,emptyList()),TaskOrderingContract.parse(task,response("s3","s1")))
        assertEquals(TaskOrdering(0,emptyList()),TaskOrderingContract.parse(task,response("s2","s1",.5)))
        assertNull(TaskOrderingContract.parse(task,JSONObject()))
    }
    @Test fun excludesKnownSensitiveCategoriesAndTitles() {
        assertFalse(TaskOrderingContract.eligible(Task(title="Revisar cosas",area="Finanzas")))
        assertFalse(TaskOrderingContract.eligible(Task(title="Escribir",project="Diario personal")))
        assertFalse(TaskOrderingContract.eligible(Task(title="Gestionar cuenta bancaria")))
        assertFalse(TaskOrderingContract.eligible(Task(title="Trabajo",subtasks=listOf(SubTask("Revisar tarjeta de crédito")))))
        assertTrue(TaskOrderingContract.eligible(Task(title="Estudiar matemáticas")))
    }
    @Test fun fallbackUsesIdenticalAllowlistAndOnlyRecoverableStatuses() {
        val task=Task(id=123456,title="Task",area="PRIVATE-AREA",subtasks=listOf(SubTask("Step")))
        val today=LocalDate.of(2026,12,26)
        val primary=TaskOrderingContract.body(task,today)
        val fallback=TaskOrderingContract.body(task,today,"gemini-decision-1")
        assertEquals("gemini-decision-1",fallback.getString("model"))
        assertEquals(primary.getString("input"),fallback.getString("input"))
        assertEquals(primary.getJSONObject("questions").toString(),fallback.getJSONObject("questions").toString())
        assertFalse(fallback.toString().contains("PRIVATE"));assertFalse(fallback.toString().contains("123456"))
        listOf(404,408,500,502,503,504).forEach { assertTrue(TaskOrderingContract.recoverablePrimaryStatus(it)) }
        listOf(null,200,400,401,403,429).forEach { assertFalse(TaskOrderingContract.recoverablePrimaryStatus(it)) }
    }
}

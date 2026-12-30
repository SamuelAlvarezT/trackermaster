package com.trackermaster.core.domain
import com.trackermaster.core.domain.model.*
import org.junit.Assert.assertEquals
import org.junit.Test

class TaskImpactMatrixTest {
    @Test fun classifiesWithoutInventingValues() {
        assertEquals(ImpactQuadrant.HIGH_LOW, TaskImpactMatrix.quadrant(4,60))
        assertEquals(ImpactQuadrant.HIGH_HIGH, TaskImpactMatrix.quadrant(5,61))
        assertEquals(ImpactQuadrant.LOW_LOW, TaskImpactMatrix.quadrant(3,60))
        assertEquals(ImpactQuadrant.LOW_HIGH, TaskImpactMatrix.quadrant(1,61))
        assertEquals(ImpactQuadrant.UNRATED, TaskImpactMatrix.quadrant(null,30))
        assertEquals(ImpactQuadrant.UNRATED, TaskImpactMatrix.quadrant(5,null))
        assertEquals(ImpactQuadrant.UNRATED, TaskImpactMatrix.quadrant(6,30))
        assertEquals(ImpactQuadrant.UNRATED, TaskImpactMatrix.quadrant(5,0))
    }
}

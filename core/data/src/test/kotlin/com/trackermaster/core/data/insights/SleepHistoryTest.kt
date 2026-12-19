package com.trackermaster.core.data.insights

import android.app.usage.UsageEvents.Event
import org.junit.Assert.*
import org.junit.Test

class SleepHistoryTest {
    @Test fun usesLastScreenOffAndFirstUnlock() {
        val events = sequenceOf(
            10L to Event.SCREEN_NON_INTERACTIVE,
            11L to Event.KEYGUARD_HIDDEN,
            14L to Event.SCREEN_NON_INTERACTIVE,
            20L to Event.SCREEN_NON_INTERACTIVE,
            30L to Event.KEYGUARD_HIDDEN,
            40L to Event.KEYGUARD_HIDDEN,
        )
        assertEquals(SleepEstimate(20,30),estimateSleep(events,18))
    }

    @Test fun requiresBothEventsAndDoesNotReuseAnEarlierScreenOff() {
        assertNull(estimateSleep(sequenceOf(10L to Event.KEYGUARD_HIDDEN),9))
        assertNull(estimateSleep(sequenceOf(10L to Event.SCREEN_NON_INTERACTIVE),9))
        assertNull(estimateSleep(sequenceOf(9L to Event.SCREEN_NON_INTERACTIVE,10L to Event.KEYGUARD_HIDDEN,15L to Event.KEYGUARD_HIDDEN),12))
    }
}

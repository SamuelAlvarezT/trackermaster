package com.trackermaster.core.data.insights

import org.junit.Assert.assertEquals
import org.junit.Test

class DigitalUsageHistoryTest {
    @Test fun countsOnlyForegroundUseInsideEachWindow() {
        val events = listOf(
            UsageEvent(5, "reader", UsageSignal.OPEN),
            UsageEvent(10, "video", UsageSignal.OPEN),
            UsageEvent(13, "reader", UsageSignal.CLOSE),
            UsageEvent(20, "", UsageSignal.SCREEN_OFF),
            UsageEvent(45, "video", UsageSignal.OPEN),
            UsageEvent(55, "video", UsageSignal.CLOSE),
        )
        val day = measureUsage(foregroundUsage(events, 60), listOf(6, 22, 60),
            listOf(UsageWindow(7, 16), UsageWindow(50, 58)), UsageWindow(8, 60),
            UsageWindow(3, 17), complete = true)

        assertEquals(mapOf("reader" to 2L, "video" to 20L), day.apps)
        assertEquals(mapOf("reader" to 2L, "video" to 11L), day.focusApps)
        assertEquals(mapOf("video" to 1), day.focusOpenings)
        assertEquals(1, day.unlocks)
        assertEquals(12L, day.beforeSleepMs)
    }
}

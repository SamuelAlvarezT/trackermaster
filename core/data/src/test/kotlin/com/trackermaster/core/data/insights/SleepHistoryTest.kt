package com.trackermaster.core.data.insights

import org.junit.Assert.*
import org.junit.Test

class SleepHistoryTest {
    private val h = 3_600_000L
    private val m = 60_000L
    private fun off(t: Long) = t to ScreenSignal.OFF
    private fun on(t: Long) = t to ScreenSignal.ACTIVE
    private fun estimate(vararg events: Pair<Long, ScreenSignal>) = estimateSleep(events.asSequence(), 24*h, 48*h, 36*h)
    @Test fun joinsBriefNightUnlock() {
        val result=estimate(off(23*h),on(26*h),off(26*h+5*m),on(31*h))!!
        assertEquals(23*h,result.lastScreenOff)
        assertEquals(31*h,result.firstUnlock)
        assertEquals(5*m,result.interruptionsMillis)
        assertEquals(7*h+55*m,result.durationMillis)
    }
    @Test fun supportsLateWake() {
        assertEquals(8*h, estimate(off(27*h),on(35*h))!!.durationMillis)
    }
    @Test fun ignoresOpenAndTinyIntervals() {
        assertNull(estimate(off(23*h)))
        assertNull(estimate(off(25*h),on(25*h+5*m)))
    }
    @Test fun repeatedScreenOffRetainsFirstBoundary() {
        assertEquals(23*h,estimate(off(23*h),off(24*h),on(31*h))!!.lastScreenOff)
    }
    @Test fun longerInterruptionSeparatesSessions() {
        assertEquals(5*h, estimate(off(22*h),on(25*h),off(27*h),on(32*h))!!.durationMillis)
    }
    @Test fun rejectsWrongWakeDay() { assertNull(estimate(off(18*h),on(23*h))) }
    @Test fun manualAndSensorPriority() {
        val phone=SleepEstimate(1,2,source=SleepSource.PHONE)
        val sensor=phone.copy(source=SleepSource.GOOGLE)
        val manual=phone.copy(source=SleepSource.MANUAL)
        assertEquals(sensor,preferredSleep(phone,sensor))
        assertEquals(sensor,preferredSleep(sensor,phone))
        assertEquals(manual,preferredSleep(manual,sensor))
        assertEquals(phone,preferredSleep(null,phone))
    }

    @Test fun importKeepsManualCorrectionAndSeparateNap() {
        val day = java.time.LocalDate.of(2026, 12, 28)
        val google = SleepEstimate(23*h, 31*h, source = SleepSource.GOOGLE)
        val health = SleepEstimate(23*h+10*m, 31*h+15*m, source = SleepSource.HEALTH_CONNECT)
        val manual = SleepEstimate(23*h+30*m, 30*h, source = SleepSource.MANUAL)
        val nap = SleepEstimate(38*h, 39*h, source = SleepSource.HEALTH_CONNECT)
        assertEquals(listOf(health, nap), consolidateSleep(listOf(day to google, day to health, day to nap))[day])
        assertEquals(listOf(manual, nap), consolidateSleep(listOf(day to health, day to manual, day to google, day to nap))[day])
    }

    @Test fun deduplicatesAnIntervalAcrossWakeDays() {
        val day = java.time.LocalDate.of(2026, 12, 28)
        val google = SleepEstimate(20*h, 24*h+10*m, source = SleepSource.GOOGLE)
        val health = SleepEstimate(20*h, 24*h-10*m, source = SleepSource.HEALTH_CONNECT)
        assertEquals(mapOf(day.minusDays(1) to listOf(health)),
            consolidateSleep(listOf(day to google, day.minusDays(1) to health)))
    }
}

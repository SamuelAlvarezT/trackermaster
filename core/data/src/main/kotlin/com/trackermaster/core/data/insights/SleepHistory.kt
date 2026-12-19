package com.trackermaster.core.data.insights

import android.app.AppOpsManager
import android.app.usage.UsageEvents
import android.app.usage.UsageStatsManager
import android.content.Context
import android.os.Build
import android.os.Process
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import javax.inject.Inject
import javax.inject.Singleton

data class SleepEstimate(val lastScreenOff: Long, val firstUnlock: Long) {
    val hours: Double get() = (firstUnlock - lastScreenOff) / 3_600_000.0
}

internal fun estimateSleep(events: Sequence<Pair<Long,Int>>, midnight: Long): SleepEstimate? {
    var screenOff: Long? = null
    for ((at,type) in events) {
        if (type == UsageEvents.Event.SCREEN_NON_INTERACTIVE) screenOff = at
        if (type == UsageEvents.Event.KEYGUARD_HIDDEN) {
            if (at >= midnight) return screenOff?.takeIf { it < at }?.let { SleepEstimate(it,at) }
            screenOff = null
        }
    }
    return null
}

@Singleton
class SleepHistory @Inject constructor(@ApplicationContext private val context: Context) {
    private val prefs = context.getSharedPreferences("sleep_estimates", Context.MODE_PRIVATE)
    private val mutex = Mutex()
    private val records = MutableStateFlow(prefs.all.mapNotNull { (key, value) ->
        val day = runCatching { LocalDate.parse(key) }.getOrNull() ?: return@mapNotNull null
        val parts = (value as? String)?.split(',') ?: return@mapNotNull null
        val off = parts.getOrNull(0)?.toLongOrNull() ?: return@mapNotNull null
        val unlock = parts.getOrNull(1)?.toLongOrNull() ?: return@mapNotNull null
        day to SleepEstimate(off, unlock)
    }.toMap())
    val nights = records.asStateFlow()
    val available get() = Build.VERSION.SDK_INT >= 28

    @Suppress("DEPRECATION")
    fun hasAccess(): Boolean {
        if (!available) return false
        val ops = context.getSystemService(AppOpsManager::class.java)
        return ops.checkOpNoThrow(AppOpsManager.OPSTR_GET_USAGE_STATS, Process.myUid(), context.packageName) ==
            AppOpsManager.MODE_ALLOWED
    }

    suspend fun refresh() = withContext(Dispatchers.IO) {
        mutex.withLock {
            if (!hasAccess()) {
                if (prefs.contains("enabledAt")) prefs.edit().remove("enabledAt").apply()
                return@withLock
            }
            val now = Instant.now()
            val enabledAt = prefs.getLong("enabledAt", 0L)
            if (enabledAt == 0L) {
                prefs.edit().putLong("enabledAt", now.toEpochMilli()).apply()
                return@withLock
            }
            val zone = ZoneId.systemDefault()
            val today = now.atZone(zone).toLocalDate()
            val manager = context.getSystemService(UsageStatsManager::class.java)
            val added = buildMap {
                for (offset in 0L..6L) {
                    val wakeDay = today.minusDays(offset)
                    if (wakeDay in records.value) continue
                    val midnight = wakeDay.atStartOfDay(zone).toInstant().toEpochMilli()
                    val start = wakeDay.minusDays(1).atTime(22, 0).atZone(zone).toInstant().toEpochMilli()
                    if (midnight <= enabledAt) break
                    val end = wakeDay.atTime(9, 0).atZone(zone).toInstant().toEpochMilli()
                    val events = manager.queryEvents(maxOf(start, enabledAt), minOf(end, now.toEpochMilli())) ?: continue
                    val screenEvents = sequence {
                        val event = UsageEvents.Event()
                        while (events.getNextEvent(event)) {
                            if (event.eventType == UsageEvents.Event.SCREEN_NON_INTERACTIVE ||
                                event.eventType == UsageEvents.Event.KEYGUARD_HIDDEN) {
                                yield(event.timeStamp to event.eventType)
                            }
                        }
                    }
                    estimateSleep(screenEvents,midnight)?.let { put(wakeDay,it) }
                }
            }
            if (added.isNotEmpty()) {
                val edit = prefs.edit()
                added.forEach { (day, estimate) ->
                    edit.putString(day.toString(), "${estimate.lastScreenOff},${estimate.firstUnlock}")
                }
                if (edit.commit()) records.value = records.value + added
            }
        }
    }
}

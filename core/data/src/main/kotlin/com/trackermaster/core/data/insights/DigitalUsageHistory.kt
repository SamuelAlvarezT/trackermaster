package com.trackermaster.core.data.insights

import android.app.AppOpsManager
import android.app.usage.UsageEvents
import android.app.usage.UsageStatsManager
import android.content.Context
import android.os.Build
import android.os.Process
import androidx.hilt.work.HiltWorker
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import dagger.assisted.Assisted
import dagger.assisted.AssistedInject
import dagger.hilt.android.qualifiers.ApplicationContext
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.util.concurrent.TimeUnit
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONObject

enum class UsageCategory(val label: String) {
    UNCLASSIFIED("Sin clasificar"), PRODUCTIVE("Productiva"), DISTRACTING("Distractora"),
}

data class DigitalUsageDay(
    val apps: Map<String, Long>,
    val unlocks: Int?,
    val focusApps: Map<String, Long>,
    val focusOpenings: Map<String, Int>,
    val focusMs: Long,
    val beforeSleepMs: Long?,
    val complete: Boolean,
) {
    val usageMs get() = apps.values.sum()
}

internal data class UsageWindow(val start: Long, val end: Long) {
    fun overlap(from: Long, to: Long): Long = (minOf(end, to) - maxOf(start, from)).coerceAtLeast(0L)
}

internal enum class UsageSignal { OPEN, CLOSE, SCREEN_OFF, UNLOCK }
internal data class UsageEvent(val at: Long, val app: String, val signal: UsageSignal)
internal data class ForegroundUse(val app: String, val range: UsageWindow)

internal fun foregroundUsage(events: List<UsageEvent>, end: Long): List<ForegroundUse> = buildList {
    var active: UsageEvent? = null
    for (event in events) {
        val close = event.signal == UsageSignal.SCREEN_OFF ||
            (event.signal == UsageSignal.CLOSE && active?.app == event.app) ||
            (event.signal == UsageSignal.OPEN && active?.app != event.app)
        if (close) {
            active?.let { if (event.at > it.at) add(ForegroundUse(it.app, UsageWindow(it.at, event.at))) }
            active = null
        }
        if (event.signal == UsageSignal.OPEN && active == null && event.app.isNotBlank()) active = event
    }
    active?.let { if (end > it.at) add(ForegroundUse(it.app, UsageWindow(it.at, end))) }
}

internal fun measureUsage(
    use: List<ForegroundUse>,
    unlockTimes: List<Long>?,
    focus: List<UsageWindow>,
    day: UsageWindow,
    beforeSleep: UsageWindow?,
    complete: Boolean,
): DigitalUsageDay {
    val apps = mutableMapOf<String, Long>()
    val focusApps = mutableMapOf<String, Long>()
    val focusOpenings = mutableMapOf<String, Int>()
    for ((app, range) in use) {
        val duration = range.overlap(day.start, day.end)
        if (duration == 0L) continue
        apps.merge(app, duration, Long::plus)
        val durationInFocus = focus.sumOf { range.overlap(maxOf(day.start, it.start), minOf(day.end, it.end)) }
        if (durationInFocus <= 0) continue
        focusApps.merge(app, durationInFocus, Long::plus)
        if (range.start in day.start until day.end && focus.any { range.start in it.start until it.end })
            focusOpenings.merge(app, 1, Int::plus)
    }
    return DigitalUsageDay(
        apps, unlockTimes?.count { it in day.start until day.end }, focusApps, focusOpenings,
        focus.sumOf { it.overlap(day.start, day.end) },
        beforeSleep?.let { bed -> use.sumOf { it.range.overlap(bed.start, bed.end) } }, complete,
    )
}

/** Local rolling Focus timeline. Coalesces consecutive timer checkpoints and excludes pauses. */
@Singleton
class DigitalFocusWindows @Inject constructor(@ApplicationContext context: Context) {
    private val prefs = context.getSharedPreferences("digital_focus_windows", Context.MODE_PRIVATE)
    private val settings = context.getSharedPreferences("digital_usage_history", Context.MODE_PRIVATE)
    private val windows = prefs.getString("windows", "").orEmpty().split(';').mapNotNull { row ->
        val start = row.substringBefore(':').toLongOrNull() ?: return@mapNotNull null
        val end = row.substringAfter(':').toLongOrNull() ?: return@mapNotNull null
        if (end > start) UsageWindow(start, end) else null
    }.toMutableList()
    private var lastWrite = 0L

    @Synchronized
    internal fun record(start: Long, end: Long, flush: Boolean) {
        if (!settings.getBoolean("enabled", false)) return
        if (end > start) {
            val previous = windows.lastOrNull()
            if (previous != null && start >= previous.start && start <= previous.end + 100L) {
                windows[windows.lastIndex] = previous.copy(end = maxOf(previous.end, end))
            } else {
                windows.add(UsageWindow(start, end))
            }
        }
        if (flush || end - lastWrite >= 30_000L) {
            lastWrite = end
            windows.removeAll { it.end < end - TimeUnit.DAYS.toMillis(7) }
            prefs.edit().putString("windows", windows.joinToString(";") { "${it.start}:${it.end}" }).apply()
        }
    }

    @Synchronized
    internal fun since(start: Long): List<UsageWindow> {
        val result = mutableListOf<UsageWindow>()
        windows.filter { it.end > start }.sortedBy { it.start }.forEach { current ->
            val prior = result.lastOrNull()
            if (prior != null && prior.end >= current.start) {
                result[result.lastIndex] = prior.copy(end = maxOf(prior.end, current.end))
            } else result.add(current)
        }
        return result
    }
}

@Singleton
class DigitalUsageHistory @Inject constructor(
    @ApplicationContext private val context: Context,
    private val sleep: SleepHistory,
    private val windows: DigitalFocusWindows,
) {
    private val prefs = context.getSharedPreferences("digital_usage_history", Context.MODE_PRIVATE)
    private val mutex = Mutex()
    private val tracking = MutableStateFlow(prefs.getBoolean("enabled", false))
    val enabled = tracking.asStateFlow()
    private val groups = MutableStateFlow(readObject(prefs.getString("categories", null)).let { json ->
        json.keys().asSequence().mapNotNull { key ->
            runCatching { UsageCategory.valueOf(json.getString(key)) }.getOrNull()?.let { key to it }
        }.toMap()
    })
    val categories = groups.asStateFlow()
    private val records = MutableStateFlow(prefs.all.mapNotNull { (key, value) ->
        val day = runCatching { LocalDate.parse(key) }.getOrNull() ?: return@mapNotNull null
        val raw = value as? String ?: return@mapNotNull null
        readDay(raw)?.let { day to it }
    }.toMap())
    val days = records.asStateFlow()

    @Suppress("DEPRECATION")
    fun hasAccess(): Boolean = context.getSystemService(AppOpsManager::class.java)
        .checkOpNoThrow(AppOpsManager.OPSTR_GET_USAGE_STATS, Process.myUid(), context.packageName) ==
        AppOpsManager.MODE_ALLOWED

    fun appLabel(pkg: String): String = try {
        context.packageManager.getApplicationLabel(context.packageManager.getApplicationInfo(pkg, 0)).toString()
    } catch (_: android.content.pm.PackageManager.NameNotFoundException) { pkg }

    fun setEnabled(enabled: Boolean) {
        prefs.edit().putBoolean("enabled", enabled).apply()
        tracking.value = enabled
        val worker = WorkManager.getInstance(context)
        if (enabled) worker.enqueueUniquePeriodicWork(WORK_NAME, ExistingPeriodicWorkPolicy.KEEP,
            PeriodicWorkRequestBuilder<DigitalUsageWorker>(6, TimeUnit.HOURS).build())
        else worker.cancelUniqueWork(WORK_NAME)
    }

    fun categorize(pkg: String, category: UsageCategory) {
        val next = if (category == UsageCategory.UNCLASSIFIED) groups.value - pkg else groups.value + (pkg to category)
        prefs.edit().putString("categories", JSONObject(next.mapValues { it.value.name }).toString()).apply()
        groups.value = next
    }

    suspend fun refresh() = withContext(Dispatchers.IO) {
        mutex.withLock {
            if (!enabled.value || !hasAccess()) return@withLock
            val zone = ZoneId.systemDefault()
            val now = Instant.now()
            val today = now.atZone(zone).toLocalDate()
            val queryFrom = today.minusDays(3).atStartOfDay(zone).toInstant().toEpochMilli()
            val sampleStart = today.minusDays(2).atStartOfDay(zone).toInstant().toEpochMilli()
            val end = now.toEpochMilli()
            val manager = context.getSystemService(UsageStatsManager::class.java)
            val eventLog = manager.queryEvents(queryFrom, end) ?: return@withLock
            val events = readEvents(eventLog)
            if (events.isEmpty() || !enabled.value) return@withLock
            val use = foregroundUsage(events, end)
            val unlocks = if (Build.VERSION.SDK_INT >= 28)
                events.filter { it.signal == UsageSignal.UNLOCK }.map { it.at }.distinct() else null
            val focus = windows.since(sampleStart)
            val notes = sleep.nights.value
            val coverageStart = events.first().at
            val changes = (0L..2L).mapNotNull { offset ->
                val day = today.minusDays(offset)
                val from = day.atStartOfDay(zone).toInstant().toEpochMilli()
                val to = minOf(end, day.plusDays(1).atStartOfDay(zone).toInstant().toEpochMilli())
                if (coverageStart >= to || from >= to) return@mapNotNull null
                val complete = day < today && coverageStart <= from
                val bed = notes[day]?.lastScreenOff?.takeIf { it - ONE_HOUR >= coverageStart }
                    ?.let { UsageWindow(it - ONE_HOUR, it) }
                val previous = records.value[day]
                if (previous?.complete == true && !complete) return@mapNotNull null
                day to measureUsage(use, unlocks, focus, UsageWindow(from, to), bed, complete).let {
                    if (it.beforeSleepMs == null && previous != null) it.copy(beforeSleepMs = previous.beforeSleepMs)
                    else it
                }
            }.toMap()
            val next = (records.value + changes).filterKeys { it >= today.minusDays(89) }
            val edit = prefs.edit()
            (records.value.keys - next.keys).forEach { edit.remove(it.toString()) }
            changes.forEach { (day, row) -> edit.putString(day.toString(), writeDay(row)) }
            if (enabled.value && edit.commit()) records.value = next
        }
    }

    @Suppress("DEPRECATION")
    private fun readEvents(log: UsageEvents): List<UsageEvent> = buildList {
        val event = UsageEvents.Event()
        while (log.getNextEvent(event)) {
            val signal = when (event.eventType) {
                UsageEvents.Event.MOVE_TO_FOREGROUND -> UsageSignal.OPEN
                UsageEvents.Event.MOVE_TO_BACKGROUND, UsageEvents.Event.ACTIVITY_STOPPED -> UsageSignal.CLOSE
                UsageEvents.Event.SCREEN_NON_INTERACTIVE, UsageEvents.Event.KEYGUARD_SHOWN -> UsageSignal.SCREEN_OFF
                UsageEvents.Event.KEYGUARD_HIDDEN -> UsageSignal.UNLOCK
                else -> continue
            }
            add(UsageEvent(event.timeStamp, event.packageName.orEmpty(), signal))
        }
    }

    private fun readObject(value: String?) = runCatching { JSONObject(value ?: "{}") }.getOrDefault(JSONObject())

    private fun readDay(value: String): DigitalUsageDay? = runCatching {
        val json = JSONObject(value)
        fun numbers(key: String) = json.getJSONObject(key).let { obj ->
            obj.keys().asSequence().associateWith { obj.getLong(it) }
        }
        DigitalUsageDay(numbers("apps"), json.optInt("unlocks", -1).takeIf { it >= 0 },
            numbers("focusApps"), numbers("focusOpenings").mapValues { it.value.toInt() }, json.getLong("focusMs"),
            json.optLong("beforeSleepMs", -1).takeIf { it >= 0 }, json.optBoolean("complete"))
    }.getOrNull()

    private fun writeDay(day: DigitalUsageDay) = JSONObject()
        .put("apps", JSONObject(day.apps)).put("unlocks", day.unlocks ?: -1)
        .put("focusApps", JSONObject(day.focusApps)).put("focusOpenings", JSONObject(day.focusOpenings))
        .put("focusMs", day.focusMs).put("beforeSleepMs", day.beforeSleepMs ?: -1L)
        .put("complete", day.complete).toString()

    companion object {
        private const val ONE_HOUR = 3_600_000L
        private const val WORK_NAME = "digital-usage-history"
    }
}

@HiltWorker
class DigitalUsageWorker @AssistedInject constructor(
    @Assisted context: Context, @Assisted params: WorkerParameters, private val history: DigitalUsageHistory,
) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result = try {
        history.refresh()
        Result.success()
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (_: RuntimeException) {
        Result.retry()
    }
}

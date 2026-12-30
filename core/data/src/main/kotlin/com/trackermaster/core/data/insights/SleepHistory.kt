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

@Singleton
class SleepHistory @Inject constructor(@ApplicationContext private val context: Context) {
    private val prefs = context.getSharedPreferences("sleep_estimates", Context.MODE_PRIVATE)
    private val healthPrefs = context.getSharedPreferences("health_sleep_sessions", Context.MODE_PRIVATE)
    private val cloudPrefs = context.getSharedPreferences("cloud_sleep_uploads", Context.MODE_PRIVATE)
    private val mutex = Mutex()
    private val records = MutableStateFlow(prefs.all.mapNotNull { (key, value) ->
        val day = runCatching { LocalDate.parse(key) }.getOrNull() ?: return@mapNotNull null
        val parts = (value as? String)?.split(',') ?: return@mapNotNull null
        val off = parts.getOrNull(0)?.toLongOrNull() ?: return@mapNotNull null
        val unlock = parts.getOrNull(1)?.toLongOrNull() ?: return@mapNotNull null
        val interruption = parts.getOrNull(2)?.toLongOrNull() ?: 0L
        val source = runCatching { SleepSource.valueOf(parts.getOrNull(3) ?: "LEGACY") }.getOrDefault(SleepSource.LEGACY)
        if (unlock <= off || interruption !in 0..(unlock - off)) return@mapNotNull null
        day to SleepEstimate(off, unlock, interruption, source)
    }.toMap())
    private var imported = healthPrefs.all.mapNotNull { (key, value) ->
        val parts = (value as? String)?.split(',') ?: return@mapNotNull null
        val day = runCatching { LocalDate.parse(parts[0]) }.getOrNull() ?: return@mapNotNull null
        val start = parts.getOrNull(1)?.toLongOrNull() ?: return@mapNotNull null
        val end = parts.getOrNull(2)?.toLongOrNull() ?: return@mapNotNull null
        val awake = parts.getOrNull(3)?.toLongOrNull() ?: return@mapNotNull null
        if (end <= start || awake !in 0 until (end - start)) return@mapNotNull null
        key to (day to SleepEstimate(start, end, awake, SleepSource.HEALTH_CONNECT))
    }.toMap()
    private fun consolidated() = consolidateSleep(records.value.toList() + imported.values)
    private val sessionRecords = MutableStateFlow(consolidated())
    val sessions = sessionRecords.asStateFlow()
    private fun primary() = sessionRecords.value.mapValues { (_, day) ->
        day.firstOrNull { it.source == SleepSource.MANUAL } ?: day.maxBy { it.durationMillis }
    }
    private val primaryRecords = MutableStateFlow(primary())
    val nights = primaryRecords.asStateFlow()
    private val syncToPc = MutableStateFlow(cloudPrefs.getBoolean("sync_to_pc", false))
    val pcSyncEnabled = syncToPc.asStateFlow()

    suspend fun setPcSyncEnabled(enabled: Boolean) = withContext(Dispatchers.IO) {
        if (cloudPrefs.edit().putBoolean("sync_to_pc", enabled).commit()) syncToPc.value = enabled
    }

    private fun publish() {
        sessionRecords.value = consolidated()
        primaryRecords.value = primary()
    }

    internal suspend fun importHealthSessions(values: Map<String, Pair<LocalDate, SleepEstimate>>) =
        withContext(Dispatchers.IO) {
            mutex.withLock {
                val changes = values.filter { (id, value) -> imported[id] != value }
                if (changes.isEmpty()) return@withLock
                val edit = healthPrefs.edit()
                changes.forEach { (id, value) ->
                    val (day, estimate) = value
                    edit.putString(id, "$day,${estimate.lastScreenOff},${estimate.firstUnlock},${estimate.interruptionsMillis}")
                }
                check(edit.commit()) { "No se pudo guardar el sueño de Health Connect." }
                imported = imported + changes
                publish()
            }
        }
    private val google = MutableStateFlow(prefs.getBoolean("google_enabled", false))
    val googleEnabled = google.asStateFlow()
    private val subscription = MutableStateFlow("")
    val subscriptionStatus = subscription.asStateFlow()
    val available get() = Build.VERSION.SDK_INT >= 28

    @Suppress("DEPRECATION")
    fun hasAccess(): Boolean {
        if (!available) return false
        val ops = context.getSystemService(AppOpsManager::class.java)
        return ops.checkOpNoThrow(AppOpsManager.OPSTR_GET_USAGE_STATS, Process.myUid(), context.packageName) ==
            AppOpsManager.MODE_ALLOWED
    }

    private fun persist(day: LocalDate, candidate: SleepEstimate) {
        val prior = records.value[day]
        if (prior?.source == SleepSource.GOOGLE && candidate.source == SleepSource.GOOGLE &&
            (candidate.firstUnlock <= prior.lastScreenOff || candidate.lastScreenOff >= prior.firstUnlock) &&
            candidate.durationMillis < prior.durationMillis) return
        val estimate = preferredSleep(prior, candidate)
        if (estimate == records.value[day]) return
        if (prefs.edit().putString(day.toString(), "${estimate.lastScreenOff},${estimate.firstUnlock},${estimate.interruptionsMillis},${estimate.source.name}").commit()) {
            records.value = records.value + (day to estimate)
            publish()
        }
    }

    suspend fun refresh() = withContext(Dispatchers.IO) {
        mutex.withLock {
            if (!hasAccess()) {
                prefs.edit().remove("enabledAt").apply()
                return@withLock
            }
            val now = Instant.now()
            val enabledAt = prefs.getLong("enabledAt", 0L).takeIf { it > 0 } ?: now.toEpochMilli().also {
                prefs.edit().putLong("enabledAt", it).apply()
            }
            val zone = ZoneId.systemDefault()
            val today = now.atZone(zone).toLocalDate()
            val manager = context.getSystemService(UsageStatsManager::class.java)
            for (offset in 0L..6L) {
                val wakeDay = today.minusDays(offset)
                if (records.value[wakeDay]?.source in setOf(SleepSource.GOOGLE, SleepSource.MANUAL)) continue
                val midnight = wakeDay.atStartOfDay(zone).toInstant().toEpochMilli()
                val nextMidnight = wakeDay.plusDays(1).atStartOfDay(zone).toInstant().toEpochMilli()
                val start = wakeDay.minusDays(1).atTime(16, 0).atZone(zone).toInstant().toEpochMilli()
                val latestStart = wakeDay.atTime(12, 0).atZone(zone).toInstant().toEpochMilli()
                val from = maxOf(start, enabledAt)
                val end = minOf(nextMidnight, now.toEpochMilli())
                if (from >= end) continue
                val events = manager.queryEvents(from, end) ?: continue
                val signals = sequence {
                    val event = UsageEvents.Event()
                    while (events.getNextEvent(event)) {
                        when (event.eventType) {
                            UsageEvents.Event.SCREEN_NON_INTERACTIVE -> yield(event.timeStamp to ScreenSignal.OFF)
                            UsageEvents.Event.KEYGUARD_HIDDEN, UsageEvents.Event.SCREEN_INTERACTIVE -> yield(event.timeStamp to ScreenSignal.ACTIVE)
                        }
                    }
                }
                estimateSleep(signals, midnight, nextMidnight, latestStart)?.let { persist(wakeDay, it) }
            }
        }
    }

    suspend fun recordGoogle(start: Long, end: Long) = withContext(Dispatchers.IO) {
        mutex.withLock {
            if (!google.value || end <= start || end - start !in (30 * 60_000L)..(16 * 3_600_000L) || end > System.currentTimeMillis()) return@withLock
            val day = Instant.ofEpochMilli(end).atZone(ZoneId.systemDefault()).toLocalDate()
            persist(day, SleepEstimate(start, end, source = SleepSource.GOOGLE))
        }
    }

    suspend fun recordManual(day: LocalDate, start: Long, end: Long): Boolean = withContext(Dispatchers.IO) {
        mutex.withLock {
            if (end <= start || end - start > 16 * 3_600_000L || end > System.currentTimeMillis() ||
                Instant.ofEpochMilli(end).atZone(ZoneId.systemDefault()).toLocalDate() != day) return@withLock false
            val estimate = SleepEstimate(start, end, source = SleepSource.MANUAL)
            persist(day, estimate)
            records.value[day] == estimate
        }
    }

    suspend fun setGoogleEnabled(enabled: Boolean) {
        if (enabled && !GoogleSleepEvents.hasPermission(context)) {
            subscription.value = "Permiso de actividad física pendiente"
            return
        }
        // Disable processing immediately before unregistering; late callbacks are ignored.
        google.value = enabled
        prefs.edit().putBoolean("google_enabled", enabled).apply()
        try {
            kotlinx.coroutines.withTimeout(8000) {
                if (enabled) GoogleSleepEvents.register(context) else GoogleSleepEvents.unregister(context)
            }
            subscription.value = if (enabled) "Detección por sensores activada" else "Detección por sensores desactivada"
        } catch (_: kotlinx.coroutines.TimeoutCancellationException) { subscription.value = "El servicio no respondio; reintentar" }
        catch (cancelled: kotlinx.coroutines.CancellationException) { throw cancelled }
        catch (_: Exception) { subscription.value = "No se pudo actualizar el servicio de sensores; reintentar" }
    }

    suspend fun restoreGoogleSubscription() {
        if (google.value) setGoogleEnabled(true)
    }
}

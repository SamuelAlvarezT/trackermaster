package com.trackermaster.core.data.insights

import android.content.Context
import android.content.pm.PackageManager
import android.health.connect.HealthConnectManager
import android.health.connect.HealthConnectException
import android.health.connect.ReadRecordsRequestUsingFilters
import android.health.connect.ReadRecordsResponse
import android.health.connect.TimeInstantRangeFilter
import android.health.connect.datatypes.SleepSessionRecord
import android.health.connect.datatypes.SleepSessionRecord.StageType
import android.os.Build
import android.os.OutcomeReceiver
import androidx.annotation.RequiresApi
import dagger.hilt.android.qualifiers.ApplicationContext
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeout

@Singleton
class HealthSleepImporter @Inject constructor(
    @ApplicationContext private val context: Context,
    private val history: SleepHistory,
) {
    suspend fun refresh(): Int? {
        if (Build.VERSION.SDK_INT < 34 ||
            context.checkSelfPermission(READ_SLEEP) != PackageManager.PERMISSION_GRANTED) return null
        val manager = context.getSystemService(HealthConnectManager::class.java) ?: return null
        val sessions = withTimeout(15_000L) { manager.readSleep(Instant.now()) }
        history.importHealthSessions(sessions)
        return sessions.size
    }

    @RequiresApi(34)
    private suspend fun HealthConnectManager.readSleep(now: Instant): Map<String, Pair<LocalDate, SleepEstimate>> {
        val zone = ZoneId.systemDefault()
        val from = now.atZone(zone).toLocalDate().minusDays(29).atStartOfDay(zone).toInstant()
        val range = TimeInstantRangeFilter.Builder().setStartTime(from).setEndTime(now).build()
        val result = mutableMapOf<String, Pair<LocalDate, SleepEstimate>>()
        var token = -1L
        do {
            val request = ReadRecordsRequestUsingFilters.Builder(SleepSessionRecord::class.java)
                .setTimeRangeFilter(range).setPageSize(100)
                .apply { if (token >= 0L) setPageToken(token) }.build()
            val page = suspendCancellableCoroutine { continuation ->
                readRecords(request, { it.run() },
                    object : OutcomeReceiver<ReadRecordsResponse<SleepSessionRecord>, HealthConnectException> {
                        override fun onResult(value: ReadRecordsResponse<SleepSessionRecord>) =
                            continuation.resume(value)
                        override fun onError(error: HealthConnectException) =
                            continuation.resumeWithException(error)
                    })
            }
            for (record in page.records) {
                val start = record.startTime.toEpochMilli()
                val end = record.endTime.toEpochMilli()
                if (end <= start || record.endTime > now) continue
                val awake = record.stages.filter { it.type in awakeStages }.sumOf { stage ->
                    (minOf(end, stage.endTime.toEpochMilli()) - maxOf(start, stage.startTime.toEpochMilli()))
                        .coerceAtLeast(0L)
                }
                if (awake >= end - start) continue
                val day = record.endTime.atZone(record.endZoneOffset ?: zone).toLocalDate()
                result[record.metadata.id] = day to SleepEstimate(start, end, awake, SleepSource.HEALTH_CONNECT)
            }
            token = page.nextPageToken
        } while (token >= 0L)
        return result
    }

    companion object {
        const val READ_SLEEP = "android.permission.health.READ_SLEEP"
        private val awakeStages = setOf(
            StageType.STAGE_TYPE_AWAKE,
            StageType.STAGE_TYPE_AWAKE_IN_BED,
            StageType.STAGE_TYPE_AWAKE_OUT_OF_BED,
        )
    }
}

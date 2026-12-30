package com.trackermaster.core.data.insights

import android.Manifest
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.content.ContextCompat
import com.google.android.gms.location.ActivityRecognition
import com.google.android.gms.location.SleepSegmentEvent
import com.google.android.gms.location.SleepSegmentRequest
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.*
import kotlinx.coroutines.tasks.await
import javax.inject.Inject

internal object GoogleSleepEvents {
    private const val ACTION = "com.trackermaster.sleep.SEGMENTS"
    fun hasPermission(context: Context): Boolean = Build.VERSION.SDK_INT < 29 ||
        ContextCompat.checkSelfPermission(context, Manifest.permission.ACTIVITY_RECOGNITION) == PackageManager.PERMISSION_GRANTED
    private fun callback(context: Context) = PendingIntent.getBroadcast(context, 7301,
        Intent(context, GoogleSleepReceiver::class.java).setAction(ACTION),
        PendingIntent.FLAG_UPDATE_CURRENT or (if (Build.VERSION.SDK_INT >= 31) PendingIntent.FLAG_MUTABLE else 0))
    suspend fun register(context: Context) {
        ActivityRecognition.getClient(context).requestSleepSegmentUpdates(callback(context),
            SleepSegmentRequest(SleepSegmentRequest.SEGMENT_EVENTS_ONLY)).await()
    }
    suspend fun unregister(context: Context) {
        ActivityRecognition.getClient(context).removeSleepSegmentUpdates(callback(context)).await()
    }
    fun isCallback(intent: Intent) = intent.action == ACTION
}

@AndroidEntryPoint
class GoogleSleepReceiver : BroadcastReceiver() {
    @Inject lateinit var history: SleepHistory
    override fun onReceive(context: Context, intent: Intent) {
        if (!GoogleSleepEvents.isCallback(intent) && intent.action !in
            setOf(Intent.ACTION_BOOT_COMPLETED, Intent.ACTION_MY_PACKAGE_REPLACED)) return
        val pending = goAsync()
        CoroutineScope(SupervisorJob() + Dispatchers.IO).launch {
            try {
                withTimeout(8000) {
                    if (GoogleSleepEvents.isCallback(intent)) {
                        if (SleepSegmentEvent.hasEvents(intent)) {
                            SleepSegmentEvent.extractEvents(intent).filter { it.status == SleepSegmentEvent.STATUS_SUCCESSFUL }
                                .sortedBy { it.endTimeMillis }.forEach { history.recordGoogle(it.startTimeMillis, it.endTimeMillis) }
                        }
                    } else history.restoreGoogleSubscription()
                }
            } catch (failure: Exception) {
                android.util.Log.w("GoogleSleepReceiver", "No se pudo procesar el evento de sensores", failure)
            } finally { pending.finish() }
        }
    }
}

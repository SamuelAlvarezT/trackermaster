package com.trackermaster.app.digitalcontext

import android.Manifest
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.material3.Button
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.core.content.ContextCompat
import com.google.android.gms.location.ActivityRecognition
import com.google.android.gms.location.ActivityTransition
import com.google.android.gms.location.ActivityTransitionRequest
import com.google.android.gms.location.ActivityTransitionResult
import com.google.android.gms.location.DetectedActivity
import com.google.android.gms.location.SleepSegmentEvent
import com.google.android.gms.location.SleepSegmentRequest
import java.text.DateFormat
import java.util.Date

private const val sleepAction = "trackmaster.context.SLEEP"
private const val activityAction = "trackmaster.context.ACTIVITY"
private val activities = mapOf(
    DetectedActivity.STILL to "En reposo", DetectedActivity.WALKING to "Caminando",
    DetectedActivity.RUNNING to "Corriendo", DetectedActivity.ON_BICYCLE to "En bicicleta",
    DetectedActivity.IN_VEHICLE to "En vehículo",
)

private fun Context.signalPreferences() = getSharedPreferences("digital_signals", Context.MODE_PRIVATE)

private fun Context.signalIntent(action: String): PendingIntent = PendingIntent.getBroadcast(
    this, 0, Intent(this, DigitalSignalReceiver::class.java).setAction(action),
    PendingIntent.FLAG_UPDATE_CURRENT or if (Build.VERSION.SDK_INT >= 31) PendingIntent.FLAG_MUTABLE else 0,
)

class DigitalSignalReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val prefs = context.signalPreferences()
        when (intent.action) {
            sleepAction -> if (prefs.getBoolean(sleepAction, false) && SleepSegmentEvent.hasEvents(intent)) {
                val latest = SleepSegmentEvent.extractEvents(intent)
                    .filter { it.status == SleepSegmentEvent.STATUS_SUCCESSFUL }.maxByOrNull { it.endTimeMillis }
                if (latest != null && latest.endTimeMillis > prefs.getLong("sleep_end", 0)) {
                    prefs.edit().putLong("sleep_start", latest.startTimeMillis).putLong("sleep_end", latest.endTimeMillis).apply()
                }
            }
            activityAction -> if (prefs.getBoolean(activityAction, false) && ActivityTransitionResult.hasResult(intent)) {
                val latest = ActivityTransitionResult.extractResult(intent)?.transitionEvents?.lastOrNull()
                if (latest != null) prefs.edit().putInt("activity", latest.activityType)
                    .putLong("activity_at", System.currentTimeMillis()).apply()
            }
        }
    }
}

@Composable
internal fun DigitalSignalsCard() {
    val context = LocalContext.current
    val app = context.applicationContext
    val prefs = remember(app) { app.signalPreferences() }
    var revision by remember { mutableIntStateOf(0) }
    var pending by remember { mutableStateOf<String?>(null) }
    var notice by remember { mutableStateOf("") }
    val extraPermission = Build.VERSION.SDK_INT >= 29
    val permitted = !extraPermission || ContextCompat.checkSelfPermission(context, Manifest.permission.ACTIVITY_RECOGNITION) == PackageManager.PERMISSION_GRANTED
    val flags = remember(revision) { prefs.all }
    val sleepEnabled = flags[sleepAction] == true
    val activityEnabled = flags[activityAction] == true

    fun change(action: String, enable: Boolean) {
        pending = action
        notice = ""
        val client = ActivityRecognition.getClient(app)
        val target = app.signalIntent(action)
        val task = when {
            action == sleepAction && enable -> client.requestSleepSegmentUpdates(target, SleepSegmentRequest.getDefaultSleepSegmentRequest())
            action == sleepAction -> client.removeSleepSegmentUpdates(target)
            enable -> client.requestActivityTransitionUpdates(ActivityTransitionRequest(activities.keys.map {
                ActivityTransition.Builder().setActivityType(it).setActivityTransition(ActivityTransition.ACTIVITY_TRANSITION_ENTER).build()
            }), target)
            else -> client.removeActivityTransitionUpdates(target)
        }
        task.addOnSuccessListener {
            prefs.edit().putBoolean(action, enable).apply()
            pending = null
        }.addOnFailureListener {
            notice = "Google Play Services no pudo cambiar el seguimiento."
            pending = null
        }
    }

    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        val action = pending
        pending = null
        if (granted && action != null) change(action, true)
        else notice = "Se necesita el permiso de actividad física."
    }
    fun toggle(action: String, enabled: Boolean) {
        if (!enabled && !permitted) {
            pending = action
            permission.launch(Manifest.permission.ACTIVITY_RECOGNITION)
        } else if (enabled && !permitted) {
            prefs.edit().putBoolean(action, false).apply()
        } else change(action, !enabled)
    }
    DisposableEffect(prefs) {
        val listener = android.content.SharedPreferences.OnSharedPreferenceChangeListener { _, _ -> revision++ }
        prefs.registerOnSharedPreferenceChangeListener(listener)
        onDispose { prefs.unregisterOnSharedPreferenceChangeListener(listener) }
    }
    ContextCard("Sueño y movimiento") {
        Button(onClick = { toggle(sleepAction, sleepEnabled) }, enabled = pending == null) {
            Text(if (sleepEnabled) "Pausar detección de sueño" else "Activar Google Sleep API")
        }
        val start = flags["sleep_start"] as? Long
        val end = flags["sleep_end"] as? Long
        if (start != null && end != null) {
            Text("Último sueño detectado · ${(end - start) / 60_000} min · ${DateFormat.getDateTimeInstance().format(Date(end))}")
        } else if (sleepEnabled) Text("Esperando el primer período de sueño de Google Play Services.")
        Button(onClick = { toggle(activityAction, activityEnabled) }, enabled = pending == null) {
            Text(if (activityEnabled) "Pausar detección de movimiento" else "Activar detección de movimiento")
        }
        val activity = activities[flags["activity"] as? Int]
        val at = flags["activity_at"] as? Long
        if (activity != null && at != null) Text("$activity · ${DateFormat.getDateTimeInstance().format(Date(at))}")
        if (notice.isNotEmpty()) Text(notice)
    }
}

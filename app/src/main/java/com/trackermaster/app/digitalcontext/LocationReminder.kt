package com.trackermaster.app.digitalcontext

import android.Manifest
import android.annotation.SuppressLint
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.Button
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.trackermaster.app.MainActivity
import com.google.android.gms.location.Geofence
import com.google.android.gms.location.GeofencingEvent
import com.google.android.gms.location.GeofencingRequest
import com.google.android.gms.location.LocationServices
import com.google.android.gms.location.Priority

private const val reminderId = "trackmaster-context-location"
private const val notificationId = 4512
private const val locationAction = "trackmaster.context.LOCATION"

private fun Context.locationPreferences() = getSharedPreferences("digital_location_reminder", Context.MODE_PRIVATE)
private fun Context.locationPermission(permission: String) =
    ContextCompat.checkSelfPermission(this, permission) == PackageManager.PERMISSION_GRANTED
private fun Context.canMonitorLocation() = locationPermission(Manifest.permission.ACCESS_FINE_LOCATION) &&
    (Build.VERSION.SDK_INT < 29 || locationPermission(Manifest.permission.ACCESS_BACKGROUND_LOCATION))
private fun Context.locationTarget() = PendingIntent.getBroadcast(this, notificationId,
    Intent(this, LocationReminderReceiver::class.java).setAction(locationAction),
    PendingIntent.FLAG_UPDATE_CURRENT or if (Build.VERSION.SDK_INT >= 31) PendingIntent.FLAG_MUTABLE else 0)

@SuppressLint("MissingPermission")
private fun Context.monitorLocation(latitude: Double, longitude: Double) =
    LocationServices.getGeofencingClient(this).addGeofences(
        GeofencingRequest.Builder().setInitialTrigger(0).addGeofence(
            Geofence.Builder().setRequestId(reminderId).setCircularRegion(latitude, longitude, 150f)
                .setExpirationDuration(Geofence.NEVER_EXPIRE).setTransitionTypes(Geofence.GEOFENCE_TRANSITION_ENTER).build(),
        ).build(),
        locationTarget(),
    )

class LocationReminderReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val prefs = context.locationPreferences()
        val label = prefs.getString("label", null) ?: return
        when (intent.action) {
            Intent.ACTION_BOOT_COMPLETED -> {
                val lat = prefs.getString("latitude", null)?.toDoubleOrNull() ?: return
                val lon = prefs.getString("longitude", null)?.toDoubleOrNull() ?: return
                if (!context.canMonitorLocation()) return
                val pending = goAsync()
                context.monitorLocation(lat, lon).addOnCompleteListener { pending.finish() }
            }
            locationAction -> {
                val event = GeofencingEvent.fromIntent(intent) ?: return
                if (event.hasError() || event.geofenceTransition != Geofence.GEOFENCE_TRANSITION_ENTER ||
                    event.triggeringGeofences?.none { it.requestId == reminderId } != false) return
                val notifications = context.getSystemService(NotificationManager::class.java)
                notifications.createNotificationChannel(NotificationChannel(reminderId, "Recordatorios de lugar", NotificationManager.IMPORTANCE_DEFAULT))
                val open = PendingIntent.getActivity(context, notificationId, Intent(context, MainActivity::class.java),
                    PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
                notifications.notify(notificationId, NotificationCompat.Builder(context, reminderId)
                    .setSmallIcon(android.R.drawable.ic_dialog_map).setContentTitle("Recordatorio de TrackMaster")
                    .setContentText(label).setContentIntent(open).setAutoCancel(true).build())
            }
        }
    }
}

@SuppressLint("MissingPermission")
@Composable
internal fun LocationReminderCard() {
    val context = LocalContext.current
    val app = context.applicationContext
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val prefs = remember(app) { app.locationPreferences() }
    var saved by remember { mutableStateOf(prefs.getString("label", null)) }
    var label by remember { mutableStateOf("") }
    var latitude by remember { mutableStateOf("") }
    var longitude by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf("") }
    var permissionVersion by remember { mutableIntStateOf(0) }
    val precise = remember(permissionVersion) { app.locationPermission(Manifest.permission.ACCESS_FINE_LOCATION) }
    val background = remember(permissionVersion) { app.canMonitorLocation() }
    val notifications = remember(permissionVersion) {
        Build.VERSION.SDK_INT < 33 || app.locationPermission(Manifest.permission.POST_NOTIFICATIONS)
    }
    val location = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { permissionVersion++ }
    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { permissionVersion++ }
    DisposableEffect(lifecycle) {
        val observer = LifecycleEventObserver { _, event -> if (event == Lifecycle.Event.ON_RESUME) permissionVersion++ }
        lifecycle.addObserver(observer)
        onDispose { lifecycle.removeObserver(observer) }
    }
    ContextCard("Recordatorio al llegar a un lugar") {
        if (saved != null) {
            Text(saved.orEmpty())
            if (!background || !notifications) Text("Revisa los permisos de ubicación y notificaciones para recibir el recordatorio.")
            TextButton(enabled = !busy, onClick = {
                busy = true
                LocationServices.getGeofencingClient(app).removeGeofences(app.locationTarget()).addOnCompleteListener { result ->
                    if (result.isSuccessful) {
                        prefs.edit().clear().apply()
                        saved = null
                    } else error = "No se pudo desactivar el recordatorio."
                    busy = false
                }
            }) { Text("Desactivar recordatorio") }
        }
        if (saved == null || !background || !notifications) {
            when {
                !precise -> Button(onClick = { location.launch(arrayOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION)) }) {
                    Text("Permitir ubicación precisa")
                }
                !background -> {
                    Text("Para recibir el aviso con la app cerrada, activa la ubicación todo el tiempo en los permisos de TrackMaster.")
                    Button(onClick = {
                        if (Build.VERSION.SDK_INT == 29) permission.launch(Manifest.permission.ACCESS_BACKGROUND_LOCATION)
                        else context.startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", context.packageName, null)))
                    }) { Text("Configurar ubicación en segundo plano") }
                }
                !notifications -> Button(onClick = { permission.launch(Manifest.permission.POST_NOTIFICATIONS) }) { Text("Permitir notificaciones") }
            }
        }
        if (saved == null && background && notifications) {
            OutlinedTextField(label, { label = it.take(120) }, label = { Text("Qué quieres recordar") }, modifier = Modifier.fillMaxWidth())
            OutlinedTextField(latitude, { latitude = it }, label = { Text("Latitud") }, singleLine = true, modifier = Modifier.fillMaxWidth())
            OutlinedTextField(longitude, { longitude = it }, label = { Text("Longitud") }, singleLine = true, modifier = Modifier.fillMaxWidth())
            TextButton(enabled = !busy, onClick = {
                busy = true
                error = ""
                LocationServices.getFusedLocationProviderClient(app).getCurrentLocation(Priority.PRIORITY_HIGH_ACCURACY, null)
                    .addOnCompleteListener { result ->
                        val fix = if (result.isSuccessful) result.result else null
                        if (fix == null) error = "No se pudo obtener tu ubicación actual."
                        else { latitude = fix.latitude.toString(); longitude = fix.longitude.toString() }
                        busy = false
                    }
            }) { Text("Usar ubicación actual") }
            val lat = latitude.replace(',', '.').toDoubleOrNull()
            val lon = longitude.replace(',', '.').toDoubleOrNull()
            Button(enabled = !busy && label.isNotBlank() && lat != null && lon != null && lat in -90.0..90.0 && lon in -180.0..180.0, onClick = {
                val targetLat = lat ?: return@Button
                val targetLon = lon ?: return@Button
                val reminder = label.trim()
                busy = true
                error = ""
                app.monitorLocation(targetLat, targetLon).addOnCompleteListener {
                    if (it.isSuccessful) {
                        prefs.edit().putString("label", reminder).putString("latitude", targetLat.toString())
                            .putString("longitude", targetLon.toString()).apply()
                        saved = reminder
                    } else error = "Google Play Services no pudo registrar el lugar."
                    busy = false
                }
            }) { Text("Avisar al entrar en un radio de 150 m") }
        }
        if (error.isNotEmpty()) Text(error)
    }
}

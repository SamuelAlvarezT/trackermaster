package com.trackermaster.app.digitalcontext

import android.Manifest
import android.app.AppOpsManager
import android.app.usage.UsageStatsManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.os.Process
import android.provider.Settings
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.text.DateFormat
import java.time.LocalDate
import java.time.ZoneId
import java.util.Date

private data class AppTime(val label: String, val minutes: Long)

private fun Context.allowed(permission: String) =
    ContextCompat.checkSelfPermission(this, permission) == PackageManager.PERMISSION_GRANTED

@Suppress("DEPRECATION")
private fun Context.canReadUsage(): Boolean =
    getSystemService(AppOpsManager::class.java)
        .checkOpNoThrow(AppOpsManager.OPSTR_GET_USAGE_STATS, Process.myUid(), packageName) == AppOpsManager.MODE_ALLOWED

@Suppress("DEPRECATION")
private fun Context.appTimes(): List<AppTime> {
    val now = System.currentTimeMillis()
    val start = LocalDate.now().atStartOfDay(ZoneId.systemDefault()).toInstant().toEpochMilli()
    return getSystemService(UsageStatsManager::class.java).queryAndAggregateUsageStats(start, now)
        .values.asSequence().filter { it.totalTimeInForeground >= 60_000 }
        .sortedByDescending { it.totalTimeInForeground }.take(8).map {
            val label = try {
                packageManager.getApplicationLabel(packageManager.getApplicationInfo(it.packageName, 0)).toString()
            } catch (_: PackageManager.NameNotFoundException) { it.packageName }
            AppTime(label, it.totalTimeInForeground / 60_000)
        }.toList()
}

private fun Context.calendarEvents(): List<ContextCalendarEvent> {
    val now = System.currentTimeMillis()
    val end = LocalDate.now().plusDays(7).atStartOfDay(ZoneId.systemDefault()).toInstant().toEpochMilli()
    return readContextCalendar(now, end, limit = 12)
}

@Composable
fun DigitalContextScreen(onBack: () -> Unit, onSleep: () -> Unit, onOpenResult: (String, Long) -> Unit) {
    val context = LocalContext.current
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    var generation by remember { mutableIntStateOf(0) }
    var usageAllowed by remember { mutableStateOf(context.canReadUsage()) }
    var calendarAllowed by remember { mutableStateOf(context.allowed(Manifest.permission.READ_CALENDAR)) }
    var appTimes by remember { mutableStateOf<List<AppTime>?>(null) }
    var events by remember { mutableStateOf<List<ContextCalendarEvent>?>(null) }
    var usageError by remember { mutableStateOf(false) }
    var calendarError by remember { mutableStateOf(false) }
    val calendarPermission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { generation++ }

    DisposableEffect(lifecycle) {
        val observer = LifecycleEventObserver { _, event -> if (event == Lifecycle.Event.ON_RESUME) generation++ }
        lifecycle.addObserver(observer)
        onDispose { lifecycle.removeObserver(observer) }
    }
    LaunchedEffect(generation) {
        usageAllowed = context.canReadUsage()
        calendarAllowed = context.allowed(Manifest.permission.READ_CALENDAR)
        appTimes = null
        events = null
        usageError = false
        calendarError = false
        if (usageAllowed) {
            val result = withContext(Dispatchers.IO) { runCatching { context.appTimes() } }
            appTimes = result.getOrNull()
            usageError = result.isFailure
        }
        if (calendarAllowed) {
            val result = withContext(Dispatchers.IO) { runCatching { context.calendarEvents() } }
            events = result.getOrNull()
            calendarError = result.isFailure
        }
    }

    LazyColumn(
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        item {
            TextButton(onClick = onBack) { Text("Volver") }
            Text("Centro de Contexto Digital", style = MaterialTheme.typography.headlineSmall)
        }
        item { ContextAdviceCard(!events.isNullOrEmpty(), appTimes.orEmpty().any { it.minutes >= 60 }) }
        item {
            ContextCard("Uso de aplicaciones") {
                UsageHistoryContent(generation, usageAllowed) {
                when {
                    !usageAllowed -> {
                        Text("Android requiere acceso a las estadísticas de uso para mostrar los tiempos por aplicación.")
                        Button(onClick = { context.startActivity(Intent(Settings.ACTION_USAGE_ACCESS_SETTINGS)) }) { Text("Configurar acceso") }
                    }
                    usageError -> Text("No se pudieron consultar las estadísticas de Android.")
                    appTimes == null -> Text("Consultando el uso…")
                    appTimes.isNullOrEmpty() -> Text("Todavía no hay datos de uso para mostrar.")
                    else -> {
                        Text("Tiempo aproximado en primer plano, según Android")
                        appTimes.orEmpty().forEach { Text("${it.label} · ${it.minutes} min") }
                    }
                }
                }
            }
        }
        item {
            ContextCard("Agenda de Android") {
                when {
                    !calendarAllowed -> Button(onClick = { calendarPermission.launch(Manifest.permission.READ_CALENDAR) }) { Text("Permitir lectura de la agenda") }
                    calendarError -> Text("No se pudo consultar la agenda.")
                    events == null -> Text("Consultando próximos eventos…")
                    events.isNullOrEmpty() -> Text("Sin eventos en los próximos siete días.")
                    else -> events.orEmpty().forEach { event ->
                        val format = if (event.allDay) DateFormat.getDateInstance().apply {
                            timeZone = java.util.TimeZone.getTimeZone("UTC")
                        } else DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT)
                        Text("${format.format(Date(event.start))} · ${event.title}")
                    }
                }
            }
        }
        item { ContextCard("Sueño") { TextButton(onClick = onSleep) { Text("Ver las estimaciones de sueño de TrackMaster") } } }
        item { HealthContextCard(generation) }
        item { ContextSearchCard(onOpenResult) }
        item { DigitalSignalsCard() }
        item { LocationReminderCard() }
        item { DocumentScanCard() }
        item { DigitalInkCard() }
        item { LocalSpeechCard() }
    }
}

@Composable
internal fun ContextCard(title: String, content: @Composable () -> Unit) {
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(title, style = MaterialTheme.typography.titleMedium)
            content()
        }
    }
}

@Composable
private fun LocalSpeechCard() {
    val context = LocalContext.current
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val available = remember(context) {
        Build.VERSION.SDK_INT >= 31 && SpeechRecognizer.isOnDeviceRecognitionAvailable(context)
    }
    var recognizer by remember { mutableStateOf<SpeechRecognizer?>(null) }
    var listening by remember { mutableStateOf(false) }
    var text by remember { mutableStateOf("") }
    var notice by remember { mutableStateOf("") }
    fun release() {
        val active = recognizer
        recognizer = null
        listening = false
        active?.cancel()
        active?.destroy()
    }
    fun listen() {
        if (Build.VERSION.SDK_INT < 31 || !available || recognizer != null ||
            !lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) return
        notice = ""
        text = ""
        try {
            val active = SpeechRecognizer.createOnDeviceSpeechRecognizer(context)
            recognizer = active
            active.setRecognitionListener(object : RecognitionListener {
                override fun onReadyForSpeech(params: Bundle?) = Unit
                override fun onBeginningOfSpeech() = Unit
                override fun onRmsChanged(rmsdB: Float) = Unit
                override fun onBufferReceived(buffer: ByteArray?) = Unit
                override fun onEndOfSpeech() = Unit
                override fun onPartialResults(partialResults: Bundle?) = Unit
                override fun onEvent(eventType: Int, params: Bundle?) = Unit
                override fun onError(error: Int) {
                    if (recognizer !== active) return
                    notice = if (error == SpeechRecognizer.ERROR_LANGUAGE_UNAVAILABLE) "Instala el idioma para reconocimiento sin conexión."
                    else "No se pudo completar el dictado local."
                    release()
                }
                override fun onResults(results: Bundle?) {
                    if (recognizer !== active) return
                    text = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull().orEmpty()
                    if (text.isEmpty()) notice = "No se reconoció ninguna frase."
                    release()
                }
            })
            listening = true
            active.startListening(Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
                .putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM))
        } catch (_: RuntimeException) {
            notice = "No se pudo iniciar el dictado local."
            release()
        }
    }
    val microphone = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { allowed ->
        if (allowed) listen() else notice = "Activa el permiso de micrófono para dictar."
    }
    DisposableEffect(lifecycle) {
        val observer = LifecycleEventObserver { _, event -> if (event == Lifecycle.Event.ON_STOP) release() }
        lifecycle.addObserver(observer)
        onDispose { lifecycle.removeObserver(observer); release() }
    }
    ContextCard("Dictado local") {
        when {
            !available -> Text("Android no ofrece reconocimiento de voz sin conexión en este dispositivo.")
            listening -> Button(onClick = { release() }) { Text("Cancelar dictado") }
            else -> Button(onClick = {
                if (context.allowed(Manifest.permission.RECORD_AUDIO)) listen() else microphone.launch(Manifest.permission.RECORD_AUDIO)
            }) { Text("Dictar") }
        }
        if (notice.isNotEmpty()) Text(notice)
        if (text.isNotEmpty()) SelectionContainer { Text(text) }
    }
}

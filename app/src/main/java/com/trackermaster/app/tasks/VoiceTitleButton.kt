package com.trackermaster.app.tasks

import android.Manifest
import android.content.pm.PackageManager
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.os.SystemClock
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.platform.LocalContext
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.trackermaster.core.data.insights.TaskTranscribeClient
import com.trackermaster.core.data.insights.TaskTranscribeContract
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

// The microphone is used only while the dialog is in the foreground.
// No service, file, persistent audio cache or automatic upload.
@android.annotation.SuppressLint("MissingPermission")
private suspend fun recordVoice(stop: AtomicBoolean): ByteArray = withContext(Dispatchers.IO) {
    val rate = TaskTranscribeContract.SAMPLE_RATE
    val minimum = AudioRecord.getMinBufferSize(rate, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
    check(minimum > 0)
    val recorder = AudioRecord(MediaRecorder.AudioSource.MIC, rate, AudioFormat.CHANNEL_IN_MONO,
        AudioFormat.ENCODING_PCM_16BIT, maxOf(minimum * 2, 4096))
    val output = ByteArray(TaskTranscribeContract.MAX_BYTES)
    val samples = ShortArray(1024)
    var written = 0
    try {
        check(recorder.state == AudioRecord.STATE_INITIALIZED)
        recorder.startRecording()
        check(recorder.recordingState == AudioRecord.RECORDSTATE_RECORDING)
        val end = SystemClock.elapsedRealtime() + TaskTranscribeContract.MAX_SECONDS * 1000L
        while (!stop.get() && written < output.size && SystemClock.elapsedRealtime() < end) {
            currentCoroutineContext().ensureActive()
            val count = recorder.read(samples, 0, minOf(samples.size, (output.size-written)/2), AudioRecord.READ_NON_BLOCKING)
            check(count >= 0)
            if (count == 0) { delay(20); continue }
            for (i in 0 until count) {
                val v = samples[i].toInt()
                output[written++] = v.toByte()
                output[written++] = (v shr 8).toByte()
            }
        }
        check(written >= 3200)
        output.copyOf(written)
    } finally {
        runCatching { recorder.stop() }
        recorder.release()
        output.fill(0)
        samples.fill(0)
    }
}

@Composable
internal fun VoiceTitleButton(client: TaskTranscribeClient, enabled: Boolean = true, onText: (String) -> Unit) {
    val configured by client.configured.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    var stage by remember { mutableStateOf("closed") }
    var test by remember { mutableStateOf(true) }
    var clip by remember { mutableStateOf<ByteArray?>(null) }
    var message by remember { mutableStateOf("") }
    var stop by remember { mutableStateOf(AtomicBoolean(false)) }
    val deliver by rememberUpdatedState(onText)
    fun close() {
        stop.set(true)
        clip?.fill(0)
        clip = null
        stage = "closed"
    }
    fun begin() { stop = AtomicBoolean(false); stage = "recording" }
    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { allowed ->
        if(stage=="permission") {
            if (allowed && lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) begin()
            else { message = "Se necesita permiso del micrófono para dictar."; stage = "result" }
        }
    }
    DisposableEffect(lifecycle) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_STOP ||
                (event == Lifecycle.Event.ON_PAUSE && stage != "permission")) close()
        }
        lifecycle.addObserver(observer)
        onDispose { lifecycle.removeObserver(observer); stop.set(true); clip?.fill(0) }
    }
    LaunchedEffect(stage) {
        if (stage == "recording") {
            try {
                clip = recordVoice(stop)
                stage = "review"
            } catch (e: CancellationException) { throw e }
            catch (_: Exception) { message = "No se pudo grabar. No se envió audio."; stage = "result" }
        } else if (stage == "sending") {
            val bytes = clip
            try {
                val text = bytes?.let { client.transcribe(it, test, confirmed = true) }
                if (text == null) message = "Transcripción no confirmada. Revisa el cupo y la conexión antes de repetir."
                else if (test) message = "Gemini Transcribe 1 validado. Pulsa Voz de nuevo para dictar un título."
                else {
                    deliver(text)
                    message = "Texto añadido al campo. Revísalo y pulsa Añadir para guardarlo."
                }
                stage = "result"
            } catch (e: CancellationException) { throw e }
            catch (_: Exception) { message = "No se pudo transcribir. No se guardó ninguna tarea."; stage = "result" }
            finally { bytes?.fill(0); clip = null }
        }
    }
    TextButton(enabled = configured && enabled && stage == "closed", onClick = {
        if(!client.ready()) { message = "Cupo de voz no disponible. " + client.summary(); stage = "result" }
        else { test = !client.validated(); stage = "consent" }
    }) { Text("Voz") }

    if (stage != "closed" && stage != "permission") {
        AlertDialog(
            onDismissRequest = { close() },
            title = { Text(if(test) "Validar Gemini Transcribe 1" else "Dictar título") },
            text = { Text(when(stage) {
                "consent" -> if(test) "Di únicamente: «Revisar el cuaderno azul». Es una frase ficticia, pero tu voz se enviará a Google si después lo autorizas. Confirma Free Tier y evita voces de otras personas."
                    else "Graba solo el título de la tarea o subtarea, sin notas, diario ni finanzas. Se conserva en memoria hasta que aceptes enviarlo a Google. " + client.summary()
                "recording" -> "Grabando… Habla ahora. Máximo 15 segundos."
                "review" -> "¿Enviar esta grabación a Google Gemini Transcribe 1? No se enviará ningún otro dato de TrackMaster. Confirma que Free Tier tiene cuota disponible. El audio se descartará al terminar."
                "sending" -> "Transcribiendo… No se crearán tareas automáticamente."
                else -> message
            }) },
            confirmButton = {
                when(stage) {
                    "consent" -> TextButton(onClick = {
                        if (ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) begin()
                        else { stage = "permission"; permission.launch(Manifest.permission.RECORD_AUDIO) }
                    }) { Text("Grabar") }
                    "recording" -> TextButton(onClick = { stop.set(true) }) { Text("Detener") }
                    "review" -> TextButton(onClick = { stage = "sending" }) { Text("Enviar audio") }
                    "result" -> TextButton(onClick = { close() }) { Text("Aceptar") }
                    else -> Unit
                }
            },
            dismissButton = { if(stage!="result") TextButton(onClick = { close() }) { Text("Cancelar") } }
        )
    }
}

package com.trackermaster.app.digitalcontext

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.google.mlkit.common.model.DownloadConditions
import com.google.mlkit.common.model.RemoteModelManager
import com.google.mlkit.vision.digitalink.recognition.DigitalInkRecognition
import com.google.mlkit.vision.digitalink.recognition.DigitalInkRecognitionModel
import com.google.mlkit.vision.digitalink.recognition.DigitalInkRecognitionModelIdentifier
import com.google.mlkit.vision.digitalink.recognition.DigitalInkRecognizerOptions
import com.google.mlkit.vision.digitalink.recognition.Ink
import com.google.mlkit.vision.documentscanner.GmsDocumentScannerOptions
import com.google.mlkit.vision.documentscanner.GmsDocumentScanning
import com.google.mlkit.vision.documentscanner.GmsDocumentScanningResult
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private fun Context.activity(): Activity? {
    var current = this
    while (current is ContextWrapper) {
        if (current is Activity) return current
        current = current.baseContext
    }
    return null
}

@Composable
internal fun DocumentScanCard() {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var pendingPdf by rememberSaveable { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }
    var status by remember { mutableStateOf("") }
    val scan = rememberLauncherForActivityResult(ActivityResultContracts.StartIntentSenderForResult()) { result ->
        busy = false
        if (result.resultCode == Activity.RESULT_OK) {
            val pdf = GmsDocumentScanningResult.fromActivityResultIntent(result.data)?.pdf
            pendingPdf = pdf?.uri?.toString()
            status = if (pdf != null) "Documento escaneado · ${pdf.pageCount} páginas" else "El escáner no devolvió un PDF."
        }
    }
    val save = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/pdf")) { target ->
        val source = pendingPdf
        if (source != null && target != null) scope.launch {
            busy = true
            val saved = withContext(Dispatchers.IO) {
                runCatching {
                    checkNotNull(context.contentResolver.openInputStream(Uri.parse(source))).use { input ->
                        checkNotNull(context.contentResolver.openOutputStream(target, "wt")).use { output -> input.copyTo(output) }
                    }
                }.isSuccess
            }
            status = if (saved) "PDF guardado." else "No se pudo guardar el PDF."
            busy = false
        }
    }
    ContextCard("Escáner de documentos") {
        Button(enabled = !busy, onClick = {
            val activity = context.activity() ?: return@Button
            busy = true
            status = "Abriendo el escáner…"
            val options = GmsDocumentScannerOptions.Builder().setGalleryImportAllowed(true)
                .setResultFormats(GmsDocumentScannerOptions.RESULT_FORMAT_PDF)
                .setScannerMode(GmsDocumentScannerOptions.SCANNER_MODE_FULL).build()
            GmsDocumentScanning.getClient(options).getStartScanIntent(activity)
                .addOnSuccessListener(activity) { sender ->
                    status = ""
                    scan.launch(IntentSenderRequest.Builder(sender).build())
                }
                .addOnFailureListener(activity) {
                    busy = false
                    status = "El escáner de Google Play Services no está disponible."
                }
        }) { Text("Escanear documento o recibo") }
        if (pendingPdf != null) TextButton(enabled = !busy, onClick = { save.launch("TrackMaster-documento.pdf") }) { Text("Guardar PDF") }
        if (status.isNotEmpty()) Text(status)
    }
}

private data class InkPoint(val position: Offset, val time: Long)

@Composable
internal fun DigitalInkCard() {
    val model = remember {
        runCatching {
            DigitalInkRecognitionModelIdentifier.fromLanguageTag("es-ES")
                ?.let { DigitalInkRecognitionModel.builder(it).build() }
        }.getOrNull()
    }
    ContextCard("Escritura a mano") {
        if (model == null) Text("El modelo de escritura en español no está disponible.")
        else InkPad(model)
    }
}

@Composable
private fun InkPad(model: DigitalInkRecognitionModel) {
    val recognizer = remember(model) { DigitalInkRecognition.getClient(DigitalInkRecognizerOptions.builder(model).build()) }
    val strokes = remember { mutableStateListOf<List<InkPoint>>() }
    val draft = remember { mutableStateListOf<InkPoint>() }
    var text by rememberSaveable { mutableStateOf("") }
    var status by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    val inkColor = MaterialTheme.colorScheme.onSurface
    val border = MaterialTheme.colorScheme.outline
    DisposableEffect(recognizer) { onDispose { recognizer.close() } }
    Canvas(Modifier.fillMaxWidth().height(140.dp).border(1.dp, border).pointerInput(busy) {
        if (!busy) awaitEachGesture {
            val down = awaitFirstDown()
            draft.clear()
            draft += InkPoint(down.position, down.uptimeMillis)
            down.consume()
            do {
                val track = awaitPointerEvent().changes.firstOrNull { it.id == down.id } ?: break
                if (track.position != track.previousPosition && draft.size < 2000) {
                    draft += InkPoint(track.position, track.uptimeMillis)
                }
                track.consume()
            } while (track.pressed)
            if (strokes.size < 100) strokes += draft.toList()
            draft.clear()
        }
    }) {
        (strokes + listOf(draft.toList())).forEach { stroke ->
            stroke.firstOrNull()?.let { drawCircle(inkColor, 2.dp.toPx(), it.position) }
            stroke.zipWithNext().forEach { (a, b) -> drawLine(inkColor, a.position, b.position, 3.dp.toPx(), StrokeCap.Round) }
        }
    }
    Button(enabled = strokes.isNotEmpty() && !busy, onClick = {
        busy = true
        status = "Preparando el modelo de español. La primera vez puede requerir una descarga."
        val ink = Ink.builder().apply {
            strokes.forEach { stroke ->
                addStroke(Ink.Stroke.builder().apply {
                    stroke.forEach { point -> addPoint(Ink.Point.create(point.position.x, point.position.y, point.time)) }
                }.build())
            }
        }.build()
        RemoteModelManager.getInstance().download(model, DownloadConditions.Builder().build())
            .onSuccessTask {
                status = "Reconociendo escritura…"
                recognizer.recognize(ink)
            }.addOnSuccessListener { result ->
                text = result.candidates.firstOrNull()?.text.orEmpty()
                status = if (text.isEmpty()) "No se reconoció texto." else ""
                busy = false
            }.addOnFailureListener {
                status = "No se pudo preparar el modelo o reconocer la escritura."
                busy = false
            }
    }) { Text("Reconocer escritura") }
    TextButton(enabled = !busy && (strokes.isNotEmpty() || text.isNotEmpty()), onClick = {
        strokes.clear(); text = ""; status = ""
    }) { Text("Borrar trazos") }
    if (status.isNotEmpty()) Text(status)
    if (text.isNotEmpty()) SelectionContainer { Text(text) }
}

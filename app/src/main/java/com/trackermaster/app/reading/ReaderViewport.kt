package com.trackermaster.app.reading

import androidx.compose.foundation.Image
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.LifecycleResumeEffect
import com.trackermaster.core.data.reading.ReadingContent
import com.trackermaster.core.database.ReadingBookState
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlin.math.roundToInt

private data class PageColors(val background: Color, val text: Color)
private data class ViewportGeometry(val signature: String, val padding: Int, val pageWidth: Int, val pageHeight: Int)

private val pageThemes = mapOf(
    "DAY" to PageColors(Color(0xFFFFF9F0), Color(0xFF232122)),
    "SEPIA" to PageColors(Color(0xFFF3E5C9), Color(0xFF32271D)),
    "NIGHT" to PageColors(Color(0xFF191A20), Color(0xFFEEEAF2)),
    "OLED" to PageColors(Color.Black, Color(0xFFECEBF0)),
)

private val themeOptions = mapOf(
    "APP_DEFAULT" to "TrackMaster", "DAY" to "Día", "SEPIA" to "Sepia", "NIGHT" to "Noche", "OLED" to "OLED",
)

private val fontOptions = mapOf("system-default" to "Sistema", "serif" to "Serif", "mono" to "Monoespaciada")

/** Snapshot used both for resume and when capturing a note or bookmark. */
internal class ReadingCapture {
    var position: (() -> ReadingBookState?)? = null
    fun current() = position?.invoke()
}

@Composable
internal fun ReaderViewport(
    frame: ReadingFrame,
    initial: ReadingBookState,
    capture: ReadingCapture,
    onSave: (ReadingBookState) -> Unit,
    onReady: (Boolean) -> Unit,
    modifier: Modifier = Modifier,
) {
    val state = remember(frame) { initial }
    val content = frame.content
    val pdf = content as? ReadingContent.Page
    val chapter = content as? ReadingContent.Chapter
    val chapterText = chapter?.text?.ifBlank { "Este capítulo no contiene texto compatible." }.orEmpty()
    val vertical = rememberScrollState()
    val horizontal = rememberScrollState()
    val density = LocalDensity.current
    var viewport by remember { mutableStateOf(IntSize.Zero) }
    var textLayout by remember { mutableStateOf<TextLayoutResult?>(null) }
    var appliedSignature by remember { mutableStateOf<String?>(null) }
    var lastKnown by remember { mutableStateOf(state) }

    val padding = if (pdf == null) with(density) { state.marginDp.dp.roundToPx() } else 0
    val pageWidth = (viewport.width * state.zoomLevel).roundToInt().coerceAtLeast(1)
    val pageHeight = if (pdf == null) 0 else
        (pageWidth * pdf.bitmap.height.toFloat() / pdf.bitmap.width).roundToInt().coerceAtLeast(1)
    val visiblePageWidth = minOf(viewport.width, pageWidth)
    val visiblePageHeight = minOf(viewport.height, pageHeight)
    val signature = "v1/${viewport.width}/${viewport.height}/${density.density}/${density.fontScale}/" +
        "${state.fontName}/${state.fontSizeSp}/${state.lineHeightSp}/${state.marginDp}/${state.zoomLevel}"
    val geometry by rememberUpdatedState(ViewportGeometry(signature, padding, pageWidth, pageHeight))
    val colors = pageThemes[state.themeId] ?: PageColors(MaterialTheme.colorScheme.background, MaterialTheme.colorScheme.onBackground)

    fun readPosition(): ReadingBookState? {
        val current = geometry
        if (appliedSignature != current.signature || viewport.height <= 0) return null
        val layout = textLayout
        val anchor = if (layout == null || chapterText.isEmpty()) null else {
            layout.getOffsetForPosition(Offset(0f, (vertical.value - current.padding).toFloat()))
                .coerceIn(0, chapterText.length)
        }
        val lineTop = if (layout == null || anchor == null) null else layout.getLineTop(layout.getLineForOffset(anchor))
        return state.copy(
            scrollXpx = horizontal.value, scrollYpx = vertical.value, layoutSignature = current.signature,
            textOffset = anchor,
            anchorViewportY = lineTop?.let { ((it + current.padding - vertical.value) / viewport.height).coerceIn(-1f, 1f) },
            pdfCenterX = if (pdf != null) center(horizontal.value, viewport.width, current.pageWidth) else null,
            pdfCenterY = if (pdf != null) center(vertical.value, viewport.height, current.pageHeight) else null,
        )
    }

    val save by rememberUpdatedState(onSave)
    val ready by rememberUpdatedState(onReady)
    DisposableEffect(capture) {
        capture.position = { readPosition() }
        onDispose { capture.position = null }
    }
    LaunchedEffect(signature) {
        if (viewport.width == 0 || viewport.height == 0) return@LaunchedEffect
        ready(false)
        withFrameNanos { }
        val layout = if (chapter != null) snapshotFlow { textLayout }.filterNotNull().first() else null
        snapshotFlow { vertical.maxValue != Int.MAX_VALUE && (pdf == null || horizontal.maxValue != Int.MAX_VALUE) }.first { it }
        val previous = lastKnown
        val sameLayout = previous.layoutSignature == signature
        val pdfX = previous.pdfCenterX
        val pdfY = previous.pdfCenterY
        val textOffset = previous.textOffset
        val x = if (sameLayout || pdf == null || pdfX == null) previous.scrollXpx
            else (pdfX * pageWidth - visiblePageWidth / 2f).roundToInt()
        val y = when {
            sameLayout -> previous.scrollYpx
            pdf != null && pdfY != null -> (pdfY * pageHeight - visiblePageHeight / 2f).roundToInt()
            layout != null && textOffset != null && chapterText.isNotEmpty() ->
                (layout.getLineTop(layout.getLineForOffset(textOffset.coerceIn(0, chapterText.length))) +
                    padding - (previous.anchorViewportY ?: 0f) * viewport.height).roundToInt()
            else -> previous.scrollYpx
        }
        horizontal.restore(x)
        vertical.restore(y)
        appliedSignature = signature
        ready(true)
    }
    LaunchedEffect(frame) {
        snapshotFlow { readPosition() }.filterNotNull().collectLatest {
            lastKnown = it
            delay(600)
            save(it)
        }
    }
    LifecycleResumeEffect(frame) {
        onPauseOrDispose { readPosition()?.let(save) }
    }

    Box(modifier.background(colors.background).onSizeChanged { viewport = it }) {
        val pageModifier = Modifier.fillMaxSize().alpha(if (appliedSignature == signature) 1f else 0f)
        if (pdf != null) {
            Box(pageModifier.verticalScroll(vertical).horizontalScroll(horizontal)) {
                Image(
                    bitmap = pdf.bitmap.asImageBitmap(), contentDescription = "Página ${state.sectionIndex + 1}",
                    contentScale = ContentScale.FillBounds,
                    modifier = Modifier.size(with(density) { pageWidth.toDp() }, with(density) { pageHeight.toDp() }),
                )
            }
        } else {
            val family = when (state.fontName) {
                "serif" -> FontFamily.Serif
                "mono" -> FontFamily.Monospace
                else -> FontFamily.Default
            }
            Box(pageModifier.verticalScroll(vertical).padding(state.marginDp.dp)) {
                SelectionContainer {
                    Text(
                        text = chapterText,
                        style = TextStyle(
                            color = colors.text, fontFamily = family,
                            fontSize = (state.fontSizeSp * state.zoomLevel).sp,
                            lineHeight = (state.lineHeightSp * state.zoomLevel).sp,
                        ),
                        onTextLayout = { textLayout = it },
                    )
                }
            }
        }
        if (appliedSignature != signature) CircularProgressIndicator(Modifier.align(Alignment.Center))
    }
}

private suspend fun ScrollState.restore(offset: Int) = scrollTo(offset.coerceIn(0, maxValue))

private fun center(scroll: Int, viewport: Int, page: Int): Float =
    ((scroll + minOf(viewport, page) / 2f) / page).coerceIn(0f, 1f)

@Composable
internal fun ReadingSettings(
    initial: ReadingBookState,
    pdf: Boolean,
    onApply: (ReadingBookState) -> Unit,
    onDismiss: () -> Unit,
) {
    var draft by remember(initial) { mutableStateOf(initial) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Ajustes de lectura") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                ReadingOption("Tema", draft.themeId, themeOptions) { draft = draft.copy(themeId = it) }
                if (!pdf) {
                    ReadingOption("Fuente", draft.fontName, fontOptions) { draft = draft.copy(fontName = it) }
                    ReadingStep("Tamaño de fuente", "${draft.fontSizeSp.roundToInt()} sp",
                        draft.fontSizeSp > 12, draft.fontSizeSp < 32) { step ->
                        val size = (draft.fontSizeSp + step).coerceIn(12f, 32f)
                        draft = draft.copy(fontSizeSp = size, lineHeightSp = size * 1.5f)
                    }
                }
                ReadingStep("Zoom", "${(draft.zoomLevel * 100).roundToInt()} %",
                    draft.zoomLevel > 1f, draft.zoomLevel < 3f) { step ->
                    draft = draft.copy(zoomLevel = (draft.zoomLevel + step * .25f).coerceIn(1f, 3f))
                }
            }
        },
        confirmButton = { TextButton({ onApply(draft) }) { Text("Aplicar") } },
        dismissButton = { TextButton(onDismiss) { Text("Cancelar") } },
    )
}

@Composable
private fun ReadingOption(label: String, current: String, options: Map<String, String>, onSelect: (String) -> Unit) {
    var expanded by remember { mutableStateOf(false) }
    Box {
        OutlinedButton({ expanded = true }) { Text("$label · ${options[current].orEmpty()}") }
        DropdownMenu(expanded, { expanded = false }) {
            options.forEach { (id, name) ->
                DropdownMenuItem(text = { Text(name) }, onClick = { onSelect(id); expanded = false })
            }
        }
    }
}

@Composable
private fun ReadingStep(
    label: String, current: String, canDecrease: Boolean, canIncrease: Boolean, onStep: (Int) -> Unit,
) {
    Text(label, style = MaterialTheme.typography.labelLarge)
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        OutlinedButton({ onStep(-1) }, Modifier.semantics { contentDescription = "Reducir $label" }, enabled = canDecrease) { Text("−") }
        Text(current, Modifier.weight(1f))
        OutlinedButton({ onStep(1) }, Modifier.semantics { contentDescription = "Aumentar $label" }, enabled = canIncrease) { Text("+") }
    }
}

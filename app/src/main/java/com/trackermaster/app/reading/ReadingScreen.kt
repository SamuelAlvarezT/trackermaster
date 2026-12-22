package com.trackermaster.app.reading

import android.net.Uri
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import com.trackermaster.app.SharedContent
import com.trackermaster.core.data.progress.ProgressClock
import com.trackermaster.core.data.reading.ReadingContent
import com.trackermaster.core.data.reading.ReadingRepository
import com.trackermaster.core.data.repository.HabitRepository
import com.trackermaster.core.database.ReadingBook
import com.trackermaster.core.database.ReadingBookState
import com.trackermaster.core.database.ReadingBookmark
import com.trackermaster.core.database.ReadingNote
import com.trackermaster.core.database.ReadingSession
import com.trackermaster.core.domain.model.ProgressType
import dagger.hilt.android.lifecycle.HiltViewModel
import java.time.Instant
import java.time.LocalDate
import java.util.UUID
import javax.inject.Inject
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*

class ReadingFrame(val state: ReadingBookState, val content: ReadingContent)

@HiltViewModel
class ReadingViewModel @Inject constructor(
    val repository: ReadingRepository,
    habits: HabitRepository,
    private val clock: ProgressClock,
    private val savedState: SavedStateHandle,
) : ViewModel() {
    val timedHabits = habits.observeActiveHabits().map { list ->
        list.filter { it.progressType in listOf(ProgressType.TIMER, ProgressType.STOPWATCH) }
    }
    val focusHabit = habits.observeActiveFocusHabitId()
    val book = MutableStateFlow<ReadingBook?>(null)
    val frame = MutableStateFlow<ReadingFrame?>(null)
    val error = MutableStateFlow<String?>(null)
    val importing = MutableStateFlow(false)
    @OptIn(ExperimentalCoroutinesApi::class)
    val notes = book.flatMapLatest { selected -> selected?.let { repository.notes(it.id) } ?: flowOf(emptyList()) }
    @OptIn(ExperimentalCoroutinesApi::class)
    val bookmarks = book.flatMapLatest { selected -> selected?.let { repository.bookmarks(it.id) } ?: flowOf(emptyList()) }

    private var loader: Job? = null
    private var sequence = 0L
    private var latestSnapshot: Pair<ReadingFrame, ReadingBookState>? = null

    init {
        val id = savedState.get<String>("activeBookId")
        if (id != null) viewModelScope.launch { repository.book(id)?.let(::open) }
    }

    fun import(uri: Uri, openBook: Boolean) = viewModelScope.launch {
        if (importing.value) return@launch
        importing.value = true
        try {
            val imported = repository.import(uri)
            if (openBook) open(imported)
        }
        catch (e: CancellationException) { throw e }
        catch (e: Exception) { error.value = e.message ?: "No se pudo importar el libro." }
        finally { importing.value = false }
    }

    fun open(selected: ReadingBook) {
        loader?.cancel()
        latestSnapshot = null
        book.value = selected
        frame.value = null
        savedState["activeBookId"] = selected.id
        loader = viewModelScope.launch {
            try {
                val state = repository.beginReading(selected)
                sequence = state.snapshotSequence
                load(selected, state)
            } catch (e: CancellationException) { throw e }
            catch (e: Exception) { error.value = e.message ?: "No se pudo abrir el libro." }
        }
    }

    fun showPosition(state: ReadingBookState) {
        val selected = book.value ?: return
        if (state.bookId != selected.id || state.sectionIndex !in 0 until selected.sectionCount) return
        val existing = frame.value
        latestSnapshot = null
        if (existing != null && state.sectionIndex == existing.state.sectionIndex) {
            frame.value = ReadingFrame(state, existing.content)
            return
        }
        loader?.cancel()
        frame.value = null
        loader = viewModelScope.launch {
            try { load(selected, state) }
            catch (e: CancellationException) { throw e }
            catch (e: Exception) { error.value = e.message ?: "No se pudo abrir la sección." }
        }
    }

    private suspend fun load(selected: ReadingBook, state: ReadingBookState) {
        val loaded = repository.content(selected, state.sectionIndex)
        frame.value = ReadingFrame(state, loaded)
    }

    fun persist(source: ReadingFrame, state: ReadingBookState) {
        if (frame.value !== source) return
        latestSnapshot = source to state
        repository.saveReadingState(state.copy(snapshotSequence = ++sequence)) {
            error.value = "No se pudo guardar la posición de lectura."
        }
    }

    fun resumePosition(source: ReadingFrame): ReadingBookState =
        latestSnapshot?.takeIf { it.first === source }?.second ?: source.state

    fun close() {
        loader?.cancel()
        latestSnapshot = null
        frame.value = null
        book.value = null
        savedState.remove<String>("activeBookId")
    }

    fun saveNote(note: ReadingNote) = viewModelScope.launch { repository.save(note) }
    fun deleteNote(id: String) = viewModelScope.launch { repository.deleteNote(id) }
    fun addBookmark(state: ReadingBookState, label: String) = viewModelScope.launch {
        repository.saveBookmark(ReadingBookmark(
            id = UUID.randomUUID().toString(), bookId = state.bookId, label = label, sectionIndex = state.sectionIndex,
            scrollXpx = state.scrollXpx, scrollYpx = state.scrollYpx, textOffset = state.textOffset,
            anchorViewportY = state.anchorViewportY, pdfCenterX = state.pdfCenterX, pdfCenterY = state.pdfCenterY,
            layoutSignature = state.layoutSignature, createdAtMs = clock.wallMs(),
        ))
    }
    fun deleteBookmark(id: String) = viewModelScope.launch { repository.deleteBookmark(id) }
    fun link(id: Long?) = viewModelScope.launch { repository.link(id) }

    fun track(book: ReadingBook, habit: Long?): () -> Unit {
        val session = UUID.randomUUID().toString()
        val totals = mutableMapOf<LocalDate, Long>()
        var previousTick = clock.elapsedMs()
        var previousWall = clock.wallMs()
        fun capture(): List<ReadingSession> {
            val now = clock.elapsedMs()
            var remaining = (now - previousTick).coerceIn(0, 30_000)
            var cursor = Instant.ofEpochMilli(previousWall).atZone(clock.zone())
            previousTick = now
            previousWall = clock.wallMs()
            return buildList {
                while (remaining > 0) {
                    val day = cursor.toLocalDate()
                    val boundary = day.plusDays(1).atStartOfDay(clock.zone()).toInstant().toEpochMilli()
                    val duration = minOf(remaining, boundary - cursor.toInstant().toEpochMilli())
                    if (duration <= 0) break
                    val total = totals.getOrDefault(day, 0L) + duration
                    totals[day] = total
                    add(ReadingSession("$session/$day", book.id, day.toEpochDay(), total))
                    remaining -= duration
                    cursor = cursor.plusNanos(duration * 1_000_000)
                }
            }
        }
        val ticker = viewModelScope.launch {
            while (true) {
                delay(15_000)
                val snapshots = capture()
                withContext(NonCancellable) { snapshots.forEach { repository.checkpoint(it, habit) } }
            }
        }
        return {
            ticker.cancel()
            capture()
            val final = totals.map { (day, duration) -> ReadingSession("$session/$day", book.id, day.toEpochDay(), duration) }
            viewModelScope.launch(start = CoroutineStart.UNDISPATCHED) {
                withContext(NonCancellable) { final.forEach { repository.checkpoint(it, habit) } }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ReadingScreen(onBack: () -> Unit, requestedHabit: Long? = null, excerpt: SharedContent? = null,
    onExcerptConsumed: () -> Unit = {}, vm: ReadingViewModel = hiltViewModel()) {
    val books by vm.repository.books.collectAsStateWithLifecycle(emptyList())
    val sessions by vm.repository.sessions.collectAsStateWithLifecycle(emptyList())
    val linked by vm.repository.linkedHabit.collectAsStateWithLifecycle(null)
    val focusHabit by vm.focusHabit.collectAsStateWithLifecycle(null)
    val habits by vm.timedHabits.collectAsStateWithLifecycle(emptyList())
    val book by vm.book.collectAsStateWithLifecycle()
    val frame by vm.frame.collectAsStateWithLifecycle()
    val importing by vm.importing.collectAsStateWithLifecycle()
    val error by vm.error.collectAsStateWithLifecycle()
    val notes by vm.notes.collectAsStateWithLifecycle(emptyList())
    val bookmarks by vm.bookmarks.collectAsStateWithLifecycle(emptyList())
    var linkRequest by remember(requestedHabit) { mutableStateOf(requestedHabit) }
    var habitMenu by remember { mutableStateOf(false) }
    var active by remember { mutableStateOf(true) }
    var showNotes by remember { mutableStateOf(false) }
    var showSettings by remember { mutableStateOf(false) }
    var editing by remember { mutableStateOf<ReadingNote?>(null) }
    val scope = rememberCoroutineScope()
    val pick = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        uri?.let { vm.import(it, openBook = excerpt == null) }
    }
    val selected = book
    val currentFrame = frame
    val capture = remember(currentFrame) { ReadingCapture() }
    var pageReady by remember(currentFrame) { mutableStateOf(false) }

    fun persistPosition() {
        if (currentFrame != null) capture.current()?.let { vm.persist(currentFrame, it) }
    }
    fun closeBook() {
        persistPosition()
        vm.close()
    }
    fun jumpTo(state: ReadingBookState) {
        persistPosition()
        vm.showPosition(state)
    }
    if (selected != null && currentFrame != null && pageReady && active && !showNotes && !showSettings && editing == null) {
        val habitForReading = linked?.takeUnless { it == focusHabit }
        LifecycleResumeEffect(selected.id, currentFrame.state.sectionIndex, habitForReading) {
            val stop = vm.track(selected, habitForReading)
            onPauseOrDispose { stop() }
        }
    }
    BackHandler(selected != null) { closeBook() }
    linkRequest?.takeUnless { it == linked }?.let { id ->
        habits.firstOrNull { it.id == id }?.let { habit ->
            AlertDialog(onDismissRequest={linkRequest=null},title={Text("Vincular " + habit.name)},
                text={Text("Los minutos de lectura se sumarán a este hábito.")},
                confirmButton={TextButton({vm.link(id);linkRequest=null}) {Text("Vincular")}},
                dismissButton={TextButton({linkRequest=null}) {Text("Cancelar")}})
        }
    }
    error?.let { message ->
        AlertDialog(onDismissRequest={vm.error.value=null},title={Text("Lectura")},text={Text(message)},
            confirmButton={TextButton({vm.error.value=null}) {Text("Cerrar")}})
    }
    if (selected == null) {
        Scaffold(contentWindowInsets = WindowInsets(0, 0, 0, 0), topBar = {
            TopAppBar(title = { Text("Biblioteca") },
                navigationIcon = { TextButton(onBack) { Text("Volver") } },
                actions = {
                    TextButton({ pick.launch(arrayOf("application/epub+zip", "application/pdf")) }, enabled = !importing) {
                        Text("Importar")
                    }
                })
        }) { insets ->
            LazyColumn(Modifier.padding(insets).fillMaxSize(),contentPadding=PaddingValues(16.dp),
            verticalArrangement=Arrangement.spacedBy(12.dp)) {
                item {
                    if (excerpt != null) {
                        Text(excerpt.subject?.let { "Asocia la cita de «$it» a un libro." } ?: "Elige el libro de la cita compartida.")
                        TextButton(onExcerptConsumed) { Text("Descartar cita") }
                    }
                    Box {
                        OutlinedButton({habitMenu=true}) {Text(habits.firstOrNull { it.id == linked }?.name ?: "Vincular hábito de duración")}
                        DropdownMenu(habitMenu,{habitMenu=false}) {
                            DropdownMenuItem(text={Text("Sin hábito")},onClick={vm.link(null);habitMenu=false})
                            habits.forEach { habit -> DropdownMenuItem(text={Text(habit.name)},onClick={vm.link(habit.id);habitMenu=false}) }
                        }
                    }
                    if (importing) LinearProgressIndicator(Modifier.fillMaxWidth().padding(top=8.dp))
                    if (books.isEmpty()) Text("Importa un EPUB o PDF para empezar.",Modifier.padding(top=12.dp))
                }
                items(books,key={it.id}) { item ->
                    OutlinedCard(onClick={
                        val quote = excerpt?.text
                        if (quote.isNullOrBlank()) { active=true;vm.open(item) }
                        else scope.launch {
                            val id = UUID.nameUUIDFromBytes((item.id + "\n" + quote).toByteArray()).toString()
                            val saved = vm.repository.notes(item.id).first().firstOrNull { it.id == id }
                            editing = saved ?: ReadingNote(id, item.id, -1, 0, quote.take(2000), "", false, System.currentTimeMillis())
                            onExcerptConsumed()
                        }
                    },modifier=Modifier.fillMaxWidth()) {
                        Column(Modifier.padding(16.dp),verticalArrangement=Arrangement.spacedBy(8.dp)) {
                            Text(item.title,style=MaterialTheme.typography.titleMedium)
                            val minutes = sessions.filter { it.bookId == item.id }.sumOf { it.durationMs } / 60_000
                            Text("${item.format.uppercase()} · ${item.section + 1} de ${item.sectionCount} · $minutes min")
                        }
                    }
                }
            }
        }
    } else {
        val state = currentFrame?.state
        val part = state?.sectionIndex ?: selected.section
        Scaffold(contentWindowInsets = WindowInsets(0, 0, 0, 0), topBar = {
            TopAppBar(title = { Text(selected.title, maxLines = 1) },
                navigationIcon = { TextButton({ closeBook() }) { Text("Volver") } },
                actions = {
                    TextButton({ showNotes = true }, enabled = pageReady) { Text("Notas") }
                    TextButton({ showSettings = true }, enabled = pageReady) { Text("Ajustes") }
                })
        }) { insets ->
            Column(Modifier.padding(insets).fillMaxSize()) {
                if (currentFrame == null) {
                    Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = androidx.compose.ui.Alignment.Center) {
                        if (error == null) CircularProgressIndicator()
                    }
                } else key(currentFrame) {
                    ReaderViewport(currentFrame, vm.resumePosition(currentFrame), capture,
                        { vm.persist(currentFrame, it) }, { pageReady = it },
                        Modifier.weight(1f).fillMaxWidth())
                }
                Row(Modifier.fillMaxWidth().padding(horizontal=8.dp),horizontalArrangement=Arrangement.SpaceBetween) {
                    TextButton({ state?.let { jumpTo(it.atSection(part - 1)) } },enabled=pageReady && part>0) {Text("Anterior")}
                    TextButton({active=!active}) {Text(if(active) "Pausar" else "Reanudar")}
                    TextButton({ state?.let { jumpTo(it.atSection(part + 1)) } },enabled=pageReady && part+1<selected.sectionCount) {Text("Siguiente")}
                }
                Text("${part+1} / ${selected.sectionCount}",Modifier.padding(horizontal=16.dp,vertical=6.dp))
            }
        }
    }
    if (showSettings && currentFrame != null) ReadingSettings(
        initial = currentFrame.state, pdf = selected?.format == "pdf",
        onApply = { settings ->
            val position = capture.current() ?: currentFrame.state
            val updated = position.copy(fontName = settings.fontName, fontSizeSp = settings.fontSizeSp,
                lineHeightSp = settings.lineHeightSp, themeId = settings.themeId, zoomLevel = settings.zoomLevel)
            vm.persist(currentFrame, updated)
            vm.showPosition(updated)
            showSettings = false
        },
        onDismiss = { showSettings = false },
    )
    if (showNotes && selected != null && currentFrame != null) ReadingAnnotations(
        notes = notes, bookmarks = bookmarks,
        onDismiss = { showNotes = false },
        onEdit = { editing = it; showNotes = false },
        onOpenNote = { note ->
            jumpTo(currentFrame.state.atSection(note.section).copy(scrollYpx = note.offset, textOffset = note.textOffset,
                anchorViewportY = note.anchorViewportY, pdfCenterX = note.pdfCenterX, pdfCenterY = note.pdfCenterY))
            showNotes = false
        },
        onOpenBookmark = { bookmark ->
            jumpTo(currentFrame.state.atSection(bookmark.sectionIndex).copy(
                scrollXpx = bookmark.scrollXpx, scrollYpx = bookmark.scrollYpx, textOffset = bookmark.textOffset,
                anchorViewportY = bookmark.anchorViewportY, pdfCenterX = bookmark.pdfCenterX,
                pdfCenterY = bookmark.pdfCenterY, layoutSignature = bookmark.layoutSignature))
            showNotes = false
        },
        onNewNote = {
            val state = capture.current() ?: currentFrame.state
            editing = ReadingNote(UUID.randomUUID().toString(), selected.id, state.sectionIndex,
                state.scrollYpx, "", "", false, System.currentTimeMillis(), state.textOffset,
                state.anchorViewportY, state.pdfCenterX, state.pdfCenterY)
            showNotes = false
        },
        onSaveBookmark = { vm.addBookmark(capture.current() ?: currentFrame.state, it) },
        onDeleteBookmark = { vm.deleteBookmark(it) },
    )
    editing?.let { original ->
        var note by remember(original.id) { mutableStateOf(original) }
        var confirmRemoval by remember(original.id) { mutableStateOf(false) }
        AlertDialog(onDismissRequest={editing=null},title={Text("Anotación")},text={
            Column(Modifier.verticalScroll(rememberScrollState())) {
                OutlinedTextField(note.quotation,{note=note.copy(quotation=it.take(2000))},label={Text("Cita")})
                OutlinedTextField(note.note,{note=note.copy(note=it.take(4000))},label={Text("Nota")})
                Row { Checkbox(note.includeInContext,{note=note.copy(includeInContext=it)});Text("Incluir en el contexto de Gemini") }
                if (notes.any { it.id == original.id }) TextButton({ confirmRemoval = true }) { Text("Eliminar nota") }
            }
        },confirmButton={TextButton({vm.saveNote(note);editing=null},enabled=note.note.isNotBlank() || note.quotation.isNotBlank()) {Text("Guardar")}},
            dismissButton={TextButton({editing=null}) {Text("Cancelar")}})
        if (confirmRemoval) AlertDialog(onDismissRequest = { confirmRemoval = false },
            title = { Text("¿Eliminar esta anotación?") },
            confirmButton = { TextButton({ vm.deleteNote(original.id); editing = null }) { Text("Eliminar") } },
            dismissButton = { TextButton({ confirmRemoval = false }) { Text("Cancelar") } })
    }
}

private fun ReadingBookState.atSection(section: Int) = copy(
    sectionIndex = section, scrollXpx = 0, scrollYpx = 0, textOffset = null, anchorViewportY = null,
    pdfCenterX = null, pdfCenterY = null, layoutSignature = null,
)

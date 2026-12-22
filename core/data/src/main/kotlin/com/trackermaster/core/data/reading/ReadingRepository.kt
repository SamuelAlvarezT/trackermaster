package com.trackermaster.core.data.reading

import android.content.Context
import android.graphics.Bitmap
import android.net.Uri
import android.provider.OpenableColumns
import androidx.room.withTransaction
import com.trackermaster.core.data.backup.BackupFiles
import com.trackermaster.core.data.mapper.toDomain
import com.trackermaster.core.data.mapper.toEpochMilli
import com.trackermaster.core.data.progress.ProgressClock
import com.trackermaster.core.data.progress.toDomain as scheduleToDomain
import com.trackermaster.core.data.repository.HabitRepository
import com.trackermaster.core.database.*
import com.trackermaster.core.domain.habits.HabitProgressRules
import com.trackermaster.core.domain.model.HabitLog
import com.trackermaster.core.domain.model.ProgressType
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.time.LocalDate
import javax.inject.Inject
import javax.inject.Singleton

sealed interface ReadingContent {
    data class Chapter(val text: String) : ReadingContent
    data class Page(val bitmap: Bitmap) : ReadingContent
}

@Singleton
class ReadingRepository @Inject constructor(
    @ApplicationContext private val context: Context,
    private val database: TrackermasterDatabase,
    private val habits: HabitRepository,
    private val clock: ProgressClock,
) {
    private val dao get() = database.readingDao()
    private val imports = Mutex()
    private val stateWrites = Mutex()
    private val writer = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    val books get() = dao.books()
    val sessions get() = dao.sessions()
    val linkedHabit get() = dao.habit()
    suspend fun book(id: String) = dao.book(id)
    fun notes(id: String) = dao.notes(id)
    fun bookmarks(id: String) = dao.bookmarks(id)

    suspend fun import(uri: Uri): ReadingBook = withContext(Dispatchers.IO) {
        imports.withLock {
            val resolver = context.contentResolver
            val name = resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use {
                if (it.moveToFirst()) it.getString(0) else null
            }.orEmpty()
            val format = when {
                name.endsWith(".epub", true) || resolver.getType(uri) == "application/epub+zip" -> "epub"
                name.endsWith(".pdf", true) || resolver.getType(uri) == "application/pdf" -> "pdf"
                else -> error("Elige un libro EPUB o PDF.")
            }
            val incoming = File.createTempFile("book-", ".incoming", context.cacheDir)
            try {
                val stream = requireNotNull(resolver.openInputStream(uri)) { "No se pudo abrir el archivo." }
                stream.use { input -> incoming.outputStream().use { input.copyLimited(it, 150L * 1024 * 1024) } }
                val id = BackupFiles.sha(incoming)
                val existing = dao.book(id)
                val dest = libraryFile(id, format)
                if (existing != null && dest.isFile) return@withLock existing
                val epub = if (format == "epub") ReadingDocument.epub(incoming) else null
                val count = epub?.chapters?.size ?: ReadingDocument.pageCount(incoming)
                require(count > 0) { "El libro no tiene páginas." }
                check(dest.parentFile!!.mkdirs() || dest.parentFile!!.isDirectory)
                check(incoming.renameTo(dest)) { "No se pudo guardar el libro." }
                val book = existing ?: ReadingBook(id, epub?.title
                    ?: name.substringBeforeLast('.').take(250).ifBlank { "Libro sin título" },
                    format, 0, 0, count, clock.wallMs())
                dao.insert(book)
                book
            } finally { incoming.delete() }
        }
    }

    private fun libraryFile(id: String, format: String): File {
        require(id.matches(Regex("[0-9a-f]{64}")) && format in listOf("epub", "pdf"))
        return File(context.filesDir, "reading/$id.$format")
    }

    suspend fun content(book: ReadingBook, section: Int): ReadingContent = withContext(Dispatchers.IO) {
        val file = libraryFile(book.id, book.format)
        require(file.isFile) { "Vuelve a importar el archivo para recuperar el libro." }
        require(section in 0 until book.sectionCount)
        if (book.format == "pdf") ReadingContent.Page(ReadingDocument.page(file, section))
        else ReadingContent.Chapter(ReadingDocument.text(file, ReadingDocument.epub(file).chapters, section))
    }

    suspend fun beginReading(book: ReadingBook): ReadingBookState = stateWrites.withLock {
        database.withTransaction {
            val current = dao.state(book.id) ?: ReadingBookState(
                bookId = book.id, sectionIndex = book.section, scrollYpx = book.offset,
                lastPage = book.section.takeIf { book.format == "pdf" },
            )
            current.copy(writerEpoch = current.writerEpoch + 1, snapshotSequence = 0).also {
                dao.putState(it)
            }
        }
    }

    fun saveReadingState(snapshot: ReadingBookState, onFailure: (Exception) -> Unit = {}) =
        writer.launch(start = CoroutineStart.UNDISPATCHED) {
            try {
                stateWrites.withLock {
                    withContext(Dispatchers.IO) {
                        database.withTransaction {
                            val current = dao.state(snapshot.bookId) ?: return@withTransaction
                            if (current.writerEpoch != snapshot.writerEpoch ||
                                current.snapshotSequence >= snapshot.snapshotSequence) return@withTransaction
                            val book = dao.book(snapshot.bookId) ?: return@withTransaction
                            val section = snapshot.sectionIndex.coerceIn(0, book.sectionCount - 1)
                            val timestamp = clock.wallMs()
                            dao.putState(snapshot.copy(
                                sectionIndex = section, lastPage = section.takeIf { book.format == "pdf" },
                                scrollXpx = snapshot.scrollXpx.coerceAtLeast(0),
                                scrollYpx = snapshot.scrollYpx.coerceAtLeast(0),
                                lastReadTimestampMs = timestamp,
                            ))
                            dao.position(book.id, section, snapshot.scrollYpx.coerceAtLeast(0), timestamp)
                        }
                    }
                }
            } catch (error: Exception) {
                if (error is kotlinx.coroutines.CancellationException) throw error
                onFailure(error)
            }
        }

    suspend fun saveBookmark(bookmark: ReadingBookmark) = dao.insertBookmark(bookmark)
    suspend fun deleteBookmark(id: String) = dao.deleteBookmark(id)

    suspend fun link(habitId: Long?) {
        if (habitId == null) dao.unlink()
        else {
            val habit = habits.getHabit(habitId)
            require(habit != null && !habit.archived && habit.progressType in listOf(ProgressType.TIMER, ProgressType.STOPWATCH))
            dao.link(ReadingHabit(habitId = habitId))
        }
    }

    suspend fun save(note: ReadingNote) = dao.save(note)
    suspend fun deleteNote(id: String) = dao.deleteNote(id)

    /** Cumulative checkpoints can be safely retried after Room commits. */
    suspend fun checkpoint(session: ReadingSession, habitId: Long?) = database.withTransaction {
        if (session.durationMs <= 0 || dao.book(session.bookId) == null) return@withTransaction
        val previous = dao.session(session.id)
        if (previous != null && (previous.bookId != session.bookId || previous.day != session.day)) return@withTransaction
        val delta = session.durationMs - (previous?.durationMs ?: 0)
        if (delta <= 0) return@withTransaction
        dao.save(session)

        val habit = habitId?.let { habits.getHabit(it) } ?: return@withTransaction
        if (habit.archived || habit.progressType !in listOf(ProgressType.TIMER, ProgressType.STOPWATCH)) return@withTransaction
        val focus = database.progressDao().runtime()
        if (focus?.habitId == habit.id && focus.status == "RUNNING") return@withTransaction
        val day = LocalDate.ofEpochDay(session.day)
        val history = database.progressDao().history(habit.id).map { it.scheduleToDomain() }
        val version = HabitProgressRules.versionOn(habit, day, history)
        if (version.progressType !in listOf(ProgressType.TIMER, ProgressType.STOPWATCH)) return@withTransaction
        val existing = database.habitLogDao().getForDate(habit.id, day.toEpochMilli())?.toDomain()
        val base = existing ?: HabitLog(habitId = habit.id, date = day)
        val duration = base.durationMs + delta
        val target = base.targetDurationMsAtLog ?: version.targetDurationMs
        val completed = base.completed || (base.completionSource != "manual_uncomplete" && target > 0 && duration >= target)
        habits.logHabit(habit, base.copy(durationMs = duration, completed = completed))
    }

    suspend fun contextForGemini(): JSONObject {
        val recent = books.first().filter { it.openedAt > 0 }.take(6)
        val from = clock.today().minusDays(6).toEpochDay()
        val readingTime = sessions.first().filter { it.day >= from }.groupBy { it.bookId }
        return JSONObject().put("libros", JSONArray(recent.map {
            JSONObject().put("titulo", it.title).put("seccion", it.section + 1).put("secciones", it.sectionCount)
                .put("minutos_ultimos_7_dias", (readingTime[it.id]?.sumOf { session -> session.durationMs } ?: 0) / 60_000)
        })).put("anotaciones_autorizadas", JSONArray(dao.contextNotes().mapNotNull { note ->
            val book = dao.book(note.bookId) ?: return@mapNotNull null
            JSONObject().put("libro", book.title).put("seccion", note.section.takeIf { it >= 0 }?.plus(1) ?: JSONObject.NULL)
                .put("cita", note.quotation.take(250)).put("nota", note.note.take(500))
        }))
    }
}

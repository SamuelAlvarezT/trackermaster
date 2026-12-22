package com.trackermaster.core.data.reading

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.trackermaster.core.data.mapper.toEpochMilli
import com.trackermaster.core.data.progress.ProgressClock
import com.trackermaster.core.data.repository.HabitRepository
import com.trackermaster.core.database.*
import com.trackermaster.core.domain.model.Habit
import com.trackermaster.core.domain.model.ProgressType
import com.trackermaster.core.domain.model.ScheduleType
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.time.LocalDate
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28])
class ReadingRepositoryTest {
    private lateinit var db: TrackermasterDatabase
    private lateinit var repository: ReadingRepository
    private lateinit var habits: HabitRepository
    private lateinit var context: Context
    private val day = LocalDate.of(2026, 12, 20)
    private val book = ReadingBook("fixture", "Libro de prueba", "epub", 1, 0, 3, 1)

    @Before fun setup() {
        context = ApplicationProvider.getApplicationContext()
        db = Room.inMemoryDatabaseBuilder(context, TrackermasterDatabase::class.java).allowMainThreadQueries().build()
        val clock = object : ProgressClock(context) {
            override fun today() = day
        }
        habits = HabitRepository(db.habitDao(), db.habitLogDao(), db.achievementDao(), db, clock)
        repository = ReadingRepository(context, db, habits, clock)
    }

    @After fun close() = db.close()

    @Test fun retryCreditsTheHabitOnlyForNewReadingTime() = runTest {
        db.readingDao().insert(book)
        val id = habits.saveHabit(Habit(name="Lectura",progressType=ProgressType.STOPWATCH,
            scheduleType=ScheduleType.DAILY,targetDurationMs=60_000))
        repository.link(id)
        val checkpoint = ReadingSession("window",book.id,day.toEpochDay(),30_000)
        repository.checkpoint(checkpoint,id)
        repository.checkpoint(checkpoint,id)
        repository.checkpoint(checkpoint.copy(durationMs=65_000),id)
        repository.checkpoint(checkpoint,id)
        val log = db.habitLogDao().getForDate(id,day.toEpochMilli())!!
        assertEquals(65_000L,log.durationMs)
        assertTrue(log.completed)
        assertEquals(65_000L,repository.sessions.first().single().durationMs)
    }

    @Test fun staleScrollCannotMoveAnOpenBookBackAndPrivateNotesStayLocal() = runTest {
        db.readingDao().insert(book)
        val old = repository.beginReading(book)
        val opened = repository.beginReading(book)
        val saved = opened.copy(sectionIndex = 2, scrollYpx = 40, zoomLevel = 1.5f,
            fontName = "serif", themeId = "SEPIA", snapshotSequence = 2)
        repository.saveReadingState(saved).join()
        repository.saveReadingState(opened.copy(sectionIndex = 1, scrollYpx = 500, snapshotSequence = 1)).join()
        repository.saveReadingState(old.copy(sectionIndex = 1, scrollYpx = 900, snapshotSequence = 3)).join()
        val current = db.readingDao().book(book.id)!!
        assertEquals(2,current.section)
        assertEquals(40,current.offset)
        val resumed = repository.beginReading(book)
        assertEquals(1.5f, resumed.zoomLevel, 0f)
        assertEquals("serif", resumed.fontName)
        assertEquals("SEPIA", resumed.themeId)
        repository.saveBookmark(ReadingBookmark("mark", book.id, "Pasaje", 2, 0, 40,
            textOffset = 17, createdAtMs = 1))
        assertEquals(17, repository.bookmarks(book.id).first().single().textOffset)
        repository.save(ReadingNote("1",book.id,1,0,"private","private body",false,1))
        repository.save(ReadingNote("2",book.id,2,40,"chosen","selected body",true,2))
        val payload = repository.contextForGemini().toString()
        assertTrue(payload.contains("selected body"))
        assertFalse(payload.contains("private body"))
    }

    @Test fun epubFollowsTheSpineAndIgnoresScriptContent() {
        val file = java.io.File.createTempFile("epub-test",".epub",context.cacheDir)
        try {
            ZipOutputStream(file.outputStream()).use { zip ->
                val entries = mapOf(
                    "META-INF/container.xml" to """<container><rootfiles><rootfile full-path="OPS/book.opf"/></rootfiles></container>""",
                    "OPS/book.opf" to """<package xmlns:dc="http://purl.org/dc/elements/1.1/"><metadata><dc:title>Prueba</dc:title></metadata><manifest><item id="a" href="a.xhtml" media-type="application/xhtml+xml"/><item id="b" href="b.xhtml" media-type="application/xhtml+xml"/></manifest><spine><itemref idref="b"/><itemref idref="a"/></spine></package>""",
                    "OPS/a.xhtml" to "<p>Uno</p>",
                    "OPS/b.xhtml" to "<p>Dos</p><script>Omitir</script>",
                )
                entries.forEach { (name, contents) ->
                    zip.putNextEntry(ZipEntry(name))
                    zip.write(contents.toByteArray())
                    zip.closeEntry()
                }
            }
            val index = ReadingDocument.epub(file)
            assertEquals("Prueba",index.title)
            assertEquals(listOf("OPS/b.xhtml", "OPS/a.xhtml"),index.chapters)
            assertEquals("Dos",ReadingDocument.text(file,index.chapters,0))
        } finally { file.delete() }
    }
}

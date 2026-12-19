package com.trackermaster.core.data.repository

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.trackermaster.core.data.progress.ProgressClock
import com.trackermaster.core.database.JournalEventsMigration
import com.trackermaster.core.database.TrackermasterDatabase
import com.trackermaster.core.database.entity.HabitEntity
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.flow.first
import org.junit.*
import org.junit.Assert.*
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.time.ZoneId

@RunWith(RobolectricTestRunner::class) @Config(sdk = [28])
class JournalTemplateTest {
    private lateinit var db: TrackermasterDatabase
    private lateinit var repo: JournalRepository
    private lateinit var clock: ProgressClock
    @Before fun setup() {
        val context=ApplicationProvider.getApplicationContext<Context>()
        db=Room.inMemoryDatabaseBuilder(context,TrackermasterDatabase::class.java).addCallback(JournalEventsMigration.callback).allowMainThreadQueries().build()
        clock=ProgressClock(context);repo=JournalRepository(db.journalDao(),db,clock)
    }
    @After fun close() = db.close()
    @Test fun blankAnswersCompleteLinkedHabitAndReopenWithoutDuplicates() = runTest {
        val date=clock.today()
        val habitId=db.habitDao().insert(HabitEntity(name="Write",progressType="CHECKBOX",scheduleType="DAILY",colorArgb=0))
        val template=repo.observeTemplates().first().first()
        repo.saveTemplate(template.copy(habitId=habitId))
        val draft=repo.templateDraft(template.id,date)
        val id=repo.saveTemplateDraft(draft)
        assertTrue(db.habitLogDao().getForDate(habitId,date.atStartOfDay(ZoneId.systemDefault()).toInstant().toEpochMilli())!!.completed)
        val reopened=repo.templateDraft(template.id,date)
        assertEquals(id,reopened.entry.id)
        repo.saveTemplateDraft(reopened.copy(answers=listOf("one", "", "", "", "")))
        assertEquals(1,db.lifeDao().contributions(habitId,date.toEpochDay()).size)
        repo.deleteTemplate(template.id)
        assertEquals(id,repo.templateDraftForEntry(id)!!.entry.id)
    }
    @Test fun templateCompletesTimedHabitWithoutInventingTime() = runTest {
        val date=clock.today()
        val habitId=db.habitDao().insert(HabitEntity(name="Write",progressType="TIMER",scheduleType="DAILY",colorArgb=0,targetDurationMs=1_800_000))
        val template=repo.observeTemplates().first().first()
        repo.saveTemplate(template.copy(habitId=habitId))
        repo.saveTemplateDraft(repo.templateDraft(template.id,date))
        val log=db.habitLogDao().getForDate(habitId,date.atStartOfDay(ZoneId.systemDefault()).toInstant().toEpochMilli())!!
        assertTrue(log.completed)
        assertEquals(0L,log.durationMs)
        assertEquals(1,db.lifeDao().contributions(habitId,date.toEpochDay()).size)
    }
}

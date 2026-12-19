package com.trackermaster.core.data.repository

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.trackermaster.core.data.mapper.toDomain
import com.trackermaster.core.database.TrackermasterDatabase
import com.trackermaster.core.database.entity.HabitEntity
import com.trackermaster.core.database.entity.HabitLogEntity
import com.trackermaster.core.domain.habits.HabitEvent
import com.trackermaster.core.domain.habits.HabitEventRules
import kotlinx.coroutines.test.runTest
import org.junit.*
import org.junit.Assert.*
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.time.LocalDate
import java.time.ZoneId

@RunWith(RobolectricTestRunner::class) @Config(sdk = [28])
class HabitEventRepositoryTest {
    private lateinit var db: TrackermasterDatabase
    private lateinit var repo: HabitEventRepository
    @Before fun setup() {
        db=Room.inMemoryDatabaseBuilder(ApplicationProvider.getApplicationContext<Context>(),TrackermasterDatabase::class.java).allowMainThreadQueries().build()
        repo=HabitEventRepository(db)
    }
    @After fun close() = db.close()
    @Test fun deletingOneOverlappingEventKeepsProgressAndOtherException() = runTest {
        val day=LocalDate.of(2026,12,7)
        val id=db.habitDao().insert(HabitEntity(name="Study",progressType="TIMER",scheduleType="DAILY",colorArgb=0,
            createdEpochDay=day.toEpochDay(),creationDateKnown=true))
        val epoch=day.atStartOfDay(ZoneId.systemDefault()).toInstant().toEpochMilli()
        val logId=db.habitLogDao().insert(HabitLogEntity(habitId=id,dateEpoch=epoch,durationMs=900_000))
        val first=repo.save(HabitEvent(name="Exam",dates=setOf(day)))
        val second=repo.save(HabitEvent(name="Trip",dates=setOf(day)))
        val habit=db.habitDao().getById(id)!!.toDomain()
        val changed=repo.all().first { it.id==first }.copy(excludedDays=setOf(id to day))
        repo.save(changed)
        assertTrue(HabitEventRules.excepted(repo.all(),habit,day,emptyList()))
        repo.delete(second)
        assertFalse(HabitEventRules.excepted(repo.all(),habit,day,emptyList()))
        val preserved=db.habitLogDao().getForDate(id,epoch)!!
        assertEquals(logId,preserved.id);assertEquals(900_000L,preserved.durationMs)
    }
}

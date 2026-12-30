package com.trackermaster.core.data.repository

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.trackermaster.core.database.*
import com.trackermaster.core.data.mapper.*
import com.trackermaster.core.domain.model.*
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.*
import org.junit.Assert.*
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.time.LocalDate

@RunWith(RobolectricTestRunner::class) @Config(sdk=[28])
class HabitDetailRepositoryTest {
 private lateinit var db:TrackermasterDatabase
 @Before fun setup() { db=Room.inMemoryDatabaseBuilder(ApplicationProvider.getApplicationContext<Context>(),TrackermasterDatabase::class.java).allowMainThreadQueries().build() }
 @After fun close()=db.close()
 @Test fun dailyMarksAndTaskReversal()=runTest {
    val day=LocalDate.now()
    val id=db.habitDao().insert(Habit(name="Avanzar en tasks",progressType=ProgressType.CHECKBOX,scheduleType=ScheduleType.DAILY).toEntity())
    val details=HabitDetailRepository(db)
    details.saveStep(HabitDetailStep("a",id,"Paso",0))
    details.mark("a",day,true)
    assertEquals(1,details.marks(day).first().size)
    assertTrue(details.marks(day.plusDays(1)).first().isEmpty())
    assertEquals(1,details.marks(day).first().size)
    val tasks=TaskRepository(db.taskDao(),db)
    val ids=(1..4).map { tasks.insertTask(Task(title="T$it")) }
    ids.take(3).forEach { details.link(HabitTaskLink(id,it),true,day) }
    suspend fun toggle(taskId:Long) { tasks.toggleTask(tasks.observeAllTasks().first().first { it.id==taskId }) }
    suspend fun log()=db.habitLogDao().getForDate(id,day.toEpochMilli())
    toggle(ids[0]);toggle(ids[1]);toggle(ids[3])
    assertEquals(2,log()?.value);assertEquals(false,log()?.completed)
    toggle(ids[2]);assertEquals(3,log()?.value);assertEquals(true,log()?.completed)
    toggle(ids[2]);assertEquals(2,log()?.value);assertEquals(false,log()?.completed)
    toggle(ids[2]);assertEquals(3,log()?.value)
 }
}

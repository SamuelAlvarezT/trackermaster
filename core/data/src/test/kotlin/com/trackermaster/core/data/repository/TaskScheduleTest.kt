package com.trackermaster.core.data.repository

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.trackermaster.core.database.TrackermasterDatabase
import com.trackermaster.core.domain.model.Task
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.*
import org.junit.Assert.*
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class) @Config(sdk=[28])
class TaskScheduleTest {
    private lateinit var db: TrackermasterDatabase
    private lateinit var repo: TaskRepository
    @Before fun setup() {
        db=Room.inMemoryDatabaseBuilder(ApplicationProvider.getApplicationContext<Context>(),TrackermasterDatabase::class.java).allowMainThreadQueries().build()
        repo=TaskRepository(db.taskDao(),db)
    }
    @After fun close() = db.close()
    @Test fun changingDatePreservesTimeAndChangingTimePreservesDate() = runTest {
        val id=repo.insertTask(Task(title="Test",plannedDate="2026-12-05",plannedTimeMinutes=635))
        repo.setPlannedDate(id,"2026-12-06")
        var task=repo.observeAllTasks().first().single()
        assertEquals("2026-12-06",task.plannedDate);assertEquals(635,task.plannedTimeMinutes)
        repo.setPlannedTime(id,750)
        task=repo.observeAllTasks().first().single()
        assertEquals("2026-12-06",task.plannedDate);assertEquals(750,task.plannedTimeMinutes)
        repo.setPlannedDate(id,null)
        task=repo.observeAllTasks().first().single()
        assertNull(task.plannedDate);assertEquals(750,task.plannedTimeMinutes)
    }
}

package com.trackermaster.core.database

import androidx.room.testing.MigrationTestHelper
import androidx.sqlite.db.framework.FrameworkSQLiteOpenHelperFactory
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class) @Config(sdk = [28])
class JournalEventsMigrationTest {
    @get:Rule val helper = MigrationTestHelper(InstrumentationRegistry.getInstrumentation(), TrackermasterDatabase::class.java, emptyList(), FrameworkSQLiteOpenHelperFactory())
    @Test fun preservesHabitsAndAddsInitialTemplate() {
        helper.createDatabase("journal-events-sixteen", 16).apply {
            execSQL("INSERT INTO habits(id,name,progressType,scheduleType,scheduleDaysBitmask,targetCount,targetDurationMs,checklistItemsJson,colorArgb,archived,description,sortOrder,createdEpochDay,creationDateKnown) VALUES(1,'Keep','TIMER','DAILY',0,1,1800000,'[]',0,0,'',0,1,1)")
            execSQL("INSERT INTO tasks(id,title,completed,createdAtEpoch,subtasksJson) VALUES(1,'Keep task',0,1,'')")
            execSQL("INSERT INTO journal_contributions(entryId,habitId,day,count,durationMs) VALUES(3,1,10,1,0)")
            close()
        }
        helper.runMigrationsAndValidate("journal-events-sixteen", 17, true, JournalEventsMigration.MIGRATION_16_17).use { db ->
            db.query("SELECT name FROM habits WHERE id=1").use { assertTrue(it.moveToFirst()); assertEquals("Keep",it.getString(0)) }
            db.query("SELECT name FROM journal_templates WHERE id=1").use { assertTrue(it.moveToFirst()); assertEquals("Reflexión del día",it.getString(0)) }
            db.query("SELECT title,plannedTimeMinutes FROM tasks WHERE id=1").use { assertTrue(it.moveToFirst()); assertEquals("Keep task",it.getString(0)); assertTrue(it.isNull(1)) }
            db.query("SELECT count,markComplete FROM journal_contributions WHERE entryId=3").use { assertTrue(it.moveToFirst()); assertEquals(1,it.getInt(0)); assertEquals(0,it.getInt(1)) }
        }
    }
}

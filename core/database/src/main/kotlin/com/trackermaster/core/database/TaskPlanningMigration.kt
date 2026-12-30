package com.trackermaster.core.database

import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase
import com.trackermaster.core.domain.model.TaskStepIdentity

object TaskPlanningMigration {
    val MIGRATION_21_22 = object : Migration(21, 22) {
        override fun migrate(db: SupportSQLiteDatabase) {
            db.execSQL("ALTER TABLE tasks ADD COLUMN impact INTEGER")
            db.execSQL("ALTER TABLE tasks ADD COLUMN importance INTEGER")
            db.execSQL("ALTER TABLE tasks ADD COLUMN prerequisiteIds TEXT")
            var lastId = 0L
            while (true) {
                val page = db.query(
                    "SELECT id,subtasksJson FROM tasks WHERE id>? AND subtasksJson<>'' ORDER BY id LIMIT 200",
                    arrayOf(lastId),
                ).use { cursor ->
                    buildList { while (cursor.moveToNext()) add(cursor.getLong(0) to cursor.getString(1)) }
                }
                if (page.isEmpty()) break
                for ((id, raw) in page) {
                    val updated = TaskStepIdentity.persistMissingIds(raw)
                    if (updated != raw) db.execSQL("UPDATE tasks SET subtasksJson=? WHERE id=?", arrayOf(updated, id))
                }
                lastId = page.last().first
            }
        }
    }

    val MIGRATION_17_18 = object : Migration(17, 18) {
        override fun migrate(db: SupportSQLiteDatabase) {
            for (column in listOf("priority", "project", "area")) {
                db.execSQL("ALTER TABLE tasks ADD COLUMN $column TEXT NOT NULL DEFAULT ''")
            }
            db.execSQL("ALTER TABLE tasks ADD COLUMN estimatedMinutes INTEGER")
        }
    }
}

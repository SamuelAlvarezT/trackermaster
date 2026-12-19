package com.trackermaster.core.database

import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase

object TaskPlanningMigration {
    val MIGRATION_17_18 = object : Migration(17, 18) {
        override fun migrate(db: SupportSQLiteDatabase) {
            for (column in listOf("priority", "project", "area")) {
                db.execSQL("ALTER TABLE tasks ADD COLUMN $column TEXT NOT NULL DEFAULT ''")
            }
            db.execSQL("ALTER TABLE tasks ADD COLUMN estimatedMinutes INTEGER")
        }
    }
}

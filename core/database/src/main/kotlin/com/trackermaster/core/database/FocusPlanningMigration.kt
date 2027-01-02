package com.trackermaster.core.database

import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase

object FocusPlanningMigration {
    val MIGRATION_22_23 = object : Migration(22, 23) {
        override fun migrate(db: SupportSQLiteDatabase) {
            db.execSQL("ALTER TABLE focus_sessions ADD COLUMN activityKey TEXT")
            db.execSQL("ALTER TABLE focus_sessions ADD COLUMN activityTitle TEXT")
            db.execSQL("ALTER TABLE focus_sessions ADD COLUMN agendaDay TEXT")
            db.execSQL("ALTER TABLE focus_sessions ADD COLUMN activityEstimate INTEGER")
            db.execSQL("ALTER TABLE focus_sessions ADD COLUMN activityReserved INTEGER")
        }
    }
}

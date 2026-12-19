package com.trackermaster.core.database

import androidx.room.*
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase
import kotlinx.coroutines.flow.Flow

@Entity(tableName = "habit_events")
data class HabitEventEntity(@PrimaryKey(autoGenerate = true) val id: Long = 0, val name: String)

@Entity(tableName = "habit_event_dates", primaryKeys = ["eventId", "epochDay"])
data class HabitEventDateEntity(val eventId: Long, val epochDay: Long)

/** epochDay Long.MIN_VALUE excludes the habit for every date of this event. */
@Entity(tableName = "habit_event_exclusions", primaryKeys = ["eventId", "habitId", "epochDay"])
data class HabitEventExclusionEntity(val eventId: Long, val habitId: Long, val epochDay: Long)

@Entity(tableName = "journal_templates")
data class JournalTemplateEntity(@PrimaryKey(autoGenerate = true) val id: Long = 0, val name: String,
    val fieldsJson: String, val habitId: Long?, val deleted: Boolean = false)

@Entity(tableName = "journal_template_entries", primaryKeys = ["templateId", "epochDay"],
    indices = [Index(value = ["entryId"], unique = true)])
data class JournalTemplateEntryEntity(val templateId: Long, val epochDay: Long, val entryId: Long, val fieldsJson: String, val answersJson: String)

@Dao
interface JournalEventsDao {
    @Query("SELECT * FROM habit_events ORDER BY name,id") fun observeEvents(): Flow<List<HabitEventEntity>>
    @Query("SELECT * FROM habit_event_dates") fun observeDates(): Flow<List<HabitEventDateEntity>>
    @Query("SELECT * FROM habit_event_exclusions") fun observeExclusions(): Flow<List<HabitEventExclusionEntity>>
    @Query("SELECT * FROM habit_events") suspend fun events(): List<HabitEventEntity>
    @Query("SELECT * FROM habit_event_dates") suspend fun dates(): List<HabitEventDateEntity>
    @Query("SELECT * FROM habit_event_exclusions") suspend fun exclusions(): List<HabitEventExclusionEntity>
    @Insert(onConflict = OnConflictStrategy.REPLACE) suspend fun saveEvent(event: HabitEventEntity): Long
    @Insert(onConflict = OnConflictStrategy.REPLACE) suspend fun saveDates(dates: List<HabitEventDateEntity>)
    @Insert(onConflict = OnConflictStrategy.REPLACE) suspend fun saveExclusions(exclusions: List<HabitEventExclusionEntity>)
    @Query("DELETE FROM habit_event_dates WHERE eventId=:id") suspend fun deleteDates(id: Long)
    @Query("DELETE FROM habit_event_exclusions WHERE eventId=:id") suspend fun deleteExclusions(id: Long)
    @Query("DELETE FROM habit_events WHERE id=:id") suspend fun deleteEvent(id: Long)
    @Query("SELECT * FROM journal_templates WHERE deleted=0 ORDER BY id") fun observeTemplates(): Flow<List<JournalTemplateEntity>>
    @Query("SELECT * FROM journal_templates WHERE id=:id") suspend fun template(id: Long): JournalTemplateEntity?
    @Insert(onConflict = OnConflictStrategy.REPLACE) suspend fun saveTemplate(value: JournalTemplateEntity): Long
    @Query("UPDATE journal_templates SET deleted=1 WHERE id=:id") suspend fun deleteTemplate(id: Long)
    @Query("SELECT * FROM journal_template_entries WHERE templateId=:template AND epochDay=:day") suspend fun templateEntry(template: Long, day: Long): JournalTemplateEntryEntity?
    @Query("SELECT * FROM journal_template_entries WHERE entryId=:entry") suspend fun templateEntryById(entry: Long): JournalTemplateEntryEntity?
    @Insert(onConflict = OnConflictStrategy.ABORT) suspend fun saveTemplateEntry(entry: JournalTemplateEntryEntity)
    @Query("DELETE FROM journal_template_entries WHERE entryId=:entry") suspend fun deleteTemplateEntry(entry: Long)
}

object JournalEventsMigration {
    private const val fields = "[\"Tres cosas que hice bien hoy: 1\",\"Tres cosas que hice bien hoy: 2\",\"Tres cosas que hice bien hoy: 3\",\"Un pensamiento que tuve y quiero cambiar\",\"Una alternativa más útil\"]"
    fun seed(db: SupportSQLiteDatabase) {
        db.execSQL("INSERT OR IGNORE INTO journal_templates(id,name,fieldsJson,habitId,deleted) VALUES(1,?,?,NULL,0)", arrayOf("Reflexión del día", fields))
    }
    val callback = object : RoomDatabase.Callback() { override fun onCreate(db: SupportSQLiteDatabase) { seed(db) } }
    val MIGRATION_16_17 = object : Migration(16, 17) {
        override fun migrate(db: SupportSQLiteDatabase) {
            db.execSQL("CREATE TABLE IF NOT EXISTS habit_events (id INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, name TEXT NOT NULL)")
            db.execSQL("CREATE TABLE IF NOT EXISTS habit_event_dates (eventId INTEGER NOT NULL, epochDay INTEGER NOT NULL, PRIMARY KEY(eventId,epochDay))")
            db.execSQL("CREATE TABLE IF NOT EXISTS habit_event_exclusions (eventId INTEGER NOT NULL, habitId INTEGER NOT NULL, epochDay INTEGER NOT NULL, PRIMARY KEY(eventId,habitId,epochDay))")
            db.execSQL("CREATE TABLE IF NOT EXISTS journal_templates (id INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, name TEXT NOT NULL, fieldsJson TEXT NOT NULL, habitId INTEGER, deleted INTEGER NOT NULL)")
            db.execSQL("CREATE TABLE IF NOT EXISTS journal_template_entries (templateId INTEGER NOT NULL, epochDay INTEGER NOT NULL, entryId INTEGER NOT NULL, fieldsJson TEXT NOT NULL, answersJson TEXT NOT NULL, PRIMARY KEY(templateId,epochDay))")
            db.execSQL("CREATE UNIQUE INDEX IF NOT EXISTS index_journal_template_entries_entryId ON journal_template_entries(entryId)")
            db.execSQL("ALTER TABLE journal_contributions ADD COLUMN markComplete INTEGER NOT NULL DEFAULT 0")
            db.execSQL("ALTER TABLE tasks ADD COLUMN plannedTimeMinutes INTEGER")
            seed(db)
        }
    }
}

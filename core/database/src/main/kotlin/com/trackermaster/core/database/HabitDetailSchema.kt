package com.trackermaster.core.database

import androidx.room.*
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase
import kotlinx.coroutines.flow.Flow

@Entity(tableName="habit_detail_steps", foreignKeys=[ForeignKey(entity=com.trackermaster.core.database.entity.HabitEntity::class,parentColumns=["id"],childColumns=["habitId"],onDelete=ForeignKey.CASCADE)], indices=[Index("habitId")])
data class HabitDetailStep(@PrimaryKey val id:String,val habitId:Long,val title:String,val position:Int,val retiredDay:Long?=null)
@Entity(tableName="habit_detail_marks", primaryKeys=["stepId","day"])
data class HabitDetailMark(val stepId:String,val day:Long)
@Entity(tableName="habit_detail_notes")
data class HabitDetailNote(@PrimaryKey val habitId:Long,val text:String)
@Entity(tableName="habit_task_links", primaryKeys=["habitId","taskId","subId"])
data class HabitTaskLink(val habitId:Long,val taskId:Long,val subId:String = "")

@Dao
interface HabitDetailDao {
 @Query("SELECT * FROM habit_detail_steps WHERE habitId=:id ORDER BY position") fun steps(id:Long):Flow<List<HabitDetailStep>>
 @Query("SELECT * FROM habit_detail_marks WHERE day=:day") fun marks(day:Long):Flow<List<HabitDetailMark>>
 @Query("SELECT * FROM habit_detail_notes WHERE habitId=:id") fun note(id:Long):Flow<HabitDetailNote?>
 @Query("SELECT * FROM habit_task_links WHERE habitId=:id") fun links(id:Long):Flow<List<HabitTaskLink>>
 @Query("SELECT * FROM habit_task_links") suspend fun allLinks():List<HabitTaskLink>
 @Insert(onConflict=OnConflictStrategy.REPLACE) suspend fun saveStep(step:HabitDetailStep)
 @Delete suspend fun deleteStep(step:HabitDetailStep)
 @Insert(onConflict=OnConflictStrategy.REPLACE) suspend fun mark(mark:HabitDetailMark)
 @Delete suspend fun unmark(mark:HabitDetailMark)
 @Insert(onConflict=OnConflictStrategy.REPLACE) suspend fun saveNote(note:HabitDetailNote)
 @Insert(onConflict=OnConflictStrategy.REPLACE) suspend fun link(link:HabitTaskLink)
 @Delete suspend fun unlink(link:HabitTaskLink)
}
val HABIT_DETAIL_MIGRATION = object:Migration(20,21) {
 override fun migrate(db:SupportSQLiteDatabase) {
  db.execSQL("CREATE TABLE IF NOT EXISTS habit_detail_steps (id TEXT NOT NULL PRIMARY KEY, habitId INTEGER NOT NULL, title TEXT NOT NULL, position INTEGER NOT NULL, retiredDay INTEGER, FOREIGN KEY(habitId) REFERENCES habits(id) ON DELETE CASCADE)")
  db.execSQL("CREATE INDEX IF NOT EXISTS index_habit_detail_steps_habitId ON habit_detail_steps(habitId)")
  db.execSQL("CREATE TABLE IF NOT EXISTS habit_detail_marks (stepId TEXT NOT NULL, day INTEGER NOT NULL, PRIMARY KEY(stepId,day))")
  db.execSQL("CREATE TABLE IF NOT EXISTS habit_detail_notes (habitId INTEGER NOT NULL PRIMARY KEY, text TEXT NOT NULL)")
  db.execSQL("CREATE TABLE IF NOT EXISTS habit_task_links (habitId INTEGER NOT NULL, taskId INTEGER NOT NULL, subId TEXT NOT NULL, PRIMARY KEY(habitId,taskId,subId))")
 }
}

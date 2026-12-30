package com.trackermaster.core.data.repository

import androidx.room.withTransaction
import com.trackermaster.core.database.*
import com.trackermaster.core.data.mapper.*
import com.trackermaster.core.data.progress.toDomain
import com.trackermaster.core.domain.model.*
import kotlinx.coroutines.flow.*
import java.time.LocalDate
import javax.inject.Inject
import javax.inject.Singleton

fun Task.linkedCompletion(subId:String):Long? = if(subId.isEmpty()) completedAtEpoch.takeIf { completed }
    else subtasks.firstOrNull { it.stableId==subId && it.completed }?.completedAtEpoch

internal object LinkedHabitProgress {
 suspend fun reconcile(db:TrackermasterDatabase,taskId:Long,epochs:List<Long>) {
    val links=db.habitDetailDao().allLinks()
    links.filter { it.taskId==taskId }.map { it.habitId }.distinct().forEach { id ->
       epochs.map { it.toLocalDate() }.distinct().forEach { date -> recalculate(db,id,date,links.filter { it.habitId==id }) }
    }
 }
 suspend fun recalculate(db:TrackermasterDatabase,id:Long,date:LocalDate,links:List<HabitTaskLink>,configure:Boolean=false) {
    val habit=db.habitDao().getById(id)?.toDomain() ?: return
    val history=db.progressDao().history(id).map { it.toDomain() }
    val version=com.trackermaster.core.domain.habits.HabitProgressRules.versionOn(habit,date,history)
    if (!com.trackermaster.core.domain.habits.HabitProgressRules.isDue(habit,date,version)) return
    if(habit.creationDateKnown && date.toEpochDay()<habit.createdEpochDay) return
    val count=links.distinct().count { link -> db.taskDao().taskById(link.taskId)?.toDomain()?.linkedCompletion(link.subId)?.toLocalDate()==date }
    val dao=db.habitLogDao()
    val existing=dao.getForDate(id,date.toEpochMilli())
    if(count==0 && existing?.completionSource!="linked_tasks" && !configure) return
    if(count==0) { if(existing!=null && (existing.completionSource=="linked_tasks" || existing.completed || existing.value>0)) dao.delete(existing); return }
    val log=HabitLog(id=existing?.id ?: 0,habitId=id,date=date,value=count,completed=count>=3,
      progressTypeAtLog=ProgressType.COUNTER,targetCountAtLog=3,completionSource="linked_tasks").toEntity()
    if(existing==null) dao.insert(log) else dao.update(log)
 }
}

@Singleton
class HabitDetailRepository @Inject constructor(private val db:TrackermasterDatabase) {
 private val dao get()=db.habitDetailDao()
 fun steps(id:Long)=dao.steps(id)
 fun marks(date:LocalDate)=dao.marks(date.toEpochDay())
 fun note(id:Long)=dao.note(id)
 fun links(id:Long)=dao.links(id)
 fun tasks()=db.taskDao().observeTasks().map { rows -> rows.map { it.toDomain() } }
 suspend fun saveStep(step:HabitDetailStep)=dao.saveStep(step)
 suspend fun deleteStep(step:HabitDetailStep)=dao.saveStep(step.copy(retiredDay=LocalDate.now().toEpochDay()))
 suspend fun reorder(steps:List<HabitDetailStep>)=db.withTransaction { steps.forEachIndexed { i,s -> dao.saveStep(s.copy(position=i)) } }
 suspend fun mark(step:String,date:LocalDate,checked:Boolean) {
    val mark=HabitDetailMark(step,date.toEpochDay())
    if(checked) dao.mark(mark) else dao.unmark(mark)
 }
 suspend fun note(id:Long,text:String)=dao.saveNote(HabitDetailNote(id,text))
 suspend fun link(link:HabitTaskLink,checked:Boolean,date:LocalDate)=db.withTransaction {
    if(checked) dao.link(link) else dao.unlink(link)
    LinkedHabitProgress.recalculate(db,link.habitId,date,dao.allLinks().filter { it.habitId==link.habitId },configure=true)
 }
}

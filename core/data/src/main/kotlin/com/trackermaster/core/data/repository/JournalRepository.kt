package com.trackermaster.core.data.repository

import androidx.room.withTransaction
import com.trackermaster.core.data.insights.LifeJson
import com.trackermaster.core.data.mapper.*
import com.trackermaster.core.data.progress.*
import com.trackermaster.core.database.*
import com.trackermaster.core.database.dao.JournalDao
import com.trackermaster.core.database.entity.*
import com.trackermaster.core.domain.HabitScheduleLogic
import com.trackermaster.core.domain.habits.HabitProgressRules
import com.trackermaster.core.domain.model.*
import kotlinx.coroutines.flow.*
import java.time.*
import javax.inject.*
import org.json.JSONArray
import org.json.JSONObject
import java.util.Base64

data class JournalRevision(val id: Long,val savedAt: Long,val entry: JournalEntry)
data class JournalTemplate(val id: Long = 0, val name: String, val fields: List<String>, val habitId: Long? = null)
data class JournalTemplateDraft(val templateId: Long, val fields: List<String>, val answers: List<String>, val entry: JournalEntry)
private fun encodeFields(values: List<String>) = JSONArray(values).toString()
private fun decodeFields(raw: String): List<String> = JSONArray(raw).let { array -> (0 until array.length()).map { array.getString(it) } }
private const val TEMPLATE_MARKER = "<!--journal-template:"
private fun templatePayload(fields: List<String>, answers: List<String>): String {
    val json = JSONObject().put("fields", JSONArray(fields)).put("answers", JSONArray(answers)).toString()
    return TEMPLATE_MARKER + Base64.getEncoder().encodeToString(json.toByteArray(Charsets.UTF_8)) + "-->"
}
private fun templateSnapshot(body: String, fieldsJson: String, answersJson: String): Pair<List<String>, List<String>> =
    runCatching {
        require(body.startsWith(TEMPLATE_MARKER))
        val end = body.indexOf("-->", TEMPLATE_MARKER.length)
        val json = JSONObject(String(Base64.getDecoder().decode(body.substring(TEMPLATE_MARKER.length, end)), Charsets.UTF_8))
        decodeFields(json.getJSONArray("fields").toString()) to decodeFields(json.getJSONArray("answers").toString())
    }.getOrElse { decodeFields(fieldsJson) to decodeFields(answersJson) }
@Singleton
class JournalRepository @Inject constructor(private val journalDao: JournalDao,private val db: TrackermasterDatabase,private val clock: ProgressClock) {
    private val life get()=db.lifeDao()
    fun observeAllEntries(): Flow<List<JournalEntry>> = combine(journalDao.observeEntries(),journalDao.observeAllAttachments()) { entries,attachments ->
        entries.map { e -> e.toDomain().copy(attachments=attachments.filter { it.entryId==e.id }.map { it.toDomain() }) }
    }
    fun observeEntries() = observeAllEntries().map { entries -> entries.filter { it.deletedAt==null }.sortedByDescending { it.contentDate } }
    fun versions(id: Long) = life.versions(id).map { rows -> rows.map { JournalRevision(it.id,it.savedAt,LifeJson.journal(it.payload)) } }
    private suspend fun read(id: Long) = journalDao.getById(id)?.toDomain()?.let { e -> e.copy(attachments=journalDao.getAttachments(id).map { it.toDomain() }) }
    fun observeTemplates() = db.journalEventsDao().observeTemplates().map { rows -> rows.map { JournalTemplate(it.id, it.name, decodeFields(it.fieldsJson), it.habitId) } }
    suspend fun saveTemplate(value: JournalTemplate): Long {
        require(value.name.isNotBlank() && value.fields.isNotEmpty() && value.fields.all { it.isNotBlank() })
        return db.journalEventsDao().saveTemplate(JournalTemplateEntity(value.id, value.name.trim(), encodeFields(value.fields), value.habitId))
    }
    suspend fun deleteTemplate(id: Long) = db.journalEventsDao().deleteTemplate(id)
    suspend fun templateDraft(templateId: Long, date: LocalDate): JournalTemplateDraft = db.withTransaction {
        val dao = db.journalEventsDao()
        val template = requireNotNull(dao.template(templateId))
        val existing = dao.templateEntry(templateId, date.toEpochDay())
        if (existing != null) {
            val entry = requireNotNull(read(existing.entryId))
            require(entry.deletedAt == null) { "La entrada de esta fecha está en la papelera; recupérala para editarla." }
            val (fields, answers) = templateSnapshot(entry.richTextHtml, existing.fieldsJson, existing.answersJson)
            JournalTemplateDraft(templateId, fields, answers, entry)
        } else {
            require(!template.deleted)
            val fields = decodeFields(template.fieldsJson)
            val now = LocalDateTime.ofInstant(Instant.ofEpochMilli(clock.wallMs()), clock.zone())
            JournalTemplateDraft(templateId, fields, List(fields.size) { "" },
                JournalEntry(title=template.name, richTextHtml="", createdAt=now, updatedAt=now, contentDate=date, habitId=template.habitId))
        }
    }
    suspend fun templateDraftForEntry(id: Long): JournalTemplateDraft? {
        val mapping = db.journalEventsDao().templateEntryById(id) ?: return null
        val entry = read(id) ?: return null
        val (fields, answers) = templateSnapshot(entry.richTextHtml, mapping.fieldsJson, mapping.answersJson)
        return JournalTemplateDraft(mapping.templateId, fields, answers, entry)
    }
    suspend fun saveTemplateDraft(draft: JournalTemplateDraft): Long = db.withTransaction {
        require(draft.fields.isNotEmpty() && draft.answers.size == draft.fields.size)
        val body = templatePayload(draft.fields, draft.answers) + draft.fields.zip(draft.answers).joinToString("\n\n") { (field, answer) -> "$field\n$answer" }
        saveInternal(draft.entry.copy(richTextHtml=body), draft)
    }

    suspend fun save(entry: JournalEntry): Long = db.withTransaction { saveInternal(entry, null) }
    private suspend fun saveInternal(entry: JournalEntry, draft: JournalTemplateDraft?): Long {
        require(entry.kind in listOf("PERSONAL","DREAM") && entry.contribution in 1..1440)
        val dao = db.journalEventsDao()
        val previousMapping = if (entry.id != 0L) dao.templateEntryById(entry.id) else null
        val templateId = draft?.templateId ?: previousMapping?.templateId
        if (templateId != null) {
            val conflict = dao.templateEntry(templateId, entry.contentDate.toEpochDay())
            require(conflict == null || conflict.entryId == entry.id) { "Ya existe una entrada de esta plantilla para esa fecha." }
        }
        val old=read(entry.id)
        if(old!=null && life.versions(old.id).first().isEmpty()) snapshot(old)
        val changed=entry.copy(createdAt=old?.createdAt ?: entry.createdAt,updatedAt=LocalDateTime.ofInstant(Instant.ofEpochMilli(clock.wallMs()),clock.zone()))
        val entity=changed.entity()
        val id=if(old==null) journalDao.insert(entity) else { journalDao.update(entity);entry.id }
        if (templateId != null) {
            val fields = draft?.fields?.let(::encodeFields) ?: requireNotNull(previousMapping).fieldsJson
            val answers = draft?.answers?.let(::encodeFields) ?: requireNotNull(previousMapping).answersJson
            dao.deleteTemplateEntry(id)
            dao.saveTemplateEntry(JournalTemplateEntryEntity(templateId, entry.contentDate.toEpochDay(), id, fields, answers))
        }
        life.deleteAttachments(id)
        changed.attachments.distinctBy { it.path }.forEach { journalDao.insertAttachment(it.copy(id=0,entryId=id).toEntity()) }
        updateContribution(changed.copy(id=id),old!=null,templateId != null)
        snapshot(changed.copy(id=id))
        return id
    }
    suspend fun importEntries(entries: List<JournalEntry>, seenIds: Set<Long>) = db.withTransaction {
        val appearedSincePreview = journalDao.observeEntries().first().filter { it.id !in seenIds }
        require(entries.none { incoming -> appearedSincePreview.any { existing ->
            existing.contentEpochDay == incoming.contentDate.toEpochDay() && existing.richTextHtml == incoming.richTextHtml
        } }) { "Apareció una posible coincidencia desde la vista previa. Revisa el archivo de nuevo." }
        entries.forEach { save(it) }
    }
    suspend fun trash(id: Long) { read(id)?.let { save(it.copy(deletedAt=clock.wallMs())) } }
    suspend fun recover(id: Long) { read(id)?.let { save(it.copy(deletedAt=null)) } }
    suspend fun restore(id: Long,revisionId: Long) = db.withTransaction {
        val current=requireNotNull(read(id))
        val revision=life.versions(id).first().first { it.id==revisionId }
        save(LifeJson.journal(revision.payload).copy(id=id,createdAt=current.createdAt,deletedAt=current.deletedAt))
    }
    suspend fun permanentlyDelete(id: Long) = db.withTransaction {
        val current=requireNotNull(read(id));require(current.deletedAt!=null)
        updateContribution(current.copy(deletedAt = current.deletedAt ?: clock.wallMs()), templateComplete = db.journalEventsDao().templateEntryById(id) != null)
        db.journalEventsDao().deleteTemplateEntry(id)
        life.deleteVersions(id);life.deleteAttachments(id);journalDao.getById(id)?.let { journalDao.delete(it) }
        // Files are retained: snapshots and older backups may still refer to the same paths.
    }
    private suspend fun snapshot(entry: JournalEntry) = life.saveVersion(JournalVersionEntity(entryId=entry.id,savedAt=clock.wallMs(),payload=LifeJson.journal(entry)))

    private suspend fun updateContribution(entry: JournalEntry,allowArchived: Boolean=true,templateComplete: Boolean=false) {
        val old=life.contribution(entry.id)
        val affected=mutableSetOf<Pair<Long,Long>>()
        if(old!=null) affected+=old.habitId to old.day
        val before=affected.associateWith { (habit,day) -> life.contributions(habit,day) }.toMutableMap()
        life.deleteContribution(entry.id)
        if(entry.deletedAt==null && entry.habitId!=null) {
            // A deleted habit must not prevent recovering the entry and its complete history.
            val habit=db.habitDao().getById(requireNotNull(entry.habitId))?.toDomain()
            if(habit!=null) {
            val v=HabitProgressRules.versionOn(habit,entry.contentDate,db.progressDao().history(habit.id).map { it.toDomain() })
            require(!habit.archived || allowArchived) { "Selecciona un hábito activo" }
            if(templateComplete || (v.progressType!=ProgressType.CHECKLIST && HabitProgressRules.isDue(habit,entry.contentDate,v))) {
                val key=habit.id to entry.contentDate.toEpochDay()
                if(key !in before) before[key]=life.contributions(key.first,key.second)
                affected+=key
                val timed=v.progressType in listOf(ProgressType.TIMER,ProgressType.STOPWATCH)
                life.saveContribution(JournalContributionEntity(entry.id,habit.id,key.second,
                    if(templateComplete || timed) 0 else entry.contribution,
                    if(templateComplete || !timed) 0 else entry.contribution*60_000L, markComplete=templateComplete))
            }
            }
        }
        for((habitId,day) in affected) {
            val habit=db.habitDao().getById(habitId)?.toDomain() ?: continue
            val date=LocalDate.ofEpochDay(day)
            val v=HabitProgressRules.versionOn(habit,date,db.progressDao().history(habitId).map { it.toDomain() })
            val existing=db.habitLogDao().getForDate(habitId,date.toEpochMilli())?.toDomain()
            val prior=before[habitId to day].orEmpty();val after=life.contributions(habitId,day)
            val base=existing ?: HabitLog(habitId=habitId,date=date,progressTypeAtLog=v.progressType,targetCountAtLog=v.targetCount,targetDurationMsAtLog=v.targetDurationMs,checklistSizeAtLog=v.checklistSize)
            val count=(base.value-prior.sumOf { it.count }).coerceAtLeast(0)+after.sumOf { it.count }
            val duration=(base.durationMs-prior.sumOf { it.durationMs }).coerceAtLeast(0)+after.sumOf { it.durationMs }
            val independent=base.completed && base.completionSource!="journal"
            val changed=base.copy(value=count,durationMs=duration,completed=independent)
            val complete=independent || after.any { it.markComplete } || if(v.progressType==ProgressType.CHECKBOX) after.isNotEmpty() else HabitProgressRules.progress(changed,v)>=1.0
            val result=changed.copy(completed=complete,completionSource=if(independent || (!complete && base.completionSource == "manual_uncomplete")) base.completionSource else "journal")
            if(existing==null) db.habitLogDao().insert(result.toEntity()) else db.habitLogDao().update(result.toEntity())
        }
    }
    fun writingStreak() = observeEntries().map { HabitScheduleLogic.journalWritingStreak(it.map { e -> e.contentDate }) }
}
private fun JournalEntry.entity() = JournalEntryEntity(id,title,richTextHtml,createdAt.toEpochMilli(),updatedAt.toEpochMilli(),moodLevel,
    kind,contentDate.toEpochDay(),tags,emotions,lucid,habitId,contribution,deletedAt)

package com.trackermaster.core.data.sync

import android.database.Cursor
import androidx.room.withTransaction
import com.trackermaster.core.data.repository.LinkedHabitProgress
import com.trackermaster.core.database.CloudSyncSchema
import com.trackermaster.core.database.TrackermasterDatabase
import com.trackermaster.core.domain.model.TaskDependencies
import com.trackermaster.core.domain.model.TaskStepIdentity
import java.security.MessageDigest
import javax.inject.Inject
import javax.inject.Singleton

data class PendingRecord(val sequence: Long, val kind: String, val key: String)
data class SyncIdentity(val datasetId: String, val ownerUid: String, val lastCompletedAt: Long)

@Singleton
class CloudSyncStore @Inject constructor(private val room: TrackermasterDatabase) {
    private val db get() = room.openHelper.writableDatabase
    fun identity(): SyncIdentity = db.query("SELECT datasetId,ownerUid,lastCompletedAt FROM cloud_sync_state WHERE id=1").use {
        check(it.moveToFirst()); SyncIdentity(it.getString(0), it.getString(1), it.getLong(2))
    }
    fun pendingCount(): Int = db.query("SELECT COUNT(*) FROM cloud_sync_outbox").use { it.moveToFirst(); it.getInt(0) }
    fun onlyTimerUpdates(): Boolean = db.query("""
        SELECT EXISTS(SELECT 1 FROM cloud_sync_outbox WHERE tableName='focus_sessions')
          AND NOT EXISTS(SELECT 1 FROM cloud_sync_outbox WHERE tableName NOT IN ('focus_sessions','habit_logs'))
          AND NOT EXISTS(SELECT 1 FROM cloud_sync_outbox q
            LEFT JOIN focus_sessions f ON q.recordKey=hex(CAST(f.id AS BLOB))
            WHERE q.tableName='focus_sessions' AND (f.id IS NULL OR f.completed=1 OR f.completedAtEpoch IS NOT NULL))
    """).use { it.moveToFirst(); it.getInt(0) == 1 }

    // Bound the number of different documents, not the number of timer ticks.
    fun uploadPage(): List<PendingRecord> {
        val page = pending()
        if (page.all { it.kind == "habit_logs" }) return page
        val keys = mutableSetOf<Pair<String,String>>()
        return page.takeWhile { keys.add(it.kind to it.key); keys.size <= 10 }
    }
    fun bindOwner(uid: String) {
        val current = identity()
        check(current.ownerUid.isEmpty() || current.ownerUid == uid) { "Esta base está vinculada a otra cuenta." }
        if (current.ownerUid == uid) return
        db.execSQL("UPDATE cloud_sync_state SET ownerUid=? WHERE id=1", arrayOf(uid))
    }
    fun pending(): List<PendingRecord> = db.query("SELECT sequence,tableName,recordKey FROM cloud_sync_outbox ORDER BY sequence LIMIT 50").use { cursor ->
        buildList { while (cursor.moveToNext()) add(PendingRecord(cursor.getLong(0), cursor.getString(1), cursor.getString(2))) }
    }
    fun acknowledge(records: List<PendingRecord>) {
        // Delete precisely what was acknowledged: concurrent edits have different sequences.
        db.beginTransaction()
        try {
            records.forEach {
                db.execSQL("INSERT OR REPLACE INTO cloud_record_versions(recordId,revision) VALUES (?,?)", arrayOf(documentId(it.kind, it.key), it.sequence))
                db.execSQL("DELETE FROM cloud_sync_outbox WHERE sequence=?", arrayOf(it.sequence))
            }
            db.setTransactionSuccessful()
        } finally { db.endTransaction() }
    }
    fun complete(at: Long) { db.execSQL("UPDATE cloud_sync_state SET lastCompletedAt=? WHERE id=1", arrayOf(at)) }

    suspend fun plannerStepIds(): Map<String, String> = buildMap {
        for (task in room.taskDao().allTasks()) {
            if (task.subtasksJson.isEmpty()) continue
            val records = TaskStepIdentity.persistMissingIds(task.subtasksJson).split(TaskStepIdentity.RECORD_SEPARATOR)
            records.forEachIndexed { index, record ->
                val stepId = record.split(TaskStepIdentity.FIELD_SEPARATOR).getOrNull(3)
                if (stepId != null && TaskStepIdentity.canShare(stepId)) put("${task.id}_$index", stepId)
            }
        }
    }

    suspend fun applyTaskRequest(operation: String, action: String, activity: String, title: String, revision: Long): String = room.withTransaction {
        val receipt = "plan/${identity().datasetId}/$operation"
        db.query("SELECT state FROM assistant_commands WHERE id=?", arrayOf(receipt)).use {
            if (it.moveToFirst()) return@withTransaction it.getString(0)
        }
        val clean = title.replace('\u001e', ' ').replace('\u001f', ' ').trim()
        val applied = when (action) {
            "create" -> if (clean.isBlank()) false else {
                db.execSQL("INSERT INTO tasks(title,completed,createdAtEpoch,subtasksJson,archived) VALUES (?,0,?,'',0)",
                    arrayOf(clean, System.currentTimeMillis()))
                true
            }
            "complete", "reopen", "step", "edit" -> changeTask(action, activity, clean, revision)
            else -> false
        }
        val result = if (applied) "applied" else "conflict"
        db.execSQL("INSERT INTO assistant_commands(id,state,effectiveDay) VALUES (?,?,?)",
            arrayOf(receipt, result, java.time.LocalDate.now().toString()))
        result
    }

    private suspend fun changeTask(action: String, activity: String, title: String, revision: Long): Boolean {
        val id = activity.substringBefore('_').toLongOrNull() ?: return false
        val (key, raw) = db.query("SELECT ${CloudSyncSchema.keyExpression("tasks")},subtasksJson FROM tasks WHERE id=? AND archived=0 AND cancelledAtEpoch IS NULL",
            arrayOf(id)).use { if (!it.moveToFirst()) return false else it.getString(0) to it.getString(1) }
        val current = db.query("SELECT revision FROM cloud_record_versions WHERE recordId=?",
            arrayOf(documentId("tasks", key))).use { it.moveToFirst() && it.getLong(0) == revision }
        if (!current || db.query("SELECT 1 FROM cloud_sync_outbox WHERE tableName='tasks' AND recordKey=? LIMIT 1",
                arrayOf(key)).use { it.moveToFirst() }) return false
        val edit = if (action == "edit") runCatching { org.json.JSONObject(title) }.getOrNull() ?: return false else null
        val stableStep = if (edit?.has("completed") == true) {
            edit.optString("stepId").takeIf(TaskStepIdentity::canShare) ?: return false
        } else null
        if (edit != null && stableStep == null) return applyTaskDetails(id, raw, edit)
        val done = if (stableStep != null) edit?.opt("completed") as? Boolean ?: return false else action == "complete"
        val now = System.currentTimeMillis()
        if (action == "step" || '_' in activity || stableStep != null) {
            val steps = if (raw.isEmpty()) mutableListOf() else TaskStepIdentity.persistMissingIds(raw).split('\u001e').toMutableList()
            var oldCompletion: Long? = null
            var newCompletion: Long? = null
            if (action == "step") {
                if (title.isBlank() || '_' in activity) return false
                steps.add(listOf(title, "false", "", java.util.UUID.randomUUID().toString()).joinToString("\u001f"))
            } else {
                val reference = activity.substringAfter('_')
                val index = when {
                    stableStep != null -> stepIndex(steps, stableStep)
                    reference.startsWith("s") -> stepIndex(steps, reference.drop(1))
                    else -> reference.toIntOrNull() ?: return false
                }
                if (index !in steps.indices) return false
                val fields = steps[index].split('\u001f').toMutableList()
                if (fields[0].isBlank()) return false
                while (fields.size < 5) fields.add("")
                oldCompletion = fields[4].toLongOrNull()
                if (fields[1].toBoolean() == done) return true
                newCompletion = now.takeIf { done }
                fields[1] = done.toString()
                fields[4] = newCompletion?.toString().orEmpty()
                steps[index] = fields.joinToString("\u001f")
            }
            db.execSQL("UPDATE tasks SET subtasksJson=? WHERE id=?", arrayOf(steps.joinToString("\u001e"), id))
            LinkedHabitProgress.reconcile(room, id, listOfNotNull(oldCompletion, newCompletion))
        } else {
            val old = room.taskDao().taskById(id) ?: return false
            if (old.completed == done) return true
            val completion = now.takeIf { done }
            room.taskDao().setCompletion(id, done, completion)
            LinkedHabitProgress.reconcile(room, id, listOfNotNull(old.completedAtEpoch, completion))
        }
        return true
    }

    private fun stepIndex(steps: List<String>, stableId: String): Int =
        steps.indexOfFirst { it.split('\u001f').getOrNull(3) == stableId }

    private suspend fun applyTaskDetails(id: Long, subtasks: String, value: org.json.JSONObject): Boolean {
        if (value.has("stepId")) {
            val stableId = value.optString("stepId").takeIf(String::isNotBlank) ?: return false
            if (!value.has("estimate")) return false
            val estimate = readInteger(value, "estimate", 1440)
            if (estimate == null && !value.isNull("estimate")) return false
            val steps = TaskStepIdentity.persistMissingIds(subtasks).split('\u001e').toMutableList()
            val index = stepIndex(steps, stableId)
            if (index < 0) return false
            val fields = steps[index].split('\u001f').toMutableList()
            while (fields.size < 6) fields.add("")
            fields[5] = estimate?.toString().orEmpty()
            steps[index] = fields.joinToString("\u001f")
            db.execSQL("UPDATE tasks SET subtasksJson=? WHERE id=?", arrayOf(steps.joinToString("\u001e"), id))
            return true
        }
        if (value.has("prerequisites")) {
            val items = value.optJSONArray("prerequisites") ?: return false
            if (items.length() > TaskDependencies.LIMIT) return false
            val ids = (0 until items.length()).map { index ->
                (items.opt(index) as? String)?.toLongOrNull()?.takeIf { it > 0 } ?: return false
            }
            val dao = room.taskDao()
            val graph = dao.allTasks().associate { it.id to TaskDependencies.decode(it.prerequisiteIds) }
            if (!TaskDependencies.canSet(id, ids, graph)) return false
            dao.updatePrerequisites(id, ids.takeIf { it.isNotEmpty() }?.joinToString(","))
            return true
        }
        val title = value.optString("title").trim()
        val priority = value.optString("priority")
        val project = value.optString("project").trim()
        val area = value.optString("area").trim()
        val day = value.optString("due").takeIf(String::isNotBlank)
        val estimate = readInteger(value, "estimate", 1440)
        if (title.isBlank() || title.length > 250 || priority !in listOf("","Alta","Media","Baja") ||
            project.length > 80 || area.length > 80 || (estimate == null && !value.isNull("estimate")) ||
            (day != null && runCatching { java.time.LocalDate.parse(day) }.isFailure)) return false
        val impact = readInteger(value, "impact", 5)
        val importance = readInteger(value, "importance", 5)
        if (impact == null && !value.isNull("impact") || importance == null && !value.isNull("importance")) return false
        db.execSQL("UPDATE tasks SET title=?,priority=?,project=?,area=?,plannedDate=?,estimatedMinutes=?,impact=CASE WHEN ? THEN ? ELSE impact END,importance=CASE WHEN ? THEN ? ELSE importance END WHERE id=?",
            arrayOf(title,priority,project,area,day,estimate,if(value.has("impact")) 1 else 0,impact,if(value.has("importance")) 1 else 0,importance,id))
        return true
    }

    private fun readInteger(value: org.json.JSONObject, key: String, max: Int): Int? {
        val number = (value.opt(key) as? Number)?.toDouble() ?: return null
        return number.takeIf { it in 1.0..max.toDouble() && it % 1.0 == 0.0 }?.toInt()
    }

    /** Room update and receipt commit together; retries never apply a command twice. */
    fun applyTarget(commandId: String, recordId: String, recordKey: String, localId: Long,
                    expectedRevision: Long, expectedTargetMs: Long, targetMs: Long, effectiveFrom: String): String {
        require(targetMs in 300_000L..3_600_000L)
        require(documentId("habits", recordKey) == recordId)
        val today = java.time.LocalDate.now(java.time.ZoneId.of("America/Bogota"))
        val requested = java.time.LocalDate.parse(effectiveFrom)
        db.beginTransaction()
        try {
            val receipt = db.query("SELECT state,effectiveDay FROM assistant_commands WHERE id=?", arrayOf(commandId)).use {
                if (it.moveToFirst()) it.getString(0) to java.time.LocalDate.parse(it.getString(1)) else null
            }
            if (receipt != null && receipt.first != "waiting") return receipt.first
            val effective = receipt?.second ?: if (requested < today) today.plusDays(1) else requested
            if (today < effective) {
                db.execSQL("INSERT OR IGNORE INTO assistant_commands(id,state,effectiveDay) VALUES (?,'waiting',?)", arrayOf(commandId, effective.toString()))
                db.setTransactionSuccessful()
                return "waiting"
            }
            val version = db.query("SELECT revision FROM cloud_record_versions WHERE recordId=?", arrayOf(recordId)).use { if (it.moveToFirst()) it.getLong(0) else -1L }
            val pending = db.query("SELECT COUNT(*) FROM cloud_sync_outbox WHERE tableName='habits' AND recordKey=?", arrayOf(recordKey)).use { it.moveToFirst(); it.getInt(0) > 0 }
            val habit = db.query("SELECT targetDurationMs,archived,progressType FROM habits WHERE id=? AND ${CloudSyncSchema.keyExpression("habits") }=?", arrayOf(localId, recordKey)).use {
                if (it.moveToFirst()) Triple(it.getLong(0), it.getInt(1), it.getString(2)) else null
            }
            val state = if (pending || version != expectedRevision || habit == null || habit.first != expectedTargetMs || habit.second != 0 || habit.third !in listOf("TIMER", "STOPWATCH")) "conflict" else "applied"
            if (state == "applied") db.execSQL("UPDATE habits SET targetDurationMs=? WHERE id=?", arrayOf(targetMs, localId))
            db.execSQL("INSERT OR REPLACE INTO assistant_commands(id,state,effectiveDay) VALUES (?,?,?)", arrayOf(commandId, state, effective.toString()))
            db.setTransactionSuccessful()
            return state
        } finally { db.endTransaction() }
    }

    fun payload(record: PendingRecord): Map<String, Any?>? {
        check(record.kind in CloudSyncSchema.tables)
        return db.query("SELECT * FROM `${record.kind}` WHERE ${CloudSyncSchema.keyExpression(record.kind)}=?", arrayOf(record.key)).use { cursor ->
            if (!cursor.moveToFirst()) null else buildMap {
                cursor.columnNames.forEachIndexed { index, name ->
                    // Integer strings preserve Long ids and money exactly in JavaScript.
                    put(name, when (cursor.getType(index)) {
                        Cursor.FIELD_TYPE_NULL -> null
                        Cursor.FIELD_TYPE_INTEGER -> cursor.getLong(index).toString()
                        Cursor.FIELD_TYPE_FLOAT -> cursor.getDouble(index)
                        Cursor.FIELD_TYPE_STRING -> cursor.getString(index)
                        else -> error("Unsupported cloud field: $name")
                    })
                }
            }.let { SyncProjection.sanitize(record.kind, it) }
        }
    }

    companion object {
        fun documentId(kind: String, key: String): String = MessageDigest.getInstance("SHA-256")
            .digest("$kind:$key".toByteArray(Charsets.UTF_8)).joinToString("") { "%02x".format(it) }
    }
}

object SyncProjection {
    fun sanitize(kind: String, input: Map<String, Any?>): Map<String, Any?> = input.toMutableMap().apply {
        // Paths/URIs cannot be used on a PC and must not leak local filesystem information.
        listOf("path", "previewPath", "imageUri").forEach { field ->
            if (containsKey(field)) { put("${field}LocalOnly", !get(field)?.toString().isNullOrBlank()); remove(field) }
        }
        if (kind == "money_receipts") remove("draftJson") // OCR drafts may contain local file paths.
    }
    fun eventDay(kind: String, data: Map<String, Any?>): Long {
        fun value(key: String) = data[key]?.toString()?.toLongOrNull()
        val days = when (kind) {
            "transactions" -> value("dateEpochDay")
            "money_plans" -> value("nextDueEpochDay")
            "money_plan_occurrences" -> value("dueEpochDay")
            else -> null
        }
        if (days != null) return days
        val millis = listOf("dateEpoch", "timestampEpoch", "startedAtEpoch", "completedAtEpoch", "createdAtEpoch", "createdAt", "unlockedAtEpoch", "updatedAtEpoch")
            .firstNotNullOfOrNull { value(it) }
        return millis?.let { java.time.Instant.ofEpochMilli(it).atZone(java.time.ZoneId.systemDefault()).toLocalDate().toEpochDay() } ?: 0L
    }
}

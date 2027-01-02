package com.trackermaster.core.data.sync

import android.util.AtomicFile
import com.trackermaster.core.domain.model.CalendarCategory
import java.io.File
import java.security.MessageDigest
import org.json.JSONArray
import org.json.JSONObject

internal class PlannerLocal(private val folder: File) {
    private fun storage(scope: String, name: String): AtomicFile {
        val key = MessageDigest.getInstance("SHA-256").digest(scope.toByteArray())
            .joinToString("") { "%02x".format(it) }
        val directory = File(folder, key)
        directory.mkdirs()
        return AtomicFile(File(directory, "$name.json"))
    }

    @Synchronized
    fun read(scope: String, name: String): List<PlanEntry>? {
        val file = storage(scope, name)
        if (!file.baseFile.exists() && !File(file.baseFile.path + ".bak").exists()) return null
        val records = JSONArray(file.readFully().toString(Charsets.UTF_8))
        return List(records.length()) { index ->
            val record = records.getJSONObject(index)
            PlanEntry(
                day = record.getString("day"), activity = record.getString("activity"),
                title = record.getString("title"), start = record.getInt("start"), minutes = record.getInt("minutes"),
                revision = record.getLong("revision"), id = record.getString("id"),
                stepId = record.optString("stepId").takeIf(String::isNotBlank),
                localState = record.optString("localState").takeIf(String::isNotBlank)?.let { PlanLocalState.valueOf(it) },
                category = record.optString("category").takeIf(String::isNotBlank)?.let { CalendarCategory.parse(it) },
                flexible = record.takeIf { it.has("flexible") }?.optBoolean("flexible"),
                removed = record.optBoolean("removed"),
                baseRevision = record.optLong("baseRevision"),
            )
        }
    }

    @Synchronized
    fun save(scope: String, name: String, entries: List<PlanEntry>) {
        val file = storage(scope, name)
        val records = JSONArray(entries.map { entry ->
            JSONObject().put("day", entry.day).put("activity", entry.activity)
                .put("title", entry.title).put("start", entry.start).put("minutes", entry.minutes)
                .put("revision", entry.revision).put("id", entry.id).put("stepId", entry.stepId)
                .put("localState", entry.localState?.name)
                .put("category", entry.category?.stored).put("flexible", entry.flexible)
                .put("removed", entry.removed).put("baseRevision", entry.baseRevision)
        })
        val stream = file.startWrite()
        try {
            stream.write(records.toString().toByteArray(Charsets.UTF_8))
            file.finishWrite(stream)
        } catch (failure: Exception) {
            file.failWrite(stream)
            throw failure
        }
    }
}

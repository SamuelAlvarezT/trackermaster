package com.trackermaster.core.data.sync

import java.time.LocalDate
import java.util.UUID
import javax.inject.Inject
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.tasks.await
import kotlinx.coroutines.withContext

data class PlanEntry(
    val day: String,
    val activity: String = "",
    val title: String = "",
    val start: Int = -1,
    val minutes: Int = 25,
    val revision: Long = 0,
    val id: String = UUID.randomUUID().toString(),
) {
    val choice get() = start == -1
    val key get() = if (choice) "${day}_$activity" else id
}

class PlannerRepository @Inject constructor(private val cloud: CloudSyncManager) {
    fun observe(day: LocalDate) = callbackFlow<List<PlanEntry>> {
        val registration = cloud.plannerEntries().whereEqualTo("day", day.toString())
            .addSnapshotListener { snapshot, error ->
                if (error != null) {
                    close(error)
                } else if (snapshot != null) {
                    trySend(snapshot.documents.map { doc ->
                        PlanEntry(day.toString(), doc.getString("activity").orEmpty(), doc.getString("title").orEmpty(),
                            doc.getLong("start")!!.toInt(), doc.getLong("minutes")!!.toInt(),
                            doc.getLong("revision")!!, doc.id)
                    })
                }
            }
        awaitClose { registration.remove() }
    }.flowOn(Dispatchers.IO)

    suspend fun save(entry: PlanEntry, remove: Boolean) = withContext(Dispatchers.IO) {
        val ref = cloud.plannerEntries().document(entry.key)
        ref.firestore.runTransaction { transaction ->
            val previous = transaction.get(ref)
            check((previous.getLong("revision") ?: 0L) == entry.revision)
            if (remove) transaction.delete(ref)
            else transaction.set(ref, mapOf(
                "day" to entry.day, "activity" to entry.activity, "title" to entry.title,
                "start" to entry.start, "minutes" to entry.minutes, "revision" to entry.revision + 1,
                "kind" to if (entry.choice) "choice" else "block"
            ))
            Unit
        }.await()
    }
}

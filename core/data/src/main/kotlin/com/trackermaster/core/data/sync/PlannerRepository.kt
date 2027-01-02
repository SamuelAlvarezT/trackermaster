package com.trackermaster.core.data.sync

import android.content.Context
import com.google.firebase.firestore.MetadataChanges
import com.google.firebase.firestore.FirebaseFirestoreException
import com.google.firebase.firestore.DocumentSnapshot
import com.google.firebase.firestore.FieldValue
import com.google.firebase.firestore.Source
import com.trackermaster.core.domain.model.CalendarCategory
import com.trackermaster.core.domain.model.CalendarRange
import com.trackermaster.core.domain.model.CalendarRepeat
import java.time.LocalDate
import java.util.UUID
import javax.inject.Inject
import javax.inject.Singleton
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.tasks.await
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import java.io.File

data class PlanEntry(
    val day: String,
    val activity: String = "",
    val title: String = "",
    val start: Int = -1,
    val minutes: Int = 25,
    val revision: Long = 0,
    val id: String = UUID.randomUUID().toString(),
    val stepId: String? = null,
    val localState: PlanLocalState? = null,
    val category: CalendarCategory? = null,
    val flexible: Boolean? = null,
    val removed: Boolean = false,
    val baseRevision: Long = 0,
) {
    val choice get() = start == -1
    val key get() = if (choice) "${day}_$activity" else id
    val isFlexible get() = flexible ?: activity.isNotEmpty()
}

data class PlanSeries(
    val block: PlanEntry,
    val repeat: CalendarRepeat,
    val until: LocalDate? = null,
    val skipped: Set<LocalDate> = emptySet(),
) {
    fun occurs(day: LocalDate): Boolean =
        repeat.occurs(day, LocalDate.parse(block.day), until, skipped)
}

enum class PlanLocalState { PENDING, CONFLICT }

data class PlanDay(
    val day: String,
    val order: List<String> = emptyList(),
    val important: List<String> = emptyList(),
    val revision: Long = 0,
    val review: PlanReview? = null,
)

data class PlanReview(
    val completed: Int,
    val pending: Int,
    val unavailable: Int,
    val plannedMinutes: Int,
    val pendingMinutes: Int,
    val overloadMinutes: Int? = null,
)

private fun DocumentSnapshot.planIds(field: String): List<String> =
    (get(field) as? List<*>)?.filterIsInstance<String>().orEmpty()

private fun DocumentSnapshot.readReview(): PlanReview? {
    val value = get("review") as? Map<*, *> ?: return null
    return PlanReview(
        completed = (value["completed"] as? Number)?.toInt() ?: return null,
        pending = (value["pending"] as? Number)?.toInt() ?: return null,
        unavailable = (value["unavailable"] as? Number)?.toInt() ?: return null,
        plannedMinutes = (value["plannedMinutes"] as? Number)?.toInt() ?: return null,
        pendingMinutes = (value["pendingMinutes"] as? Number)?.toInt() ?: return null,
        overloadMinutes = (value["overloadMinutes"] as? Number)?.toInt(),
    )
}

private fun DocumentSnapshot.planEntry(): PlanEntry? {
    val day = getString("day") ?: return null
    val start = getLong("start")?.toInt() ?: return null
    val minutes = getLong("minutes")?.toInt() ?: return null
    val revision = getLong("revision") ?: return null
    return PlanEntry(day = day, activity = getString("activity").orEmpty(), title = getString("title").orEmpty(),
        start = start, minutes = minutes, revision = revision, id = id, stepId = getString("stepId"),
        category = getString("category")?.let { CalendarCategory.parse(it) }, flexible = getBoolean("flexible"))
}

private const val REMOVED_CHOICE = "removed_choice"

private fun DocumentSnapshot.removedChoice(): PlanEntry? {
    if (getString("kind") != REMOVED_CHOICE) return null
    val day = getString("day") ?: return null
    val revision = getLong("revision") ?: return null
    val activity = id.removePrefix("${day}_")
    return PlanEntry(day = day, activity = activity, revision = revision, id = id, removed = true)
}

private fun DocumentSnapshot.choiceBaseRevision(): Long? = when {
    !exists() -> 0
    getString("kind") == REMOVED_CHOICE -> getLong("revision")
    else -> null
}

internal fun PlanEntry.removalFields() = mapOf(
    "kind" to REMOVED_CHOICE, "day" to day, "revision" to revision + 1,
)

internal fun PlanEntry.matchesStoredVersion(kind: String?, storedRevision: Long?): Boolean =
    storedRevision == revision && kind == (if (choice) "choice" else "block")

private fun PlanEntry.cloudFields(nextRevision: Long, storedStep: String?) = buildMap<String, Any> {
    put("day", day)
    put("activity", activity)
    put("title", title)
    put("start", start)
    put("minutes", minutes)
    put("revision", nextRevision)
    put("kind", if (choice) "choice" else "block")
    if (storedStep != null) put("stepId", storedStep)
    if (!choice) {
        category?.let { put("category", it.stored) }
        flexible?.let { put("flexible", it) }
    }
}

@Singleton
class PlannerRepository @Inject constructor(
    private val cloud: CloudSyncManager,
    @ApplicationContext context: Context,
) {
    private val local = PlannerLocal(File(context.noBackupFilesDir, "planner"))
    private val outbox = Mutex()
    private val localChanges = MutableStateFlow(0)
    private data class Snapshot(val entries: List<PlanEntry>, val fromCache: Boolean)
    private fun dayDocument(day: String) =
        checkNotNull(cloud.plannerEntries().parent).collection("days").document(day)

    private fun seriesCollection() =
        checkNotNull(cloud.plannerEntries().parent).collection("calendar_series")

    private fun reschedulesCollection() =
        checkNotNull(cloud.plannerEntries().parent).collection("reschedules")

    fun observeReschedules(range: CalendarRange) = callbackFlow<Int> {
        val registration = reschedulesCollection().whereGreaterThanOrEqualTo("day", range.start.toString())
            .whereLessThan("day", range.endExclusive.toString()).addSnapshotListener(MetadataChanges.INCLUDE) { snapshot, error ->
                if (error != null) close(error)
                else if (snapshot != null && !snapshot.metadata.isFromCache) trySend(snapshot.size())
            }
        awaitClose { registration.remove() }
    }.flowOn(Dispatchers.IO)

    fun observeReviews(range: CalendarRange) = callbackFlow<List<PlanReview>> {
        val days = dayDocument(range.start.toString()).parent
        val registration = days.whereGreaterThanOrEqualTo("day", range.start.toString())
            .whereLessThan("day", range.endExclusive.toString()).addSnapshotListener { snapshot, error ->
                if (error != null) close(error)
                else if (snapshot != null) trySend(snapshot.documents.mapNotNull { it.readReview() })
            }
        awaitClose { registration.remove() }
    }.flowOn(Dispatchers.IO)

    fun observeCalendar(range: CalendarRange) = callbackFlow<List<PlanEntry>> {
        val registration = cloud.plannerEntries().whereGreaterThanOrEqualTo("day", range.start.toString())
            .whereLessThan("day", range.endExclusive.toString())
            .addSnapshotListener { snapshot, error ->
                if (error != null) close(error)
                else if (snapshot != null) trySend(snapshot.documents.mapNotNull { it.planEntry() }.filterNot { it.choice })
            }
        awaitClose { registration.remove() }
    }.flowOn(Dispatchers.IO)

    suspend fun loadCalendarDay(day: LocalDate): List<PlanEntry> = withContext(Dispatchers.IO) {
        cloud.plannerEntries().whereEqualTo("day", day.toString()).get(Source.SERVER).await().documents
            .mapNotNull { it.planEntry() }.filterNot { it.choice }
    }

    fun observeSeries() = callbackFlow<List<PlanSeries>> {
        val registration = seriesCollection().addSnapshotListener { snapshot, error ->
            if (error != null) close(error)
            else if (snapshot != null) trySend(snapshot.documents.mapNotNull { doc ->
                val block = doc.planEntry() ?: return@mapNotNull null
                if (runCatching { LocalDate.parse(block.day) }.isFailure) return@mapNotNull null
                val repeat = CalendarRepeat.parse(doc.getString("repeat")) ?: return@mapNotNull null
                val until = doc.getString("until")?.let { runCatching { LocalDate.parse(it) }.getOrNull() }
                val skipped = doc.planIds("skipped").mapNotNull { runCatching { LocalDate.parse(it) }.getOrNull() }.toSet()
                PlanSeries(block, repeat, until, skipped)
            })
        }
        awaitClose { registration.remove() }
    }.flowOn(Dispatchers.IO)

    suspend fun saveSeries(series: PlanSeries, original: PlanEntry? = null) = withContext(Dispatchers.IO) {
        val block = series.block
        require(!block.choice && (series.until == null || series.until >= LocalDate.parse(block.day)))
        val ref = seriesCollection().document(block.id)
        val originalRef = original?.let { cloud.plannerEntries().document(it.key) }
        ref.firestore.runTransaction { tx ->
            val prior = tx.get(ref)
            val ordinary = originalRef?.let { tx.get(it) }
            check((prior.getLong("revision") ?: 0L) == block.revision)
            if (original != null) check(block.revision == 0L && ordinary?.getLong("revision") == original.revision)
            tx.set(ref, block.cloudFields(block.revision + 1, prior.getString("stepId") ?: block.stepId) +
                mapOf("repeat" to series.repeat.stored, "until" to series.until?.toString(),
                    "skipped" to series.skipped.sorted().map(LocalDate::toString)))
            if (originalRef != null) tx.delete(originalRef)
            Unit
        }.await()
    }

    suspend fun endSeries(series: PlanSeries, occurrence: LocalDate) = withContext(Dispatchers.IO) {
        require(series.occurs(occurrence))
        if (occurrence > LocalDate.parse(series.block.day)) {
            saveSeries(series.copy(until = occurrence.minusDays(1)))
        } else {
            val ref = seriesCollection().document(series.block.id)
            ref.firestore.runTransaction { tx ->
                check(tx.get(ref).getLong("revision") == series.block.revision)
                tx.delete(ref)
                Unit
            }.await()
        }
    }

    suspend fun changeOccurrence(series: PlanSeries, date: LocalDate, replacement: PlanEntry?) = withContext(Dispatchers.IO) {
        require(series.occurs(date))
        val ref = seriesCollection().document(series.block.id)
        val entry = cloud.plannerEntries().document("occ-${series.block.id}-$date")
        ref.firestore.runTransaction { tx ->
            val current = tx.get(ref)
            check(current.getLong("revision") == series.block.revision)
            if (replacement != null) check(!tx.get(entry).exists())
            tx.update(ref, mapOf("revision" to series.block.revision + 1,
                "skipped" to (series.skipped + date).sorted().map(LocalDate::toString)))
            if (replacement != null) tx.set(entry, replacement.cloudFields(1, current.getString("stepId") ?: replacement.stepId))
            Unit
        }.await()
    }

    fun observeDay(day: LocalDate) = callbackFlow<PlanDay> {
        val registration = dayDocument(day.toString()).addSnapshotListener { snapshot, error ->
            if (error != null) close(error)
            else if (snapshot != null) trySend(PlanDay(
                day = day.toString(),
                order = snapshot.planIds("order"),
                important = snapshot.planIds("important"),
                revision = snapshot.getLong("revision") ?: 0,
                review = snapshot.readReview(),
            ))
        }
        awaitClose { registration.remove() }
    }.flowOn(Dispatchers.IO)

    suspend fun saveDay(day: PlanDay) = withContext(Dispatchers.IO) {
        val ref = dayDocument(day.day)
        ref.firestore.runTransaction { transaction ->
            val previous = transaction.get(ref)
            check((previous.getLong("revision") ?: 0L) == day.revision)
            check(previous.get("review") == null)
            transaction.set(ref, mapOf(
                "day" to day.day, "order" to day.order, "important" to day.important,
                "revision" to day.revision + 1,
            ))
            Unit
        }.await()
    }

    suspend fun saveReview(day: PlanDay, choices: List<PlanEntry>, review: PlanReview?) = withContext(Dispatchers.IO) {
        val ref = dayDocument(day.day)
        val entries = cloud.plannerEntries()
        ref.firestore.runTransaction { transaction ->
            val previous = transaction.get(ref)
            check((previous.getLong("revision") ?: 0L) == day.revision)
            if (review != null) {
                for (choice in choices) {
                    check(choice.day == day.day && choice.choice)
                    val latest = transaction.get(entries.document(choice.key))
                    check(choice.matchesStoredVersion(latest.getString("kind"), latest.getLong("revision")))
                }
            }
            val summary = review?.let {
                mapOf("completed" to it.completed, "pending" to it.pending, "unavailable" to it.unavailable,
                    "plannedMinutes" to it.plannedMinutes, "pendingMinutes" to it.pendingMinutes,
                    "closedAt" to FieldValue.serverTimestamp()) +
                    (it.overloadMinutes?.let { minutes -> mapOf("overloadMinutes" to minutes) } ?: emptyMap())
            }
            transaction.set(ref, mapOf(
                "day" to day.day, "order" to previous.planIds("order"), "important" to previous.planIds("important"),
                "revision" to day.revision + 1, "review" to summary,
            ))
            Unit
        }.await()
    }

    suspend fun moveChoice(entry: PlanEntry, day: LocalDate) = withContext(Dispatchers.IO) {
        require(entry.choice && entry.day != day.toString() && entry.revision > 0)
        val target = entry.copy(day = day.toString())
        val entries = cloud.plannerEntries()
        val sourceRef = entries.document(entry.key)
        val targetRef = entries.document(target.key)
        val oldDayRef = dayDocument(entry.day)
        val newDayRef = dayDocument(target.day)
        val rescheduleRef = reschedulesCollection().document()
        entries.firestore.runTransaction { transaction ->
            val source = transaction.get(sourceRef)
            val destination = transaction.get(targetRef)
            val oldDay = transaction.get(oldDayRef)
            val newDay = transaction.get(newDayRef)
            check(entry.matchesStoredVersion(source.getString("kind"), source.getLong("revision")))
            val targetRevision = checkNotNull(destination.choiceBaseRevision()) { "CHOICE_ALREADY_EXISTS" }
            check(oldDay.get("review") == null && newDay.get("review") == null) { "DAY_CLOSED" }
            transaction.set(targetRef, buildMap<String, Any> {
                put("day", target.day)
                put("kind", "choice")
                put("activity", entry.activity)
                put("title", "")
                put("start", -1)
                put("minutes", entry.minutes)
                put("revision", targetRevision + 1)
                (source.getString("stepId") ?: entry.stepId)?.let { put("stepId", it) }
            })
            transaction.set(sourceRef, entry.removalFields())
            transaction.set(rescheduleRef, mapOf("day" to entry.day, "destination" to target.day,
                "activity" to entry.activity, "createdAt" to FieldValue.serverTimestamp()))
            val oldOrder = oldDay.planIds("order")
            val oldImportant = oldDay.planIds("important")
            if (entry.key in oldOrder || entry.key in oldImportant) {
                transaction.update(oldDayRef, mapOf(
                    "order" to oldOrder - entry.key, "important" to oldImportant - entry.key,
                    "revision" to checkNotNull(oldDay.getLong("revision")) + 1,
                ))
            }
            if (entry.key in oldImportant) {
                val newImportant = (newDay.planIds("important") + target.key).distinct()
                transaction.set(newDayRef, mapOf(
                    "day" to target.day, "order" to newDay.planIds("order"), "important" to newImportant,
                    "revision" to ((newDay.getLong("revision") ?: 0L) + 1),
                ))
            }
            Unit
        }.await()
    }

    fun observe(day: LocalDate) = flow {
        val entries = cloud.plannerEntries()
        val scope = entries.path
        val cache = "day-$day"
        val updates = callbackFlow<Snapshot> {
            trySend(Snapshot(emptyList(), fromCache = true))
            val registration = entries.whereEqualTo("day", day.toString())
                .addSnapshotListener(MetadataChanges.INCLUDE) { snapshot, error ->
                if (error != null) {
                    close(error)
                } else if (snapshot != null) {
                    val dayEntries = snapshot.documents.mapNotNull { it.planEntry() ?: it.removedChoice() }
                    trySend(Snapshot(dayEntries, snapshot.metadata.isFromCache))
                }
            }
            awaitClose { registration.remove() }
        }
        emitAll(combine(updates, localChanges) { snapshot, _ ->
            val server = if (snapshot.fromCache) local.read(scope, cache) ?: snapshot.entries
                else snapshot.entries.also { local.save(scope, cache, it) }
            val visible = server.filterNot { it.removed }.associateBy { it.key }.toMutableMap()
            for (choice in local.read(scope, "outbox").orEmpty().filter { it.day == day.toString() }) {
                val existing = visible[choice.key]
                if (existing == null) visible[choice.key] = choice
                else if (choice.localState == PlanLocalState.CONFLICT) {
                    visible[choice.key] = existing.copy(localState = PlanLocalState.CONFLICT)
                }
            }
            visible.values.toList()
        })
    }.flowOn(Dispatchers.IO)

    suspend fun enqueueChoice(entry: PlanEntry) = withContext(Dispatchers.IO) {
        require(entry.choice && entry.revision == 0L)
        val scope = cloud.plannerEntries().path
        outbox.withLock {
            val pending = local.read(scope, "outbox").orEmpty()
            check(pending.none { it.key == entry.key })
            val removed = local.read(scope, "day-${entry.day}")?.find { it.removed && it.key == entry.key }
            local.save(scope, "outbox", pending + entry.copy(
                localState = PlanLocalState.PENDING,
                baseRevision = removed?.revision ?: 0,
            ))
            localChanges.update { it + 1 }
        }
    }

    suspend fun discardChoice(entry: PlanEntry) = withContext(Dispatchers.IO) {
        val scope = cloud.plannerEntries().path
        outbox.withLock {
            val pending = local.read(scope, "outbox").orEmpty()
            if (pending.any { it.key == entry.key }) {
                local.save(scope, "outbox", pending.filterNot { it.key == entry.key })
                localChanges.update { it + 1 }
            }
        }
    }

    suspend fun syncChoices() = withContext(Dispatchers.IO) {
        val entries = cloud.plannerEntries()
        val scope = entries.path
        outbox.withLock {
            val pending = local.read(scope, "outbox").orEmpty().firstOrNull { it.localState == PlanLocalState.PENDING }
                ?: return@withLock
            val ref = entries.document(pending.key)
            val synced = try {
                withTimeout(5_000) {
                    ref.firestore.runTransaction { transaction ->
                        val existing = transaction.get(ref)
                        val revision = existing.choiceBaseRevision()
                        if (revision == null) {
                            return@runTransaction existing.getString("kind") == "choice" &&
                                existing.getString("activity") == pending.activity &&
                                existing.getLong("minutes") == pending.minutes.toLong() &&
                                (existing.getString("stepId") == pending.stepId ||
                                    existing.getString("stepId") == null)
                        }
                        if (revision != pending.baseRevision) return@runTransaction false
                        transaction.set(ref, buildMap<String, Any> {
                            put("day", pending.day)
                            put("activity", pending.activity)
                            put("kind", "choice")
                            put("title", "")
                            put("start", -1)
                            put("minutes", pending.minutes)
                            put("revision", revision + 1)
                            pending.stepId?.let { put("stepId", it) }
                        })
                        true
                    }.await()
                }
            } catch (_: TimeoutCancellationException) {
                return@withLock
            } catch (failure: FirebaseFirestoreException) {
                if (failure.code != FirebaseFirestoreException.Code.PERMISSION_DENIED) return@withLock
                false
            }
            val updated = local.read(scope, "outbox").orEmpty().flatMap {
                when {
                    it.key != pending.key -> listOf(it)
                    synced -> emptyList()
                    else -> listOf(it.copy(localState = PlanLocalState.CONFLICT))
                }
            }
            local.save(scope, "outbox", updated)
            localChanges.update { it + 1 }
        }
    }

    suspend fun save(entry: PlanEntry, remove: Boolean) = withContext(Dispatchers.IO) {
        val ref = cloud.plannerEntries().document(entry.key)
        suspend fun write(includeStepId: Boolean) {
            ref.firestore.runTransaction { transaction ->
                val previous = transaction.get(ref)
                check(if (previous.exists()) entry.matchesStoredVersion(previous.getString("kind"), previous.getLong("revision"))
                    else !remove && entry.revision == 0L)
                if (remove && entry.choice) transaction.set(ref, entry.removalFields())
                else if (remove) transaction.delete(ref)
                else {
                    val stableId = previous.getString("stepId") ?: entry.stepId?.takeIf { includeStepId }
                    val block = entry.copy(
                        category = entry.category ?: previous.getString("category")?.let { CalendarCategory.parse(it) },
                        flexible = entry.flexible ?: previous.getBoolean("flexible"),
                    )
                    transaction.set(ref, block.cloudFields(entry.revision + 1, stableId))
                }
                Unit
            }.await()
        }
        try {
            write(includeStepId = true)
        } catch (failure: FirebaseFirestoreException) {
            if (entry.stepId == null || remove || failure.code != FirebaseFirestoreException.Code.PERMISSION_DENIED) throw failure
            // Compatibilidad mientras la cuenta utiliza las reglas anteriores.
            write(includeStepId = false)
        }
    }
}

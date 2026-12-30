package com.trackermaster.core.data.sync

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import androidx.credentials.CredentialManager
import androidx.credentials.ClearCredentialStateRequest
import androidx.credentials.GetCredentialRequest
import com.google.android.libraries.identity.googleid.GetGoogleIdOption
import com.google.android.libraries.identity.googleid.GoogleIdTokenCredential
import com.google.firebase.FirebaseApp
import com.google.firebase.FirebaseOptions
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.auth.GoogleAuthProvider
import com.google.firebase.firestore.FieldValue
import com.google.firebase.firestore.FirebaseFirestore
import com.google.firebase.firestore.FirebaseFirestoreException
import com.google.firebase.firestore.FirebaseFirestoreSettings
import com.google.firebase.firestore.MemoryCacheSettings
import com.trackermaster.core.data.R
import com.trackermaster.core.data.repository.HabitRepository
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.tasks.await
import javax.inject.Inject
import javax.inject.Singleton
import java.util.UUID
import java.time.LocalDate

data class CloudStatus(val configured: Boolean = false, val signedIn: Boolean = false,
    val pending: Int = 0, val syncing: Boolean = false, val lastCompletedAt: Long = 0,
    val error: String? = null)

@Singleton
class CloudSyncManager @Inject constructor(@ApplicationContext private val context: Context,
    private val store: CloudSyncStore,
    private val sleepHistory: com.trackermaster.core.data.insights.SleepHistory,
    private val habitRepository: HabitRepository) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val mutex = Mutex()
    private var foregroundJob: Job? = null
    private val connectivity = context.getSystemService(ConnectivityManager::class.java)
    private var networkCallback: ConnectivityManager.NetworkCallback? = null
    @Volatile private var retryAfter = 0L
    private var retryDelay = 5_000L
    private var nextCommandCheck = 0L
    private var nextTaskCheck = 0L
    private var nextSleepCheck = 0L
    private val sleepUploads = context.getSharedPreferences("cloud_sleep_uploads", Context.MODE_PRIVATE)
    private val sleepSyncMessage = MutableStateFlow("")
    val sleepStatus: StateFlow<String> = sleepSyncMessage
    private val owner = context.getString(R.string.cloud_owner_uid)
    private val writerKey = context.getString(R.string.cloud_writer_key)
    private val clientId = context.getString(R.string.cloud_web_client_id)
    private val configured = listOf(context.getString(R.string.cloud_api_key),
        context.getString(R.string.cloud_application_id), context.getString(R.string.cloud_project_id),
        clientId, owner, writerKey).all { it.isNotBlank() } && writerKey.matches(Regex("[a-fA-F0-9]{64}"))
    private val firebase by lazy {
        check(configured)
        FirebaseApp.getApps(context).firstOrNull { it.name == "trackmaster-cloud" }
            ?: FirebaseApp.initializeApp(context, FirebaseOptions.Builder()
                .setApiKey(context.getString(R.string.cloud_api_key))
                .setApplicationId(context.getString(R.string.cloud_application_id))
                .setProjectId(context.getString(R.string.cloud_project_id)).build(), "trackmaster-cloud")
    }
    private val auth by lazy { FirebaseAuth.getInstance(firebase) }
    private val firestore by lazy {
        FirebaseFirestore.getInstance(firebase).apply {
            // Room is the durable queue; don't keep a second persistent queue with writer proofs.
            firestoreSettings = FirebaseFirestoreSettings.Builder()
                .setLocalCacheSettings(MemoryCacheSettings.newBuilder().build()).build()
        }
    }
    private val mutableStatus = MutableStateFlow(CloudStatus(configured = configured))
    val status: StateFlow<CloudStatus> = mutableStatus

    suspend fun studentBenefits(): String? {
        if (!configured || auth.currentUser?.uid != owner) return null
        val identity = store.identity()
        if (identity.ownerUid != owner || identity.lastCompletedAt <= 0) return null
        return withTimeoutOrNull(12000) {
            firestore.collection("users").document(owner).collection("datasets")
                .document(identity.datasetId).collection("reports").document("student-benefits")
                .get().await().getString("payload")
        }
    }

    internal fun plannerEntries(): com.google.firebase.firestore.CollectionReference {
        check(configured && auth.currentUser?.uid == owner)
        val identity = store.identity()
        check(identity.ownerUid == owner && identity.lastCompletedAt > 0)
        return firestore.collection("users").document(owner).collection("plans")
            .document(identity.datasetId).collection("entries")
    }

    fun foreground(active: Boolean) {
        if (!active) {
            foregroundJob?.cancel(); foregroundJob = null
            networkCallback?.let { connectivity.unregisterNetworkCallback(it) }
            networkCallback = null
            return
        }
        if (foregroundJob?.isActive == true) return
        if (configured && networkCallback == null) {
            networkCallback = object : ConnectivityManager.NetworkCallback() {
                override fun onAvailable(network: Network) { retryAfter = 0 }
            }.also { connectivity.registerDefaultNetworkCallback(it) }
        }
        foregroundJob = scope.launch {
            while (isActive) {
                try {
                    refresh()
                    check(!java.io.File(context.noBackupFilesDir, "cloud-sync-restored").exists()) {
                        "Cierra completamente y vuelve a abrir TrackMaster para cargar el respaldo."
                    }
                    if (configured && auth.currentUser?.uid == owner && System.currentTimeMillis() >= retryAfter) {
                        sync()
                        if (sleepHistory.pcSyncEnabled.value && System.currentTimeMillis() >= nextSleepCheck) {
                            nextSleepCheck = System.currentTimeMillis() + 30_000L
                            try {
                                uploadSleep()
                            } catch (_: TimeoutCancellationException) {
                                sleepSyncMessage.value = "El envío del sueño está pendiente de conexión."
                            } catch (cancelled: CancellationException) {
                                throw cancelled
                            } catch (_: Exception) {
                                sleepSyncMessage.value = "El sueño sigue pendiente de sincronización con PC."
                            }
                        }
                        if (System.currentTimeMillis() >= nextTaskCheck) {
                            nextTaskCheck = System.currentTimeMillis() + 30_000L
                            receiveTasks()
                            uploadAgendaHabits()
                        }
                        if (System.currentTimeMillis() >= nextCommandCheck) {
                            receiveCommands()
                            nextCommandCheck = System.currentTimeMillis() + 300_000L
                        }
                    }
                } catch (timeout: TimeoutCancellationException) { failed(timeout) }
                catch (cancelled: CancellationException) { throw cancelled }
                catch (failure: Exception) { failed(failure) }
                delay(1_500)
            }
        }
    }

    private var lastAgendaHabits: Triple<String, LocalDate, List<Map<String, Any?>>>? = null

    private suspend fun uploadAgendaHabits() = mutex.withLock {
        val identity = store.identity()
        if (identity.ownerUid != owner || identity.lastCompletedAt <= 0L) return@withLock
        val day = LocalDate.now()
        val items = habitRepository.observeAgendaHabits(day).first().take(500).map { habit ->
            mapOf("id" to habit.id.toString(), "minutes" to habit.remainingMinutes)
        }
        val snapshot = Triple(identity.datasetId, day, items)
        if (snapshot == lastAgendaHabits) return@withLock
        val user = firestore.collection("users").document(owner)
        val token = UUID.randomUUID().toString()
        val ref = user.collection("datasets").document(identity.datasetId).collection("agenda_habits").document(day.toString())
        try {
            withTimeout(12_000) {
                val batch = firestore.batch()
                batch.set(user.collection("writerProof").document(token), mapOf("key" to writerKey, "at" to FieldValue.serverTimestamp()))
                batch.set(ref, mapOf("day" to day.toString(), "items" to items,
                    "updatedAt" to FieldValue.serverTimestamp(), "writeToken" to token))
                batch.commit().await()
            }
            lastAgendaHabits = snapshot
        } catch (failure: FirebaseFirestoreException) {
            if (failure.code != FirebaseFirestoreException.Code.PERMISSION_DENIED) throw failure
            // Las versiones anteriores de las reglas no ofrecen este resumen.
            lastAgendaHabits = snapshot
        }
    }

    private suspend fun uploadSleep() {
        val identity = store.identity()
        if (identity.lastCompletedAt == 0L || identity.ownerUid != owner) return
        val user = firestore.collection("users").document(owner)
        val destination = user.collection("datasets").document(identity.datasetId).collection("sleep_days")
        val prefix = "${identity.datasetId}/"
        val zoneId = java.time.ZoneId.systemDefault().id
        val current = sleepHistory.sessions.value.mapKeys { it.key.toString() }
        val known = sleepUploads.all.keys.filter { it.startsWith(prefix) }.map { it.removePrefix(prefix) }
        val changed = (current.keys + known).mapNotNull { day ->
            val sessions = current[day].orEmpty()
            val snapshot = "$zoneId:$sessions"
            if (sessions.isEmpty() || sleepUploads.getString(prefix + day, null) != snapshot)
                Triple(day, sessions, snapshot) else null
        }
        changed.chunked(10).forEach { days ->
            if (!sleepHistory.pcSyncEnabled.value || auth.currentUser?.uid != owner) return
            val batch = firestore.batch()
            val token = UUID.randomUUID().toString()
            batch.set(user.collection("writerProof").document(token),
                mapOf("key" to writerKey, "at" to FieldValue.serverTimestamp()))
            days.forEach { (day, sessions) ->
                batch.set(destination.document(day), mapOf(
                    "day" to day, "zoneId" to zoneId,
                    "durationMs" to sessions.sumOf { it.durationMillis },
                    "sessions" to sessions.map { session -> mapOf(
                        "startMs" to session.lastScreenOff, "endMs" to session.firstUnlock,
                        "durationMs" to session.durationMillis, "source" to session.source.name,
                    ) },
                    "writeToken" to token, "updatedAt" to FieldValue.serverTimestamp(),
                ))
            }
            withTimeout(30_000L) { batch.commit().await() }
            val edit = sleepUploads.edit()
            days.forEach { (day, sessions, snapshot) ->
                if (sessions.isEmpty()) edit.remove(prefix + day) else edit.putString(prefix + day, snapshot)
            }
            edit.apply()
        }
        if (sleepHistory.sessions.value.isNotEmpty()) sleepSyncMessage.value = "Sueño sincronizado con TrackMaster PC."
    }

    suspend fun signIn(activityContext: Context) {
        try {
            check(configured) { "Configura Firebase siguiendo docs/cloud-sync/SETUP.md." }
            val option = GetGoogleIdOption.Builder().setServerClientId(clientId)
                .setFilterByAuthorizedAccounts(false).build()
            val response = CredentialManager.create(activityContext).getCredential(activityContext,
                GetCredentialRequest.Builder().addCredentialOption(option).build())
            check(response.credential.type == GoogleIdTokenCredential.TYPE_GOOGLE_ID_TOKEN_CREDENTIAL)
            val token = GoogleIdTokenCredential.createFrom(response.credential.data).idToken
            val result = auth.signInWithCredential(GoogleAuthProvider.getCredential(token, null)).await()
            if (result.user?.uid != owner) {
                auth.signOut()
                error("Inicia sesión con la cuenta propietaria de TrackMaster.")
            }
            withContext(Dispatchers.IO) { store.bindOwner(owner) }
            retryAfter = 0; nextCommandCheck = 0; mutableStatus.value = mutableStatus.value.copy(error = null)
        } catch (cancelled: CancellationException) { throw cancelled }
        catch (failure: Exception) { failed(failure) }
    }

    suspend fun signOut(activityContext: Context) {
        mutex.withLock {
            if (configured) auth.signOut()
            mutableStatus.value = mutableStatus.value.copy(signedIn = false, syncing = false, error = null)
        }
        try { CredentialManager.create(activityContext).clearCredentialState(ClearCredentialStateRequest()) }
        catch (cancelled: CancellationException) { throw cancelled }
        catch (_: Exception) { /* Firebase session has already ended. */ }
    }
    @Volatile private var nextTimerUpload = 0L
    fun retry() { retryAfter = 0; nextTimerUpload = 0; mutableStatus.value = mutableStatus.value.copy(error = null) }
    suspend fun prepareRestore() {
        foregroundJob?.cancelAndJoin()
        foregroundJob = null
        // In-flight writes to the old dataset remain isolated from the restored dataset.
        mutableStatus.value = mutableStatus.value.copy(syncing = false)
    }

    private fun refresh() {
        val identity = store.identity()
        mutableStatus.value = mutableStatus.value.copy(pending = store.pendingCount(),
            lastCompletedAt = identity.lastCompletedAt, signedIn = configured && auth.currentUser?.uid == owner)
    }
    private fun failurePhase(failure: Exception): String = when ((failure as? FirebaseFirestoreException)?.code) {
        FirebaseFirestoreException.Code.RESOURCE_EXHAUSTED -> "quota"
        FirebaseFirestoreException.Code.PERMISSION_DENIED -> "denied"
        FirebaseFirestoreException.Code.UNAVAILABLE, FirebaseFirestoreException.Code.DEADLINE_EXCEEDED -> "unavailable"
        else -> if (failure is TimeoutCancellationException) "unavailable" else "retrying"
    }

    private fun failed(failure: Exception) {
        // Do not display raw SDK messages: they can contain request details.
        val error = when (failurePhase(failure)) {
            "quota" -> "Firebase indicó que se agotó una cuota o un límite de uso. Revisa los límites del proyecto."
            "denied" -> "Firebase rechazó el envío. Revisa la cuenta y las reglas publicadas."
            "unavailable" -> "Firebase no respondió a tiempo. TrackMaster reintentará con conexión."
            else -> if (failure is IllegalStateException) failure.message
                else "No se pudo sincronizar. TrackMaster reintentará el envío."
        }
        mutableStatus.value = mutableStatus.value.copy(syncing = false, error = error)
        retryAfter = System.currentTimeMillis() + retryDelay
        retryDelay = (retryDelay * 2).coerceAtMost(300_000)
    }

    // Progress is informational. Older rules or a network failure must not stop the upload.
    private suspend fun reportProgress(phase: String, pending: Int) {
        try {
            withTimeoutOrNull(3_000) {
                val user = firestore.collection("users").document(owner)
                val token = UUID.randomUUID().toString()
                val batch = firestore.batch()
                batch.set(user.collection("writerProof").document(token),
                    mapOf("key" to writerKey, "at" to FieldValue.serverTimestamp()))
                batch.set(user.collection("meta").document("progress"), mapOf(
                    "pending" to pending, "phase" to phase, "writeToken" to token,
                    "updatedAt" to FieldValue.serverTimestamp()))
                batch.commit().await()
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: FirebaseFirestoreException) {
            // Android retains the local status even when Firestore cannot receive it.
        }
    }

    private suspend fun receiveTasks() = mutex.withLock {
        if (auth.currentUser?.uid != owner) return@withLock
        val user = firestore.collection("users").document(owner)
        val plan = user.collection("plans").document(store.identity().datasetId)
        val requests = plan.collection("requests")
        val page = try {
            withTimeout(15_000) { requests.whereEqualTo("status", "queued").limit(20).get().await() }
        } catch (e: FirebaseFirestoreException) {
            if (e.code == FirebaseFirestoreException.Code.PERMISSION_DENIED) return@withLock
            throw e
        }
        for (request in page.documents) {
            val result = store.applyTaskRequest(request.id, request.getString("action").orEmpty(),
                request.getString("activity").orEmpty(), request.getString("title").orEmpty(),
                request.getLong("revision") ?: -1L)
            val token = UUID.randomUUID().toString()
            val batch = firestore.batch()
            batch.set(user.collection("writerProof").document(token), mapOf("key" to writerKey, "at" to FieldValue.serverTimestamp()))
            batch.update(request.reference, mapOf("status" to result, "writeToken" to token))
            withTimeout(30_000) { batch.commit().await() }
        }
        migratePlannerReferences(plan.collection("entries"), plan.id)
    }

    private var plannerMigrationDataset: String? = null
    private var plannerMigrationCursor: String? = null
    private var plannerMigrationFinished = false

    private suspend fun migratePlannerReferences(
        entries: com.google.firebase.firestore.CollectionReference,
        dataset: String,
    ) {
        if (plannerMigrationDataset != dataset) {
            plannerMigrationDataset = dataset
            plannerMigrationCursor = null
            plannerMigrationFinished = false
        }
        if (plannerMigrationFinished || store.identity().lastCompletedAt <= 0L) return
        try {
            val query = entries.orderBy(com.google.firebase.firestore.FieldPath.documentId()).limit(20)
            val page = withTimeout(15_000) {
                (plannerMigrationCursor?.let { query.startAfter(it) } ?: query)
                    .get(com.google.firebase.firestore.Source.SERVER).await()
            }
            val legacy = page.documents.filter { doc ->
                doc.getString("stepId") == null && doc.getString("activity").orEmpty().contains('_')
            }
            if (legacy.isNotEmpty()) {
                val ids = store.plannerStepIds()
                val bindings = legacy.mapNotNull { doc ->
                    val alias = doc.getString("activity") ?: return@mapNotNull null
                    val step = ids[alias] ?: return@mapNotNull null
                    Triple(doc.reference, alias, step)
                }
                if (bindings.isNotEmpty()) withTimeout(20_000) {
                    firestore.runTransaction { tx ->
                        val current = bindings.map { (ref, alias, step) -> Triple(tx.get(ref), alias, step) }
                        for ((record, alias, step) in current) {
                            val revision = record.getLong("revision") ?: continue
                            if (record.getString("activity") == alias && record.getString("stepId") == null) {
                                tx.update(record.reference, mapOf("stepId" to step, "revision" to revision + 1))
                            }
                        }
                        Unit
                    }.await()
                }
            }
            plannerMigrationCursor = page.documents.lastOrNull()?.id
            plannerMigrationFinished = page.size() < 20
        } catch (failure: FirebaseFirestoreException) {
            if (failure.code == FirebaseFirestoreException.Code.PERMISSION_DENIED) {
                // The deployed rules still accept positional references. Retry after restarting the upgraded client.
                plannerMigrationFinished = true
            } else throw failure
        }
    }

    private suspend fun receiveCommands() = mutex.withLock {
        val identity = store.identity()
        val user = firestore.collection("users").document(owner)
        val dataset = user.collection("datasets").document(identity.datasetId)
        val commands = dataset.collection("commands").whereEqualTo("status", "queued").limit(20).get().await()
        for (command in commands.documents) {
            val decision = dataset.collection("decisions").document(command.id).get().await()
            if (decision.getString("decision") != "approved" || decision.getString("decidedBy") != owner) continue
            val result = store.applyTarget("${identity.datasetId}/${command.id}", command.getString("habitId") ?: continue,
                command.getString("recordKey") ?: continue, command.getString("localHabitId")?.toLongOrNull() ?: continue,
                command.getLong("expectedRevision") ?: continue, command.getLong("expectedTargetMs") ?: continue,
                command.getLong("targetDurationMs") ?: continue, command.getString("effectiveFrom") ?: continue)
            if (result == "waiting") continue
            val token = UUID.randomUUID().toString()
            val batch = firestore.batch()
            batch.set(user.collection("writerProof").document(token), mapOf("key" to writerKey, "at" to FieldValue.serverTimestamp()))
            batch.update(command.reference, mapOf("status" to result, "appliedAt" to FieldValue.serverTimestamp(), "writeToken" to token))
            withTimeout(30_000) { batch.commit().await() }
        }
    }

    private suspend fun sync() = mutex.withLock {
        check(auth.currentUser?.uid == owner)
        store.bindOwner(owner)
        val identity = store.identity()
        if (store.pendingCount() == 0 && identity.lastCompletedAt != 0L && System.currentTimeMillis() - identity.lastCompletedAt < 21_600_000L) return@withLock
        if (identity.lastCompletedAt != 0L && android.os.SystemClock.elapsedRealtime() < nextTimerUpload && store.onlyTimerUpdates()) return@withLock
        mutableStatus.value = mutableStatus.value.copy(syncing = true, error = null)
        try {
            val user = firestore.collection("users").document(owner)
            val dataset = user.collection("datasets").document(identity.datasetId)
            var lastReport = android.os.SystemClock.elapsedRealtime()
            reportProgress("uploading", store.pendingCount())
            while (currentCoroutineContext().isActive) {
                val records = store.uploadPage()
                if (records.isEmpty()) break
                val batch = firestore.batch()
                val writeToken = UUID.randomUUID().toString()
                batch.set(user.collection("writerProof").document(writeToken),
                    mapOf("key" to writerKey, "at" to FieldValue.serverTimestamp()))
                // Coalesce this page only; newer queue entries remain pending after acknowledgement.
                records.groupBy { it.kind to it.key }.values.forEach { changes ->
                    val record = changes.last()
                    val payload = store.payload(record)
                    val reference = dataset.collection(record.kind)
                        .document(CloudSyncStore.documentId(record.kind, record.key))
                    batch.set(reference, mapOf("schemaVersion" to 1, "kind" to record.kind, "writeToken" to writeToken,
                        "recordKey" to record.key, "revision" to record.sequence,
                        "deleted" to (payload == null), "eventDay" to SyncProjection.eventDay(record.kind, payload.orEmpty()),
                        "data" to payload.orEmpty(), "updatedAt" to FieldValue.serverTimestamp()))
                    if (record.kind == "journal_entries") {
                        batch.set(dataset.collection("journal_metrics").document(reference.id), mapOf(
                            "schemaVersion" to 1, "kind" to "journal_metrics", "writeToken" to writeToken,
                            "recordKey" to record.key, "revision" to record.sequence, "deleted" to (payload == null),
                            "eventDay" to SyncProjection.eventDay(record.kind, payload.orEmpty()),
                            "data" to emptyMap<String, String>(), "updatedAt" to FieldValue.serverTimestamp()))
                    }
                    if (record.kind == "habits" && payload != null) {
                        val policyRef = dataset.collection("habitPolicies").document(reference.id)
                        val policy = policyRef.get().await()
                        if (policy.getBoolean("enabled") == true) {
                            val target = payload["targetDurationMs"]?.toString()?.toLongOrNull() ?: 0L
                            val day = java.time.LocalDate.now(java.time.ZoneId.of("America/Bogota")).toString()
                            batch.update(policyRef, mapOf("baseRevision" to record.sequence, "targetMs" to target,
                                "trackedFrom" to if (policy.getLong("targetMs") == target) policy.getString("trackedFrom") else day))
                        }
                    }
                }
                withTimeout(30_000) { batch.commit().await() }
                store.acknowledge(records)
                if (records.any { it.kind == "focus_sessions" }) {
                    nextTimerUpload = android.os.SystemClock.elapsedRealtime() + 60_000L
                }
                refresh()
                val now = android.os.SystemClock.elapsedRealtime()
                if (now - lastReport >= 30_000) {
                    reportProgress("uploading", mutableStatus.value.pending)
                    lastReport = now
                }
            }
            currentCoroutineContext().ensureActive()
            reportProgress("publishing", store.pendingCount())
            // Publish the dataset only after its initial upload has completed.
            val finalBatch = firestore.batch()
            val finalToken = UUID.randomUUID().toString()
            finalBatch.set(user.collection("writerProof").document(finalToken),
                mapOf("key" to writerKey, "at" to FieldValue.serverTimestamp()))
            finalBatch.set(user.collection("meta").document("sync"), mapOf(
                "schemaVersion" to 1, "datasetId" to identity.datasetId, "writeToken" to finalToken,
                "lastCompletedAt" to FieldValue.serverTimestamp()))
            withTimeout(30_000) { finalBatch.commit().await() }
            // New edits can arrive while committing metadata; never label those as completed.
            if (store.pendingCount() == 0) store.complete(System.currentTimeMillis())
            retryDelay = 5_000; retryAfter = 0
            refresh()
            val remaining = mutableStatus.value.pending
            reportProgress(if (remaining == 0) "complete" else "uploading", remaining)
        } catch (timeout: TimeoutCancellationException) {
            reportProgress(failurePhase(timeout), store.pendingCount())
            throw timeout
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: Exception) {
            reportProgress(failurePhase(failure), store.pendingCount())
            throw failure
        } finally { mutableStatus.value = mutableStatus.value.copy(syncing = false) }
    }
}

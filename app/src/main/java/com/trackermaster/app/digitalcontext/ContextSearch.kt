package com.trackermaster.app.digitalcontext

import android.app.appsearch.AppSearchBatchResult
import android.app.appsearch.AppSearchManager
import android.app.appsearch.AppSearchResult
import android.app.appsearch.AppSearchSchema
import android.app.appsearch.AppSearchSession
import android.app.appsearch.BatchResultCallback
import android.app.appsearch.GenericDocument
import android.app.appsearch.PutDocumentsRequest
import android.app.appsearch.SearchSpec
import android.app.appsearch.SearchResult
import android.app.appsearch.SetSchemaRequest
import android.app.appsearch.SetSchemaResponse
import android.content.Context
import android.os.Build
import android.text.Html
import androidx.annotation.RequiresApi
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.Button
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.trackermaster.core.data.insights.SleepHistory
import com.trackermaster.core.data.repository.FocusRepository
import com.trackermaster.core.data.repository.HabitRepository
import com.trackermaster.core.data.repository.JournalRepository
import com.trackermaster.core.data.repository.TaskRepository
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import java.util.concurrent.Executor
import java.util.function.Consumer
import javax.inject.Inject
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import java.time.LocalDate

internal data class ContextSearchHit(val id: Long, val kind: String, val title: String)
private data class SearchDocument(val hit: ContextSearchHit, val text: String)
@RequiresApi(31)
private class EntryDocument(id: String) : GenericDocument.Builder<EntryDocument>("records", id, "Entry")

@HiltViewModel
internal class ContextSearchViewModel @Inject constructor(
    @ApplicationContext private val context: Context,
    private val tasks: TaskRepository,
    private val habits: HabitRepository,
    private val journal: JournalRepository,
    focus: FocusRepository,
    sleep: SleepHistory,
) : ViewModel() {
    val today = combine(tasks.observeTasks(), habits.observePendingHabits(), focus.observeSessions(), sleep.nights) { tasks, habits, sessions, nights ->
        val day = LocalDate.now()
        TodayContext(
            tasks.count { !it.completed && it.cancelledAtEpoch == null && it.plannedDate == day.toString() },
            habits.size,
            sessions.filter { (it.startedAt ?: it.completedAt)?.toLocalDate() == day }.sumOf { it.actualDurationMs } / 60_000,
            nights[day]?.let { (it.firstUnlock - it.lastScreenOff) / 60_000 },
        )
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), null)
    var query by mutableStateOf("")
    var hits by mutableStateOf<List<ContextSearchHit>?>(null)
        private set
    var busy by mutableStateOf(false)
        private set
    var error by mutableStateOf(false)
        private set

    fun search() {
        if (Build.VERSION.SDK_INT < 31 || busy) return
        val terms = Regex("[\\p{L}\\p{N}]+").findAll(query).take(12)
            .joinToString(" ") { it.value.take(100).lowercase(java.util.Locale.ROOT) }
        if (terms.isBlank()) return
        busy = true
        hits = null
        error = false
        viewModelScope.launch {
            try {
                hits = withContext(Dispatchers.IO) {
                    val documents = buildList {
                        tasks.observeAllTasks().first().forEach {
                            add(SearchDocument(ContextSearchHit(it.id, "task", it.title),
                                (listOf(it.title, it.project, it.area) + it.subtasks.map { step -> step.title }).joinToString(" ")))
                        }
                        (habits.observeActiveHabits().first() + habits.observeArchivedHabits().first()).forEach {
                            add(SearchDocument(ContextSearchHit(it.id, "habit", it.name), "${it.name} ${it.description}"))
                        }
                        journal.observeAllEntries().first().filter { it.deletedAt == null }.forEach {
                            val body = Html.fromHtml(it.richTextHtml, Html.FROM_HTML_MODE_LEGACY).toString()
                            val title = it.title.ifBlank { it.contentDate.toString() }
                            add(SearchDocument(ContextSearchHit(it.id, "journal", title), "$title ${it.tags} $body"))
                        }
                    }
                    searchIndex(context, terms, documents)
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: RuntimeException) {
                error = true
            } finally {
                busy = false
            }
        }
    }
}

internal data class TodayContext(val tasks: Int, val habits: Int, val focusMinutes: Long, val sleepMinutes: Long?)

@Composable
internal fun ContextAdviceCard(hasUpcomingEvents: Boolean, heavyAppTime: Boolean, model: ContextSearchViewModel = hiltViewModel()) {
    val today by model.today.collectAsStateWithLifecycle()
    val context = today ?: return
    ContextCard("Sugerencias para hoy") {
        Text("${context.tasks} tareas programadas pendientes · ${context.habits} hábitos pendientes · ${context.focusMinutes} min de Focus")
        context.sleepMinutes?.let { Text("Sueño estimado · $it min") }
        if (context.tasks > 0 && context.focusMinutes == 0L) {
            Text(if (hasUpcomingEvents) "Busca un hueco en la agenda para dedicar un bloque de Focus a una tarea pendiente."
                else "Dedica el primer bloque de Focus a una tarea programada.")
        }
        if (heavyAppTime && (context.tasks > 0 || context.habits > 0)) {
            Text("Revisa qué aplicaciones ocuparon más tiempo antes de elegir tu próxima prioridad.")
        }
    }
}

@Composable
internal fun ContextSearchCard(onOpen: (String, Long) -> Unit, model: ContextSearchViewModel = hiltViewModel()) {
    ContextCard("Buscar en TrackMaster") {
        if (Build.VERSION.SDK_INT < 31) {
            Text("La búsqueda con AppSearch requiere Android 12 o posterior.")
        } else {
            OutlinedTextField(
                model.query, { model.query = it },
                label = { Text("Tareas, hábitos y diario") },
                enabled = !model.busy, singleLine = true, modifier = Modifier.fillMaxWidth(),
            )
            Button(onClick = model::search, enabled = !model.busy && model.query.any(Char::isLetterOrDigit)) {
                Text(if (model.busy) "Buscando…" else "Buscar")
            }
            if (model.error) Text("No se pudo consultar el índice local.")
            if (model.hits?.isEmpty() == true) Text("Sin resultados.")
            model.hits.orEmpty().forEach { hit ->
                val module = when (hit.kind) { "task" -> "Tarea"; "habit" -> "Hábito"; else -> "Diario" }
                TextButton(onClick = { onOpen(hit.kind, hit.id) }) { Text("$module · ${hit.title}") }
            }
        }
    }
}

@RequiresApi(31)
private suspend fun searchIndex(context: Context, query: String, documents: List<SearchDocument>): List<ContextSearchHit> {
    if (documents.isEmpty()) return emptyList()
    val manager = checkNotNull(context.getSystemService(AppSearchManager::class.java))
    val executor = Executor { it.run() }
    val session = checkNotNull(appSearchResult<AppSearchSession> { callback ->
        manager.createSearchSession(AppSearchManager.SearchContext.Builder("trackmaster-digital-context").build(), executor, callback)
    })
    session.use {
        val schema = AppSearchSchema.Builder("Entry").addProperty(
            AppSearchSchema.StringPropertyConfig.Builder("text")
                .setTokenizerType(AppSearchSchema.StringPropertyConfig.TOKENIZER_TYPE_PLAIN)
                .setIndexingType(AppSearchSchema.StringPropertyConfig.INDEXING_TYPE_PREFIXES)
                .build(),
        ).build()
        val spec = SearchSpec.Builder().addFilterNamespaces("records")
            .setTermMatch(SearchSpec.TERM_MATCH_PREFIX).setResultCountPerPage(15).build()
        appSearchResult<SetSchemaResponse> { callback ->
            session.setSchema(SetSchemaRequest.Builder().addSchemas(schema)
                .setSchemaTypeDisplayedBySystem("Entry", false).build(), executor, executor, callback)
        }
        appSearchResult<Void> { callback -> session.remove("", spec, executor, callback) }
        val byId = documents.associateBy { "${it.hit.kind}:${it.hit.id}" }
        try {
            for (batch in byId.entries.chunked(100)) {
                val request = PutDocumentsRequest.Builder().addGenericDocuments(batch.map { (key, value) ->
                    EntryDocument(key)
                        .setPropertyString("text", value.text.take(12000))
                        .setTtlMillis(600_000)
                        .build()
                }).build()
                suspendCancellableCoroutine { continuation ->
                    session.put(request, executor, object : BatchResultCallback<String, Void> {
                        override fun onResult(result: AppSearchBatchResult<String, Void>) {
                            if (result.isSuccess) continuation.resume(Unit)
                            else continuation.resumeWithException(IllegalStateException("Indexing failed"))
                        }
                        override fun onSystemError(error: Throwable?) {
                            continuation.resumeWithException(error ?: IllegalStateException("AppSearch unavailable"))
                        }
                    })
                }
            }
            return session.search(query, spec).use { results ->
                appSearchResult<MutableList<SearchResult>> { callback -> results.getNextPage(executor, callback) }.orEmpty()
                    .mapNotNull { byId[it.genericDocument.id]?.hit }
            }
        } finally {
            withContext(NonCancellable) { runCatching { appSearchResult<Void> { callback -> session.remove("", spec, executor, callback) } } }
        }
    }
}

@RequiresApi(31)
private suspend fun <T> appSearchResult(start: (Consumer<AppSearchResult<T>>) -> Unit): T? =
    suspendCancellableCoroutine { continuation ->
        start(Consumer { result ->
            if (result.isSuccess) continuation.resume(result.resultValue)
            else continuation.resumeWithException(IllegalStateException(result.errorMessage))
        })
    }

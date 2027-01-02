package com.trackermaster.core.data.insights

import android.content.Context
import android.security.keystore.*
import com.trackermaster.core.data.progress.ProgressClock
import com.trackermaster.core.data.mapper.toEpochMilli
import com.trackermaster.core.database.*
import com.trackermaster.core.domain.insights.*
import com.trackermaster.core.domain.model.FocusCategoryType
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.json.*
import java.io.File
import java.net.URL
import java.security.KeyStore
import java.security.MessageDigest
import java.time.*
import javax.crypto.*
import javax.crypto.spec.GCMParameterSpec
import javax.inject.*

/** Deliberate allowlist: personal titles, notes, bodies, names and image paths cannot reach the API. */
object AggregatePayload {
    private val basicMetrics = setOf(
        "reading_minutes", "sleep_hours", "habits", "habits_not_done", "habits_unrecorded",
        "tasks_done", "tasks_pending", "tasks_overdue", "tasks_ontime", "focus", "sessions"
    ) + FocusCategoryType.entries.map { "focus_${it.name}" }
    private val moneyMetric = Regex("(income|expense|balance)_[A-Z]{3}|budget_(\\d+|unknown)")
    private val journalMetrics = setOf("journal", "frequency", "dreams")
    private val basicGoals = setOf(GoalSource.HABIT, GoalSource.TASK, GoalSource.FOCUS)

    fun encode(report: LifeReport, privacy: GeminiReportPrivacy = GeminiReportPrivacy()): String {
        val metrics = report.metrics.filter { metric ->
            when {
                report.includesHealthSleep && metric.key == "sleep_hours" -> false
                metric.key in basicMetrics -> true
                metric.key in journalMetrics -> privacy.journal
                moneyMetric.matches(metric.key) -> privacy.money
                else -> false
            }
        }.mapIndexed { index, metric ->
            if (metric.key.startsWith("budget_") && metric.key != "budget_unknown") {
                metric.copy(key = "budget_${index + 1}")
            } else metric
        }
        val goals = report.goals.filter { (goal, _) ->
            goal.source in basicGoals || (privacy.money && goal.source == GoalSource.SAVINGS)
        }
        return serialize(report, metrics, goals)
    }

    internal fun localFingerprint(report: LifeReport, goalVersions: String): String {
        val metrics = report.metrics.filterNot { report.includesHealthSleep && it.key == "sleep_hours" }
        return fingerprint(serialize(report, metrics, report.goals) + goalVersions)
    }

    private fun serialize(report: LifeReport, metrics: List<LifeMetric>, goals: List<Pair<LifeGoal, Double>>): String = JSONObject().apply {
        put("from",report.comparison.current.start);put("to",report.comparison.current.end)
        put("previousFrom",report.comparison.previous.start);put("previousTo",report.comparison.previous.end)
        put("metrics",JSONArray().apply { metrics.forEach { m ->
            put(JSONObject().put("metric",m.key).put("unit",m.unit)
                .put("value",if (m.hasData) m.value else JSONObject.NULL)
                .put("previous",if (m.previousHasData) m.previous else JSONObject.NULL))
        } })
        if (!report.includesHealthSleep) put("sleepNights",report.sleepDaily.size)
        put("goalCount",goals.size)
        put("goals",JSONArray().apply { goals.forEachIndexed { index,(goal,value) ->
            put(JSONObject().put("id","goal_${index+1}").put("ratio",GoalRules.ratio(value,goal.target)).put("completed",goal.status=="COMPLETED")
                .put("planSteps",goal.steps.size).put("completedSteps",goal.steps.count { it.completed }))
        } })
    }.toString()
    fun fingerprint(raw: String) = MessageDigest.getInstance("SHA-256").digest(raw.toByteArray()).joinToString("") { "%02x".format(it) }
}

@Singleton
class LifeApiKey @Inject constructor(@ApplicationContext context: Context): ProtectedString(context,"life-gemini") {
    val usage = AiMeter(context)
    private val privacyPrefs = context.getSharedPreferences("gemini_report_privacy", Context.MODE_PRIVATE)
    private val privacyState = kotlinx.coroutines.flow.MutableStateFlow(
        GeminiReportPrivacy(privacyPrefs.getBoolean("money", false), privacyPrefs.getBoolean("journal", false))
    )
    val reportPrivacy: kotlinx.coroutines.flow.StateFlow<GeminiReportPrivacy> = privacyState

    @Synchronized
    fun setReportPrivacy(money: Boolean? = null, journal: Boolean? = null) {
        val current = privacyState.value
        val updated = GeminiReportPrivacy(money ?: current.money, journal ?: current.journal)
        check(privacyPrefs.edit().putBoolean("money", updated.money).putBoolean("journal", updated.journal).commit())
        privacyState.value = updated
    }
}

open class ProtectedString(context: Context, private val alias: String) {
    private val file=File(context.noBackupFilesDir,"$alias-key")
    private val configuredState = kotlinx.coroutines.flow.MutableStateFlow(file.exists())
    val isConfigured: kotlinx.coroutines.flow.StateFlow<Boolean> = configuredState
    private fun key(): javax.crypto.SecretKey {
        val store=KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        return (store.getKey(alias,null) as? javax.crypto.SecretKey) ?: KeyGenerator.getInstance("AES","AndroidKeyStore").apply {
            init(KeyGenParameterSpec.Builder(alias,KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM).setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE).build())
        }.generateKey()
    }
    fun configured() = isConfigured.value
    fun save(value: String) {
        if (value.isBlank()) {
            check(!file.exists() || file.delete())
            configuredState.value = false
            return
        }
        val cipher=Cipher.getInstance("AES/GCM/NoPadding").apply { init(Cipher.ENCRYPT_MODE,key()) }
        val encrypted=cipher.doFinal(value.trim().toByteArray())
        file.writeBytes(byteArrayOf(cipher.iv.size.toByte())+cipher.iv+encrypted)
        configuredState.value = true
    }
    internal fun read(): String? = if(!file.exists()) null else runCatching {
        val bytes=file.readBytes();val size=bytes[0].toInt()
        Cipher.getInstance("AES/GCM/NoPadding").apply { init(Cipher.DECRYPT_MODE,key(),GCMParameterSpec(128,bytes.copyOfRange(1,1+size))) }
            .doFinal(bytes.copyOfRange(1+size,bytes.size)).toString(Charsets.UTF_8)
    }.getOrNull()
}

@Singleton
class LifeReviews @Inject constructor(private val repo: LifeRepository,private val db: TrackermasterDatabase,private val clock: ProgressClock,private val keys: LifeApiKey) {
    private val mutex=Mutex()
    suspend fun weeklyReview(): ReviewRecord? {
        if (!keys.configured()) return null
        val sunday = Instant.ofEpochMilli(clock.wallMs()).atZone(clock.zone()).toLocalDate()
            .with(java.time.temporal.TemporalAdjusters.previousOrSame(DayOfWeek.SUNDAY))
        return generate(LifePeriod.LAST_SEVEN,sunday.minusDays(1),withAi=true,scheduledId="weekly-$sunday")
    }

    suspend fun generate(period: LifePeriod,anchor: LocalDate,withAi: Boolean=false,refresh: Boolean=false,scheduledId: String?=null): ReviewRecord =
        generate(period, anchor, withAi, refresh, scheduledId) { prompt, privacy ->
            askGemini(prompt, structured = true, schema = GeminiReviewContract.schema(), privacy = privacy)
        }

    internal suspend fun generate(
        period: LifePeriod, anchor: LocalDate, withAi: Boolean, refresh: Boolean, scheduledId: String?,
        requestReport: suspend (String, GeminiReportPrivacy) -> String
    ): ReviewRecord = mutex.withLock {
        if (scheduledId != null) repo.reviews().first().firstOrNull { it.id == scheduledId }?.let { return@withLock it }
        val report=repo.report(period,anchor).first()
        val privacy = keys.reportPrivacy.value
        val payload = if (withAi) AggregatePayload.encode(report, privacy) else ""
        val calculated = report.calculatedText()
        val goalVersions = report.goals.joinToString { LifeJson.goal(it.first) }
        val localFingerprint = AggregatePayload.localFingerprint(report, goalVersions)
        val fingerprint = if (withAi) AggregatePayload.fingerprint("gemini-report-v2:$localFingerprint:$payload") else localFingerprint
        val span=report.comparison.current
        val existing=repo.reviews().first().firstOrNull { it.period==period.name && it.start==span.start && it.end==span.end && it.provisional==report.comparison.provisional && it.fingerprint==fingerprint && (!withAi || it.analysis.startsWith("Interpretación de IA")) }
        if(existing!=null && !refresh && scheduledId==null) return@withLock existing
        val text = if (withAi) GeminiReviewContract.render(
            requestReport(
                "Interpreta estas estadísticas. ${GeminiReviewContract.INSTRUCTIONS} El sueño es una estimación. Datos: $payload",
                privacy
            )
        ) else localAdvice(report)
        val record=ReviewRecord(scheduledId ?: java.util.UUID.randomUUID().toString(),period.name,span.start,span.end,report.comparison.provisional,
            clock.wallMs(),fingerprint,calculated,text)
        db.lifeDao().saveReview(LifeReviewEntity(record.id,record.period,record.start.toEpochDay(),record.end.toEpochDay(),record.provisional,record.createdAt,record.fingerprint,record.calculated,record.analysis))
        record
    }
    /** Foreground catch-up: runs off the main thread; never requires the app to be open on Sunday. */
    suspend fun catchUp() = withContext(Dispatchers.Default) {
        val data=repo.data().first()
        val first=(data.activity.logs.map { it.date }+data.activity.journal.map { it.contentDate }+data.activity.tasks.filter { it.createdAt.toEpochMilli()>0 }.map { it.createdAt.toLocalDate() }+
            data.finance.transactions.filter { it.dateEpochDay!=0L }.map { LocalDate.ofEpochDay(it.dateEpochDay) }+data.focus.contributions.map { LocalDate.ofEpochDay(it.dateEpochDay) }+
            data.focus.sessions.mapNotNull { (it.startedAtEpoch ?: it.completedAtEpoch)?.let { ms -> Instant.ofEpochMilli(ms).atZone(clock.zone()).toLocalDate() } }).minOrNull() ?: data.today
        val stored=repo.reviews().first()
        for(period in listOf(LifePeriod.WEEK,LifePeriod.MONTH,LifePeriod.QUARTER,LifePeriod.HALF,LifePeriod.YEAR)) {
            var bounds=LifePeriods.bounds(period,first)
            while(bounds.end<data.today || (period==LifePeriod.WEEK && bounds.end==data.today)) {
                if(stored.none { it.period==period.name && it.start==bounds.start && it.end==bounds.end && !it.provisional }) generate(period,bounds.end)
                bounds=LifePeriods.bounds(period,bounds.end.plusDays(1))
            }
        }
    }
    private fun localAdvice(report: LifeReport): String = buildString {
        appendLine("Revisión local basada en registros; sin interpretación de IA.")
        if(report.comparison.provisional) appendLine("Periodo provisional: sus resultados aún pueden cambiar.")
        val habit=report.metrics.first { it.key=="habits" }
        appendLine("Avances: cumplimiento de hábitos ${"%.1f".format(habit.value)} %. ${LifeCalculations.variation(habit.value,habit.previous)} respecto al periodo anterior.")
        if(report.goals.isEmpty()) appendLine("No hay objetivos ni planes definidos para este periodo.")
        else report.goals.forEach { (g,v) ->
            appendLine("${g.title}: ${"%.1f".format(GoalRules.ratio(v,g.target)*100)} %; ${g.steps.count { it.completed }}/${g.steps.size} pasos realizados. Criterio: ${g.criterion.ifBlank { "meta medible" }}.")
        }
        appendLine("### Dificultades y acciones para el siguiente periodo")
        report.difficulties.firstOrNull()?.let { appendLine("- Revisa la dificultad de ${it.first} y reserva una acción concreta en tu plan.") }
        val overdue=report.metrics.first { it.key=="tasks_overdue" }.value.toInt()
        if(overdue>0) appendLine("- Reprograma o completa las $overdue tareas vencidas.")
        if(report.goals.any { GoalRules.ratio(it.second,it.first.target)<1 }) appendLine("- Elige el próximo paso pendiente de tus objetivos y asigna una fecha.")
        if(report.metrics.first { it.key=="focus" }.value==0.0) appendLine("- Si el trabajo concentrado forma parte de tu plan, registra una sesión de Focus.")
        append("Los progresos manuales utilizan la última versión guardada hasta la fecha consultada; no se inventan estados anteriores al primer registro.")
    }
    internal suspend fun askGemini(
        prompt: String,
        structured: Boolean = false,
        schema: JSONObject? = null,
        privacy: GeminiReportPrivacy? = null
    ): String = withContext(Dispatchers.IO) {
        val key=keys.read() ?: error("Configura una clave válida de un proyecto gratuito sin facturación")
        val model = keys.usage.model
        val config = JSONObject().put("maxOutputTokens",1800).put("temperature",0.3)
        if (structured) config.put("responseMimeType","application/json")
        if (schema != null) config.put("responseJsonSchema", schema)
        val body = JSONObject().put("contents",JSONArray().put(JSONObject().put("parts",JSONArray().put(JSONObject().put("text",prompt)))))
            .put("generationConfig",config).toString()
        val response = GeminiRetry.execute(minimumDelayMs = keys.usage.minimumSpacing(model), request = {
            check(privacy == null || keys.reportPrivacy.value == privacy) { "Cambió el permiso de datos. Genera el informe de nuevo." }
            check(keys.configured()) { "Configura una clave API de Gemini." }
            keys.usage.reserve(model)
            check(privacy == null || keys.reportPrivacy.value == privacy) { "Cambió el permiso de datos. Genera el informe de nuevo." }
            requestGemini(model, key, body)
        })
        when (response.status) {
            200 -> readAnswer(model, response.body)
            400,401,403 -> error("Clave inválida, acceso denegado o modelo no disponible. Revisa la configuración en AI Studio.")
            429 -> {
                when (GeminiRetry.classify(response.body)) {
                    GeminiRetry.Limit.DAILY -> {
                        keys.usage.blockDaily(model)
                        error("Se agotó la cuota diaria de Gemini. Se reinicia a medianoche, hora del Pacífico. Se conserva la revisión anterior.")
                    }
                    GeminiRetry.Limit.TEMPORARY -> {
                        keys.usage.cooldown()
                        error("Gemini alcanzó un límite temporal. Inténtalo más tarde. Se conserva la revisión anterior.")
                    }
                    GeminiRetry.Limit.UNKNOWN -> {
                        keys.usage.cooldown()
                        error("Gemini rechazó la solicitud por cuota. Revisa AI Studio. Se conserva la revisión anterior.")
                    }
                }
            }
            else -> error("API no disponible (${response.status}). Se conserva la revisión anterior.")
        }
    }

    private fun requestGemini(model: String, key: String, body: String): GeminiRetry.Response {
        val connection=URL("https://generativelanguage.googleapis.com/v1beta/models/$model:generateContent").openConnection() as javax.net.ssl.HttpsURLConnection
        try {
            connection.requestMethod="POST";connection.connectTimeout=15000;connection.readTimeout=30000;connection.doOutput=true
            connection.instanceFollowRedirects = false
            connection.setRequestProperty("Content-Type","application/json");connection.setRequestProperty("x-goog-api-key",key)
            connection.outputStream.use { it.write(body.toByteArray(Charsets.UTF_8)) }
            val status = connection.responseCode
            val stream = when (status) {
                200 -> connection.inputStream
                429 -> connection.errorStream
                else -> null
            }
            return GeminiRetry.Response(status, stream?.bufferedReader()?.use { it.readText() }.orEmpty(),
                connection.getHeaderField("Retry-After"))
        } catch (_: java.io.IOException) { error("Sin conexión o tiempo de espera agotado. Se conserva la revisión anterior.") }
        finally { connection.disconnect() }
    }

    private fun readAnswer(model: String, body: String): String {
        val response = runCatching { JSONObject(body) }.getOrNull()
            ?: error("Gemini devolvió una respuesta inválida. Se conserva la revisión anterior.")
        keys.usage.record(model, response.optJSONObject("usageMetadata"))
        val candidate = response.optJSONArray("candidates")?.optJSONObject(0)
        val finish = candidate?.optString("finishReason").orEmpty()
        check(finish.isEmpty() || finish == "STOP") {
            "Gemini no completó la respuesta. Se conserva la revisión anterior."
        }
        val parts = candidate?.optJSONObject("content")?.optJSONArray("parts")
        val answer = parts?.let { content -> (0 until content.length()).mapNotNull { index ->
            content.optJSONObject(index)?.takeUnless { it.optBoolean("thought") }?.opt("text") as? String
        }.joinToString("\n") }.orEmpty()
        check(answer.isNotBlank()) { "Gemini no devolvió un análisis. Se conserva la revisión anterior." }
        return answer
    }
}

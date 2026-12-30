package com.trackermaster.core.data.insights

import com.trackermaster.core.domain.model.TaskDecisionFacts
import com.trackermaster.core.domain.model.TaskPriorityRules
import com.trackermaster.core.domain.model.Task
import com.trackermaster.core.domain.model.TaskOrdering
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.time.LocalDate
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import javax.inject.Inject
import javax.inject.Singleton

object TaskDecisionContract {
    fun body(facts: TaskDecisionFacts): JSONObject = JSONObject()
        .put("model", "gemini-decision-2")
        .put("input", JSONObject().put("done",facts.done).put("timing",facts.timing.wire).toString())
        .put("questions",JSONObject().put("priority",JSONObject().put("type","choice")
            .put("instructions","Clasifica exclusivamente según los campos. Si done es true elige completed; si es false, usa timing.")
            .put("criteria",JSONObject().put("urgent","Pendiente y fecha vencida o de hoy (overdue o today).")
                .put("scheduled","Pendiente con fecha futura (future).")
                .put("completed","done es true.")
                .put("unplanned","Pendiente sin fecha (unscheduled).")
                .put("unknown","Pendiente con fecha desconocida o inválida (unknown)."))))

    fun confirms(facts: TaskDecisionFacts,response:JSONObject):Boolean {
        val answer=response.optJSONObject("answers")?.optJSONObject("priority")?:return false
        val confidence=answer.opt("confidence") as? Number?:return false
        return answer.opt("type")=="choice" && TaskPriorityRules.isConfirmed(facts,answer.opt("choice") as? String,confidence.toDouble())
    }
}

@Singleton
class TaskDecisionClient @Inject constructor(private val keys:LifeApiKey) {
    private val orderingLock=Mutex()
    val configured get()=keys.isConfigured
    val automatic get()=keys.usage.automaticDecision
    fun setAutomatic(enabled:Boolean)=keys.usage.setAutomaticDecision(enabled)
    val fallback get()=keys.usage.decisionFallback
    fun setFallback(enabled:Boolean)=keys.usage.setDecisionFallback(enabled)
    fun ready()=keys.usage.decisionReady()
    fun summary()=keys.usage.decisionSummary()

    suspend fun order(task:Task,today:LocalDate):TaskOrdering?=withContext(Dispatchers.IO) {
        orderingLock.withLock {
            if(!automatic.value || !configured.value || !TaskOrderingContract.eligible(task))return@withLock null
            val body=TaskOrderingContract.body(task,today)
            val cacheKey=AggregatePayload.fingerprint(body.toString()+TaskOrderingContract.candidates(task).joinToString(","))
            // Store only positional decisions, not titles or prompts. Reuse across unchanged inputs.
            keys.usage.cachedOrdering(cacheKey)?.let { cached ->
                val parts=cached.split(";")
                val focus=parts.firstOrNull()?.toIntOrNull()
                val steps=parts.getOrNull(1).orEmpty().split(",").mapNotNull { it.toIntOrNull() }
                val candidates=TaskOrderingContract.candidates(task)
                if(focus!=null && focus in 0..2 && steps.distinct().size==steps.size && steps.all { it in candidates })
                    return@withLock TaskOrdering(focus,steps)
            }
            if(!ready())return@withLock null
            val key=keys.read()?:return@withLock null
            val primaryReady=keys.usage.decisionPrimaryReady()
            if(!primaryReady&&!fallback.value)return@withLock null
            val selected=if(primaryReady)"gemini-decision-2" else "gemini-decision-1"
            var attempt=requestOrdering(task,today,key,selected)
            if(selected=="gemini-decision-2"&&TaskOrderingContract.recoverablePrimaryStatus(attempt.status)) {
                keys.usage.pauseDecisionPrimary()
                if(fallback.value&&automatic.value&&ready())attempt=requestOrdering(task,today,key,"gemini-decision-1")
            }
            val result=attempt.result
            if(result==null) {keys.usage.decisionPause();return@withLock null}
            keys.usage.saveOrdering(cacheKey,"${result.focus};${result.steps.joinToString(",")}")
            result
        }
    }

    private data class OrderingAttempt(val result:TaskOrdering?,val status:Int?)
    private suspend fun requestOrdering(task:Task,today:LocalDate,key:String,model:String):OrderingAttempt {
        if(!automatic.value||(model=="gemini-decision-1"&&!fallback.value))return OrderingAttempt(null,null)
        var connection:HttpURLConnection?=null
        try {
            keys.usage.reserveDecision(model)
            kotlinx.coroutines.currentCoroutineContext().ensureActive()
            if(!automatic.value||(model=="gemini-decision-1"&&!fallback.value))return OrderingAttempt(null,null)
            val http=URL("https://generativelanguage.googleapis.com/v1beta/decisions").openConnection() as HttpURLConnection
            connection=http
            http.instanceFollowRedirects=false;http.requestMethod="POST";http.connectTimeout=10000;http.readTimeout=20000;http.doOutput=true
            http.setRequestProperty("Content-Type","application/json");http.setRequestProperty("x-goog-api-key",key)
            http.outputStream.use { it.write(TaskOrderingContract.body(task,today,model).toString().toByteArray(Charsets.UTF_8)) }
            val status=http.responseCode
            if(status!=200) {if(status==429)keys.usage.cooldown();return OrderingAttempt(null,status)}
            val raw=http.inputStream.bufferedReader(Charsets.UTF_8).use { reader ->
                val buffer=CharArray(32769);var count=0
                while(count<buffer.size){val n=reader.read(buffer,count,buffer.size-count);if(n<0)break;count+=n}
                check(count<=32768);String(buffer,0,count)
            }
            val response=JSONObject(raw);keys.usage.recordDecision(response,model)
            return OrderingAttempt(TaskOrderingContract.parse(task,response),status)
        }catch(e:CancellationException){throw e}
        catch(_:Exception){return OrderingAttempt(null,null)}
        finally{connection?.disconnect()}
    }

    /** Manual privacy-preserving check, independent of automatic ordering. No database access. */
    suspend fun verify(facts:TaskDecisionFacts,confirmedFreeTier:Boolean):String=withContext(Dispatchers.IO) {
        if(!confirmedFreeTier)return@withContext "Confirma primero el plan gratuito y el cupo disponible."
        if(!ready())return@withContext "Cupo manual de Decision 2 agotado o bloqueado hasta el siguiente día de cuota."
        val key=keys.read()?:return@withContext "Configura la clave Gemini en Ajustes."
        if(facts.done)return@withContext "La tarea ya está completada. No se requiere una consulta."
        var connection:HttpURLConnection?=null
        try {
            keys.usage.reserveDecision()
            val http=URL("https://generativelanguage.googleapis.com/v1beta/decisions").openConnection() as HttpURLConnection
            connection=http
            http.instanceFollowRedirects=false;http.requestMethod="POST";http.connectTimeout=15000;http.readTimeout=30000;http.doOutput=true
            http.setRequestProperty("Content-Type","application/json");http.setRequestProperty("x-goog-api-key",key)
            http.outputStream.use { it.write(TaskDecisionContract.body(facts).toString().toByteArray(Charsets.UTF_8)) }
            when(http.responseCode) {
                200 -> {
                    val raw=http.inputStream.bufferedReader(Charsets.UTF_8).use { reader ->
                        val buffer=CharArray(16385);var count=0
                        while(count<buffer.size){val n=reader.read(buffer,count,buffer.size-count);if(n<0)break;count+=n}
                        check(count<=16384);String(buffer,0,count)
                    }
                    val response=JSONObject(raw);keys.usage.recordDecision(response)
                    if(TaskDecisionContract.confirms(facts,response)) "Decision 2 confirmó la clasificación local."
                    else "Decision 2 no confirmó con suficiente confianza. Se conserva la clasificación local."
                }
                429 -> {keys.usage.cooldown();"Cuota del proveedor agotada. Se conserva la clasificación local."}
                else -> "Decision 2 no disponible. Se conserva la clasificación local."
            }
        }catch(e:CancellationException){throw e}
        catch(_:Exception){"No se confirmó Decision 2. Se conserva la clasificación local."}
        finally{connection?.disconnect()}
    }
}

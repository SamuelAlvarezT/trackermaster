package com.trackermaster.core.data.insights

import android.content.Context
import java.time.LocalDate
import java.time.ZoneId
import org.json.JSONObject
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

class AiMeter(context: Context) {
    private val prefs=context.getSharedPreferences("ai_meter",Context.MODE_PRIVATE)
    private val mutex=Mutex()
    private fun day()=LocalDate.now(ZoneId.of("America/Los_Angeles")).toString()
    val options=listOf("gemini-3.5-flash-lite","gemini-3.1-flash-lite","gemini-3.8-flash")
    private val decisionModel="gemini-decision-2"
    private val fallbackModel="gemini-decision-1"
    private val decisionCap=24
    private val voiceModel=TaskTranscribeContract.MODEL
    private val voiceCap=15
    private val ttsModel=ReportSpeechContract.MODEL
    private val ttsCap=3
    fun ttsReady()=prefs.getInt(day()+ttsModel,0)<ttsCap&&prefs.getLong("tts-pause-until",0L)<=System.currentTimeMillis()
    fun ttsValidated():Boolean {
        val date=runCatching { LocalDate.parse(prefs.getString("tts-validated",null)) }.getOrNull()?:return false
        val today=LocalDate.parse(day())
        return !date.isAfter(today)&&date.plusDays(30).isAfter(today)
    }
    fun markTtsValidated(){check(prefs.edit().putString("tts-validated",day()).commit())}
    fun ttsSummary()=prefs.getInt(day()+ttsModel,0).toString()+"/"+ttsCap+" audios hoy"
    fun pauseTts(){prefs.edit().putLong("tts-pause-until",System.currentTimeMillis()+15*60*1000L).apply();cooldown()}
    suspend fun reserveTts()=mutex.withLock {
        check(ttsReady())
        val wait=prefs.getLong("next",0L)-System.currentTimeMillis()
        check(wait<=22000)
        if(wait>0)delay(wait)
        check(ttsReady())
        val prefix=day()+ttsModel
        check(prefs.edit().putInt(prefix,prefs.getInt(prefix,0)+1).putLong("next",System.currentTimeMillis()+22000L).commit())
    }
    @Synchronized fun recordTts(usage:JSONObject?){
        if(usage==null)return
        val prefix=day()+ttsModel+"tokens"
        val count=usage.optLong("total_tokens",usage.optLong("total_input_tokens",0L)+usage.optLong("total_output_tokens",0L)).coerceAtLeast(0L)
        prefs.edit().putLong(prefix,prefs.getLong(prefix,0L)+count).apply()
    }
    fun transcribeReady() = prefs.getInt(day()+voiceModel,0)<voiceCap &&
        prefs.getLong("voice-pause-until",0L)<=System.currentTimeMillis()
    fun transcribeValidated():Boolean {
        val date=runCatching { LocalDate.parse(prefs.getString("voice-validated",null)) }.getOrNull()?:return false
        val today=LocalDate.parse(day())
        return !date.isAfter(today)&&date.plusDays(30).isAfter(today)
    }
    fun markTranscribeValidated() {
        check(prefs.edit().putString("voice-validated",day()).commit())
    }
    fun transcribeSummary()=prefs.getInt(day()+voiceModel,0).toString()+"/"+voiceCap+" solicitudes de voz hoy"
    fun pauseTranscribe() {
        prefs.edit().putLong("voice-pause-until",System.currentTimeMillis()+15*60*1000L).apply()
        cooldown()
    }
    suspend fun reserveTranscribe()=mutex.withLock {
        check(transcribeReady())
        val wait=prefs.getLong("next",0L)-System.currentTimeMillis()
        check(wait<=16000)
        if(wait>0)delay(wait)
        check(transcribeReady())
        val prefix=day()+voiceModel
        check(prefs.edit().putInt(prefix,prefs.getInt(prefix,0)+1)
            .putLong("next",System.currentTimeMillis()+6200L).commit())
    }
    @Synchronized fun recordTranscribe(usage:JSONObject?) {
        if(usage==null)return
        val prefix=day()+voiceModel+"tokens"
        val count=usage.optLong("total_tokens",usage.optLong("total_input_tokens",0L)+usage.optLong("total_output_tokens",0L)).coerceAtLeast(0L)
        prefs.edit().putLong(prefix,prefs.getLong(prefix,0L)+count).apply()
    }
    private val automaticDecisionState=kotlinx.coroutines.flow.MutableStateFlow(prefs.getBoolean("decision-auto-v1",false))
    val automaticDecision: kotlinx.coroutines.flow.StateFlow<Boolean> = automaticDecisionState
    private val decisionFallbackState=kotlinx.coroutines.flow.MutableStateFlow(prefs.getBoolean("decision-fallback-v1",false))
    val decisionFallback:kotlinx.coroutines.flow.StateFlow<Boolean> = decisionFallbackState
    fun setDecisionFallback(enabled:Boolean) {
        if(prefs.edit().putBoolean("decision-fallback-v1",enabled).commit())decisionFallbackState.value=enabled
    }
    fun setAutomaticDecision(enabled:Boolean) {
        if(prefs.edit().putBoolean("decision-auto-v1",enabled).commit()) automaticDecisionState.value=enabled
    }
    fun cachedOrdering(key:String):String?=prefs.getString("decision-order-v1/$key",null)
    fun saveOrdering(key:String,value:String) {
        val prefix="decision-order-v1/"
        val edit=prefs.edit()
        val entries=prefs.all.keys.filter { it.startsWith(prefix) }
        if(entries.size>=128) entries.forEach { edit.remove(it) }
        edit.putString(prefix+key,value).apply()
    }
    fun decisionPause() { prefs.edit().putLong("decision-pause-until",System.currentTimeMillis()+15*60*1000L).apply() }
    fun pauseDecisionPrimary() { prefs.edit().putLong("decision-primary-pause",System.currentTimeMillis()+15*60*1000L).apply() }
    fun decisionPrimaryReady()=prefs.getLong("decision-primary-pause",0L)<=System.currentTimeMillis()
    // The PC spent all six requests on this quota day. Never bypass that limit
    // by making an Android Decision request before the next Pacific day.
    private val decisionBlockedThrough="2026-12-25"
    private fun decisionCount(day:String)=prefs.getInt(day+decisionModel,0)+prefs.getInt(day+fallbackModel,0)
    fun decisionReady():Boolean=day()>decisionBlockedThrough && decisionCount(day())<decisionCap &&
        prefs.getLong("decision-pause-until",0L)<=System.currentTimeMillis()
    fun decisionSummary():String {
        val date=day();val primary=prefs.getInt(date+decisionModel,0);val backup=prefs.getInt(date+fallbackModel,0)
        return "${primary+backup}/$decisionCap solicitudes · D2: $primary · D1: $backup · ${prefs.getLong(date+decisionModel+"tokens",0L)+prefs.getLong(date+fallbackModel+"tokens",0L)} tokens informados"
    }
    suspend fun reserveDecision(selected:String=decisionModel)=mutex.withLock {
        require(selected==decisionModel||selected==fallbackModel)
        check(decisionReady()) { "Cupo de Decision 2 no disponible" }
        val wait=prefs.getLong("next",0L)-System.currentTimeMillis()
        check(wait<=16000) { "Pausa de cuota activa" }
        if(wait>0) delay(wait)
        check(decisionReady()) { "Cupo de Decision 2 no disponible" }
        val prefix=day()+selected
        check(prefs.edit().putInt(prefix,prefs.getInt(prefix,0)+1).putLong("next",System.currentTimeMillis()+6200L).commit())
    }
    @Synchronized fun recordDecision(response:JSONObject,selected:String=decisionModel) {
        require(selected==decisionModel||selected==fallbackModel)
        val usage=response.optJSONObject("usage")?:response.optJSONObject("usageMetadata")?:return
        val count=usage.optLong("total_tokens",usage.optLong("totalTokenCount",usage.optLong("total_input_tokens",usage.optLong("input_tokens",0L)))).coerceAtLeast(0L)
        val key=day()+selected+"tokens"
        prefs.edit().putLong(key,prefs.getLong(key,0L)+count).apply()
    }
    val model get()=prefs.getString("model",null)?.takeIf { it in options } ?: options.first()
    fun choose(value:String) { require(value in options); prefs.edit().putString("model",value).apply() }
    private fun cap(m:String)=if(m==options.last()) 15 else 350
    fun summary():String {
        val prefix=day()+model
        return "${prefs.getInt(prefix,0)}/${cap(model)} solicitudes · ${prefs.getLong(prefix+"tokens",0L)} tokens informados"
    }
    internal fun minimumSpacing(selected: String) = if (selected == options.last()) 15_500L else 6_200L
    suspend fun reserve(selected: String)=mutex.withLock {
        require(selected in options)
        checkProviderDay(selected)
        val now=System.currentTimeMillis()
        val wait=prefs.getLong("next",0L)-now
        check(wait<=16000) { "Pausa de cuota activa. Inténtalo más tarde." }
        if(wait>0) delay(wait)
        checkProviderDay(selected)
        val prefix=day()+selected
        val count=prefs.getInt(prefix,0)
        check(count<cap(selected)) { "Límite diario local alcanzado" }
        val interval=minimumSpacing(selected)
        val edit=prefs.edit()
        prefs.all.keys.filter { it.startsWith("20") && !it.startsWith(day()) }.forEach { edit.remove(it) }
        check(edit.putInt(prefix,count+1).putLong("next",System.currentTimeMillis()+interval).commit())
    }
    fun blockDaily(selected: String) {
        require(selected in options)
        check(prefs.edit().putString("provider-daily/$selected", day()).commit())
    }
    private fun checkProviderDay(selected: String) {
        check(prefs.getString("provider-daily/$selected", null) != day()) {
            "Cuota diaria de Gemini agotada hasta medianoche, hora del Pacífico."
        }
    }
    @Synchronized fun record(selected:String,usage:JSONObject?) {
        val key=day()+selected+"tokens"
        prefs.edit().putLong(key,prefs.getLong(key,0)+(usage?.optLong("totalTokenCount") ?: 0L)).apply()
    }
    fun cooldown() { prefs.edit().putLong("next",System.currentTimeMillis()+60000L).apply() }
}

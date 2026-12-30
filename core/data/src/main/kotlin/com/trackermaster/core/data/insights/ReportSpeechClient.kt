package com.trackermaster.core.data.insights

import android.util.Base64
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.nio.ByteBuffer
import java.nio.ByteOrder
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.math.roundToInt

object ReportSpeechContract {
    const val MODEL = "gemini-3.8-flash-tts"
    const val TEST = "Esta es una prueba de voz de TrackMaster. Todo está listo para continuar."
    private val descriptions = linkedMapOf(
        "habits" to "Cumplimiento de hábitos", "habits_unrecorded" to "Compromisos de hábitos sin registro",
        "tasks_done" to "Tareas completadas", "focus" to "Minutos de enfoque registrados"
    )
    private val savedTitles=mapOf("habits" to "Habits · cumplimiento","habits_unrecorded" to "Habits · Sin registro",
        "tasks_done" to "Tasks · completadas","focus" to "Focus · minutos efectivos")
    private fun render(provisional:Boolean, values:Map<String,Double>):String? {
        val items=descriptions.mapNotNull { (key,label)->
            val v=values[key]?.takeIf { it.isFinite()&&it>=0&&it<=10000000&&(key!="habits"||it<=100) }?:return@mapNotNull null
            label+": "+v.roundToInt()+(if(key=="habits") " por ciento." else ".")
        }
        if(items.isEmpty())return null
        return "Resumen de TrackMaster. "+(if(provisional)"Periodo provisional, sujeto a cambios. " else "Periodo cerrado. ")+
            items.joinToString(" ")+" Los indicadores sin datos suficientes se omiten."
    }
    fun live(r:LifeReport):String? = render(r.comparison.provisional,r.metrics.filter { it.hasData && it.key in descriptions }.associate { it.key to it.value })
    fun saved(calculated:String,provisional:Boolean):String? {
        // Only exact known labels and the numeric current value, never the
        // saved analysis, detail, dates or free-form text.
        val values=mutableMapOf<String,Double>()
        for((key,label) in savedTitles) {
            val matches=calculated.lineSequence().mapNotNull { line ->
                Regex("^"+Regex.escape(label)+": ([0-9]{1,8}\\.[0-9]{2}) (?:%|min)?\\s*· anterior ").find(line)?.groupValues?.get(1)?.toDoubleOrNull()
            }.toList()
            if(matches.size==1)values[key]=matches[0]
        }
        return render(provisional,values)
    }
    fun body(text:String):JSONObject {
        require(text.isNotBlank()&&text.length<=650)
        val content=JSONObject().put("type","text").put("text",text)
            .put("annotations",JSONArray().put(JSONObject().put("type","speech_metadata").put("style","clear, calm, natural Spanish narration")))
        return JSONObject().put("model",MODEL).put("store",false)
            .put("input",JSONArray().put(JSONObject().put("type","user_input").put("content",JSONArray().put(content))))
            .put("response_format",JSONObject().put("type","audio").put("mime_type","audio/wav"))
            .put("generation_config",JSONObject().put("speech_config",JSONArray().put(JSONObject().put("voice","Kore"))))
    }
    fun wav(response:JSONObject):ByteArray?=runCatching {
        check(response.optString("status")=="completed")
        val steps=response.getJSONArray("steps");val parts=mutableListOf<JSONObject>()
        for(i in 0 until steps.length()){
            val step=steps.optJSONObject(i)?:continue
            if(step.optString("type")!="model_output")continue
            val content=step.optJSONArray("content")?:continue
            for(j in 0 until content.length())content.optJSONObject(j)?.takeIf { it.optString("type")=="audio" }?.let(parts::add)
        }
        val part=parts.single();check(part.optString("mime_type")=="audio/wav")
        val encoded=part.getString("data");check(encoded.length in 1..4800000)
        val b=Base64.decode(encoded,Base64.DEFAULT);check(b.size in 44..3600000)
        val buf=ByteBuffer.wrap(b).order(ByteOrder.LITTLE_ENDIAN)
        fun tag(at:Int)=String(b,at,4,Charsets.US_ASCII)
        check(tag(0)=="RIFF"&&tag(8)=="WAVE"&&buf.getInt(4)==b.size-8)
        var at=12;var fmt=false;var data=false
        while(at+8<=b.size){
            val size=buf.getInt(at+4);check(size>=0&&size<=b.size-at-8)
            val end=at+8+size
            when(tag(at)){
                "fmt "->{check(!fmt&&size>=16&&buf.getShort(at+8).toInt()==1&&buf.getShort(at+10).toInt()==1&&
                    buf.getInt(at+12)==24000&&buf.getInt(at+16)==48000&&buf.getShort(at+20).toInt()==2&&buf.getShort(at+22).toInt()==16);fmt=true}
                "data"->{check(!data&&size>=4800&&size%2==0&&(at+8 until end).any{b[it].toInt()!=0});data=true}
            }
            at=end+(size%2)
        }
        check(at==b.size&&fmt&&data);b
    }.getOrNull()
}

@Singleton
class ReportSpeechClient @Inject constructor(private val keys:LifeApiKey) {
    private val lock=Mutex()
    val configured get()=keys.isConfigured
    fun validated()=keys.usage.ttsValidated()
    fun ready()=keys.usage.ttsReady()
    fun summary()=keys.usage.ttsSummary()
    suspend fun generate(text:String,test:Boolean,confirmed:Boolean):ByteArray?=withContext(Dispatchers.IO){
        lock.withLock {
            if(!confirmed||!ready()||(!test&&!validated())||(test&&text!=ReportSpeechContract.TEST))return@withLock null
            val key=keys.read()?:return@withLock null
            var connection:HttpURLConnection?=null
            try{
                keys.usage.reserveTts()
                currentCoroutineContext().ensureActive()
                val http=URL("https://generativelanguage.googleapis.com/v1beta/interactions").openConnection() as HttpURLConnection
                connection=http;http.instanceFollowRedirects=false;http.requestMethod="POST";http.connectTimeout=15000;http.readTimeout=60000;http.doOutput=true
                http.setRequestProperty("Content-Type","application/json");http.setRequestProperty("x-goog-api-key",key);http.setRequestProperty("Api-Revision","2026-05-20")
                http.outputStream.use { it.write(ReportSpeechContract.body(text).toString().toByteArray(Charsets.UTF_8)) }
                if(http.responseCode!=200){if(http.responseCode==429)keys.usage.pauseTts();return@withLock null}
                val raw=http.inputStream.bufferedReader(Charsets.UTF_8).use { reader ->
                    val out=StringBuilder();val buf=CharArray(8192)
                    while(true){val n=reader.read(buf);if(n<0)break;check(out.length+n<=5000000);out.append(buf,0,n)}
                    out.toString()
                }
                currentCoroutineContext().ensureActive()
                val response=JSONObject(raw);keys.usage.recordTts(response.optJSONObject("usage"))
                val wav=ReportSpeechContract.wav(response)?:return@withLock null
                if(test)keys.usage.markTtsValidated()
                wav
            }catch(e:CancellationException){throw e}catch(_:Exception){null}
            finally{connection?.disconnect()}
        }
    }
}

package com.trackermaster.feature.insights

import android.media.AudioAttributes
import android.media.MediaDataSource
import android.media.MediaPlayer
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.trackermaster.core.data.insights.ReportSpeechClient
import com.trackermaster.core.data.insights.ReportSpeechContract
import kotlinx.coroutines.CancellationException

@Composable
internal fun ReportSpeechButton(client:ReportSpeechClient,summary:String?) {
    val configured by client.configured.collectAsStateWithLifecycle()
    val lifecycle=LocalLifecycleOwner.current.lifecycle
    var stage by remember(summary) { mutableStateOf("closed") }
    var test by remember(summary) { mutableStateOf(true) }
    var audio by remember(summary) { mutableStateOf<ByteArray?>(null) }
    var player by remember(summary) { mutableStateOf<MediaPlayer?>(null) }
    var playing by remember(summary) { mutableStateOf(false) }
    var message by remember(summary) { mutableStateOf("") }
    fun stop(){
        player?.let{runCatching{it.release()}}
        player=null;playing=false
    }
    fun close(){stop();audio?.fill(0);audio=null;stage="closed"}
    DisposableEffect(lifecycle,summary){
        val observer=LifecycleEventObserver{_,e->if(e==Lifecycle.Event.ON_PAUSE||e==Lifecycle.Event.ON_STOP)close()}
        lifecycle.addObserver(observer)
        onDispose{lifecycle.removeObserver(observer);close()}
    }
    LaunchedEffect(stage,summary){
        if(stage=="generating"){
            try{
                audio=client.generate(if(test)ReportSpeechContract.TEST else summary.orEmpty(),test,true)
                message=if(audio==null)"No se confirmó el audio. Revisa la cuota y la conexión; no se reintentó."
                    else if(test)"Prueba de formato correcta. Escucha la muestra antes de usar los informes reales."
                    else "Audio generado. Puedes volver a escucharlo sin otra llamada."
                stage="result"
            }catch(e:CancellationException){throw e}
            catch(_:Exception){message="No se pudo generar el audio.";stage="result"}
        }
    }
    OutlinedButton(enabled=configured&&summary!=null&&stage=="closed",onClick={
        if(!client.ready()){message="Cupo de audio no disponible. "+client.summary();stage="result"}
        else{test=!client.validated();stage="confirm"}
    }){Text("Escuchar con Gemini")}
    if(stage!="closed"){
        AlertDialog(onDismissRequest={close()},title={Text(if(test)"Validar voz Gemini" else "Resumen hablado")},
            text={Column(verticalArrangement=Arrangement.spacedBy(8.dp)){
                Text(when(stage){
                    "confirm"->if(test)"Prueba ficticia sin información personal: "+ReportSpeechContract.TEST
                        else "Solo se enviará el siguiente texto agregado a Google:\n"+summary
                    "generating"->"Generando audio con Gemini 3.8 Flash TTS…"
                    else->message
                })
                if(stage=="confirm")Text("Confirma que AI Studio sigue en Free Tier y tiene cuota. "+client.summary()+" El audio solo se mantendrá en memoria mientras esté abierto el diálogo.")
                if(stage=="result"&&audio!=null)Row{
                    TextButton(onClick={
                        if(playing){stop()}
                        else {
                            val b=audio?:return@TextButton
                            stop()
                            try{
                                val m=MediaPlayer();player=m;playing=true
                                m.setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA).setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build())
                                m.setDataSource(object:MediaDataSource(){
                                    override fun getSize()=b.size.toLong()
                                    override fun readAt(position:Long,buffer:ByteArray,offset:Int,size:Int):Int{
                                        if(position<0||position>=b.size)return -1
                                        val n=minOf(size,b.size-position.toInt());b.copyInto(buffer,offset,position.toInt(),position.toInt()+n);return n
                                    }
                                    override fun close()=Unit
                                })
                                m.setOnPreparedListener{if(player===it)it.start()}
                                m.setOnCompletionListener{if(player===it)stop()}
                                m.setOnErrorListener{mp,_,_->if(player===mp){stop();message="No se pudo reproducir el audio."};true}
                                m.prepareAsync()
                            }catch(_:Exception){stop();message="No se pudo reproducir el audio."}
                        }
                    }){Text(if(playing)"Detener" else "Reproducir")}
                }
            }},
            confirmButton={when(stage){
                "confirm"->TextButton(onClick={stage="generating"}){Text("Generar audio")}
                "result"->TextButton(onClick={close()}){Text("Cerrar")}
                else->Unit
            }},
            dismissButton={if(stage!="result")TextButton(onClick={close()}){Text("Cancelar")}})
    }
}

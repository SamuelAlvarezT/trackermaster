package com.trackermaster.core.data.insights

import android.util.Base64
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.nio.ByteBuffer
import java.nio.ByteOrder

@RunWith(RobolectricTestRunner::class) @Config(sdk=[28])
class ReportSpeechContractTest {
    @Test fun savedSummaryUsesOnlyAggregates(){
        val text=ReportSpeechContract.saved(
            "Habits · cumplimiento: 50.00 % · anterior 30.00 %. PRIVATE\n"+
            "Tasks · completadas: 3.00  · anterior 1.00 . PRIVATE\n"+
            "Focus · minutos efectivos: 30.00 min · anterior 3.00 min. PRIVATE\n"+
            "Money · gastos: 123456.00 COP · anterior 0.00 COP. PRIVATE",true)!!
        assertTrue(text.contains("Periodo provisional"))
        assertTrue(text.contains("50 por ciento"))
        assertTrue(text.contains("Tareas completadas: 3"))
        assertTrue(text.contains("Minutos de enfoque registrados: 30"))
        assertFalse(text.contains("PRIVATE"));assertFalse(text.contains("123456"))
        assertNull(ReportSpeechContract.saved("Money · gastos: 12.00 COP · anterior 0.00 COP.",false))
    }
    @Test fun usesSingleVoiceWithoutExtraContext(){
        val req=ReportSpeechContract.body(ReportSpeechContract.TEST)
        assertEquals("gemini-3.8-flash-tts",req.getString("model"))
        assertFalse(req.getBoolean("store"))
        assertEquals("audio/wav",req.getJSONObject("response_format").getString("mime_type"))
        assertEquals("Kore",req.getJSONObject("generation_config").getJSONArray("speech_config").getJSONObject(0).getString("voice"))
    }
    @Test fun validatesWavAndRejectsMalformedAudio(){
        val b=ByteBuffer.allocate(4844).order(ByteOrder.LITTLE_ENDIAN)
        b.put("RIFF".toByteArray()).putInt(4836).put("WAVEfmt ".toByteArray()).putInt(16)
            .putShort(1).putShort(1).putInt(24000).putInt(48000).putShort(2).putShort(16)
            .put("data".toByteArray()).putInt(4800).put(1)
        val part=JSONObject().put("type","audio").put("mime_type","audio/wav").put("data",Base64.encodeToString(b.array(),Base64.NO_WRAP))
        val x=JSONObject().put("status","completed").put("steps",JSONArray().put(JSONObject().put("type","model_output").put("content",JSONArray().put(part))))
        assertEquals(4844,ReportSpeechContract.wav(x)?.size)
        assertNull(ReportSpeechContract.wav(x.put("status","in_progress")))
        x.put("status","completed");part.put("data","YmFk")
        assertNull(ReportSpeechContract.wav(x))
    }
}

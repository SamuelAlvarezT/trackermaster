package com.trackermaster.core.data.insights

import android.util.Base64
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk=[28])
class TaskTranscribeContractTest {
    @Test fun audioRequestHasOnlyAudioAndTranscriptionOptions() {
        val pcm = ByteArray(3200) { (it % 127).toByte() }
        val request = TaskTranscribeContract.body(pcm)
        assertEquals(setOf("model","input","store","generation_config"),request.keys().asSequence().toSet())
        assertEquals("gemini-transcribe-1",request.getString("model"))
        assertFalse(request.getBoolean("store"))
        val part = request.getJSONArray("input").getJSONObject(0)
        assertEquals(setOf("type","mime_type","data"),part.keys().asSequence().toSet())
        assertEquals("audio/l16;rate=16000",part.getString("mime_type"))
        assertArrayEquals(pcm,Base64.decode(part.getString("data"),Base64.DEFAULT))
    }
    @Test fun emptyOddAndOversizedClipsRejected() {
        for (size in listOf(0,3199,3201,TaskTranscribeContract.MAX_BYTES+2)) {
            assertTrue(runCatching { TaskTranscribeContract.body(ByteArray(size)) }.isFailure)
        }
    }
    @Test fun parsesOnlyCompletedText() {
        val part=JSONObject().put("type","text").put("text","  Revisar el cuaderno azul. ")
        val step=JSONObject().put("type","model_output").put("content",JSONArray().put(part))
        val response=JSONObject().put("status","completed").put("steps",JSONArray().put(step))
        assertEquals("Revisar el cuaderno azul.",TaskTranscribeContract.parse(response))
        assertTrue(TaskTranscribeContract.confirmsTest(TaskTranscribeContract.parse(response)!!))
        assertNull(TaskTranscribeContract.parse(response.put("status","in_progress")))
        assertNull(TaskTranscribeContract.parse(JSONObject().put("status","completed").put("output_text","")))
        assertNull(TaskTranscribeContract.parse(JSONObject().put("status","completed").put("output_text","x".repeat(501))))
    }
    @Test fun testDoesNotAcceptUnrelatedOrPartialSpeech() {
        assertTrue(TaskTranscribeContract.confirmsTest("Revisar el cuaderno azul."))
        assertFalse(TaskTranscribeContract.confirmsTest("Revisar el cuaderno"))
        assertFalse(TaskTranscribeContract.confirmsTest("Revisar el cuaderno azul y otras cosas"))
    }
}

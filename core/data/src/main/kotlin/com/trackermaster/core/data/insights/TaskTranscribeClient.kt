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
import java.text.Normalizer
import javax.inject.Inject
import javax.inject.Singleton

object TaskTranscribeContract {
    const val MODEL = "gemini-transcribe-1"
    const val SAMPLE_RATE = 16000
    const val MAX_SECONDS = 15
    const val MAX_BYTES = SAMPLE_RATE * MAX_SECONDS * 2
    const val TEST_PHRASE = "Revisar el cuaderno azul"

    fun body(pcm: ByteArray): JSONObject {
        require(pcm.size in 3200..MAX_BYTES && pcm.size % 2 == 0)
        return JSONObject().put("model", MODEL).put("store", false)
            .put("input", JSONArray().put(JSONObject().put("type", "audio")
                .put("mime_type", "audio/l16;rate=16000")
                .put("data", Base64.encodeToString(pcm, Base64.NO_WRAP))))
            .put("generation_config", JSONObject().put("transcription_config",
                JSONObject().put("mode", JSONObject().put("type", "verbatim"))
                    .put("language_codes", JSONArray().put("es-419"))))
    }

    fun parse(response: JSONObject): String? {
        if (response.optString("status") != "completed") return null
        val direct = response.opt("output_text") as? String
        val steps = response.optJSONArray("steps")
        val text = direct ?: buildString {
            if (steps != null) for (i in 0 until steps.length()) {
                val step = steps.optJSONObject(i) ?: continue
                if (step.optString("type") != "model_output") continue
                val parts = step.optJSONArray("content") ?: continue
                for (j in 0 until parts.length()) {
                    val part = parts.optJSONObject(j) ?: continue
                    if (part.optString("type") == "text") {
                        val value = part.opt("text") as? String ?: continue
                        if (isNotEmpty()) append(' ')
                        append(value)
                    }
                }
            }
        }
        if (text.length > 500 || text.any { it.isISOControl() && !it.isWhitespace() }) return null
        return text.trim().replace(Regex("\\s+"), " ").takeIf { it.isNotBlank() }
    }

    fun confirmsTest(text: String): Boolean {
        val normalized = Normalizer.normalize(text.lowercase(java.util.Locale.ROOT), Normalizer.Form.NFD)
            .replace(Regex("\\p{M}+"), "").replace(Regex("[^a-z ]"), "").trim()
            .replace(Regex("\\s+"), " ")
        return normalized == "revisar el cuaderno azul"
    }
}

@Singleton
class TaskTranscribeClient @Inject constructor(private val keys: LifeApiKey) {
    private val lock = Mutex()
    val configured get() = keys.isConfigured
    fun validated() = keys.usage.transcribeValidated()
    fun summary() = keys.usage.transcribeSummary()
    fun ready() = keys.usage.transcribeReady()

    // Only manually confirmed, bounded clips; no title, note, ID, location or other context.
    // The validation clip must contain the fictitious phrase explicitly disclosed in the UI.
    suspend fun transcribe(pcm: ByteArray, test: Boolean, confirmed: Boolean): String? =
        withContext(Dispatchers.IO) {
            lock.withLock {
                if (!confirmed || !ready() || (!test && !validated())) return@withLock null
                val key = keys.read() ?: return@withLock null
                val body = TaskTranscribeContract.body(pcm).toString().toByteArray(Charsets.UTF_8)
                var connection: HttpURLConnection? = null
                try {
                    keys.usage.reserveTranscribe()
                    currentCoroutineContext().ensureActive()
                    val http = URL("https://generativelanguage.googleapis.com/v1beta/interactions").openConnection() as HttpURLConnection
                    connection = http
                    http.instanceFollowRedirects = false
                    http.requestMethod = "POST"
                    http.connectTimeout = 15000
                    http.readTimeout = 35000
                    http.doOutput = true
                    http.setRequestProperty("Content-Type", "application/json")
                    http.setRequestProperty("x-goog-api-key", key)
                    http.setRequestProperty("Api-Revision", "2026-05-20")
                    http.setFixedLengthStreamingMode(body.size)
                    http.outputStream.use { it.write(body) }
                    if (http.responseCode != 200) {
                        if (http.responseCode == 429) keys.usage.pauseTranscribe()
                        return@withLock null
                    }
                    val raw = http.inputStream.bufferedReader(Charsets.UTF_8).use { reader ->
                        val buffer = CharArray(32769)
                        var count = 0
                        while (count < buffer.size) {
                            val n = reader.read(buffer, count, buffer.size - count)
                            if (n < 0) break
                            count += n
                        }
                        check(count <= 32768)
                        String(buffer, 0, count)
                    }
                    currentCoroutineContext().ensureActive()
                    val response = JSONObject(raw)
                    keys.usage.recordTranscribe(response.optJSONObject("usage"))
                    val text = TaskTranscribeContract.parse(response) ?: return@withLock null
                    if (test) {
                        if (!TaskTranscribeContract.confirmsTest(text)) return@withLock null
                        keys.usage.markTranscribeValidated()
                    }
                    text
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    null
                } finally {
                    body.fill(0)
                    connection?.disconnect()
                }
            }
        }
}

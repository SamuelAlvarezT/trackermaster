package com.trackermaster.core.data.insights

import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import org.json.JSONObject
import java.time.Instant
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter

object GeminiRetry {
    enum class Limit { DAILY, TEMPORARY, UNKNOWN }
    data class Response(val status: Int, val body: String, val retryAfter: String? = null)

    private val daily = Regex("per[ _-]*day|daily|\\brpd\\b|\\btpd\\b", RegexOption.IGNORE_CASE)
    private val temporary = Regex("per[ _-]*(minute|second)|\\brpm\\b|\\btpm\\b", RegexOption.IGNORE_CASE)
    private val permanent = Regex("billing[ _-]*(disabled|required|not[ _-]*enabled)|spend[ _-]*limit|monthly|per[ _-]*month", RegexOption.IGNORE_CASE)
    private val retryDuration = Regex("(\\d+)(?:\\.(\\d{1,9}))?s")
    private const val MAX_ATTEMPTS = 4
    private const val MAX_WAIT_MS = 60_000L

    fun classify(body: String): Limit {
        val error = errorBody(body) ?: return Limit.UNKNOWN
        val hints = buildList {
            add(error.optString("message"))
            val details = error.optJSONArray("details")
            for (i in 0 until (details?.length() ?: 0)) {
                val detail = details?.optJSONObject(i) ?: continue
                when (detail.optString("@type").substringAfterLast('/')) {
                    "google.rpc.QuotaFailure" -> {
                        val violations = detail.optJSONArray("violations")
                        for (j in 0 until (violations?.length() ?: 0)) {
                            val item = violations?.optJSONObject(j) ?: continue
                            for (key in listOf("quotaId", "quotaMetric", "description")) add(item.optString(key))
                        }
                    }
                    "google.rpc.ErrorInfo" -> {
                        add(detail.optString("reason"))
                        val metadata = detail.optJSONObject("metadata")
                        for (key in listOf("quota_limit", "quota_metric", "quotaLimit", "quotaMetric")) {
                            add(metadata?.optString(key).orEmpty())
                        }
                    }
                }
            }
        }
        return when {
            hints.any { daily.containsMatchIn(it) } -> Limit.DAILY
            hints.any { permanent.containsMatchIn(it) } -> Limit.UNKNOWN
            hints.any { temporary.containsMatchIn(it) } -> Limit.TEMPORARY
            else -> Limit.UNKNOWN
        }
    }

    suspend fun execute(
        request: suspend () -> Response,
        pause: suspend (Long) -> Unit = { delay(it) },
        minimumDelayMs: Long = 1_000L,
    ): Response {
        for (attempt in 1..MAX_ATTEMPTS) {
            currentCoroutineContext().ensureActive()
            val response = request()
            if (response.status != 429 || attempt == MAX_ATTEMPTS || classify(response.body) != Limit.TEMPORARY) return response
            val backoff = (minimumDelayMs shl (attempt - 1)).coerceIn(1_000L, MAX_WAIT_MS)
            val wait = maxOf(backoff, retryAfterMs(response))
            if (wait > MAX_WAIT_MS) return response
            pause(wait)
        }
        error("La solicitud de Gemini terminó sin respuesta.")
    }

    private fun retryAfterMs(response: Response): Long {
        val header = response.retryAfter?.trim()
        val headerMs = header?.toLongOrNull()?.let(::secondsToMillis)
            ?: header?.let { runCatching {
                ZonedDateTime.parse(it, DateTimeFormatter.RFC_1123_DATE_TIME).toInstant().toEpochMilli() -
                    Instant.now().toEpochMilli()
            }.getOrNull() } ?: 0L
        val details = errorBody(response.body)?.optJSONArray("details")
        var detailMs = 0L
        for (index in 0 until (details?.length() ?: 0)) {
            val detail = details?.optJSONObject(index) ?: continue
            if (detail.optString("@type").substringAfterLast('/') != "google.rpc.RetryInfo") continue
            val parts = retryDuration.matchEntire(detail.optString("retryDelay"))?.groupValues ?: continue
            val seconds = secondsToMillis(parts[1].toLongOrNull() ?: Long.MAX_VALUE)
            val fractionalMs = (parts[2].padEnd(9, '0').toLong() + 999_999L) / 1_000_000L
            detailMs = maxOf(detailMs, seconds + fractionalMs)
        }
        return maxOf(0L, headerMs, detailMs)
    }

    private fun secondsToMillis(seconds: Long) = seconds.coerceIn(0, MAX_WAIT_MS / 1_000 + 1) * 1_000

    private fun errorBody(body: String) = runCatching { JSONObject(body).optJSONObject("error") }.getOrNull()
}

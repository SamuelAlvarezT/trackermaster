package com.trackermaster.core.data.insights

import androidx.test.platform.app.InstrumentationRegistry
import com.trackermaster.core.domain.insights.DateSpan
import com.trackermaster.core.domain.insights.PeriodComparison
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import java.time.LocalDate

class GeminiNativeSafetyTest {
    @Before fun useOnlyTheValidationApk() {
        assumeTrue(InstrumentationRegistry.getInstrumentation().targetContext.packageName.startsWith("com.trackermaster.validation."))
    }

    @Test fun reportConsentStartsOffAndIsIndependent() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val prefs = context.getSharedPreferences("gemini_report_privacy", android.content.Context.MODE_PRIVATE)
        check(prefs.edit().clear().commit())
        try {
            val key = LifeApiKey(context)
            assertEquals(GeminiReportPrivacy(), key.reportPrivacy.value)
            val day = LocalDate.of(2027, 1, 2)
            val report = LifeReport(
                PeriodComparison(DateSpan(day, day), DateSpan(day.minusDays(1), day.minusDays(1)), day),
                listOf(
                    LifeMetric("habits", "Hábitos", 25.0),
                    LifeMetric("expense_COP", "Gasto ficticio", 42.0, "COP"),
                    LifeMetric("journal", "Diario ficticio", 2.0)
                ),
                emptyMap(), emptyMap(), emptyList(), emptyList()
            )
            fun metricKeys(privacy: GeminiReportPrivacy): Set<String> {
                val array = JSONObject(AggregatePayload.encode(report, privacy)).getJSONArray("metrics")
                return (0 until array.length()).map { array.getJSONObject(it).getString("metric") }.toSet()
            }
            assertEquals(setOf("habits"), metricKeys(key.reportPrivacy.value))
            key.setReportPrivacy(money = true)
            assertEquals(setOf("habits", "expense_COP"), metricKeys(key.reportPrivacy.value))
            key.setReportPrivacy(money = false, journal = true)
            assertEquals(setOf("habits", "journal"), metricKeys(LifeApiKey(context).reportPrivacy.value))
        } finally {
            check(prefs.edit().clear().commit())
        }
    }

    @Test fun reportValidatorRejectsMalformedOrUnexpectedContent() {
        val valid = """{"summary":"Hubo progreso.","difficulties":[],"actions":["Reserva un bloque."]}"""
        assertTrue(GeminiReviewContract.render(valid).contains("### Acciones sugeridas"))
        for (raw in listOf(
            "Texto libre",
            """{"summary":42,"difficulties":[],"actions":[]}""",
            """{"summary":"Hola","difficulties":[],"actions":[],"unknown":"Campo inesperado"}""",
            """{"summary":"Hola","summary":"Duplicado","difficulties":[],"actions":[]}""",
            """{"summary":"Hola","difficulties":[],"actions":["Uno","Dos","Tres","Cuatro"]}""",
            """{"summary":"Hola","difficulties":[],"actions":[]} extra"""
        )) {
            val failure = runCatching { GeminiReviewContract.render(raw) }.exceptionOrNull()
            assertTrue(failure?.message.orEmpty().contains("formato inválido"))
        }
    }

    @Test fun retriesOnlyTemporary429AndStopsAfterFourAttempts() = runBlocking {
        val temporary = GeminiRetry.Response(429, quota("GenerateRequestsPerMinutePerProjectPerModel"))
        val daily = GeminiRetry.Response(429, quota("GenerateRequestsPerDayPerProjectPerModel"))
        val ambiguous = GeminiRetry.Response(429, """{"error":{"status":"RESOURCE_EXHAUSTED"}}""", "3")
        val pauses = mutableListOf<Long>()
        var attempts = 0
        val exhausted = GeminiRetry.execute({ attempts++; temporary }, { pauses.add(it) })
        assertEquals(429, exhausted.status)
        assertEquals(4, attempts)
        assertEquals(listOf(1_000L, 2_000L, 4_000L), pauses)
        for (response in listOf(daily, ambiguous, temporary.copy(status = 503))) {
            attempts = 0
            assertSame(response, GeminiRetry.execute({ attempts++; response }, { fail("Reintento inesperado") }))
            assertEquals(1, attempts)
        }
        attempts = 0
        pauses.clear()
        val success = GeminiRetry.execute(
            { if (++attempts == 1) temporary.copy(retryAfter = "3") else GeminiRetry.Response(200, "ok") },
            { pauses.add(it) }
        )
        assertEquals(200, success.status)
        assertEquals(listOf(3_000L), pauses)
    }

    private fun quota(id: String) = """{"error":{"message":"Cuota alcanzada","details":[{"@type":"type.googleapis.com/google.rpc.QuotaFailure","violations":[{"quotaId":"$id"}]},{"@type":"type.googleapis.com/google.rpc.RetryInfo","retryDelay":"0.5s"}]}}"""
}

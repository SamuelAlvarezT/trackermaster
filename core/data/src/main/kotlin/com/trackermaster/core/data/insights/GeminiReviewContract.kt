package com.trackermaster.core.data.insights

import android.util.JsonReader
import android.util.JsonToken
import org.json.JSONObject
import java.io.StringReader

/** Only aggregates explicitly enabled by the user can leave the device. */
data class GeminiReportPrivacy(val money: Boolean = false, val journal: Boolean = false)

object GeminiReviewContract {
    const val INSTRUCTIONS = "Devuelve solo JSON con summary (texto), difficulties (lista de hasta tres textos) y actions (lista de hasta tres textos). Escribe en español, con texto plano y sin enlaces. Usa solo hechos de los datos, distingue dificultades de sugerencias y reconoce la falta de datos."
    private val keys = setOf("summary", "difficulties", "actions")

    fun schema(): JSONObject = JSONObject("""{
        "type":"object",
        "required":["summary","difficulties","actions"],
        "additionalProperties":false,
        "properties":{
          "summary":{"type":"string"},
          "difficulties":{"type":"array","maxItems":3,"items":{"type":"string"}},
          "actions":{"type":"array","maxItems":3,"items":{"type":"string"}}
        }
    }""")

    fun render(raw: String): String {
        val report = try {
            require(raw.length <= 8_000)
            JsonReader(StringReader(raw)).use { reader ->
                val seen = mutableSetOf<String>()
                var summary = ""
                var difficulties = emptyList<String>()
                var actions = emptyList<String>()
                reader.beginObject()
                while (reader.hasNext()) {
                    val name = reader.nextName()
                    require(name in keys && seen.add(name))
                    when (name) {
                        "summary" -> summary = readText(reader, 1_800)
                        "difficulties" -> difficulties = readList(reader)
                        "actions" -> actions = readList(reader)
                    }
                }
                reader.endObject()
                require(seen == keys && reader.peek() == JsonToken.END_DOCUMENT)
                Review(summary, difficulties, actions)
            }
        } catch (_: IllegalArgumentException) {
            invalid()
        } catch (_: IllegalStateException) {
            invalid()
        } catch (_: java.io.IOException) {
            invalid()
        }
        return buildString {
            appendLine("Interpretación de IA · Gemini")
            appendLine()
            appendLine(report.summary)
            if (report.difficulties.isNotEmpty()) {
                appendLine()
                appendLine("### Dificultades")
                report.difficulties.forEach { appendLine("- $it") }
            }
            if (report.actions.isNotEmpty()) {
                appendLine()
                appendLine("### Acciones sugeridas")
                report.actions.forEach { appendLine("- $it") }
            }
        }.trimEnd()
    }

    private data class Review(val summary: String, val difficulties: List<String>, val actions: List<String>)

    private fun readList(reader: JsonReader): List<String> = buildList {
        reader.beginArray()
        while (reader.hasNext()) {
            require(size < 3)
            val entry = readText(reader, 350)
            require(none { it.equals(entry, ignoreCase = true) })
            add(entry)
        }
        reader.endArray()
    }

    private fun readText(reader: JsonReader, limit: Int): String {
        require(reader.peek() == JsonToken.STRING)
        val value = reader.nextString().trim()
        require(value.isNotEmpty() && value.length <= limit && value.none { it.isISOControl() || it in "<>[]`" })
        require(!value.contains("://"))
        return value
    }

    private fun invalid(): Nothing =
        error("Gemini devolvió un informe con formato inválido. Se conserva la revisión anterior.")
}

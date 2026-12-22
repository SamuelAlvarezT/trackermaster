package com.trackermaster.core.data.reading

import android.graphics.Bitmap
import android.graphics.pdf.PdfRenderer
import android.os.ParcelFileDescriptor
import android.util.Xml
import androidx.core.text.HtmlCompat
import org.xmlpull.v1.XmlPullParser
import java.io.File
import java.io.InputStream
import java.net.URI
import java.util.zip.ZipFile
import kotlin.math.roundToInt

internal data class EpubIndex(val title: String?, val chapters: List<String>)

internal object ReadingDocument {
    fun epub(file: File): EpubIndex = ZipFile(file).use { zip ->
        var packagePath: String? = null
        xml(zip.readEntry("META-INF/container.xml", 128_000)) { node ->
            if (node.name == "rootfile" && packagePath == null) packagePath = node.attribute("full-path")
        }
        val path = requireNotNull(packagePath) { "El EPUB no tiene un índice válido." }
        val resources = mutableMapOf<String, String>()
        val spine = mutableListOf<String>()
        var title: String? = null
        xml(zip.readEntry(path, 1_000_000)) { node ->
            when (node.name.substringAfter(':')) {
                "title" -> if (title == null) title = node.nextText().trim().take(250).ifBlank { null }
                "item" -> {
                    val id = node.attribute("id")
                    val href = node.attribute("href")
                    if (id != null && href != null && node.attribute("media-type") in listOf("application/xhtml+xml", "text/html")) resources[id] = href
                }
                "itemref" -> node.attribute("idref")?.let(spine::add)
            }
        }
        val packageUri = URI(null, null, "/$path", null)
        val chapters = spine.mapNotNull(resources::get).mapNotNull { href ->
            val resolved = runCatching { packageUri.resolve(href).normalize() }.getOrNull() ?: return@mapNotNull null
            if (resolved.isAbsolute || resolved.authority != null) return@mapNotNull null
            resolved.path?.removePrefix("/")?.takeIf { zip.getEntry(it)?.isDirectory == false }
        }
        require(chapters.isNotEmpty()) { "El EPUB no contiene capítulos HTML legibles." }
        EpubIndex(title, chapters)
    }

    fun text(file: File, entries: List<String>, index: Int): String = ZipFile(file).use { zip ->
        val html = zip.readEntry(entries[index], 3_000_000).toString(Charsets.UTF_8)
            .replace(Regex("(?is)<(?:script|style)\\b[^>]*>.*?</(?:script|style)\\s*>"), "")
        HtmlCompat.fromHtml(html, HtmlCompat.FROM_HTML_MODE_LEGACY).toString().trim()
    }

    fun pageCount(file: File): Int = withPdf(file) { it.pageCount }

    fun page(file: File, index: Int): Bitmap = withPdf(file) { pdf ->
        pdf.openPage(index).use { page ->
            val scale = minOf(1200.0 / page.width, 1800.0 / page.height)
            Bitmap.createBitmap((page.width * scale).roundToInt().coerceAtLeast(1),
                (page.height * scale).roundToInt().coerceAtLeast(1), Bitmap.Config.ARGB_8888).apply {
                eraseColor(android.graphics.Color.WHITE)
                page.render(this, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
            }
        }
    }

    private fun <T> withPdf(file: File, block: (PdfRenderer) -> T): T {
        val descriptor = ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY)
        val renderer = try { PdfRenderer(descriptor) } catch (failure: Exception) {
            descriptor.close()
            throw failure
        }
        return renderer.use(block)
    }

    private fun xml(bytes: ByteArray, onStart: (XmlPullParser) -> Unit) {
        val parser = Xml.newPullParser()
        parser.setFeature(XmlPullParser.FEATURE_PROCESS_DOCDECL, false)
        parser.setInput(bytes.inputStream(), null)
        var event = parser.eventType
        while (event != XmlPullParser.END_DOCUMENT) {
            if (event == XmlPullParser.START_TAG) onStart(parser)
            event = parser.nextToken()
        }
    }

    private fun XmlPullParser.attribute(name: String) = getAttributeValue(null, name)
    private fun ZipFile.readEntry(path: String, limit: Int): ByteArray {
        val entry = requireNotNull(getEntry(path)) { "Falta una sección del EPUB." }
        require(!entry.isDirectory && entry.size <= limit) { "La sección del EPUB supera el límite." }
        return getInputStream(entry).use { stream ->
            java.io.ByteArrayOutputStream().also { stream.copyLimited(it, limit.toLong()) }.toByteArray()
        }
    }
}

internal fun InputStream.copyLimited(output: java.io.OutputStream, limit: Long) {
    val buffer = ByteArray(64 * 1024)
    var size = 0L
    while (true) {
        val count = read(buffer)
        if (count < 0) return
        size += count
        require(size <= limit) { "El archivo supera el límite admitido." }
        output.write(buffer, 0, count)
    }
}

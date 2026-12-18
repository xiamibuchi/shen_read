package io.shenread.core.epub

import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import org.jsoup.Jsoup
import org.jsoup.safety.Cleaner
import org.jsoup.safety.Safelist
import java.io.ByteArrayOutputStream
import java.net.URI
import java.util.Base64
import java.util.zip.ZipFile

/** A bounded, script-free web projection. Original publication anchors remain authoritative. */
object EpubWebDocuments {
    suspend fun chapter(path: String, href: String, text: EpubSpeechChapter): String {
        val job = currentCoroutineContext()
        return ZipFile(path).use { zip ->
            val name = requireNotNull(resourcePath(href)) { "EPUB 章节地址无效" }
            val source = requireNotNull(zip.readBounded(name, MAX_HTML)) { "EPUB 章节过大或已缺失" }.toString(Charsets.UTF_8)
            val document = Jsoup.parse(source)
            require(document.getAllElements().size <= MAX_ELEMENTS && text.spans.size <= MAX_SPANS) { "本章结构较复杂，暂用文字阅读" }
            document.select(
                "script,style,link,iframe,object,embed,form,input,button,textarea,select,svg,math,template",
            ).remove()
            document.getAllElements().forEach { node ->
                job.ensureActive()
                // Never trust author-provided coordinate or controller attributes.
                node.attributes().asList().filter { it.key.startsWith("data-") }.forEach { node.removeAttr(it.key) }
                node.attr("style", safeStyle(node.attr("style")))
            }
            text.spans.forEach { span ->
                job.ensureActive()
                val node = span.location.cssSelector?.let { selector ->
                    runCatching { document.selectFirst(selector) }.getOrNull()
                } ?: return@forEach
                // A selector without matching original text must not manufacture a reliable jump.
                if (node.text().replace(WHITESPACE, " ").trim() ==
                    text.text.substring(span.start, span.end).replace(WHITESPACE, " ").trim()
                ) {
                    node.attr("data-web-offset", span.start.toString())
                }
            }
            var totalImages = 0
            var imageCount = 0
            document.select("img").forEach { image ->
                job.ensureActive()
                val resolved = resolve(name, image.attr("src"))
                val type = resolved?.substringAfterLast('.')?.lowercase()?.let(IMAGE_TYPES::get)
                val bytes = if (type != null && imageCount < MAX_IMAGES && totalImages < MAX_IMAGE_TOTAL) {
                    zip.readBounded(requireNotNull(resolved), minOf(MAX_IMAGE, MAX_IMAGE_TOTAL - totalImages))
                } else {
                    null
                }
                if (bytes == null) {
                    image.removeAttr("src")
                } else {
                    totalImages += bytes.size
                    imageCount++
                    image.attr("src", "data:$type;base64," + Base64.getEncoder().encodeToString(bytes))
                }
                image.removeAttr("srcset")
            }
            val safe = Cleaner(SAFE).clean(document)
            safe.outputSettings().prettyPrint(false)
            safe.body().html()
        }
    }

    internal fun safeStyle(value: String): String = value.split(';').mapNotNull { declaration ->
        val parts = declaration.split(':', limit = 2)
        if (parts.size != 2) return@mapNotNull null
        val key = parts[0].trim().lowercase()
        val content = parts[1].trim()
        if (key !in STYLE_KEYS || content.length > MAX_STYLE_VALUE || !STYLE_VALUE.matches(content)) {
            null
        } else {
            "$key:$content"
        }
    }.joinToString(";")

    private fun resourcePath(href: String): String? = runCatching {
        val uri = URI(href)
        if (uri.isAbsolute || uri.rawAuthority != null || uri.rawQuery != null) {
            null
        } else {
            uri.normalize().path.removePrefix("/").takeIf { it.isNotBlank() && !it.startsWith("../") }
        }
    }.getOrNull()
    private fun resolve(base: String, relative: String): String? = runCatching {
        val uri = URI(relative)
        if (uri.isAbsolute || uri.rawAuthority != null) null else resourcePath(URI(base).resolve(uri).toString())
    }.getOrNull()
    private fun ZipFile.readBounded(name: String, limit: Int): ByteArray? {
        val entry = getEntry(name) ?: return null
        if (entry.isDirectory || entry.size !in 0..limit.toLong()) return null
        return getInputStream(entry).use { stream ->
            val output = ByteArrayOutputStream()
            val buffer = ByteArray(8192)
            while (true) {
                val count = stream.read(buffer, 0, minOf(buffer.size, limit + 1 - output.size()))
                if (count < 0) break
                output.write(buffer, 0, count)
                if (output.size() > limit) return@use null
            }
            output.toByteArray()
        }
    }
    private val SAFE = Safelist.relaxed().addTags("ruby", "rt", "rp", "section", "aside", "figure", "figcaption", "hr")
        .addAttributes(":all", "style", "id", "data-web-offset")
        .removeAttributes("a", "href").addProtocols("img", "src", "data")
    private val STYLE_KEYS = setOf(
        "text-align", "text-indent", "font-weight", "font-style", "font-size",
        "font-variant", "line-height", "letter-spacing", "white-space", "vertical-align", "writing-mode",
        "margin", "margin-left", "margin-right", "margin-top", "margin-bottom", "padding", "padding-left",
        "padding-right", "padding-top", "padding-bottom", "border-collapse", "border-width", "border-style",
    )
    private val STYLE_VALUE = Regex("[A-Za-z0-9 .%+\\-]+")
    private val WHITESPACE = Regex("\\s+")
    private val IMAGE_TYPES = mapOf(
        "png" to "image/png",
        "jpg" to "image/jpeg",
        "jpeg" to "image/jpeg",
        "gif" to "image/gif",
        "webp" to "image/webp",
        "avif" to "image/avif",
    )
    private const val MAX_HTML = 4 * 1024 * 1024
    private const val MAX_IMAGE = 2 * 1024 * 1024
    private const val MAX_IMAGE_TOTAL = 8 * 1024 * 1024
    private const val MAX_IMAGES = 64
    private const val MAX_STYLE_VALUE = 80
    private const val MAX_ELEMENTS = 20_000
    private const val MAX_SPANS = 2000
}

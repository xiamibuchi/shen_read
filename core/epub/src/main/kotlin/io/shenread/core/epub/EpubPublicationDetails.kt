package io.shenread.core.epub

import io.shenread.core.model.book.PublicationField
import org.jsoup.Jsoup
import org.jsoup.parser.Parser
import java.io.File
import java.util.zip.ZipFile

/** Reads only the bounded package documents; does not construct or disturb a reading session. */
object EpubPublicationDetails {
    private const val MAX_XML_BYTES = 4 * 1024 * 1024

    fun read(file: File): List<PublicationField> = ZipFile(file).use { zip ->
        fun document(path: String): org.jsoup.nodes.Document {
            val entry = requireNotNull(zip.getEntry(path)) { "EPUB 缺少出版信息" }
            require(entry.size in 0..MAX_XML_BYTES.toLong()) { "EPUB 出版信息过大" }
            val bytes = ByteArray(entry.size.toInt())
            zip.getInputStream(entry).use { input ->
                var offset = 0
                while (offset < bytes.size) {
                    val count = input.read(bytes, offset, bytes.size - offset)
                    require(count > 0) { "EPUB 出版信息不完整" }
                    offset += count
                }
                require(input.read() == -1) { "EPUB 出版信息长度无效" }
            }
            return Jsoup.parse(bytes.inputStream(), null, "", Parser.xmlParser())
        }
        val container = document("META-INF/container.xml")
        val rootFiles = container.allElements.filter { it.tagName().substringAfter(':') == "rootfile" }
        val root = rootFiles.firstOrNull { it.attr("media-type") == "application/oebps-package+xml" }
            ?: rootFiles.firstOrNull() ?: error("EPUB 缺少出版信息路径")
        val path = root.attr("full-path")
        require(path.isNotBlank() && !path.startsWith('/') && path.split('/').none { it == ".." })
        val metadata = document(path).allElements.firstOrNull { it.tagName().substringAfter(':') == "metadata" }
            ?: return@use emptyList()
        metadata.children().mapNotNull(::field).distinct()
    }

    private fun field(element: org.jsoup.nodes.Element): PublicationField? {
        val tag = element.tagName().substringAfter(':')
        val key = if (tag == "meta") {
            // Refinements (author sort/roles, identifier type, etc.) describe another field.
            if (element.hasAttr("refines")) return null
            element.attr("property").ifBlank { element.attr("name") }
        } else if (tag == "date") {
            val event = element.attr("opf:event").ifBlank { element.attr("event") }
            if (event.isBlank()) "date" else "date:$event"
        } else {
            tag
        }
        val value = element.text().ifBlank { element.attr("content") }.trim()
        return if (key.isBlank() || value.isBlank()) null else PublicationField(key, value)
    }
}

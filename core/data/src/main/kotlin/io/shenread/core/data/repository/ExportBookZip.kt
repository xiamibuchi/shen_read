package io.shenread.core.data.repository

import java.io.OutputStream
import java.util.zip.CRC32
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/** Actual EPUB 3 package. XML text is escaped instead of interpreted as markup. */
internal class ExportBookZip(output: OutputStream, title: String, author: String, count: Int) : AutoCloseable {
    private val zip = ZipOutputStream(output)
    init {
        val mime = "application/epub+zip".toByteArray()
        zip.putNextEntry(
            ZipEntry("mimetype").apply {
                method = ZipEntry.STORED
                size = mime.size.toLong()
                compressedSize = size
                crc = CRC32().apply { update(mime) }.value
            },
        )
        zip.write(mime)
        zip.closeEntry()
        entry(
            "META-INF/container.xml",
            """<?xml version="1.0"?>
            <container version="1.0" xmlns="urn:oasis:names:tc:opendocument:xmlns:container">
            <rootfiles><rootfile full-path="OPS/book.opf" media-type="application/oebps-package+xml"/></rootfiles>
            </container>
            """.trimIndent(),
        )
        val items = (0 until count).joinToString("") {
            "<item id='c" + it + "' href='c" + it + ".xhtml' media-type='application/xhtml+xml'/>"
        }
        val spine = (0 until count).joinToString("") { "<itemref idref='c" + it + "'/>" }
        val modified = java.time.Instant.now().truncatedTo(java.time.temporal.ChronoUnit.SECONDS)
        entry(
            "OPS/book.opf",
            "<package xmlns='http://www.idpf.org/2007/opf' version='3.0' unique-identifier='id'>" +
                "<metadata xmlns:dc='http://purl.org/dc/elements/1.1/'><dc:identifier id='id'>urn:uuid:" +
                java.util.UUID.randomUUID() + "</dc:identifier><dc:title>" + xml(title) + "</dc:title><dc:creator>" +
                xml(author) + "</dc:creator><dc:language>zh</dc:language><meta property='dcterms:modified'>" +
                modified + "</meta></metadata><manifest>" +
                "<item id='nav' href='nav.xhtml' media-type='application/xhtml+xml' properties='nav'/>" +
                items + "</manifest><spine>" + spine + "</spine></package>",
        )
    }
    fun navigation(titles: List<String>) {
        val links = titles.mapIndexed { index, value ->
            "<li><a href='c" + index + ".xhtml'>" + xml(value) + "</a></li>"
        }.joinToString("")
        entry(
            "OPS/nav.xhtml",
            "<html xmlns='http://www.w3.org/1999/xhtml' " +
                "xmlns:epub='http://www.idpf.org/2007/ops'><head><title>目录</title></head>" +
                "<body><nav epub:type='toc'><ol>" + links + "</ol></nav></body></html>",
        )
    }
    fun beginChapter(index: Int, title: String) {
        zip.putNextEntry(ZipEntry("OPS/c" + index + ".xhtml"))
        write("<html xmlns='http://www.w3.org/1999/xhtml'><head><title>" + xml(title) + "</title></head>")
        write("<body><h1>" + xml(title) + "</h1><pre style='white-space:pre-wrap'>")
    }
    fun text(text: String) = write(xml(text))
    fun endChapter() {
        write("</pre></body></html>")
        zip.closeEntry()
    }
    private fun write(text: String) = zip.write(text.toByteArray(Charsets.UTF_8))
    private fun entry(path: String, text: String) {
        zip.putNextEntry(ZipEntry(path))
        write(text)
        zip.closeEntry()
    }
    override fun close() = zip.close()
    companion object {
        fun xml(text: String): String = text.filter { it >= ' ' || it == '\n' || it == '\r' || it == '\t' }
            .replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")
            .replace("\"", "&quot;").replace("'", "&apos;")
    }
}

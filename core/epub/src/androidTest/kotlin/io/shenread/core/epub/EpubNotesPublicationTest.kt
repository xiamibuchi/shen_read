package io.shenread.core.epub

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import org.junit.Assert.*
import org.junit.Test
import java.io.File
import java.util.UUID
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class EpubNotesPublicationTest {
    @Test fun realPublicationResolvesCrossResourceRoleNotesAndKeepsFormattingAndLinks() = runBlocking {
        withPublication(
            "<aside id='note' role='doc-footnote'><p><b>注释正文</b>" +
                "<ruby>漢<rt>hàn</rt></ruby><a href='chapter.xhtml#origin'>返回链接</a></p></aside>",
        ) { session ->
            val href = session.metadata.readingOrder.last().href + "#note"
            val note = session.noteDocuments.read(href)!!
            assertTrue(note.semantic)
            assertTrue(note.html.contains("<b>注释正文</b>"))
            assertTrue(note.html.contains("<rt>hàn</rt>"))
            assertTrue(note.html.contains("chapter.xhtml%23origin"))
            assertNull(session.noteDocuments.read(href.substringBefore('#') + "#missing"))
            assertNull(session.noteDocuments.asset(href))
        }
    }

    @Test fun oversizedChapterIsBoundedAndFailsWithoutANavigatorOrPositionChange() = runBlocking {
        withPublication("<aside id='note' epub:type='footnote'>" + "字".repeat(800_000) + "</aside>") { session ->
            try {
                session.noteDocuments.read(session.metadata.readingOrder.last().href + "#note")
                fail("Oversized note chapter accepted")
            } catch (error: IllegalArgumentException) {
                assertTrue(error.message.orEmpty().contains("章节过大"))
            }
            assertNull(session.navigator)
            assertNull(session.note.value)
        }
    }
    private suspend fun withPublication(body: String, action: suspend (ReadiumSession) -> Unit) {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val file = File(context.cacheDir, "notes-" + UUID.randomUUID() + ".epub")
        val entries = mapOf(
            "mimetype" to "application/epub+zip",
            "META-INF/container.xml" to "<container xmlns='urn:oasis:names:tc:opendocument:xmlns:container' " +
                "version='1.0'><rootfiles><rootfile full-path='content.opf' " +
                "media-type='application/oebps-package+xml'/></rootfiles></container>",
            "content.opf" to """
                <package xmlns='http://www.idpf.org/2007/opf' version='3.0' unique-identifier='id'>
                <metadata xmlns:dc='http://purl.org/dc/elements/1.1/'><dc:identifier id='id'>notes</dc:identifier>
                <dc:title>Notes</dc:title><dc:language>zh</dc:language></metadata>
                <manifest><item id='c' href='chapter.xhtml' media-type='application/xhtml+xml'/>
                <item id='n' href='notes.xhtml' media-type='application/xhtml+xml'/></manifest>
                <spine><itemref idref='c'/><itemref idref='n'/></spine></package>
            """.trimIndent(),
            "chapter.xhtml" to "<html xmlns='http://www.w3.org/1999/xhtml'><head><title>Chapter</title></head>" +
                "<body><p id='origin'>阅读正文</p></body></html>",
            "notes.xhtml" to "<html xmlns='http://www.w3.org/1999/xhtml' xmlns:epub='http://www.idpf.org/2007/ops'>" +
                "<head><meta charset='utf-8'/><title>Notes</title></head><body>" + body + "</body></html>",
        )
        ZipOutputStream(file.outputStream()).use { zip ->
            entries.forEach { (path, text) ->
                zip.putNextEntry(ZipEntry(path))
                zip.write(text.toByteArray())
                zip.closeEntry()
            }
        }
        try {
            val session = withContext(Dispatchers.IO) { EpubEngines.create(context).open(file.path) as ReadiumSession }
            try {
                action(session)
            } finally {
                withContext(Dispatchers.Main) { session.close() }
            }
        } finally {
            file.delete()
        }
    }
}

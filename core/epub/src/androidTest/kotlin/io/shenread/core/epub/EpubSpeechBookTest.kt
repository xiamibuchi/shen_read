package io.shenread.core.epub

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Test
import java.io.File
import java.util.UUID
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class EpubSpeechBookTest {
    @Test fun speechLeaseKeepsDataAliveAfterReaderClosesAndLastReleaseClosesPublication() = runBlocking {
        withBook("<p id='first'>第一句。第二句。</p><p id='last'>第三句。</p>") { file, session ->
            val lease = requireNotNull(EpubSpeechBooks.acquire(file.path, "speech-test"))
            try {
                withContext(Dispatchers.Main) { session.close() }
                assertNull(session.navigator)
                val chapter = lease.chapter(0)
                assertTrue(chapter.text.contains("第一句。第二句。"))
                val offset = chapter.text.indexOf("第二句")
                val location = chapter.locationAt(offset, offset + 4)
                assertEquals("第二句。", location.highlight)
                assertEquals(offset, chapter.offsetOf(location))
                assertTrue(location.href.endsWith("chapter.xhtml"))
                assertNotNull(location.cssSelector)
                val paragraph = requireNotNull(chapter.paragraphAt(offset))
                assertEquals("第一句。第二句。", paragraph.highlight)
                assertSame(paragraph, chapter.paragraphAt(offset + 1))
                assertNull(paragraph.before)
                assertNull(paragraph.after)
                assertSame(chapter, lease.chapter(0))
                assertEquals(2, lease.chapterCount)
                assertTrue(lease.chapter(1).text.isEmpty())
            } finally {
                lease.close()
            }
            assertNull(EpubSpeechBooks.acquire(file.path, "speech-test"))
        }
    }

    @Test fun chunkedChapterProducesOriginalAnchorsAcrossAllRenderParts() = runBlocking {
        withBook((1..5000).joinToString("") { "<p id='p$it'>第${it}段。长章节听书需要保留原文定位，并且跨分块连续朗读。</p>" }) { file, session ->
            assertTrue(session.chunksActive())
            val lease = requireNotNull(EpubSpeechBooks.acquire(file.path, "speech-test"))
            try {
                val chapter = lease.chapter(0)
                assertTrue(chapter.text.contains("第1段"))
                assertTrue(chapter.text.contains("第5000段"))
                val at = chapter.text.indexOf("第4500段")
                val target = chapter.locationAt(at)
                assertFalse(target.href.contains("_shenread_part"))
                assertEquals(at, chapter.offsetOf(target))
            } finally {
                lease.close()
            }
        }
    }

    private suspend fun withBook(body: String, action: suspend (File, ReadiumSession) -> Unit) {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val folder = File(context.cacheDir, "speech-" + UUID.randomUUID()).apply { mkdirs() }
        val file = File(folder, "book.epub")
        val entries = mapOf(
            "mimetype" to "application/epub+zip",
            "META-INF/container.xml" to
                "<container xmlns='urn:oasis:names:tc:opendocument:xmlns:container' version='1.0'><rootfiles><rootfile full-path='book.opf' media-type='application/oebps-package+xml'/></rootfiles></container>",
            "book.opf" to """<package xmlns='http://www.idpf.org/2007/opf' version='3.0' unique-identifier='id'>
                <metadata xmlns:dc='http://purl.org/dc/elements/1.1/'><dc:identifier id='id'>speech</dc:identifier><dc:title>听书测试</dc:title><dc:language>zh</dc:language></metadata>
                <manifest><item id='c' href='chapter.xhtml' media-type='application/xhtml+xml'/><item id='e' href='empty.xhtml' media-type='application/xhtml+xml'/></manifest>
                <spine><itemref idref='c'/><itemref idref='e'/></spine></package>""",
            "chapter.xhtml" to
                "<html xmlns='http://www.w3.org/1999/xhtml'><head><title>正文</title></head><body>$body</body></html>",
            "empty.xhtml" to
                "<html xmlns='http://www.w3.org/1999/xhtml'><head><title>空白</title></head><body></body></html>",
        )
        ZipOutputStream(file.outputStream()).use { zip ->
            entries.forEach { (path, value) ->
                zip.putNextEntry(ZipEntry(path))
                zip.write(value.toByteArray())
                zip.closeEntry()
            }
        }
        val session =
            withContext(Dispatchers.IO) {
                EpubEngines.create(context).open(file.path, revision = "speech-test") as ReadiumSession
            }
        try {
            action(file, session)
        } finally {
            withContext(Dispatchers.Main) { session.close() }
            EpubEngines.removeBookCaches(context, folder)
            file.delete()
            folder.delete()
        }
    }
}

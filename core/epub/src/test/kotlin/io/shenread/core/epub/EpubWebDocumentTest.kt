package io.shenread.core.epub

import io.shenread.core.model.book.EpubLocation
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class EpubWebDocumentTest {
    @Test fun untrustedMarkupCannotRunScriptsOrLoadExternalResourcesAndCoordinatesAreOwned() = runBlocking {
        val file = File.createTempFile("web-epub", ".epub")
        try {
            ZipOutputStream(file.outputStream()).use { zip ->
                zip.putNextEntry(ZipEntry("OPS/ch.xhtml"))
                zip.write(
                    """<html><head><style>@import 'https://bad';</style></head><body>
                    <script>alert(1)</script><iframe src='/api/v1/library/books'></iframe>
                    <p id='real' onclick='steal()' data-web-offset='999' style='text-align:center;background:url(https://bad)'>你好世界</p>
                    <img src='https://bad/a.jpg' onerror='steal()'><a href='/api/v1/library/books'>链接</a>
                    <form action='/api/v1/devices/revoke'><button>提交</button></form></body></html>""".toByteArray(),
                )
                zip.closeEntry()
            }
            val text = EpubSpeechChapter(
                "章",
                "你好世界",
                listOf(
                    EpubSpeechSpan(
                        0,
                        4,
                        EpubLocation("OPS/ch.xhtml", cssSelector = "#real"),
                    ),
                ),
            )
            val safe = EpubWebDocuments.chapter(file.path, "OPS/ch.xhtml", text)
            assertFalse(safe.contains("<script"))
            assertFalse(safe.contains("<iframe"))
            assertFalse(safe.contains("onclick"))
            assertFalse(safe.contains("onerror"))
            assertFalse(safe.contains("https://bad"))
            assertFalse(safe.contains("href="))
            assertFalse(safe.contains("<form"))
            assertFalse(safe.contains("999"))
            assertTrue(safe.contains("data-web-offset=\"0\""))
            assertTrue(safe.contains("text-align:center"))
        } finally {
            file.delete()
        }
    }

    @Test fun styleProjectionRejectsFunctionsAndEscapeSequences() {
        assertEquals(
            "font-weight:bold;text-align:right",
            EpubWebDocuments.safeStyle(
                "position:fixed;background-image:url(x);font-weight:bold;text-align:right;line-height:expression(x);font-size:var(--x)",
            ),
        )
    }
}

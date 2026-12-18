package io.shenread.core.epub

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.util.UUID
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class EpubWebResourcesPublicationTest {
    @Test fun originalManifestReadsOnlyDeclaredLocalResourcesAndClosesSession() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val file = File(context.cacheDir, "web-resources-${UUID.randomUUID()}.epub")
        val entries = mapOf(
            "mimetype" to "application/epub+zip",
            "META-INF/container.xml" to """
                <container xmlns="urn:oasis:names:tc:opendocument:xmlns:container" version="1.0">
                <rootfiles><rootfile full-path="book.opf" media-type="application/oebps-package+xml"/></rootfiles>
                </container>
            """.trimIndent(),
            "book.opf" to """
                <package xmlns="http://www.idpf.org/2007/opf" version="3.0" unique-identifier="id">
                <metadata xmlns:dc="http://purl.org/dc/elements/1.1/">
                <dc:identifier id="id">web-resource-test</dc:identifier><dc:title>网页资源</dc:title>
                <dc:language>zh</dc:language></metadata><manifest>
                <item id="c" href="Text/chapter.xhtml" media-type="application/xhtml+xml"/>
                <item id="s" href="Styles/main.css" media-type="text/css"/>
                <item id="j" href="script.js" media-type="text/javascript"/>
                <item id="r" href="https://external.invalid/remote.css" media-type="text/css"/>
                </manifest><spine><itemref idref="c"/></spine></package>
            """.trimIndent(),
            "Text/chapter.xhtml" to """
                <html xmlns="http://www.w3.org/1999/xhtml"><head><title>正文</title>
                <link rel="stylesheet" href="../Styles/main.css"/></head><body><p>原文😀</p></body></html>
            """.trimIndent(),
            "Styles/main.css" to "p{font-weight:bold}",
            "script.js" to "alert('author script must not be served')",
            "not-declared.txt" to "This local entry is deliberately outside the OPF manifest",
        )
        try {
            ZipOutputStream(file.outputStream()).use { zip ->
                entries.forEach { (path, value) ->
                    zip.putNextEntry(ZipEntry(path))
                    zip.write(value.toByteArray())
                    zip.closeEntry()
                }
            }
            withContext(Dispatchers.IO) {
                EpubPackageGuard.validate(file)
                val engine = EpubEngines.create(context)
                engine.open(file.path, prepareReading = false, revision = "resource-test").use { session ->
                    val resources = session.webResources
                    assertTrue(resources.any { it.href == "Text/chapter.xhtml" })
                    assertTrue(resources.any { it.href == "Styles/main.css" })
                    assertFalse(resources.any { it.href == "script.js" || it.href.startsWith("https:") })
                    val css = session.webResource("Styles/main.css")
                    assertEquals("text/css", css.mediaType)
                    assertEquals(entries["Styles/main.css"], css.bytes.toString(Charsets.UTF_8))
                    val chapter = session.webResource("Text/chapter.xhtml").bytes.toString(Charsets.UTF_8)
                    assertTrue(chapter.contains("原文😀"))
                    for (path in listOf("../book.opf", "book.opf", "not-declared.txt", "script.js", "/api/v1/books")) {
                        assertTrue(path, runCatching { session.webResource(path) }.isFailure)
                    }
                }
            }
        } finally {
            file.delete()
        }
    }
}

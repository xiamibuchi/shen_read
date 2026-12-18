package io.shenread.core.data.repository

import org.junit.Assert.*
import org.junit.Test
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream
import javax.xml.parsers.DocumentBuilderFactory

class BookExportZipTest {
    @Test fun epubHasStoredMimetypeRealSpineNavigationAndEscapedChineseText() {
        val file = File.createTempFile("export-epub", ".epub")
        try {
            ExportBookZip(file.outputStream(), "书<&名", "作'者", 2).use { writer ->
                writer.navigation(listOf("第一章", "第二章"))
                repeat(2) { index ->
                    writer.beginChapter(index, "章<&")
                    writer.text("中文<script>&内容\n下一行")
                    writer.endChapter()
                }
            }
            ZipFile(file).use { zip ->
                val first = zip.entries().nextElement()
                assertEquals("mimetype", first.name)
                assertEquals(ZipEntry.STORED, first.method)
                assertEquals("application/epub+zip", zip.getInputStream(first).reader().readText())
                val parser = DocumentBuilderFactory.newInstance().apply { isNamespaceAware = true }.newDocumentBuilder()
                val opf = zip.getInputStream(zip.getEntry("OPS/book.opf")).use(parser::parse)
                assertEquals(2, opf.getElementsByTagNameNS("http://www.idpf.org/2007/opf", "itemref").length)
                val page = zip.getInputStream(zip.getEntry("OPS/c1.xhtml")).use(parser::parse)
                assertTrue(page.documentElement.textContent.contains("中文<script>&内容"))
                assertEquals(0, page.getElementsByTagName("script").length)
                assertNotNull(zip.getEntry("OPS/nav.xhtml"))
            }
        } finally {
            file.delete()
        }
    }

    @Test fun backupRoundTripValidatesAssetsBeforeExposure() = withDirectory { directory ->
        val source = File(directory, "chapter-0.txt").apply { writeText("中文原文") }
        val backup = File(directory, "archive.zip")
        val hash = ReadingArchiveFiles.hash(source)
        ReadingArchiveFiles.write(backup, "{\"format\":1}", mapOf(source.name to source)) {}
        val output = File(directory, "output").apply { mkdirs() }
        ReadingArchiveFiles.extract(backup, output, mapOf(source.name to hash)) {}
        assertEquals(source.readText(), File(output, source.name).readText())
        assertEquals("{\"format\":1}", ReadingArchiveFiles.metadata(backup))
    }

    @Test fun tamperedAssetIsRejected() = withDirectory { directory ->
        val backup = archive(directory, "chapter-0.txt", "被篡改")
        assertFails { ReadingArchiveFiles.extract(backup, directory, mapOf("chapter-0.txt" to "0".repeat(64))) {} }
    }

    @Test fun traversalAndUnknownEntriesAreRejected() = withDirectory { directory ->
        val backup = archive(directory, "../outside.txt", "不允许")
        assertFails { ReadingArchiveFiles.extract(backup, directory, mapOf("../outside.txt" to "unused")) {} }
        assertFails { ReadingArchiveFiles.extract(backup, directory, emptyMap()) {} }
        assertFalse(File(directory.parentFile, "outside.txt").exists())
    }

    @Test fun copyingHonorsExpandedLimitAndCancellation() {
        assertFails {
            ReadingArchiveFiles.copy(ByteArray(11).inputStream(), java.io.ByteArrayOutputStream(), 10) {}
        }
        var cancelled = false
        try {
            ReadingArchiveFiles.copy(ByteArray(11).inputStream(), java.io.ByteArrayOutputStream(), 20) {
                throw java.util.concurrent.CancellationException()
            }
        } catch (_: java.util.concurrent.CancellationException) {
            cancelled = true
        }
        assertTrue(cancelled)
    }

    private fun archive(directory: File, name: String, text: String): File {
        val file = File(directory, "input.zip")
        ZipOutputStream(file.outputStream()).use { zip ->
            for ((key, value) in mapOf("reading-backup.json" to "{}", name to text)) {
                zip.putNextEntry(ZipEntry(key))
                zip.write(value.toByteArray())
                zip.closeEntry()
            }
        }
        return file
    }
    private fun assertFails(action: () -> Unit) {
        var failed = false
        try {
            action()
        } catch (_: IllegalArgumentException) {
            failed = true
        }
        assertTrue(failed)
    }
    private fun withDirectory(action: (File) -> Unit) {
        val directory = java.nio.file.Files.createTempDirectory("book-export-test").toFile()
        try {
            action(directory)
        } finally {
            directory.deleteRecursively()
        }
    }
}

package io.shenread.core.archive

import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayOutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class ZipArchiveEngineTest {
    @get:Rule val temporary = TemporaryFolder()

    @Test fun zipUsesTheSameEntryLimitsAndStreamingExtractionContract() {
        val file = temporary.newFile("data.zip")
        ZipOutputStream(file.outputStream()).use {
            it.putNextEntry(ZipEntry("a.txt"))
            it.write("正文".toByteArray())
            it.closeEntry()
        }
        val engine = ArchiveEngines.forFile(file)
        val item = engine.inspect(file) {}.single()
        val output = ByteArrayOutputStream()
        engine.openExtraction(file).use { it.extract(item, output) {} }
        assertEquals("正文", output.toString("UTF-8"))
        assertThrows(IllegalArgumentException::class.java) {
            ArchiveEngines.forFile(file, ArchiveLimits(entryBytes = 1)).inspect(file) {}
        }
    }
}

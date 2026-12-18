package io.shenread.core.data.localbook

import kotlinx.coroutines.CancellationException
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayOutputStream
import java.util.zip.CRC32
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class PageArchiveTest {
    @get:Rule val temporary = TemporaryFolder()
    private fun archive(vararg names: String) = temporary.newFile().apply {
        ZipOutputStream(outputStream()).use { zip ->
            names.forEach { name ->
                zip.putNextEntry(ZipEntry(name))
                zip.write(byteArrayOf(1, 2, 3))
                zip.closeEntry()
            }
        }
    }

    @Test fun naturalOrderSupportsNestedPathsAndLargeNumbers() {
        val file =
            archive(
                "chapter10/1.jpg",
                "chapter2/10.PNG",
                "chapter2/2.webp",
                "__MACOSX/x.jpg",
                ".hidden.jpg",
                "ComicInfo.xml",
            )
        val pages = ZipPageArchive().inspect(file) {}
        assertEquals(listOf("chapter2/2.webp", "chapter2/10.PNG", "chapter10/1.jpg"), pages.map { it.id })
        assertTrue(NaturalPageOrder.compare("99999999999999999999.jpg", "100000000000000000000.jpg") < 0)
    }

    @Test fun rejectsEpubInsteadOfImportingItsCoverAsAComic() {
        val file = archive("cover.jpg", "META-INF/container.xml")
        assertThrows(IllegalArgumentException::class.java) { ZipPageArchive().inspect(file) {} }
    }

    @Test fun rejectsTraversalAbsoluteAndWindowsPaths() {
        listOf("../outside.jpg", "/outside.jpg", "C:/outside.jpg", "folder\\outside.jpg").forEach { name ->
            assertThrows(IllegalArgumentException::class.java) { ZipPageArchive().inspect(archive(name)) {} }
        }
    }

    @Test fun enforcesEntryPageAndInflatedByteLimits() {
        val file = archive("1.jpg", "2.jpg", "info.xml")
        listOf(
            ZipPageArchive(entryLimit = 2),
            ZipPageArchive(pageLimit = 1),
            ZipPageArchive(pageByteLimit = 2),
            ZipPageArchive(totalByteLimit = 5),
        ).forEach { adapter ->
            assertThrows(IllegalArgumentException::class.java) { adapter.inspect(file) {} }
        }
    }

    @Test fun extractionChecksSizeCrcAndCancellation() {
        val file = archive("1.jpg")
        val adapter = ZipPageArchive()
        val page = adapter.inspect(file) {}.single()
        val output = ByteArrayOutputStream()
        adapter.extract(file, page, output) {}
        assertArrayEquals(byteArrayOf(1, 2, 3), output.toByteArray())
        assertThrows(IllegalArgumentException::class.java) { adapter.extract(file, page.copy(crc = 0), output) {} }
        assertThrows(CancellationException::class.java) {
            adapter.extract(file, page, output) { throw CancellationException() }
        }
        assertThrows(CancellationException::class.java) { adapter.inspect(file) { throw CancellationException() } }
    }

    @Test fun rejectsEmptyArchivesAndUnsupportedImages() {
        assertThrows(IllegalArgumentException::class.java) {
            ZipPageArchive().inspect(archive("image.svg", "book.txt")) {}
        }
        assertThrows(IllegalArgumentException::class.java) { ZipPageArchive().inspect(archive()) {} }
    }

    @Test fun damagedPageIsNotInflatedUntilRequestedAndCrcIsVerified() {
        val file = temporary.newFile()
        val bytes = byteArrayOf(1, 2, 3)
        ZipOutputStream(file.outputStream()).use { zip ->
            zip.putNextEntry(
                ZipEntry("1.jpg").apply {
                    method = ZipEntry.STORED
                    size = bytes.size.toLong()
                    crc = CRC32().apply { update(bytes) }.value
                },
            )
            zip.write(bytes)
            zip.closeEntry()
        }
        // Fixed ZIP local header: 30 bytes plus the five-byte ASCII fixture entry name.
        java.io.RandomAccessFile(file, "rw").use {
            it.seek(35)
            it.write(99)
        }
        val adapter = ZipPageArchive()
        val page = adapter.inspect(file) {}.single()
        assertThrows(IllegalArgumentException::class.java) { adapter.extract(file, page, ByteArrayOutputStream()) {} }
    }

    @Test fun rejectsDuplicateCentralDirectoryNames() {
        val file = archive("1.jpg", "2.jpg")
        val bytes = file.readBytes()
        val needle = "2.jpg".toByteArray()
        for (index in 0..bytes.size - needle.size) {
            if (needle.indices.all { bytes[index + it] == needle[it] }) bytes[index] = '1'.code.toByte()
        }
        file.writeBytes(bytes)
        assertThrows(IllegalArgumentException::class.java) { ZipPageArchive().inspect(file) {} }
    }
}

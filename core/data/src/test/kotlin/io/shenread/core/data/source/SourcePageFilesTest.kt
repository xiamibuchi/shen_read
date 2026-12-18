package io.shenread.core.data.source

import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class SourcePageFilesTest {
    @get:Rule val temporary = TemporaryFolder()

    @Test fun cacheReturnsTextAndReusesDownloadedBytesAcrossInstances() {
        var downloads = 0
        val root = temporary.newFolder()
        fun files() = SourcePageFiles(root) {
            downloads++
            "中文正文".toByteArray()
        }
        assertEquals("中文正文", files().cache("https://files.test/library.js", 60))
        assertEquals("中文正文", files().cache("https://files.test/library.js", 60))
        assertEquals(1, downloads)
        root.resolve("cache").listFiles()!!.single().setLastModified(1)
        assertEquals("中文正文", files().cache("https://files.test/library.js", 60))
        assertEquals(2, downloads)
    }

    @Test fun hexDownloadPreservesBinaryAndDoesNotFetchTheUrl() {
        val files = SourcePageFiles(temporary.newFolder()) { error("Must not download hex content") }
        val path = files.download("https://files.test/binary.bin", "00ff4142")
        assertArrayEquals(byteArrayOf(0, -1, 65, 66), files.read(path))
        assertEquals(4, files.fileValue(path).length())
        assertTrue(files.fileValue(path).exists())
        assertTrue(files.delete(path))
        assertFalse(files.fileValue(path).exists())
    }

    @Test fun traversalAbsoluteDevicePathsAndOtherSourceFilesCannotBeReadOrDeleted() {
        val parent = temporary.newFolder()
        val other = File(parent, "other/secret").apply {
            parentFile.mkdirs()
            writeText("private")
        }
        val files = SourcePageFiles(File(parent, "source")) { byteArrayOf() }
        listOf("../other/secret", "/../other/secret", "C:/secret", "..\\other\\secret").forEach { path ->
            assertThrows(IllegalArgumentException::class.java) { files.read(path) }
            assertThrows(IllegalArgumentException::class.java) { files.delete(path) }
        }
        assertThrows(IllegalArgumentException::class.java) { files.delete("/") }
        assertEquals("private", other.readText())
    }
}

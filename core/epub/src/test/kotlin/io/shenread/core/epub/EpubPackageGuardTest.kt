package io.shenread.core.epub

import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class EpubPackageGuardTest {
    @get:Rule val temporary = TemporaryFolder()
    private fun zip(vararg entries: Pair<String, ByteArray>): File = temporary.newFile().apply {
        ZipOutputStream(outputStream()).use { zip ->
            entries.forEach { (path, data) ->
                zip.putNextEntry(ZipEntry(path))
                zip.write(data)
                zip.closeEntry()
            }
        }
    }

    @Test fun detectsRenamedEpubWithoutConfusingImageArchive() {
        assertTrue(EpubPackageGuard.isEpub(zip("META-INF/container.xml" to "container".toByteArray())))
        assertTrue(EpubPackageGuard.isEpub(zip("mimetype" to "application/epub+zip".toByteArray())))
        assertFalse(EpubPackageGuard.isEpub(zip("cover.png" to byteArrayOf(1, 2))))
    }

    @Test fun requiresContainerEvenWithMimetype() {
        assertThrows(IllegalArgumentException::class.java) {
            EpubPackageGuard.validate(zip("mimetype" to "application/epub+zip".toByteArray()))
        }
    }

    @Test fun rejectsTraversalAbsoluteAndControlPaths() {
        listOf("../escape.xhtml", "/escape.xhtml", "C:/escape.xhtml", "a\\b.xhtml", "bad\n.xhtml").forEach { path ->
            assertThrows(IllegalArgumentException::class.java) {
                EpubPackageGuard.validate(zip("META-INF/container.xml" to byteArrayOf(), path to byteArrayOf()))
            }
        }
    }

    @Test fun preservesCancellationDuringContainerValidation() {
        val source = zip("META-INF/container.xml" to byteArrayOf())
        assertThrows(java.util.concurrent.CancellationException::class.java) {
            EpubPackageGuard.validate(source) { throw java.util.concurrent.CancellationException() }
        }
    }
}

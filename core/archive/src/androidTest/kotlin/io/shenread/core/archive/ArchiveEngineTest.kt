// Deterministic fixture byte sizes, CRC boundaries and cancellation counters.
@file:Suppress("MagicNumber")

package io.shenread.core.archive

import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.*
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.util.UUID
import java.util.concurrent.CancellationException

class ArchiveEngineTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()

    private fun <T> fixture(name: String, action: (File) -> T): T {
        val file = File(instrumentation.targetContext.cacheDir, "archive-${UUID.randomUUID()}")
        try {
            instrumentation.context.assets.open("archive-fixtures/$name").use { source ->
                file.outputStream().use { source.copyTo(it) }
            }
            return action(file)
        } finally {
            file.delete()
        }
    }

    @Test fun readsStoredRarAndSolidAndNonSolidSevenZipWithBoundedWrites() {
        android.util.Log.i("ArchiveProbe", String(me.zhanghai.android.libarchive.Archive.versionDetails()))
        for (name in listOf("pages.rar", "pages-solid.7z", "pages-random.7z")) {
            fixture(name) { file ->
                val engine = ArchiveEngines.create()
                val entries = engine.inspect(file) {}
                assertEquals(setOf("1.png", "2.png", "10.png"), entries.map { it.name }.toSet())
                // Reverse access forces a rescan of solid archives, not only sequential reads.
                for (item in entries.reversed()) {
                    val output = ByteArrayOutputStream()
                    engine.extract(file, item, output) {}
                    assertEquals(item.size, output.size().toLong())
                    assertArrayEquals(byteArrayOf(-119, 80, 78, 71), output.toByteArray().take(4).toByteArray())
                }
            }
        }
    }

    @Test fun readsRealCompressedRar4AndRar5SolidRecords() {
        fixture("rar4-compressed.rar") { file ->
            val output = ByteArrayOutputStream()
            ArchiveEngines.create().extract(file, ArchiveItem("LibarchiveAddingTest.html", 20111, false), output) {}
            assertEquals(20111, output.size())
            assertTrue(output.toString("UTF-8").contains("libarchive", ignoreCase = true))
        }
        fixture("rar5-solid.rar") { file ->
            val engine = ArchiveEngines.create()
            val entries = engine.inspect(file) {}
            assertEquals(4, entries.size)
            for (item in entries.reversed()) {
                val output = ByteArrayOutputStream()
                engine.extract(file, item, output) {}
                assertEquals(4096, output.size())
            }
        }
        fixture("rar5-unicode.rar") { file ->
            val output = ByteArrayOutputStream()
            ArchiveEngines.create().extract(file, ArchiveItem("👋🌎.txt", 13, false), output) {}
            assertEquals(13, output.size())
        }
    }

    @Test fun extractionCursorReusesForwardReadsAndRecoversAfterRewindAndCancellation() {
        for (name in listOf("pages-solid.7z", "rar5-solid.rar")) {
            fixture(name) { file ->
                val engine = ArchiveEngines.create()
                val entries = engine.inspect(file) {}
                engine.openExtraction(file).use { cursor ->
                    for (item in entries + entries.reversed() + entries) {
                        val actual = ByteArrayOutputStream()
                        val expected = ByteArrayOutputStream()
                        cursor.extract(item, actual) {}
                        engine.extract(file, item, expected) {}
                        assertArrayEquals(expected.toByteArray(), actual.toByteArray())
                    }
                    assertThrows(CancellationException::class.java) {
                        cursor.extract(entries.last(), ByteArrayOutputStream()) { throw CancellationException() }
                    }
                    val output = ByteArrayOutputStream()
                    cursor.extract(entries.first(), output) {}
                    assertEquals(entries.first().size, output.size().toLong())
                    cursor.close()
                    assertThrows(IllegalStateException::class.java) {
                        cursor.extract(entries.first(), ByteArrayOutputStream()) {}
                    }
                }
            }
        }
    }

    @Test fun refusesEncryptionVolumesAndLinksWithoutPublishingPartialArchives() {
        for (name in listOf(
            "pages-encrypted.7z",
            "pages-encrypted-header.7z",
            "rar5-encrypted.rar",
            "rar4-volume.rar",
            "rar5-symlink.rar",
            "rar5-unicode.rar",
        )) {
            fixture(name) { file ->
                assertThrows(Exception::class.java) { ArchiveEngines.create().inspect(file) {} }
            }
        }
    }

    @Test fun enforcesDeclaredLimitsAndCancellationAndCanReopenAfterFailure() {
        fixture("pages-solid.7z") { file ->
            for (limits in listOf(
                ArchiveLimits(entries = 2),
                ArchiveLimits(entryBytes = 1),
                ArchiveLimits(totalBytes = 10),
            )) {
                assertThrows(IllegalArgumentException::class.java) { ArchiveEngines.create(limits).inspect(file) {} }
            }
            val engine = ArchiveEngines.create()
            var checks = 0
            assertThrows(CancellationException::class.java) {
                engine.inspect(file) { if (++checks > 3) throw CancellationException() }
            }
            assertEquals(3, engine.inspect(file) {}.size)
            val page = engine.inspect(file) {}.first()
            assertThrows(IllegalArgumentException::class.java) {
                engine.extract(file, page.copy(size = 1), ByteArrayOutputStream()) {}
            }
        }
    }

    @Test fun damagedPageFailsCrcAndOutputFailureDoesNotLeakTheReader() {
        fixture("pages.rar") { file ->
            val engine = ArchiveEngines.create()
            val item = engine.inspect(file) {}.first()
            val brokenOutput = object : java.io.OutputStream() {
                override fun write(value: Int): Unit = throw IOException("fixture disk full")
            }
            assertThrows(IOException::class.java) { engine.extract(file, item, brokenOutput) {} }
            engine.extract(file, item, ByteArrayOutputStream()) {}
            val bytes = file.readBytes()
            val png = byteArrayOf(-119, 80, 78, 71)
            val offset = (0..bytes.size - png.size).first { index -> png.indices.all { bytes[index + it] == png[it] } }
            bytes[offset + 20] = (bytes[offset + 20].toInt() xor 1).toByte()
            file.writeBytes(bytes)
            assertThrows(IOException::class.java) { engine.extract(file, item, ByteArrayOutputStream()) {} }
        }
    }

    @Test fun corruptSevenZipPayloadIsNotReturnedAsAReadablePage() {
        fixture("pages-random.7z") { file ->
            val engine = ArchiveEngines.create()
            val item = engine.inspect(file) {}.first()
            val bytes = file.readBytes()
            // The first packed data stream follows the fixed 32-byte 7z start header.
            bytes[33] = (bytes[33].toInt() xor 1).toByte()
            file.writeBytes(bytes)
            assertThrows(IOException::class.java) { engine.extract(file, item, ByteArrayOutputStream()) {} }
        }
    }
}

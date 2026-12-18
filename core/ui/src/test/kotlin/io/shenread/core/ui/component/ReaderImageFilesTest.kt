package io.shenread.core.ui.component

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.test.runTest
import org.junit.Assert.*
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.io.OutputStream

class ReaderImageFilesTest {
    @Test fun copyPreservesEncodedBytesAndRejectsEmptyResources() = runTest {
        val original = ByteArray(150_001) { (it % 251).toByte() }
        val output = ByteArrayOutputStream()
        copyReaderImage(ByteArrayInputStream(original), output)
        assertArrayEquals(original, output.toByteArray())
        try {
            copyReaderImage(ByteArrayInputStream(byteArrayOf()), output)
            fail()
        } catch (
            _: IllegalArgumentException,
        ) { }
    }

    @Test fun oversizedCopyStopsWithoutAllocatingAnImageSizedBuffer() = runTest {
        val maximum = 128L * 1024 * 1024
        var written = 0L
        val input = object : InputStream() {
            override fun read() = 0
            override fun read(bytes: ByteArray, offset: Int, length: Int) = length
        }
        val output = object : OutputStream() {
            override fun write(value: Int) {
                written++
            }
            override fun write(bytes: ByteArray, offset: Int, length: Int) {
                written += length
            }
        }
        try {
            copyReaderImage(input, output)
            fail()
        } catch (_: IllegalArgumentException) { }
        assertEquals(maximum, written)
    }

    @Test fun cancellationPropagatesAndNamesNeverControlTheDestinationPath() = runTest {
        val cancelled = object : InputStream() {
            override fun read(): Int = throw CancellationException("取消")
        }
        try {
            copyReaderImage(cancelled, ByteArrayOutputStream())
            fail()
        } catch (_: CancellationException) { }
        assertEquals("插图.png", safeReaderImageName("../../插图.jpg", "image/png"))
        assertEquals("书内图片.webp", safeReaderImageName("..", "image/webp"))
        assertFalse(safeReaderImageName("a\\b?:.png", "image/png").contains('\\'))
    }
}

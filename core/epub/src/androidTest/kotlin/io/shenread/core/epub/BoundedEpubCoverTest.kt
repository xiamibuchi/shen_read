@file:Suppress("MagicNumber")

package io.shenread.core.epub

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import org.readium.r2.shared.util.AbsoluteUrl
import org.readium.r2.shared.util.Try
import org.readium.r2.shared.util.data.ReadError
import org.readium.r2.shared.util.resource.Resource
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.util.zip.CRC32

class BoundedEpubCoverTest {
    @Test fun oversizedEncodedResourceIsSkippedWithoutReadingAnyImageBytes() = runBlocking {
        val resource = ImageResource(byteArrayOf(), 5L * 1024 * 1024 + 1)
        assertNull(BoundedEpubCover.read(resource, 1024))
        assertEquals(0, resource.reads)
    }

    @Test fun excessiveEdgeIsRejectedFromHeaderBeforePixelDecode() = runBlocking {
        val resource = ImageResource(headerSize(5000, 100))
        assertNull(BoundedEpubCover.read(resource, 1024))
        assertEquals(1, resource.reads)
    }

    @Test fun excessivePixelCountIsRejectedEvenWithAcceptableEdges() = runBlocking {
        val resource = ImageResource(headerSize(3000, 2000))
        assertNull(BoundedEpubCover.read(resource, 1024))
    }

    @Test fun normalCoverUsesBoundedReadAndSampledOutput() = runBlocking {
        val bytes = png(2000, 1000)
        val resource = ImageResource(bytes)
        val bitmap = BoundedEpubCover.read(resource, 1024)
        assertNotNull(bitmap)
        try {
            assertEquals(1000, bitmap!!.width)
            assertEquals(500, bitmap.height)
            assertEquals(Color.MAGENTA, bitmap.getPixel(500, 250))
            assertEquals(0L until bytes.size.toLong(), resource.requested)
        } finally {
            bitmap?.recycle()
        }
    }

    @Test fun exactlyFiveMiBAndFiveMillionPixelsAreAccepted() = runBlocking {
        val bytes = png(2500, 2000).copyOf(5 * 1024 * 1024)
        val resource = ImageResource(bytes)
        val bitmap = BoundedEpubCover.read(resource, 1024)
        assertNotNull(bitmap)
        try {
            assertEquals(625, bitmap!!.width)
            assertEquals(500, bitmap.height)
            assertEquals(Color.MAGENTA, bitmap.getPixel(300, 250))
            assertEquals(1, resource.reads)
        } finally {
            bitmap?.recycle()
        }
    }

    @Test fun unknownOrEmptySizeAndDamagedImagesAreSkipped() = runBlocking {
        for (size in listOf(-1L, 0L)) {
            val resource = ImageResource(byteArrayOf(), size)
            assertNull(BoundedEpubCover.read(resource, 1024))
            assertEquals(0, resource.reads)
        }
        assertNull(BoundedEpubCover.read(ImageResource("not an image".toByteArray()), 1024))
    }

    private fun headerSize(width: Int, height: Int): ByteArray {
        val bytes = png(100, 100)
        ByteBuffer.wrap(bytes).putInt(16, width).putInt(20, height)
        val crc = CRC32().apply { update(bytes, 12, 17) }.value.toInt()
        ByteBuffer.wrap(bytes).putInt(29, crc)
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
        assertEquals(width, bounds.outWidth)
        assertEquals(height, bounds.outHeight)
        return bytes
    }

    private fun png(width: Int, height: Int): ByteArray = ByteArrayOutputStream().use { output ->
        val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        try {
            bitmap.eraseColor(Color.MAGENTA)
            bitmap.compress(Bitmap.CompressFormat.PNG, 100, output)
            output.toByteArray()
        } finally {
            bitmap.recycle()
        }
    }

    private class ImageResource(val bytes: ByteArray, val size: Long = bytes.size.toLong()) : Resource {
        var reads = 0
        var requested: LongRange? = null
        override val sourceUrl: AbsoluteUrl? = null
        override suspend fun length(): Try<Long, ReadError> = Try.success(size)
        override suspend fun read(range: LongRange?): Try<ByteArray, ReadError> {
            reads++
            requested = range
            return Try.success(bytes)
        }
        override suspend fun properties(): Try<Resource.Properties, ReadError> = Try.success(Resource.Properties())
        override fun close() = Unit
    }
}

package io.shenread.core.epub

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import org.readium.r2.shared.publication.Publication
import org.readium.r2.shared.publication.firstWithRel
import org.readium.r2.shared.util.getOrElse
import org.readium.r2.shared.util.resource.Resource
import java.io.IOException

/** Check encoded size and pixel dimensions before allocating pixels; never use an unbounded cover service. */
internal object BoundedEpubCover {
    private const val MAX_BYTES = 5L * 1024 * 1024
    private const val MAX_PIXELS = 5_000_000L
    private const val MAX_SOURCE_EDGE = 4096
    private const val MAX_OUTPUT_EDGE = 1024

    suspend fun read(publication: Publication, maxEdge: Int): Bitmap? {
        val link = (publication.resources + publication.readingOrder).firstWithRel("cover") ?: return null
        val resource = publication.get(link) ?: return null
        return try {
            read(resource, maxEdge)
        } finally {
            resource.close()
        }
    }

    suspend fun read(resource: Resource, maxEdge: Int): Bitmap? {
        val length = resource.length().getOrNull() ?: return null
        if (length !in 1..MAX_BYTES) return null
        // Request a bounded range even if archive metadata is malformed.
        val bytes = resource.read(0L until length).getOrElse { throw IOException("无法读取 EPUB 封面：$it") }
        if (bytes.size > MAX_BYTES) return null
        currentCoroutineContext().ensureActive()
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
        val width = bounds.outWidth
        val height = bounds.outHeight
        if (width !in 1..MAX_SOURCE_EDGE || height !in 1..MAX_SOURCE_EDGE || width.toLong() * height > MAX_PIXELS) {
            return null
        }
        val edge = maxEdge.coerceIn(1, MAX_OUTPUT_EDGE)
        var sample = 1
        while ((maxOf(width, height) + sample - 1) / sample > edge) sample *= 2
        currentCoroutineContext().ensureActive()
        return BitmapFactory.decodeByteArray(
            bytes,
            0,
            bytes.size,
            BitmapFactory.Options().apply { inSampleSize = sample },
        )
    }
}

package io.shenread.core.ui.component

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.BitmapRegionDecoder
import android.graphics.Matrix
import android.graphics.Rect
import android.graphics.RectF
import android.media.ExifInterface
import android.net.Uri
import coil3.ImageLoader
import coil3.request.SuccessResult
import com.github.panpf.zoomimage.subsampling.ImageInfo
import com.github.panpf.zoomimage.subsampling.ImageSource
import com.github.panpf.zoomimage.subsampling.RegionDecoder
import com.github.panpf.zoomimage.subsampling.SubsamplingImage
import com.github.panpf.zoomimage.util.IntRectCompat
import io.shenread.core.comic.ComicImageRegion
import okio.Buffer
import okio.Source
import okio.buffer
import okio.source
import java.io.File
import java.io.IOException
import kotlin.math.roundToInt

/** Cropping changes tile coordinates, never the original image or its decoding resolution. */
internal data class ComicRegionTiles(val source: ImageSource, val region: ComicImageRegion) {
    val image = SubsamplingImage(
        object : ImageSource {
            override val key = "${source.key}#comic:$region"
            override fun openSource(): Source = source.openSource()
        },
        ImageInfo(region.width, region.height, "image/*"),
    )
    val factory: RegionDecoder.Factory = Factory(source, region)

    private data class Factory(val source: ImageSource, val region: ComicImageRegion) : RegionDecoder.Factory {
        override suspend fun accept(subsamplingImage: SubsamplingImage) = true
        override fun checkSupport(mimeType: String) = true
        override suspend fun create(subsamplingImage: SubsamplingImage, imageSource: ImageSource): RegionDecoder =
            Decoder(source, region)
    }

    private class Decoder(val source: ImageSource, val region: ComicImageRegion) : RegionDecoder {
        private var reader: ComicRegionReader? = null
        override fun getImageInfo() = ImageInfo(region.width, region.height, "image/*")
        override fun prepare() {
            if (reader == null) reader = ComicRegionReader(source)
        }
        override fun decodeRegion(region: IntRectCompat, sampleSize: Int): Bitmap {
            prepare()
            return requireNotNull(reader).decode(
                Rect(
                    this.region.left + region.left,
                    this.region.top + region.top,
                    this.region.left + region.right,
                    this.region.top + region.bottom,
                ),
                sampleSize,
            )
        }
        override fun copy(): RegionDecoder = Decoder(source, region)
        override fun close() {
            reader?.close()
            reader = null
        }
        override fun equals(other: Any?) = other is Decoder && source.key == other.source.key && region == other.region
        override fun hashCode() = 31 * source.key.hashCode() + region.hashCode()
        override fun toString() = "ComicRegionDecoder($region)"
    }
}

/** Owns a native decoder, not a full-size bitmap. EXIF orientation matches Coil's preview. */
@Suppress("MagicNumber", "DEPRECATION")
internal class ComicRegionReader(source: ImageSource) : AutoCloseable {
    private val decoder = source.openSource().buffer().inputStream().use {
        requireNotNull(BitmapRegionDecoder.newInstance(it, false))
    }
    private val matrix = source.openSource().buffer().inputStream().use { input ->
        val orientation = try {
            ExifInterface(input).getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL)
        } catch (_: IOException) {
            ExifInterface.ORIENTATION_NORMAL
        }
        Matrix().apply {
            when (orientation) {
                2 -> setScale(-1f, 1f)

                3 -> setRotate(180f)

                4 -> setScale(1f, -1f)

                5 -> {
                    setRotate(90f)
                    postScale(-1f, 1f)
                }

                6 -> setRotate(90f)

                7 -> {
                    setRotate(90f)
                    postScale(1f, -1f)
                }

                8 -> setRotate(270f)
            }
        }
    }
    private val bounds = RectF(0f, 0f, decoder.width.toFloat(), decoder.height.toFloat()).also(matrix::mapRect)
    val width = bounds.width().roundToInt()
    val height = bounds.height().roundToInt()
    private val inverse = Matrix().also { target ->
        Matrix(matrix).apply { postTranslate(-bounds.left, -bounds.top) }.invert(target)
    }

    fun decode(region: Rect, sample: Int): Bitmap {
        val raw = RectF(region).also(inverse::mapRect)
        val rect = Rect(
            raw.left.roundToInt().coerceIn(0, decoder.width - 1),
            raw.top.roundToInt().coerceIn(0, decoder.height - 1),
            raw.right.roundToInt().coerceIn(1, decoder.width),
            raw.bottom.roundToInt().coerceIn(1, decoder.height),
        )
        val bitmap = requireNotNull(decoder.decodeRegion(rect, BitmapFactory.Options().apply { inSampleSize = sample }))
        if (matrix.isIdentity) return bitmap
        return Bitmap.createBitmap(bitmap, 0, 0, bitmap.width, bitmap.height, matrix, false).also {
            if (it !== bitmap) bitmap.recycle()
        }
    }

    override fun close() = decoder.recycle()
}

internal fun comicSourceDimensions(source: ImageSource): Pair<Int, Int>? = try {
    ComicRegionReader(source).use { it.width to it.height }
} catch (_: IOException) {
    null // Coil can still display formats that the platform's region decoder does not support.
} catch (_: IllegalArgumentException) {
    null
}

/** Reuse the exact local URI or Coil's resolved source cache, including authenticated book images. */
internal fun comicTileSource(context: Context, loader: ImageLoader, result: SuccessResult): ImageSource? {
    val cache = loader.diskCache
    val cacheKey = result.diskCacheKey ?: result.request.diskCacheKey
    if (cache != null && cacheKey != null && cache.openSnapshot(cacheKey)?.use { true } == true) {
        return object : ImageSource {
            override val key: String = cacheKey
            override fun openSource(): Source {
                val snapshot = requireNotNull(cache.openSnapshot(cacheKey)) { "Image cache is unavailable" }
                return object : okio.ForwardingSource(cache.fileSystem.source(snapshot.data)) {
                    override fun close() {
                        try {
                            super.close()
                        } finally {
                            snapshot.close()
                        }
                    }
                }
            }
        }
    }
    val data = result.request.data
    if (data is ByteArray) {
        return object : ImageSource {
            override val key = "bytes:${data.contentHashCode()}"
            override fun openSource(): Source = Buffer().write(data)
        }
    }
    val uri = when (data) {
        is Uri -> data
        is File -> Uri.fromFile(data)
        is String -> if (data.startsWith('/')) Uri.fromFile(File(data)) else Uri.parse(data)
        else -> return null
    }
    if (uri.scheme !in listOf("file", "content", "android.resource")) return null
    return object : ImageSource {
        override val key = uri.toString()
        override fun openSource(): Source = requireNotNull(context.contentResolver.openInputStream(uri)).source()
    }
}

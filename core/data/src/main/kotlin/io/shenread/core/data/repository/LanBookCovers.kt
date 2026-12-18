package io.shenread.core.data.repository

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import dagger.hilt.android.qualifiers.ApplicationContext
import io.shenread.core.contracts.repository.BookImageRepository
import io.shenread.core.contracts.repository.LanCoverPreview
import io.shenread.core.contracts.repository.LanErrorCode
import io.shenread.core.contracts.repository.LanFailure
import io.shenread.core.model.book.Book
import io.shenread.core.model.source.BookImageRequest
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withTimeout
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.UUID
import javax.inject.Inject
import javax.inject.Singleton

/** Re-encode raster images; paths and original response bytes never cross the HTTP boundary. */
@Singleton
class LanBookCovers @Inject constructor(
    @ApplicationContext private val context: Context,
    private val images: BookImageRepository,
) {
    private data class Draft(val owner: String, val book: String, val version: String, val at: Long)
    private val lock = Mutex()
    private val decoding = Semaphore(2)
    private val drafts = linkedMapOf<String, Draft>()
    private val root get() = File(context.cacheDir, "lan-cover-previews").apply { mkdirs() }

    suspend fun read(book: Book): ByteArray? = decoding.withPermit {
        val url = book.effectiveCoverUrl ?: return@withPermit null
        val uri = Uri.parse(url)
        val bytes = if (uri.scheme == "file") {
            val file = uri.path?.let(::File)?.canonicalFile ?: return@withPermit null
            if (!file.toPath().startsWith(context.filesDir.canonicalFile.toPath())) return@withPermit null
            require(file.length() <= MAX_INPUT) { "封面图片超过 8 MiB" }
            file.readBytes()
        } else if (uri.scheme in setOf("https", "http", "data")) {
            withTimeout(READ_TIMEOUT) {
                images.load(images.prepare(BookImageRequest(url, bookId = book.id)), MAX_INPUT)
            }
        } else {
            return@withPermit null
        }
        raster(bytes).first
    }

    suspend fun prepare(owner: String, book: String, version: String, bytes: ByteArray): LanCoverPreview =
        lock.withLock {
            val expired = drafts.filterValues { it.at < System.currentTimeMillis() - LIFETIME }.keys
            expired.forEach {
                drafts.remove(it)
                file(it).delete()
            }
            // A process restart invalidates previews; their bytes must not accumulate across restarts.
            root.listFiles().orEmpty().filter { it.nameWithoutExtension !in drafts }.forEach { it.delete() }
            require(drafts.size < MAX_DRAFTS) { "待保存封面过多，请稍后重试" }
            require(drafts.values.count { it.owner == owner } < MAX_OWNER_DRAFTS) { "此设备待保存封面过多，请稍后重试" }
            require(root.listFiles().orEmpty().size < MAX_DRAFTS) { "封面暂存清理未完成，请稍后重试" }
            val (jpeg, size) = raster(bytes)
            val token = UUID.randomUUID().toString()
            file(token).writeBytes(jpeg)
            drafts[token] = Draft(owner, book, version, System.currentTimeMillis())
            LanCoverPreview(token, size.first, size.second)
        }

    suspend fun preview(owner: String, token: String): ByteArray = lock.withLock {
        checked(owner, token)
        file(token).readBytes()
    }

    suspend fun <T> consume(
        owner: String,
        token: String,
        book: String,
        version: String,
        action: suspend (File) -> T,
    ): T = lock.withLock {
        val draft = checked(owner, token)
        require(draft.book == book && draft.version == version) { "封面预览与当前图书不匹配" }
        val result = action(file(token))
        drafts.remove(token)
        file(token).delete()
        result
    }

    private fun checked(owner: String, token: String): Draft = drafts[token]?.takeIf {
        it.owner == owner && it.at >= System.currentTimeMillis() - LIFETIME
    } ?: throw LanFailure(LanErrorCode.PREVIEW_STALE, "封面预览已失效，请重新选择图片")

    private fun file(token: String) = File(root, "$token.jpg")

    private fun raster(bytes: ByteArray): Pair<ByteArray, Pair<Int, Int>> {
        require(bytes.size in 1..MAX_INPUT) { "封面图片须大于 0 且不超过 8 MiB" }
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
        require(
            bounds.outWidth > 0 && bounds.outHeight > 0 &&
                bounds.outWidth.toLong() * bounds.outHeight <= MAX_PIXELS,
        ) { "请选择不超过 2400 万像素的位图图片" }
        val options = BitmapFactory.Options().apply {
            inSampleSize = 1
            while (maxOf(bounds.outWidth, bounds.outHeight) / inSampleSize > MAX_EDGE) inSampleSize *= 2
        }
        val bitmap = requireNotNull(BitmapFactory.decodeByteArray(bytes, 0, bytes.size, options)) { "无法解码封面图片" }
        try {
            val output = ByteArrayOutputStream()
            check(bitmap.compress(Bitmap.CompressFormat.JPEG, JPEG_QUALITY, output)) { "封面处理失败" }
            return output.toByteArray() to (bitmap.width to bitmap.height)
        } finally {
            bitmap.recycle()
        }
    }

    private companion object {
        const val MAX_INPUT = 8 * 1024 * 1024
        const val MAX_PIXELS = 24_000_000L
        const val MAX_EDGE = 1600
        const val MAX_DRAFTS = 12
        const val MAX_OWNER_DRAFTS = 4
        const val JPEG_QUALITY = 90
        const val LIFETIME = 15 * 60 * 1000L
        const val READ_TIMEOUT = 20_000L
    }
}

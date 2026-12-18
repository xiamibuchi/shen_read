package io.shenread.core.data.repository

import android.content.Context
import android.graphics.Bitmap
import android.graphics.ImageDecoder
import android.net.Uri
import dagger.hilt.android.qualifiers.ApplicationContext
import io.shenread.core.common.di.IoDispatcher
import io.shenread.core.database.dao.BookDao
import io.shenread.core.model.book.BookId
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.isActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.io.InputStream
import java.security.MessageDigest
import java.util.UUID
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.math.roundToInt

data class CoverPreview(val token: String, val path: String, val width: Int, val height: Int)

data class CoverCrop(val zoom: Float = 1f, val centerX: Float = .5f, val centerY: Float = .5f) {
    fun bounds(width: Int, height: Int): android.graphics.Rect {
        require(zoom.isFinite() && zoom in 1f..MAX_ZOOM && centerX in 0f..1f && centerY in 0f..1f) { "裁剪参数无效" }
        val w = (minOf(width.toFloat(), height * RATIO) / zoom).roundToInt().coerceIn(1, width)
        val h = (w / RATIO).roundToInt().coerceIn(1, height)
        val x = (width * centerX - w / 2f).roundToInt().coerceIn(0, width - w)
        val y = (height * centerY - h / 2f).roundToInt().coerceIn(0, height - h)
        return android.graphics.Rect(x, y, x + w, y + h)
    }
    companion object {
        const val RATIO = .72f
        const val MAX_ZOOM = 4f
    }
}

@Singleton
class BookCoverRepository @Inject constructor(
    @ApplicationContext private val context: Context,
    private val books: BookDao,
    @IoDispatcher private val io: CoroutineDispatcher,
) {
    private val mutex = Mutex()
    private val directory get() = File(context.filesDir, "user-covers").apply { mkdirs() }
    private val drafts get() = File(context.cacheDir, "cover-drafts").apply { mkdirs() }

    suspend fun prepare(uri: String): CoverPreview {
        var prepared: CoverPreview? = null
        try {
            return withContext(io) {
                pruneDrafts()
                requireNotNull(context.contentResolver.openInputStream(Uri.parse(uri))) { "无法读取图片" }
                    .use { prepareStream(it) }.also { prepared = it }
            }
        } finally {
            if (!currentCoroutineContext().isActive) {
                withContext(NonCancellable + io) { prepared?.let { draft(it.token).delete() } }
            }
        }
    }

    private suspend fun prepareStream(input: InputStream): CoverPreview {
        val token = UUID.randomUUID().toString()
        val raw = File(drafts, "$token.input")
        val output = File(drafts, "$token.jpg")
        var success = false
        try {
            copyBounded(input, raw)
            val bitmap = decode(raw)
            try {
                output.outputStream().use { check(bitmap.compress(Bitmap.CompressFormat.JPEG, QUALITY, it)) }
                success = true
                return CoverPreview(token, output.absolutePath, bitmap.width, bitmap.height)
            } finally {
                bitmap.recycle()
            }
        } finally {
            raw.delete()
            if (!success) output.delete()
        }
    }

    private suspend fun copyBounded(input: InputStream, file: File) = file.outputStream().use { output ->
        val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
        var total = 0L
        while (true) {
            kotlin.coroutines.coroutineContext.ensureActive()
            val count = input.read(buffer)
            if (count < 0) break
            total += count
            require(total <= MAX_INPUT) { "封面图片超过 20 MiB，请先缩小图片" }
            output.write(buffer, 0, count)
        }
    }

    private fun decode(file: File): Bitmap = ImageDecoder.decodeBitmap(ImageDecoder.createSource(file)) {
            decoder,
            info,
            _,
        ->
        val w = info.size.width
        val h = info.size.height
        require(w.toLong() * h <= MAX_PIXELS && w > 0 && h > 0) { "图片尺寸过大或无效" }
        val scale = minOf(1f, MAX_EDGE.toFloat() / maxOf(w, h))
        decoder.setTargetSize(maxOf(1, (w * scale).roundToInt()), maxOf(1, (h * scale).roundToInt()))
        decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
    }

    suspend fun save(bookId: BookId, token: String, crop: CoverCrop = CoverCrop()) = withContext(io) {
        mutex.withLock {
            crop.bounds(1, 1)
            val source = draft(token)
            val bitmap = decode(source)
            val bounds = crop.bounds(bitmap.width, bitmap.height)
            val cropped = Bitmap.createBitmap(bitmap, bounds.left, bounds.top, bounds.width(), bounds.height())
            val staged = File(directory, UUID.randomUUID().toString() + ".tmp")
            try {
                staged.outputStream().use { check(cropped.compress(Bitmap.CompressFormat.JPEG, QUALITY, it)) }
                kotlin.coroutines.coroutineContext.ensureActive()
                withContext(NonCancellable) { commit(bookId, staged) }
                source.delete()
            } finally {
                staged.delete()
                if (cropped !== bitmap) cropped.recycle()
                bitmap.recycle()
            }
        }
    }

    private suspend fun commit(id: BookId, staged: File, cleanAfter: Boolean = true) {
        val hash = MessageDigest.getInstance("SHA-256").digest(staged.readBytes())
            .joinToString("") { "%02x".format(it) }
        val output = File(directory, "$hash.jpg")
        if (!output.exists()) check(staged.renameTo(output)) { "无法保存封面，请检查存储空间" }
        try {
            check(books.setCustomCover(id.value, Uri.fromFile(output).toString()) == 1) { "图书已不存在" }
        } finally {
            if (cleanAfter) clean()
        }
    }

    suspend fun discard(token: String) = withContext(io) {
        draft(token).delete()
        Unit
    }
    suspend fun reset(bookId: BookId) = withContext(io) {
        mutex.withLock {
            books.setCustomCover(bookId.value, null)
            clean()
        }
    }
    suspend fun asset(bookId: BookId): File? = withContext(io) {
        books.getByUrl(bookId.value)?.customCoverUrl?.let(::managed)?.takeIf { it.isFile }
    }
    suspend fun restore(bookId: BookId, input: InputStream) = withContext(io) {
        val preview = prepareStream(input)
        try {
            save(bookId, preview.token)
        } finally {
            discard(preview.token)
        }
    }
    suspend fun removeOrphans() = withContext(io) { mutex.withLock { clean() } }

    // Acquire the file lock before the caller's Room transaction, like normal cover edits.
    internal suspend fun <T> withReadingRestore(block: suspend () -> T): T = mutex.withLock { block() }
    internal suspend fun restoreInTransaction(bookId: BookId, file: File, cleanAfter: Boolean = true) {
        val preview = file.inputStream().use { prepareStream(it) }
        try {
            commit(bookId, draft(preview.token), cleanAfter)
        } finally {
            discard(preview.token)
        }
    }
    private suspend fun clean() {
        val referenced = books.customCovers().mapNotNull(::managed).map { it.name }.toSet()
        directory.listFiles().orEmpty().filter {
            it.extension == "jpg" && it.name !in referenced
        }.forEach { it.delete() }
    }
    private fun managed(uri: String): File? {
        val value = Uri.parse(uri)
        if (value.scheme != "file") return null
        val file = value.path?.let(::File)?.canonicalFile ?: return null
        return file.takeIf { it.parentFile == directory.canonicalFile }
    }
    private fun draft(token: String): File {
        require(runCatching { UUID.fromString(token).toString() == token }.getOrDefault(false)) { "封面预览已失效" }
        return File(drafts, "$token.jpg")
    }
    private fun pruneDrafts() {
        val cutoff = System.currentTimeMillis() - DRAFT_LIFETIME
        drafts.listFiles().orEmpty().filter { it.lastModified() < cutoff }.forEach { it.delete() }
    }
    private companion object {
        const val MAX_INPUT = 20 * 1024 * 1024L
        const val MAX_PIXELS = 100_000_000L
        const val MAX_EDGE = 1600
        const val QUALITY = 90
        const val DRAFT_LIFETIME = 24 * 60 * 60 * 1000L
    }
}

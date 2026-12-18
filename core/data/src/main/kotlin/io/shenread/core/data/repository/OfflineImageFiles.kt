package io.shenread.core.data.repository

import android.content.Context
import android.util.AtomicFile
import dagger.hilt.android.qualifiers.ApplicationContext
import io.shenread.core.model.book.BookId
import io.shenread.core.model.source.PreparedBookImage
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.security.MessageDigest
import javax.inject.Inject
import javax.inject.Singleton

/** Explicit downloads are persistent assets, independent of Coil's evictable browsing cache. */
@Singleton
class OfflineImageFiles @Inject constructor(@ApplicationContext context: Context) {
    private val root = File(context.filesDir, "book-images")
    private val writes = Mutex()

    /** Count committed image files only; AtomicFile backups and unfinished writes are not downloads. */
    fun size(bookId: BookId): Long = File(root, hash(bookId.value)).listFiles().orEmpty()
        .filter { it.isFile && it.name.matches(Regex("[0-9a-f]{64}")) }.sumOf { it.length() }

    fun read(image: PreparedBookImage): ByteArray? {
        val file = file(image) ?: return null
        return try {
            AtomicFile(file).openRead().use { it.readBytes() }.takeIf { it.isNotEmpty() }
        } catch (_: IOException) {
            null
        }
    }

    /** Export only one decoded image at a time and reject oversized managed assets before allocation. */
    fun readBounded(image: PreparedBookImage, maxBytes: Long): ByteArray? {
        require(maxBytes in 1..Int.MAX_VALUE.toLong())
        val file = file(image) ?: return null
        return try {
            AtomicFile(file).openRead().use { input ->
                ByteArrayOutputStream().use { output ->
                    val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
                    var total = 0L
                    while (true) {
                        val count = input.read(buffer)
                        if (count < 0) break
                        total += count
                        require(total <= maxBytes) { "已下载单张图片超过导出大小限制，请先缩小图片" }
                        output.write(buffer, 0, count)
                    }
                    output.toByteArray().takeIf { it.isNotEmpty() }
                }
            }
        } catch (_: IOException) {
            null
        }
    }

    suspend fun write(image: PreparedBookImage, bytes: ByteArray) = writes.withLock {
        val target = checkNotNull(file(image)) { "离线图片缺少书籍身份" }
        check(target.parentFile?.let { it.isDirectory || it.mkdirs() } == true) { "无法创建离线图片目录" }
        val atomic = AtomicFile(target)
        val output = atomic.startWrite()
        try {
            output.write(bytes)
            atomic.finishWrite(output)
        } catch (error: IOException) {
            atomic.failWrite(output)
            throw error
        }
        // Original request identity allows backup to find bytes without evaluating source JavaScript.
        val reference = AtomicFile(File(target.parentFile, hash(image.request.url) + ".ref"))
        val index = reference.startWrite()
        try {
            index.write(target.name.toByteArray(Charsets.UTF_8))
            reference.finishWrite(index)
        } catch (error: IOException) {
            reference.failWrite(index)
            throw error
        }
    }

    /** Copy persisted, decoded bytes without allocating an entire chapter's images. Never fetches. */
    internal fun export(
        request: io.shenread.core.model.source.BookImageRequest,
        target: File,
        check: () -> Unit,
    ): Boolean {
        val book = request.bookId ?: return false
        val directory = File(root, hash(book.value))
        val identity = portableHash(request.url) ?: run {
            val reference = File(directory, hash(request.url) + ".ref")
            if (!reference.isFile) return false
            require(reference.length() == HASH_LENGTH.toLong()) { "漫画下载索引无效，请重新下载" }
            reference.readText(Charsets.UTF_8).takeIf { io.shenread.core.model.settings.isReaderAssetId(it) }
                ?: error("漫画下载索引无效，请重新下载")
        }
        val source = File(directory, identity).takeIf { it.isFile } ?: return false
        AtomicFile(source).openRead().use { input ->
            target.outputStream().use { ReadingArchiveFiles.copy(input, it, IMAGE_LIMIT, check) }
        }
        require(target.length() > 0) { "已下载漫画图片为空，请重新下载" }
        return true
    }

    internal suspend fun restore(book: BookId, hash: String, source: File, check: () -> Unit) = writes.withLock {
        require(io.shenread.core.model.settings.isReaderAssetId(hash)) { "备份图片标识无效" }
        val target = File(File(root, hash(book.value)), hash)
        check(target.parentFile?.let { it.isDirectory || it.mkdirs() } == true) { "无法保存漫画图片" }
        val atomic = AtomicFile(target)
        val output = atomic.startWrite()
        var completed = false
        try {
            source.inputStream().use { ReadingArchiveFiles.copy(it, output, IMAGE_LIMIT, check) }
            atomic.finishWrite(output)
            completed = true
        } finally {
            if (!completed) atomic.failWrite(output)
        }
    }

    internal fun remove(book: BookId) {
        val directory = File(root, hash(book.value))
        check(!directory.exists() || directory.deleteRecursively()) { "漫画备份清理失败，请重试" }
    }

    private fun file(image: PreparedBookImage): File? {
        val book = image.request.bookId ?: return null
        if (image.request.isCover) return null
        portableHash(image.url)?.let { return File(File(root, hash(book.value)), it) }
        // Cookie expiry must not make a completed download unreadable after restart/offline.
        val identity = listOf(
            image.url,
            image.source?.url,
            image.source?.rawJson,
            image.source?.jsLib,
            image.source?.ruleContent?.imageDecode,
            image.method,
            image.body,
        ).joinToString("\u0000")
        return File(File(root, hash(book.value)), hash(identity))
    }

    private fun hash(value: String): String = MessageDigest.getInstance("SHA-256")
        .digest(value.toByteArray()).joinToString("") { "%02x".format(it) }

    internal companion object {
        private const val HASH_LENGTH = 64
        const val IMAGE_LIMIT = 32L * 1024 * 1024
        private const val PORTABLE_PREFIX = "shenread-offline-image:"
        fun portableUrl(hash: String) = PORTABLE_PREFIX + hash
        fun portableHash(url: String): String? = url.takeIf { it.startsWith(PORTABLE_PREFIX) }
            ?.removePrefix(PORTABLE_PREFIX)?.takeIf { io.shenread.core.model.settings.isReaderAssetId(it) }
    }
}

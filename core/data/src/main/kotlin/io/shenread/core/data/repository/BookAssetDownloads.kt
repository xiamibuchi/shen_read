package io.shenread.core.data.repository

import android.content.Context
import android.net.Uri
import android.webkit.URLUtil
import androidx.core.content.FileProvider
import dagger.hilt.android.qualifiers.ApplicationContext
import io.shenread.core.contracts.repository.AssetDownloadScheduler
import io.shenread.core.contracts.repository.BookRepository
import io.shenread.core.contracts.repository.BookSourceRepository
import io.shenread.core.data.download.AssetDownloadRunner
import io.shenread.core.data.download.AssetSourceSnapshot
import io.shenread.core.data.download.adaptiveMime
import io.shenread.core.data.download.assetSource
import io.shenread.core.database.dao.DownloadTaskDao
import io.shenread.core.database.entity.DownloadTaskEntity
import io.shenread.core.model.book.Book
import io.shenread.core.model.book.BookId
import io.shenread.core.model.book.ChapterBody
import io.shenread.core.model.book.MediaIdentity
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class BookAssetDownloads @Inject constructor(
    @ApplicationContext private val context: Context,
    private val books: BookRepository,
    private val sources: BookSourceRepository,
    private val records: DownloadTaskDao,
    private val runner: AssetDownloadRunner,
    private val scheduler: AssetDownloadScheduler,
    private val chapters: io.shenread.core.contracts.repository.ChapterRepository,
) {
    private val mutex = Mutex()
    val tasks = records.observe().map { rows ->
        rows.filter { it.kind !in setOf("CHAPTER", "MODEL") && it.state != "RETAINED" }.map(::assetTask)
    }

    suspend fun cancel(ids: Set<Long>) = mutex.withLock {
        ids.forEach { id ->
            val task = records.get(id) ?: return@forEach
            if (!assetTask(task).canCancel) return@forEach
            if (records.cancel(id) == 0) return@forEach
            scheduler.cancel(id)
            runner.discard(id)
        }
    }

    suspend fun pause(id: Long) = mutex.withLock {
        val task = records.get(id) ?: return@withLock
        if (task.state !in setOf("WAITING", "RUNNING")) return@withLock
        if (records.pause(id) == 0) return@withLock
        scheduler.cancel(id)
        runner.stop(id)
    }

    suspend fun delete(ids: Set<Long>, deleteCompletedFiles: Set<Long>) {
        ids.forEach { id -> removeTask(id, deleteFiles = id in deleteCompletedFiles) }
    }

    private suspend fun removeTask(id: Long, deleteFiles: Boolean) = mutex.withLock {
        val initial = records.get(id) ?: return@withLock
        if (initial.kind == "CHAPTER" || initial.state == "RETAINED") return@withLock
        records.cancel(id)
        scheduler.cancel(id)
        runner.stop(id)
        val task = records.get(id) ?: return@withLock
        if (task.kind == "LIBRARY") {
            runner.removeLibraryTask(task)
        } else if (task.state == "COMPLETED" && !deleteFiles) {
            records.state(id, "RETAINED")
        } else {
            runner.discardArtifacts(task)
            records.delete(id)
        }
    }

    suspend fun resume(id: Long) = mutex.withLock {
        val task = records.get(id) ?: return@withLock
        if (task.state !in setOf("PAUSED", "FAILED", "CANCELLED", "WAITING")) return@withLock
        records.resume(id)
        scheduler.schedule(id)
    }

    /** Called from a visible activity: UIDT jobs cannot be started arbitrarily from the background. */
    suspend fun recover(userInitiated: Boolean = true) = mutex.withLock {
        records.retiredModelDownloads().forEach { task ->
            scheduler.cancel(task.id)
            runner.stop(task.id)
            runner.discardArtifacts(task)
            records.delete(task.id)
        }
        records.pending().forEach { scheduler.schedule(it.id, userInitiated) }
    }

    suspend fun headers(bookId: BookId): Map<String, String> {
        val book = books.getBook(bookId) ?: return emptyMap()
        return sourceHeaders(sources.getSource(book.origin)?.header)
    }

    suspend fun enqueue(
        bookId: BookId,
        url: String,
        chapterIndex: Int? = null,
        quality: Int = 0,
        schedule: Boolean = true,
        resumeStopped: Boolean = true,
    ): Long = mutex.withLock {
        require(Uri.parse(url).scheme in listOf("http", "https")) { "该下载地址暂不支持" }
        val book = checkNotNull(books.getBook(bookId)) { "书籍已不存在" }
        val chapter = chapterIndex?.let { index -> chapters.observeChapters(bookId).first().find { it.index == index } }
        val resource = chapterIndex?.let { chapters.getContent(bookId, it)?.body }
        val body = resource as? ChapterBody.Media
        val belongs = when (resource) {
            is ChapterBody.Media -> resource.url == url
            is ChapterBody.File -> resource.url == url
            is ChapterBody.Images -> url in resource.urls
            else -> chapterIndex == null
        }
        check(belongs) { "资源地址已变化，请从当前来源重新下载" }
        val latest = checkNotNull(books.getBook(bookId)) { "书籍已不存在" }
        check(latest.origin == book.origin && latest.sourceBookUrl == book.sourceBookUrl) { "来源已变化，请重新下载" }
        val entry = if (resource is ChapterBody.Images) url else chapter?.url ?: url
        val identity = MediaIdentity.download(book, entry, quality)
        val existing = records.byIdentity(identity)
        if (existing != null) {
            return@withLock reuse(existing, schedule, resumeStopped)
        }
        val filename = URLUtil.guessFileName(url, null, null).map {
            if (it.isLetterOrDigit() || it in "._-") it else '_'
        }.joinToString("").take(120).ifBlank { "download.bin" }
        val mime = adaptiveMime(url)
        val task = DownloadTaskEntity(
            identity = identity, bookId = bookId.value, chapterIndex = chapterIndex,
            title = book.name + (chapterIndex?.let { " · 第 " + (it + 1) + " 章/集" } ?: ""),
            url = url, fileName = filename, quality = quality,
            kind = if (mime != null) {
                "ADAPTIVE"
            } else if (book.type in
                setOf(io.shenread.core.model.book.BookType.AUDIO, io.shenread.core.model.book.BookType.VIDEO)
            ) {
                "DIRECT_MEDIA"
            } else {
                "DIRECT"
            },
            mimeType = mime,
            sourceSnapshot = AssetSourceSnapshot(book.origin, book.sourceBookUrl, chapter?.url, body?.headers.orEmpty())
                .encode(),
        )
        val inserted = records.insert(task)
        val id = if (inserted > 0) inserted else checkNotNull(records.byIdentity(identity)).id
        if (schedule) scheduler.schedule(id)
        id
    }

    private suspend fun reuse(existing: DownloadTaskEntity, schedule: Boolean, resumeStopped: Boolean): Long {
        if (!resumeStopped && existing.state in setOf("PAUSED", "CANCELLED")) return existing.id
        if (resumeStopped && existing.state == "RETAINED") records.state(existing.id, "COMPLETED")
        if (existing.state in setOf("PAUSED", "FAILED", "CANCELLED")) records.resume(existing.id)
        if (schedule && existing.state !in setOf("COMPLETED", "RETAINED")) scheduler.schedule(existing.id)
        return existing.id
    }

    suspend fun completedTask(book: Book, chapterIndex: Int, chapterUrl: String?): AssetDownloadTask? =
        records.observe().first().firstOrNull {
            it.bookId == book.id.value && it.chapterIndex == chapterIndex &&
                it.state in setOf("COMPLETED", "RETAINED") &&
                it.assetSource()?.let { source -> source.matches(book) && source.chapterUrl == chapterUrl } == true
        }?.let(::assetTask)

    suspend fun fileUri(id: Long): Uri {
        val task = checkNotNull(records.get(id))
        check(task.kind in setOf("DIRECT", "DIRECT_MEDIA") && task.state in setOf("COMPLETED", "RETAINED")) {
            "文件尚未下载完成"
        }
        return FileProvider.getUriForFile(context, context.packageName + ".download-files", runner.completed(task))
    }

    private fun assetTask(task: DownloadTaskEntity): AssetDownloadTask = AssetDownloadTask(
        task.id, task.title,
        when (task.state) {
            "RUNNING" -> AssetDownloadTask.RUNNING
            "PAUSED" -> AssetDownloadTask.PAUSED
            "COMPLETED", "RETAINED" -> AssetDownloadTask.COMPLETED
            "FAILED" -> AssetDownloadTask.FAILED
            "CANCELLED" -> AssetDownloadTask.CANCELLED
            "WAITING_INPUT" -> AssetDownloadTask.WAITING_INPUT
            else -> AssetDownloadTask.WAITING
        },
        task.downloaded, task.total, task.message, task.retryAt, task.retries,
        task.kind == "ADAPTIVE", task.percent, task.quality, task.url, task.mimeType, task.streamKeys,
        if (task.kind in setOf("DIRECT", "DIRECT_MEDIA")) runner.completed(task).toURI().toString() else null,
        task.bookId, task.chapterIndex, task.kind in setOf("ADAPTIVE", "DIRECT_MEDIA"),
        task.identity.takeIf { task.kind == "LIBRARY" }?.removePrefix("library:"),
        createdAt = task.createdAt,
    )
}

data class AssetDownloadTask(
    val id: Long,
    val title: String,
    val status: Int,
    val downloaded: Long,
    val total: Long,
    val message: String? = null,
    val retryAt: Long = 0,
    val retries: Int = 0,
    val adaptive: Boolean = false,
    val percent: Float = -1f,
    val quality: Int = 0,
    val url: String = "",
    val mimeType: String? = null,
    val streamKeys: String? = null,
    val localUrl: String? = null,
    val bookId: String = "",
    val chapterIndex: Int? = null,
    val media: Boolean = false,
    val libraryId: String? = null,
    val createdAt: Long = 0,
) {
    val canCancel: Boolean get() = status in listOf(WAITING, RUNNING, PAUSED, WAITING_INPUT)
    companion object {
        const val WAITING = 1
        const val RUNNING = 2
        const val PAUSED = 4
        const val COMPLETED = 8
        const val FAILED = 16
        const val CANCELLED = 32
        const val WAITING_INPUT = 64
    }
}

fun sourceHeaders(raw: String?): Map<String, String> = runCatching {
    val json = org.json.JSONObject(raw ?: "{}")
    json.keys().asSequence().associateWith { json.getString(it) }
}.getOrDefault(emptyMap())

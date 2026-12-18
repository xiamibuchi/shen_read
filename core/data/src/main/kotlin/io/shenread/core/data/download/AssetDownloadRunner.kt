package io.shenread.core.data.download

import androidx.media3.datasource.HttpDataSource
import io.shenread.core.contracts.repository.BookRepository
import io.shenread.core.contracts.repository.BookSourceRepository
import io.shenread.core.contracts.repository.ChapterRepository
import io.shenread.core.contracts.source.SourceParser
import io.shenread.core.contracts.source.TransientNetworkException
import io.shenread.core.data.repository.RemoteLibraryRepository
import io.shenread.core.data.repository.sourceHeaders
import io.shenread.core.data.source.CookieStore
import io.shenread.core.data.source.parseDownloadRetryAfter
import io.shenread.core.database.dao.DownloadTaskDao
import io.shenread.core.database.entity.DownloadTaskEntity
import io.shenread.core.model.book.BookId
import io.shenread.core.model.book.ChapterBody
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import javax.inject.Inject
import javax.inject.Provider
import javax.inject.Singleton

@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
@Singleton
// Persist third-party parser/transport failures; cancellation is always rethrown.
@Suppress("TooGenericExceptionCaught")
class AssetDownloadRunner @Inject constructor(
    private val tasks: DownloadTaskDao,
    private val files: DirectFileDownloader,
    private val media: AdaptiveMediaDownloader,
    private val books: BookRepository,
    private val sources: BookSourceRepository,
    private val chapters: ChapterRepository,
    private val parser: SourceParser,
    private val storage: DownloadFiles,
    private val limiter: DownloadExecutionLimiter,
    private val library: Provider<RemoteLibraryRepository>,
) {
    private val locks = ConcurrentHashMap<Long, Mutex>()
    private val active = ConcurrentHashMap<Long, Job>()
    fun partial(task: DownloadTaskEntity): File = storage.partial(task)
    fun completed(task: DownloadTaskEntity): File = storage.completed(task)

    suspend fun stop(id: Long) {
        active[id]?.cancelAndJoin()
    }

    suspend fun run(id: Long) = locks.getOrPut(id) { Mutex() }.withLock {
        limiter.execute {
            coroutineScope {
                val task = tasks.get(id) ?: return@coroutineScope
                if (task.kind == "MODEL") return@coroutineScope
                if (task.state !in setOf("WAITING", "RUNNING")) return@coroutineScope
                val job = currentCoroutineContext().job
                active[id] = job
                try {
                    if (tasks.claim(id) == 0) return@coroutineScope
                    transfer(id)
                    tasks.finish(id, "COMPLETED")
                } catch (cancelled: CancellationException) {
                    withContext(NonCancellable) {
                        tasks.finish(id, "WAITING", "系统中断下载，已保留进度，等待恢复")
                    }
                    throw cancelled
                } catch (error: Exception) {
                    tasks.finish(id, "FAILED", failureMessage(error, task.kind == "LIBRARY"))
                } finally {
                    active.remove(id, job)
                }
            }
        }
    }

    private suspend fun transfer(id: Long) {
        while (true) {
            currentCoroutineContext().ensureActive()
            val task = checkNotNull(tasks.get(id))
            if (task.state != "RUNNING") throw CancellationException("task stopped")
            delay((task.retryAt - System.currentTimeMillis()).coerceAtLeast(0))
            tasks.clearRetry(id)
            try {
                if (task.kind == "LIBRARY") {
                    library.get().executeTransfer(task)
                } else if (task.kind == "ADAPTIVE") {
                    media.download(task, headers(task), { tasks.tracks(id, it) }) { update ->
                        tasks.progress(id, update.bytes, update.total, null, null, update.percent)
                    }
                } else {
                    if (completed(task).isFile) {
                        val size = completed(task).length()
                        tasks.progress(id, size, size, task.etag, task.lastModified)
                        return
                    }
                    files.download(task, headers(task), partial(task)) { checkpoint ->
                        tasks.progress(id, checkpoint.bytes, checkpoint.total, checkpoint.etag, checkpoint.modified)
                        checkpoint.notice?.let { tasks.retry(id, task.retries, 0, it) }
                    }
                    currentCoroutineContext().ensureActive()
                    DownloadFiles.publish(partial(task), completed(task))
                }
                return
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (manifest: AdaptiveManifest) {
                tasks.adaptive(id, manifest.mime)
            } catch (error: Exception) {
                handleFailure(id, task, error)
            }
        }
    }

    private suspend fun handleFailure(id: Long, task: DownloadTaskEntity, error: Exception) {
        val status = httpStatus(error)
        var failure = error
        if (task.kind != "LIBRARY" && status in EXPIRED_HTTP_CODES && task.refreshes == 0 &&
            task.chapterIndex != null
        ) {
            try {
                tasks.refreshed(id, refresh(task))
                return
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (refreshError: Exception) {
                // A failed refresh consumes the same bounded network retry budget.
                tasks.refreshed(id, task.url)
                failure = refreshError
            }
        }
        val wait = assetRetryDelay(task.retries, failure) ?: throw failure
        tasks.retry(
            id,
            task.retries + 1,
            System.currentTimeMillis() + wait,
            "网络波动，等待第 ${task.retries + 1}/3 次重试",
        )
    }

    suspend fun headers(task: DownloadTaskEntity): Map<String, String> {
        // Legacy transfers retain their original URL, but have no trustworthy source credentials.
        val snapshot = task.assetSource() ?: return emptyMap()
        val source = sources.getSource(snapshot.origin)
        val headers = (sourceHeaders(source?.header) + snapshot.headers).toMutableMap()
        val cookie = if (source?.enabledCookieJar == true) CookieStore.cookieHeader(snapshot.origin, task.url) else ""
        if (cookie.isNotBlank() && headers.keys.none { it.equals("Cookie", true) }) headers["Cookie"] = cookie
        return headers
    }

    private suspend fun refresh(task: DownloadTaskEntity): String {
        val book = checkNotNull(books.getBook(BookId(task.bookId))) { "书籍已不存在" }
        val snapshot = checkNotNull(task.assetSource()) { "旧下载没有来源记录，请从当前资源重新下载" }
        check(snapshot.matches(book)) { "书籍已换源，旧下载地址不能替换为新源资源" }
        val source = checkNotNull(sources.getSource(book.origin)) { "书源已不存在" }
        chapters.syncChapters(book.id)
        val chapter = chapters.observeChapters(book.id).first().firstOrNull { it.url == snapshot.chapterUrl }
        val body = chapter?.url?.let { parser.contentWithContext(source, it, book, chapter).body }
        check(books.getBook(book.id)?.let(snapshot::matches) == true) { "下载刷新期间来源已变化" }
        return when (body) {
            is ChapterBody.File -> body.url
            is ChapterBody.Media -> body.url
            else -> error("无法更新下载地址，请检查书源或登录状态")
        }
    }

    suspend fun discard(id: Long) {
        stop(id)
        val task = tasks.get(id) ?: return
        if (task.kind == "LIBRARY") {
            library.get().discardFiles(task.identity.removePrefix("library:"))
            return
        }
        withContext(Dispatchers.IO) { partial(task).delete() }
        if (task.kind == "ADAPTIVE") media.remove(id)
    }

    internal suspend fun discardArtifacts(task: DownloadTaskEntity) {
        withContext(Dispatchers.IO) { storage.discard(task.id) }
        if (task.kind == "ADAPTIVE") media.remove(task.id)
    }

    internal suspend fun removeLibraryTask(task: DownloadTaskEntity) =
        library.get().removeDownloadTask(task.identity.removePrefix("library:"), task.id)
}

internal fun httpStatus(error: Throwable): Int? = when (error) {
    is DownloadHttpException -> error.status
    is HttpDataSource.InvalidResponseCodeException -> error.responseCode
    else -> error.cause?.takeUnless { it === error }?.let(::httpStatus)
}

internal fun assetRetryDelay(retries: Int, error: Throwable): Long? {
    if (retries !in 0 until MAX_ASSET_RETRIES) return null
    val chain = generateSequence(error) { it.cause?.takeUnless { cause -> cause === it } }.take(16).toList()
    if (chain.any { it is javax.net.ssl.SSLException || it is androidx.media3.common.ParserException }) return null
    val http = chain.filterIsInstance<HttpDataSource.InvalidResponseCodeException>().firstOrNull()
    val transient = chain.filterIsInstance<TransientNetworkException>().firstOrNull()
    if (http != null && http.responseCode !in RETRYABLE_HTTP_CODES) return null
    if (transient == null && http == null && chain.none { it is HttpDataSource.HttpDataSourceException }) return null
    val hint = transient?.retryAfterMillis ?: http?.headerFields?.entries
        ?.firstOrNull { it.key.equals("Retry-After", true) }?.value?.firstOrNull()?.let(::parseDownloadRetryAfter) ?: 0L
    if (hint > MAX_RETRY_DELAY_MILLIS) return null
    return (maxOf(1000L shl retries, hint) + kotlin.random.Random.nextLong(RETRY_JITTER_MILLIS))
        .coerceAtMost(MAX_RETRY_DELAY_MILLIS)
}

internal fun failureMessage(error: Throwable, library: Boolean = false): String = when (httpStatus(error)) {
    java.net.HttpURLConnection.HTTP_UNAUTHORIZED, java.net.HttpURLConnection.HTTP_FORBIDDEN ->
        if (library) "账号认证失败或访问受限，请检查书库账号与网址权限" else "下载地址或登录已失效，请更新书源登录后重试"

    java.net.HttpURLConnection.HTTP_NOT_FOUND, java.net.HttpURLConnection.HTTP_GONE ->
        if (library) "远端文件不存在或网址已过期；本地图书保留" else "下载资源不存在或地址已过期，请检查书源后重试"

    else -> if (error is TransientNetworkException) "网络重试次数已用尽，可手动重试" else error.message ?: "下载失败，可重试"
}

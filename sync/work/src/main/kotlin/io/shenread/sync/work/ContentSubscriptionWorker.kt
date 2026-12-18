package io.shenread.sync.work

import android.content.Context
import android.net.ConnectivityManager
import androidx.hilt.work.HiltWorker
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import dagger.assisted.Assisted
import dagger.assisted.AssistedInject
import io.shenread.core.contracts.repository.BookRepository
import io.shenread.core.contracts.repository.ChapterRepository
import io.shenread.core.contracts.repository.ContentSubscriptions
import io.shenread.core.contracts.repository.DownloadSubscriptions
import io.shenread.core.contracts.source.SourceEvents
import io.shenread.core.model.book.Book
import io.shenread.core.model.book.BookChapter
import io.shenread.core.model.book.BookId
import io.shenread.core.model.book.BookType
import io.shenread.core.model.book.ChapterBody
import io.shenread.core.model.book.ReadingSource
import io.shenread.core.model.source.DownloadSubscription
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.first

/** Individual failures keep their old data and wait for the next scheduled check. */
@HiltWorker
class ContentSubscriptionWorker @AssistedInject constructor(
    @Assisted context: Context,
    @Assisted params: WorkerParameters,
    private val contents: ContentSubscriptions,
    private val downloads: DownloadSubscriptions,
    private val books: BookRepository,
    private val chapters: ChapterRepository,
    private val events: SourceEvents,
    private val queue: BookDownloadQueue,
    private val assets: io.shenread.core.data.repository.BookAssetDownloads,
    private val followScopes: FollowDownloadScopes,
    private val preferences: io.shenread.core.data.repository.ContentReadingPreferences,
    private val scheduler: io.shenread.core.contracts.repository.SubscriptionScheduler,
    private val contentSync: io.shenread.core.data.sync.ContentSubscriptionSync,
) : CoroutineWorker(context, params) {
    private val mibBytes = 1024L * 1024L
    private val millisPerHour = 3_600_000L

    @Suppress("TooGenericExceptionCaught") // Operation boundary; cancellation propagates.
    override suspend fun doWork(): Result {
        try {
            contentSync.exchange()
        } catch (
            cancel: CancellationException,
        ) {
            throw cancel
        } catch (failure: Exception) {
            android.util.Log.w("SubscriptionSync", "订阅同步稍后重试", failure)
        }
        val metered = applicationContext.getSystemService(ConnectivityManager::class.java).isActiveNetworkMetered
        refreshContents(metered)
        downloads.observe().first().filter { it.enabled && (!it.wifiOnly || !metered) }.forEach { subscription ->
            try {
                val id = BookId(subscription.bookId)
                val book = requireNotNull(books.getBook(id)) { "图书已删除，请取消追更" }
                val identity = ReadingSource.key(book.origin, book.sourceBookUrl.ifBlank { book.id.value })
                check(identity == subscription.sourceKey) { "图书已换源，请重新订阅追更" }
                events.enqueue(id, "startShelfRefresh")
                chapters.syncChapters(id)
                val entries = chapters.observeChapters(id).first().filterNot { it.isVolume }
                val known = entries.map { it.url ?: it.title }.toSet()
                events.enqueue(id, "endShelfRefresh")
                val current = downloads.observe().first().find { it.bookId == subscription.bookId }
                if (current != subscription || !current.enabled) return@forEach
                val added = entries.filter { (it.url ?: it.title) !in subscription.knownChapters }
                if (added.isNotEmpty()) enqueueChapters(book, subscription, added)
                downloads.save(
                    subscription.copy(knownChapters = known, checkedAt = System.currentTimeMillis(), error = null),
                )
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                val current = downloads.observe().first().find { it.bookId == subscription.bookId }
                if (current == subscription) downloads.save(subscription.copy(error = error.message ?: "追更失败"))
            }
        }
        return Result.success()
    }

    @Suppress("TooGenericExceptionCaught") // One source failure must not stop other sources or follows.
    private suspend fun refreshContents(metered: Boolean) {
        val manual = inputData.getBoolean("manual", false)
        val defaultInterval = preferences.interval.first()
        val now = System.currentTimeMillis()
        contents.observeSources().first().filter {
            it.enabled && (manual || it.autoUpdate) && (!it.wifiOnly || !metered) &&
                (manual || now - maxOf(it.checkedAt, it.lastAttemptAt) >= retryInterval(it, defaultInterval))
        }.forEach { source ->
            try {
                val articles = contents.catchUp(source.sourceUrl)
                if (source.offlinePolicy != "NONE") {
                    val completeStates = if (source.offlinePolicy == "FULL") {
                        setOf("FULL", "PARTIAL")
                    } else {
                        setOf("IMAGES", "FULL")
                    }
                    val pending = articles.mapNotNull { contents.article(it.id) }.filter {
                        it.content == null || (source.offlinePolicy != "BODY" && it.offlineState !in completeStates)
                    }.take(source.downloadLimit).map { it.id }
                    scheduler.downloadArticles(pending, source.offlinePolicy)
                }
                trimOfflineCache(source)
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                val current = contents.observeSources().first().find { it.sourceUrl == source.sourceUrl }
                if (current != null && current.error == null) {
                    contents.save(
                        current.copy(
                            error = error.message ?: "更新或离线下载失败",
                            lastAttemptAt = now,
                            failureCount = current.failureCount + 1,
                        ),
                    )
                }
            }
        }
    }

    private fun retryInterval(source: io.shenread.core.model.source.ContentSource, defaultInterval: Int): Long = minOf(
        (source.intervalHours.takeIf { it > 0 } ?: defaultInterval) * millisPerHour *
            (1L shl source.failureCount.coerceIn(0, 3)),
        java.util.concurrent.TimeUnit.DAYS.toMillis(1),
    )

    private suspend fun trimOfflineCache(source: io.shenread.core.model.source.ContentSource) {
        if (source.cacheLimitMiB <= 0) return
        val articles = contents.observeArticles(source.sourceUrl).first()
        var bytes = articles.sumOf { it.offlineBytes }
        val limit = source.cacheLimitMiB * mibBytes
        for (article in articles.filterNot { it.starred }.sortedBy { it.discoveredAt }) {
            if (bytes <= limit) break
            contents.clearOffline(listOf(article.id))
            bytes -= article.offlineBytes
        }
    }

    private suspend fun enqueueChapters(book: Book, subscription: DownloadSubscription, added: List<BookChapter>) {
        val paused = queue.tasks.first().any {
            it.bookUrl == subscription.bookId && it.state in setOf(DownloadState.PAUSED, DownloadState.CANCELLED)
        }
        check(!paused) { "下载已暂停或取消，请在下载管理中恢复后继续追更" }
        if (book.type in setOf(BookType.TEXT, BookType.IMAGE)) {
            val request = bookDownloadRequest(subscription.bookId, wifiOnly = subscription.wifiOnly)
            followScopes.save(
                request.id,
                FollowDownloadScopes.Scope(
                    added.map { it.url ?: it.title }.toSet(),
                    subscription.wifiOnly,
                ),
            )
            WorkManager.getInstance(applicationContext).enqueueUniqueWork(
                DownloadBookWorker.uniqueWorkName(subscription.bookId),
                ExistingWorkPolicy.APPEND_OR_REPLACE,
                request,
            ).result.get()
        } else {
            enqueueAssets(subscription, added)
        }
    }

    private suspend fun enqueueAssets(subscription: DownloadSubscription, added: List<BookChapter>) {
        val stopped = assets.tasks.first().any {
            it.bookId == subscription.bookId && it.status in setOf(
                io.shenread.core.data.repository.AssetDownloadTask.PAUSED,
                io.shenread.core.data.repository.AssetDownloadTask.CANCELLED,
            )
        }
        check(!stopped) { "资源下载已暂停或取消，请先在下载管理中恢复" }
        added.forEach { chapter ->
            val id = BookId(subscription.bookId)
            val content = requireNotNull(chapters.getContentForDownload(id, chapter.index)) { "资源链接为空" }
            val url = when (val body = content.body) {
                is ChapterBody.Media -> body.url
                is ChapterBody.File -> body.url
                else -> error("此章节不是可下载媒体或文件")
            }
            val task = assets.enqueue(id, url, chapter.index, schedule = false, resumeStopped = false)
            WorkManager.getInstance(applicationContext).enqueueUniqueWork(
                "follow-asset-$task",
                ExistingWorkPolicy.KEEP,
                followAssetRequest(task, subscription.wifiOnly),
            ).result.get()
        }
    }
}

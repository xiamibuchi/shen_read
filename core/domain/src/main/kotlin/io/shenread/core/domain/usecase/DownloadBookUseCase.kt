package io.shenread.core.domain.usecase

import io.shenread.core.contracts.repository.ChapterRepository
import io.shenread.core.model.book.BookId
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit
import javax.inject.Inject

/**
 * 把整本书的正文缓存到本地。
 *
 * 逐章写入数据库（而不是攒到最后），这样用户中途取消也不会白跑 ——
 * 已经下好的章节下次打开立即可读。
 *
 * 单章失败不中断：书源偶发 502 很常见，跳过继续，
 * 最后把失败章节数报给调用方由 UI 决定是否重试。
 *
 * **并发**：早期实现是纯串行，实测某源约 25 秒/章，1000 章要 7 小时，实际不可用。
 * 现在按 [concurrency] 并发拉取；书源自己的 `concurrentRate` 仍在数据层排队限速，
 * 所以并发调高不会突破站点限制，只是把等待时间重叠起来。
 */
class DownloadBookUseCase @Inject constructor(
    private val chapterRepository: ChapterRepository,
    private val resources: io.shenread.core.contracts.repository.ChapterResourceRepository,
    private val maintenance: io.shenread.core.contracts.repository.CacheMaintenance,
) {

    data class Progress(val completed: Int, val total: Int, val failed: Int) {
        val fraction: Float get() = if (total == 0) 0f else completed.toFloat() / total
    }

    /**
     * @param onProgress 每完成一章回调一次
     * @return 失败章节数
     */
    suspend operator fun invoke(
        bookId: BookId,
        concurrency: Int = DEFAULT_CONCURRENCY,
        chapterKeys: Set<String>? = null,
        onProgress: (Progress) -> Unit = {},
    ): Int = maintenance.exclusive { download(bookId, concurrency, chapterKeys, onProgress) }

    private suspend fun download(
        bookId: BookId,
        concurrency: Int,
        chapterKeys: Set<String>?,
        onProgress: (Progress) -> Unit,
    ): Int {
        // 目录可能还没同步，先确保存在
        var chapters = chapterRepository.observeChapters(bookId).first()
        if (chapters.isEmpty()) {
            chapterRepository.syncChapters(bookId)
            chapters = chapterRepository.observeChapters(bookId).first()
        }
        chapters = chapters.filter { !it.isVolume && (chapterKeys == null || (it.url ?: it.title) in chapterKeys) }
        if (chapters.isEmpty()) return 0

        val semaphore = kotlinx.coroutines.sync.Semaphore(concurrency.coerceAtLeast(1))
        val completed = java.util.concurrent.atomic.AtomicInteger(0)
        val failedCount = java.util.concurrent.atomic.AtomicInteger(0)
        val progressLock = kotlinx.coroutines.sync.Mutex()

        kotlinx.coroutines.coroutineScope {
            chapters.map { chapter ->
                async {
                    semaphore.withPermit {
                        if (!downloadChapter(bookId, chapter.index)) failedCount.incrementAndGet()
                        // 并发下进度回调必须串行，否则 WorkManager 的 setProgress 会交错乱序
                        progressLock.withLock {
                            val done = completed.incrementAndGet()
                            onProgress(Progress(done, chapters.size, failedCount.get()))
                        }
                    }
                }
            }.awaitAll()
        }
        return failedCount.get()
    }

    private suspend fun downloadChapter(bookId: BookId, index: Int): Boolean {
        var retries = 0
        while (true) {
            try {
                val content = chapterRepository.getContentForDownload(bookId, index) ?: return false
                resources.cache(bookId, content.body)
                return true
            } catch (error: CancellationException) {
                throw error
            } catch (error: io.shenread.core.contracts.source.TransientNetworkException) {
                val jitter = kotlin.random.Random.nextLong(0, RETRY_JITTER_MILLIS)
                val wait = DownloadRetryPolicy.nextDelayMillis(retries, error.retryAfterMillis, jitter) ?: return false
                retries++
                timber.log.Timber.w(
                    error,
                    "第 ${index + 1} 章将在 ${wait}ms 后重试（$retries/${DownloadRetryPolicy.MAX_RETRIES}）",
                )
                delay(wait)
            } catch (error: IllegalStateException) {
                timber.log.Timber.w(error, "第 ${index + 1} 章缓存失败")
                return false
            } catch (error: java.io.IOException) {
                timber.log.Timber.w(error, "第 ${index + 1} 章缓存失败，非临时网络错误")
                return false
            }
        }
    }

    companion object {
        /** 与 `DownloadSettingsStore.DEFAULT_CONCURRENCY` 对齐；这里不依赖 datastore 模块。 */
        const val DEFAULT_CONCURRENCY = 8
        private const val RETRY_JITTER_MILLIS = 250L
    }
}

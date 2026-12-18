package io.shenread.core.data.source

import io.shenread.core.common.di.ApplicationScope
import io.shenread.core.contracts.repository.BookRepository
import io.shenread.core.contracts.repository.BookSourceRepository
import io.shenread.core.contracts.repository.ChapterRepository
import io.shenread.core.contracts.source.SourceEvents
import io.shenread.core.contracts.source.SourceParser
import io.shenread.core.model.book.BookId
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.withLock
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class BookSourceEvents @Inject constructor(
    private val books: BookRepository,
    private val sources: BookSourceRepository,
    private val chapters: ChapterRepository,
    private val parser: SourceParser,
    @ApplicationScope private val scope: CoroutineScope,
) : SourceEvents {
    private companion object {
        const val SAVE_INTERVAL_MS = 10_000L
    }

    private val locks = java.util.concurrent.ConcurrentHashMap<String, kotlinx.coroutines.sync.Mutex>()
    private val savedAt = java.util.concurrent.ConcurrentHashMap<String, Long>()

    // Deleted books use their snapshot; script failures remain isolated from deletion.
    @Suppress("TooGenericExceptionCaught")
    override fun enqueueSnapshot(book: io.shenread.core.model.book.Book, event: String) {
        if (book.isLocal) return
        scope.launch {
            try {
                locks.getOrPut(book.id.value) { kotlinx.coroutines.sync.Mutex() }.withLock {
                    val source = sources.getSource(book.origin) ?: return@withLock
                    parser.sourceEvent(source, event, book)
                }
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                android.util.Log.w("SourceCallback", "书源事件 $event 执行失败", error)
            }
        }
    }

    override suspend fun hasCustomButton(bookId: BookId): Boolean {
        val book = books.getBook(bookId) ?: return false
        val source = sources.getSource(book.origin) ?: return false
        return source.eventListener && source.customButton && !source.ruleContent?.callBackJs.isNullOrBlank()
    }

    override suspend fun dispatch(bookId: BookId, event: String, chapterIndex: Int?, result: String?): Boolean =
        locks.getOrPut(bookId.value) { kotlinx.coroutines.sync.Mutex() }.withLock {
            dispatchNow(bookId, event, chapterIndex, result)
        }

    private suspend fun dispatchNow(bookId: BookId, event: String, chapterIndex: Int?, result: String?): Boolean {
        val book = books.getBook(bookId) ?: return false
        if (book.isLocal) return false
        val source = sources.getSource(book.origin) ?: return false
        if (!source.eventListener || source.ruleContent?.callBackJs.isNullOrBlank()) return false
        val chapter = if (chapterIndex != null || book.lastReadChapterTitle != null) {
            chapters.observeChapters(bookId).first().find {
                if (chapterIndex != null) it.index == chapterIndex else it.title == book.lastReadChapterTitle
            }
        } else {
            null
        }
        // Only dispatch against the source identity observed for this event.
        if (books.getBook(bookId)?.origin != source.url) return false
        return parser.sourceEvent(source, event, book, chapter, result)
    }

    @Suppress("TooGenericExceptionCaught") // Background script failures cannot terminate the application scope.
    override fun enqueue(bookId: BookId, event: String, chapterIndex: Int?, result: String?) {
        scope.launch {
            try {
                locks.getOrPut(bookId.value) { kotlinx.coroutines.sync.Mutex() }.withLock {
                    val now = android.os.SystemClock.elapsedRealtime()
                    if (event != "saveRead" || now - (savedAt[bookId.value] ?: -SAVE_INTERVAL_MS) >= SAVE_INTERVAL_MS) {
                        dispatchNow(bookId, event, chapterIndex, result)
                        if (event == "saveRead") savedAt[bookId.value] = now
                    }
                }
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                android.util.Log.w("SourceCallback", "书源事件 $event 执行失败", error)
            }
        }
    }

    @Suppress("TooGenericExceptionCaught") // Source-only refresh events are isolated from the shelf operation.
    override fun enqueueSource(sourceUrl: String, event: String) {
        scope.launch {
            try {
                locks.getOrPut("source:$sourceUrl") { kotlinx.coroutines.sync.Mutex() }.withLock {
                    sources.getSource(sourceUrl)?.let { parser.sourceEvent(it, event) }
                }
            } catch (
                error: CancellationException,
            ) {
                throw error
            } catch (
                error: Exception,
            ) {
                android.util.Log.w("SourceCallback", "书源事件 $event 执行失败", error)
            }
        }
    }
}

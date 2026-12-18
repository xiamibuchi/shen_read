package io.shenread.core.data.source

import io.shenread.core.contracts.repository.BookRepository
import io.shenread.core.contracts.repository.BookSourceRepository
import io.shenread.core.contracts.repository.ChapterRepository
import io.shenread.core.contracts.source.SourceEvents
import io.shenread.core.contracts.source.SourceParser
import io.shenread.core.data.repository.BookshelfManagementRepository
import io.shenread.core.model.book.BookId
import io.shenread.core.model.book.ChapterBody
import kotlinx.coroutines.flow.first
import javax.inject.Inject

/** Callback true consumes the action; otherwise the ordinary native action runs once. */
class BookSourceActions @Inject constructor(
    private val books: BookRepository,
    private val sources: BookSourceRepository,
    private val chapters: ChapterRepository,
    private val parser: SourceParser,
    private val events: SourceEvents,
    private val management: BookshelfManagementRepository,
) {
    private companion object {
        val purchases = java.util.concurrent.ConcurrentHashMap.newKeySet<String>()
    }
    suspend fun hasPayAction(id: BookId): Boolean {
        val book = books.getBook(id) ?: return false
        return !book.isLocal && !sources.getSource(book.origin)?.ruleContent?.payAction.isNullOrBlank()
    }

    private suspend fun payChapter(book: io.shenread.core.model.book.Book) {
        val source = requireNotNull(sources.getSource(book.origin)) { "书源不存在" }
        val entries = chapters.observeChapters(book.id).first().ifEmpty {
            chapters.syncChapters(book.id)
            chapters.observeChapters(book.id).first()
        }
        val chapter =
            requireNotNull(entries.filter { !it.isVolume && it.title == book.lastReadChapterTitle }.singleOrNull()) {
                "请先打开要购买的章节；章节名称重复时请在站点购买页面选择章节"
            }
        check(books.getBook(book.id)?.origin == source.url) { "书源已切换，请重试" }
        if (parser.payAction(source, book, chapter)) {
            if (books.getBook(book.id)?.origin != source.url) return
            chapters.invalidateContent(book.id, chapter.index)
            chapters.syncChapters(book.id)
        }
    }

    suspend fun perform(id: BookId, event: String, result: String?, fallback: (String) -> Unit) {
        val book = requireNotNull(books.getBook(id)) { "图书已删除" }
        if (event == "payAction") {
            if (!purchases.add(id.value)) return
            try {
                payChapter(book)
            } finally {
                purchases.remove(id.value)
            }
            return
        }
        val deferredUrl = event in setOf("clickCopyTocUrl", "clickCopyPlayUrl")
        val knownValue = result ?: book.bookUrl.takeUnless { deferredUrl }
        if (events.dispatch(id, event, result = knownValue)) return
        val value = result ?: when (event) {
            "clickCopyTocUrl" -> sources.getSource(book.origin)?.let {
                parser.tocPageUrl(it, book.bookUrl)
            } ?: book.bookUrl

            "clickCopyPlayUrl" -> {
                val entries = chapters.observeChapters(id).first().ifEmpty {
                    chapters.syncChapters(id)
                    chapters.observeChapters(id).first()
                }
                val entry =
                    entries.find { it.title == book.lastReadChapterTitle } ?: entries.firstOrNull { !it.isVolume }
                val content = entry?.let { chapters.getContent(id, it.index) }
                when (val body = content?.body) {
                    is ChapterBody.Media -> body.url
                    is ChapterBody.File -> body.url
                    else -> error("当前章节没有可复制的媒体地址")
                }
            }

            else -> book.bookUrl
        }
        if (event == "clickClearCache") management.clearDownloads(listOf(id), intercept = false)
        fallback(value)
    }
}

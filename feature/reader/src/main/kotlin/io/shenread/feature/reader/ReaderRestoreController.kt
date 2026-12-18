package io.shenread.feature.reader

import io.shenread.core.data.repository.BookmarkRepository
import io.shenread.core.domain.usecase.LoadChapterUseCase
import io.shenread.core.model.book.*
import kotlinx.coroutines.CancellationException

internal interface ReaderRestoreHost {
    var pending: PendingReadingRestore?
    fun navigate(action: suspend (Long) -> Unit)
    fun isCurrent(ticket: Long): Boolean
    suspend fun resolve(anchor: ReadingLocator, ticket: Long, title: String, bookmarkId: Long)
    fun apply(anchor: ReadingLocator)
    fun chapter(index: Int)
    fun message(text: String)
}

/** Owns confirmed bookmark mappings, while the host retains navigation and position ownership. */
@Suppress("TooGenericExceptionCaught")
internal class ReaderRestoreController(
    private val bookId: BookId,
    private val bookmarks: BookmarkRepository,
    private val chapters: LoadChapterUseCase,
    private val host: ReaderRestoreHost,
) {
    fun open(bookmark: Bookmark) = host.navigate { ticket ->
        try {
            val anchor = bookmarks.mappedLocator(bookId, bookmark.id) ?: bookmark.locator ?: ReadingLocator(
                "",
                bookmark.charOffset.toLong(),
                bookmark.chapterIndex,
                resource = "legacy",
            )
            if (host.isCurrent(ticket)) host.resolve(anchor, ticket, bookmark.chapterTitle, bookmark.id)
        } catch (error: Exception) {
            if (error is CancellationException) throw error
            if (host.isCurrent(ticket)) host.message("书签跳转失败：" + (error.message ?: "请重试"))
        }
    }

    suspend fun finish(pending: PendingReadingRestore, anchor: ReadingLocator, ticket: Long) {
        if (!host.isCurrent(ticket)) return
        try {
            if (pending.bookmarkId != null && anchor.sourceKey != null) {
                check(bookmarks.saveMapping(bookId, pending.bookmarkId, anchor)) {
                    "书签或书源已变化，请重新打开书签"
                }
            }
        } catch (error: Exception) {
            if (error is CancellationException) throw error
            if (host.isCurrent(ticket)) {
                host.pending = pending
                host.message("书签位置未保存：" + (error.message ?: "请重试"))
            }
            return
        }
        if (host.isCurrent(ticket)) host.apply(anchor)
    }

    suspend fun fixed(anchor: ReadingLocator, ticket: Long, initial: Boolean) {
        val page = chapters(bookId, anchor.chapterIndex).getOrNull()?.body?.fixedPage()
        if (!host.isCurrent(ticket)) return
        if (page == null || page.revision != anchor.revision || page.id != anchor.pageId) {
            host.pending = PendingReadingRestore(anchor, ReadingAnchorMatch(AnchorMatchKind.MISSING), initial)
        } else {
            host.apply(anchor)
        }
    }

    fun confirm() {
        val pending = host.pending ?: return
        val anchor = pending.match.locator ?: return
        host.navigate { ticket -> finish(pending, anchor, ticket) }
    }

    fun choose(index: Int) {
        val pending = host.pending ?: return
        if (pending.bookmarkId == null) {
            host.chapter(index)
            return
        }
        val candidate = pending.match.candidates.singleOrNull { it.index == index } ?: return
        host.navigate { ticket ->
            try {
                val content = chapters(bookId, index).getOrThrow()
                check(content.chapter.url == candidate.url && content.chapter.title == candidate.title) {
                    "目录已变化，请重新打开书签"
                }
                val anchor = when (content.body) {
                    is ChapterBody.Text -> content.locatorAt(0)
                    is ChapterBody.Images -> chapterStart(content, "images")
                    else -> chapterStart(content, "media")
                }
                finish(pending, anchor, ticket)
            } catch (error: Exception) {
                if (error is CancellationException) throw error
                if (host.isCurrent(ticket)) host.message("章节载入失败：" + (error.message ?: "请重试"))
            }
        }
    }

    private fun chapterStart(content: ChapterContent, resource: String) = ReadingLocator(
        resource + "-v1",
        0,
        content.chapter.index,
        resource = resource,
        offsetInChapter = 0,
        chapterTitle = content.chapter.title,
        chapterUrl = content.chapter.url,
        sourceKey = content.sourceKey,
    )
}

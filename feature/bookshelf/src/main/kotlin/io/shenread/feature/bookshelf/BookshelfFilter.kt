package io.shenread.feature.bookshelf

import io.shenread.core.model.book.BookSummary
import io.shenread.core.model.book.BookType

enum class ShelfTypeFilter(val label: String) {
    ALL("全部"),
    TEXT("文字"),
    IMAGE("漫画"),
    AUDIO("音频"),
    FILE("文件"),
    VIDEO("视频"),
    ;

    fun matches(book: BookSummary): Boolean = when (this) {
        ALL -> true
        TEXT -> book.type == BookType.TEXT
        IMAGE -> book.type == BookType.IMAGE
        AUDIO -> book.type == BookType.AUDIO
        FILE -> book.type == BookType.FILE
        VIDEO -> book.type == BookType.VIDEO
    }
}

enum class BookshelfFilter(val label: String) {
    ALL("全部状态"),
    UNREAD("未读"),
    READING("在读"),
    FINISHED("读完"),
    LOCAL("本地"),
    NETWORK("网络"),
    UPDATES("有待读章节"),
    ERRORS("更新失败"),
    ARCHIVED("已移出"),
}

internal fun filterBooks(
    books: List<BookSummary>,
    query: String,
    filter: BookshelfFilter,
    readingHistory: Boolean = false,
): List<BookSummary> {
    val keyword = query.trim()
    return books.filter { book ->
        (
            readingHistory ||
                (
                    book.archived == (filter == BookshelfFilter.ARCHIVED) &&
                        (book.onShelf || filter == BookshelfFilter.ARCHIVED)
                    )
            ) &&
            (keyword.isEmpty() || listOf(book.name, book.author, book.tags).any { it.contains(keyword, true) }) &&
            when (filter) {
                BookshelfFilter.UNREAD -> !book.hasRead && !book.finished
                BookshelfFilter.READING -> book.hasRead && !book.finished
                BookshelfFilter.FINISHED -> book.finished
                BookshelfFilter.LOCAL -> book.isLocal
                BookshelfFilter.NETWORK -> !book.isLocal
                BookshelfFilter.UPDATES -> !book.isLocal && (book.unreadChapters ?: 0) > 0
                BookshelfFilter.ERRORS -> book.refreshError != null
                else -> true
            }
    }
}

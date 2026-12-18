package io.shenread.core.model.book

/** Literal search of visible text. Engine objects never leave their adapters. */
data class BookSearchQuery(
    val text: String = "",
    val matchCase: Boolean = false,
    val chapterIndex: Int? = null,
    val continuation: BookSearchCursor? = null,
) {
    fun resume(identity: String): BookSearchCursor? = continuation?.also {
        require(
            it.identity == identity && it.text == text && it.matchCase == matchCase &&
                it.scope == chapterIndex && it.chapterIndex >= 0 && it.offset >= 0 && (it.readOffset ?: 0) >= 0,
        ) { "正文或搜索条件已变化，请重新搜索" }
    }

    fun cursor(identity: String, chapter: Int, offset: Long, readOffset: Long? = null) =
        BookSearchCursor(identity, chapter, offset, text, matchCase, chapterIndex, readOffset)

    companion object {
        const val MAX_LENGTH = 128
        const val MAX_HITS = 500
    }
}

/** Opaque backend position: display offset for text, match sequence for EPUB, native index for PDF. */
data class BookSearchCursor(
    val identity: String,
    val chapterIndex: Int,
    val offset: Long,
    val text: String,
    val matchCase: Boolean,
    val scope: Int?,
    val readOffset: Long? = null,
)

data class BookSearchHit(
    val id: String,
    val chapterTitle: String,
    val excerpt: String,
    val matchStart: Int,
    val matchEnd: Int,
    val locator: ReadingLocator,
    val rulesKey: String = "",
    val displayStartInChapter: Long? = null,
    val displayEndInChapter: Long? = null,
)

data class BookSearchResult(
    val hits: List<BookSearchHit> = emptyList(),
    val scannedChapters: Int = 0,
    val totalChapters: Int = 0,
    val cachedChapters: Int = 0,
    val skippedChapters: Int = 0,
    val finished: Boolean = false,
    val limited: Boolean = false,
    val error: String? = null,
    val searchableChapters: Int? = null,
    val nextCursor: BookSearchCursor? = null,
)

/** Immutable coverage and content identities for a single search run. */
data class BookSearchSnapshot(
    val bookId: BookId,
    val revision: String,
    val sourceKey: String?,
    val chapters: List<BookChapter>,
    val availableChapters: Set<Int>,
    val isLocal: Boolean,
)

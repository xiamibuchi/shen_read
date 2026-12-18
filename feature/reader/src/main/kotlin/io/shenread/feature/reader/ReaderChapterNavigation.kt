package io.shenread.feature.reader

import io.shenread.core.model.book.BookChapter
import io.shenread.core.model.book.ChapterContent

/** Resolve a header/stale opening target without changing the directory's original chapter indices. */
internal fun readableChapterIndex(chapters: List<BookChapter>, target: Int, previous: Boolean = false): Int? {
    val preferred = if (previous) {
        chapters.lastOrNull { !it.isVolume && it.index <= target }
    } else {
        chapters.firstOrNull { !it.isVolume && it.index >= target }
    }
    return preferred?.index ?: if (previous) {
        chapters.firstOrNull { !it.isVolume }?.index
    } else {
        chapters.lastOrNull { !it.isVolume }?.index
    }
}

/** Sequential turns have real boundaries: never fall back to the current chapter at either end. */
internal fun adjacentReadableChapterIndex(chapters: List<BookChapter>, current: Int, previous: Boolean): Int? =
    if (previous) {
        chapters.lastOrNull { !it.isVolume && it.index < current }?.index
    } else {
        chapters.firstOrNull { !it.isVolume && it.index > current }?.index
    }

internal fun adjacentReadableTextWindow(
    content: ChapterContent,
    previous: Boolean,
    chapters: List<BookChapter>,
): Pair<Int, Long>? {
    val index = content.chapter.index
    if (previous && content.windowOffset > 0) return index to content.windowOffset - 1
    val end = content.windowOffset + content.originalText.length
    if (!previous && end < content.chapterLength) return index to end
    val next = adjacentReadableChapterIndex(chapters, index, previous) ?: return null
    return next to if (previous) Long.MAX_VALUE else 0L
}

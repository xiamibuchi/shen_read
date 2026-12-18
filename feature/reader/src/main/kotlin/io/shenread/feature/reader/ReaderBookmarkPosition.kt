package io.shenread.feature.reader

import io.shenread.core.model.book.Bookmark
import io.shenread.core.model.book.ReadingLocator
import kotlin.math.abs

/** Never identify all EPUB marks as the same zero character offset. */
internal fun Bookmark.matchesPosition(current: ReadingLocator?): Boolean {
    val saved = locator ?: return false
    if (current == null || saved.revision != current.revision || saved.resource != current.resource) return false
    val epub = saved.epub
    if (epub != null) {
        val target = current.epub ?: return false
        if (epub.href != target.href) return false
        val savedProgress = epub.progression
        val currentProgress = target.progression
        if (savedProgress != null && currentProgress != null) {
            return abs(savedProgress - currentProgress) < PROGRESSION_EPSILON
        }
        if (epub.fragments.isNotEmpty() && target.fragments.isNotEmpty()) return epub.fragments == target.fragments
        return epub == target
    }
    if (saved.pageId != null) return saved.pageId == current.pageId
    return saved.offset == current.offset && saved.chapterIndex == current.chapterIndex &&
        saved.sourceKey == current.sourceKey
}

private const val PROGRESSION_EPSILON = .000001

package io.shenread.feature.reader

import android.util.LruCache
import io.shenread.core.contracts.repository.LocalBookRepository
import io.shenread.core.data.repository.HighlightRepository
import io.shenread.core.model.book.*

/** Resolves persisted original-text anchors and maps them into the current display window. */
internal class ReaderHighlightResolver(
    private val bookId: BookId,
    private val localBooks: LocalBookRepository,
    private val highlights: HighlightRepository,
) {
    private data class ResolvedAnchor(val value: ReadingLocator?)
    private val resolved = LruCache<Pair<ReadingLocator, String>, ResolvedAnchor>(2048)

    fun clear() = resolved.evictAll()

    suspend fun overlays(content: ChapterContent): List<Highlight> {
        val list = if (content.isLocal) {
            highlights.getByBook(
                bookId,
            )
        } else {
            highlights.getByChapter(bookId, content.chapter.index)
        }
        migrate(list, content)
        val base = content.canonicalStart + content.windowOffset
        return list.mapNotNull { highlight ->
            val anchor = anchor(highlight, content)
            if (highlight.locator != null && anchor == null) return@mapNotNull null
            if (anchor != null && anchor.revision != content.revision) return@mapNotNull null
            val start = anchor?.offset?.minus(base) ?: highlight.range.start.value.toLong()
            val end = anchor?.endOffset?.minus(base) ?: highlight.range.end.value.toLong()
            if (end <= 0 || start >= content.originalText.length) return@mapNotNull null
            val originalStart = start.coerceIn(0, content.originalText.length.toLong()).toInt()
            val originalEnd = end.coerceIn(0, content.originalText.length.toLong()).toInt()
            highlight.copy(
                range = TextRange(
                    CharOffset(content.offsetMap.toDisplay(originalStart)),
                    CharOffset(content.offsetMap.toDisplay(originalEnd, true)),
                ),
            )
        }
    }

    private fun anchor(highlight: Highlight, content: ChapterContent): ReadingLocator? {
        val anchor = highlight.locator ?: return null
        return if (content.isLocal && anchor.revision != content.revision) {
            resolved.get(anchor to content.revision)?.value
        } else {
            anchor
        }
    }

    private suspend fun migrate(list: List<Highlight>, content: ChapterContent) {
        val oldAnchors = list.mapNotNull { it.locator }.filter {
            content.isLocal && it.revision != content.revision && resolved.get(it to content.revision) == null
        }.distinct()
        if (oldAnchors.isEmpty()) return
        val migrated = oldAnchors.zip(localBooks.resolveAll(bookId, oldAnchors)).toMap()
        for ((old, anchor) in migrated) resolved.put(old to content.revision, ResolvedAnchor(anchor))
    }
}

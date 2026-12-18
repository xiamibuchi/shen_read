package io.shenread.feature.reader

import io.shenread.core.model.book.BookSearchHit
import io.shenread.core.model.book.ChapterContent
import io.shenread.feature.reader.page.HighlightOverlay

/** Display ranges are ephemeral and valid only for the verified content/rules of a search hit. */
internal fun bookSearchHighlight(content: ChapterContent?, hit: BookSearchHit?, color: Int): List<HighlightOverlay> {
    if (content == null || hit == null || content.revision != hit.locator.revision ||
        content.chapter.index != hit.locator.chapterIndex || content.sourceKey != hit.locator.sourceKey
    ) {
        return emptyList()
    }
    val originalBase = content.canonicalStart + content.windowOffset
    val start =
        hit.displayStartInChapter?.minus(content.windowOffset)?.coerceIn(0, content.text.length.toLong())?.toInt()
            ?: content.offsetMap.toDisplay(
                (hit.locator.offset - originalBase).coerceIn(0, content.originalText.length.toLong()).toInt(),
            )
    val end = hit.displayEndInChapter?.minus(content.windowOffset)?.coerceIn(0, content.text.length.toLong())?.toInt()
        ?: content.offsetMap.toDisplay(
            ((hit.locator.endOffset ?: hit.locator.offset) - originalBase)
                .coerceIn(0, content.originalText.length.toLong()).toInt(),
            true,
        )
    val visibleStart = start.coerceIn(0, content.text.length)
    val visibleEnd = end.coerceIn(0, content.text.length)
    return if (visibleEnd >
        visibleStart
    ) {
        listOf(HighlightOverlay(visibleStart until visibleEnd, color))
    } else {
        emptyList()
    }
}

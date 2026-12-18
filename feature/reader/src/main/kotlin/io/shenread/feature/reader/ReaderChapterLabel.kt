package io.shenread.feature.reader

import io.shenread.core.model.book.EpubLocation
import io.shenread.core.model.book.EpubMetadata
import io.shenread.core.model.book.EpubTocEntry

/** Prefer the navigator's chapter title; TOC/resource titles fill gaps without inventing a chapter. */
internal fun EpubMetadata.readerChapterLabel(current: EpubLocation?): String? {
    if (current == null) return null
    fun String?.meaningful() = this?.trim()?.takeIf { it.isNotEmpty() && it != title && it != current.href }
    current.title.meaningful()?.let { return it }
    val href = current.href.substringBefore('#')
    fun entries(rows: List<EpubTocEntry>): Sequence<EpubTocEntry> = rows.asSequence().flatMap {
        sequenceOf(it) + entries(it.children)
    }
    val match = entries(tableOfContents).filter { it.location?.href?.substringBefore('#') == href }
        .filter { (it.location?.progression ?: 0.0) <= (current.progression ?: 0.0) }
        .maxByOrNull { it.location?.progression ?: 0.0 }
    return match?.title.meaningful()
        ?: readingOrder.firstOrNull { it.href.substringBefore('#') == href }?.title.meaningful()
}

package io.shenread.feature.reader

import io.shenread.core.model.book.EpubLocation
import io.shenread.core.model.book.Highlight

/** Only edit a mark that contains the entire selection; extending outside it creates a new mark. */
internal fun selectedTextAnnotation(marks: List<Highlight>, range: IntRange): Highlight? = marks
    .filter { !range.isEmpty() && it.range.start.value <= range.first && it.range.end.value > range.last }
    .minByOrNull { it.range.end.value - it.range.start.value }

internal fun selectedEpubAnnotation(marks: List<Highlight>, location: EpubLocation): Highlight? = marks.filter { mark ->
    val stored = mark.locator?.epub ?: return@filter false
    if (stored.href.substringBefore('#') != location.href.substringBefore('#')) return@filter false
    if (stored.cssSelector != location.cssSelector) return@filter false
    if (location.highlight.isNullOrEmpty()) return@filter false
    val start = stored.textOffset
    val selected = location.textOffset
    if (start != null && selected != null) {
        start <= selected &&
            selected.toLong() + location.highlight.orEmpty().length <=
            start.toLong() + stored.highlight.orEmpty().length
    } else {
        val sameHighlight = stored.highlight == location.highlight
        val sameContext = stored.before == location.before && stored.after == location.after
        sameHighlight && sameContext
    }
}.minByOrNull { it.locator?.epub?.highlight.orEmpty().length }

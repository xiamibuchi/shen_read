@file:Suppress("MagicNumber")

package io.shenread.core.comic

import io.shenread.core.model.book.PageViewport
import io.shenread.core.model.comic.ComicPageRule
import io.shenread.core.model.settings.ComicPageMode
import io.shenread.core.model.settings.ComicSpreadMode

typealias ComicPagePart = io.shenread.core.model.comic.ComicPagePart

data class ComicPanel(val sourceIndex: Int, val part: ComicPagePart = ComicPagePart.WHOLE) {
    fun sourceViewport(viewport: PageViewport): PageViewport = when (part) {
        ComicPagePart.WHOLE -> viewport.copy(comicPart = null)
        ComicPagePart.LEFT -> viewport.copy(x = viewport.x / 2f, comicPart = part)
        ComicPagePart.RIGHT -> viewport.copy(x = (viewport.x + 1f) / 2f, comicPart = part)
    }

    fun panelViewport(viewport: PageViewport?): PageViewport? = viewport?.let {
        when (part) {
            ComicPagePart.WHOLE -> it
            ComicPagePart.LEFT -> it.copy(x = (it.x * 2f).coerceIn(0f, 1f))
            ComicPagePart.RIGHT -> it.copy(x = (it.x * 2f - 1f).coerceIn(0f, 1f))
        }
    }
}

/** Groups stay in document order. Only the two physical positions inside a spread are mirrored. */
fun comicSpreads(
    count: Int,
    ratios: Map<Int, Float>,
    settings: ComicReaderSettings,
    rules: Map<Int, ComicPageRule> = emptyMap(),
): List<List<ComicPanel>> {
    require(count >= 0)
    val paged = settings.layout == ComicLayoutMode.HORIZONTAL_PAGED || settings.layout == ComicLayoutMode.VERTICAL_PAGED
    val double = paged && settings.pageMode == ComicPageMode.DOUBLE
    val groups = mutableListOf<List<ComicPanel>>()
    var pending: ComicPanel? = null
    fun flush() {
        pending?.let { groups += listOf(it) }
        pending = null
    }
    repeat(count) { index ->
        val wide = (ratios[index] ?: 0f) > 1f
        val split = shouldSplitComicPage(ratios[index], settings.spreadMode, rules[index])
        when {
            split && !double -> {
                val halves = if (settings.direction == ComicReadingDirection.RIGHT_TO_LEFT) {
                    listOf(ComicPagePart.RIGHT, ComicPagePart.LEFT)
                } else {
                    listOf(ComicPagePart.LEFT, ComicPagePart.RIGHT)
                }
                halves.forEach { groups += listOf(ComicPanel(index, it)) }
            }

            !double || wide || split || (index == 0 && settings.coverAlone) -> {
                flush()
                groups += listOf(ComicPanel(index))
            }

            pending == null -> pending = ComicPanel(index)

            else -> {
                groups += listOf(requireNotNull(pending), ComicPanel(index))
                pending = null
            }
        }
    }
    flush()
    return groups
}

private fun shouldSplitComicPage(ratio: Float?, default: ComicSpreadMode, rule: ComicPageRule?): Boolean =
    when (rule ?: ComicPageRule.FOLLOW_BOOK) {
        ComicPageRule.FOLLOW_BOOK -> (ratio ?: 0f) > 1f && default == ComicSpreadMode.SPLIT
        ComicPageRule.KEEP -> false
        ComicPageRule.SPLIT -> ratio != null
    }

fun comicSpreads(
    pages: List<ComicPage>,
    ratios: Map<Int, Float>,
    settings: ComicReaderSettings,
    rules: Map<String, ComicPageRule>,
): List<List<ComicPanel>> = comicSpreads(
    pages.size,
    ratios,
    settings,
    pages.mapIndexedNotNull { index, page ->
        rules[page.id]?.let { index to it }
    }.toMap(),
)

fun List<List<ComicPanel>>.spreadForSource(index: Int, viewport: PageViewport?): Int {
    val matches = indices.filter { group -> this[group].any { it.sourceIndex == index } }
    val part = viewport?.comicPart
    if (part != null && part != ComicPagePart.WHOLE) {
        matches.firstOrNull { group -> this[group].any { it.part == part } }?.let { return it }
    }
    if (viewport == null || viewport.x == .5f) return matches.firstOrNull() ?: 0
    return matches.firstOrNull { group ->
        this[group].any {
            it.part == ComicPagePart.WHOLE ||
                (it.part == ComicPagePart.RIGHT) == (viewport.x >= .5f)
        }
    } ?: matches.firstOrNull() ?: 0
}

/** Keep a half-page anchor while temporarily showing its complete source image at fit scale. */
fun ComicProgress.displayed(panel: ComicPanel, viewport: PageViewport, wideSource: Boolean = true): ComicProgress {
    val original = panel.sourceViewport(viewport)
    val previous = this.viewport
    val retained = wideSource && panel.part == ComicPagePart.WHOLE && panel.sourceIndex == itemIndex &&
        previous?.comicPart in setOf(ComicPagePart.LEFT, ComicPagePart.RIGHT) && viewport.zoom <= 1.01f
    return copy(
        itemIndex = panel.sourceIndex,
        offsetPx = 0,
        viewport = if (retained) {
            original.copy(
                x = requireNotNull(previous).x,
                comicPart = previous.comicPart,
            )
        } else {
            original
        },
    )
}

/** Navigation counts reading screens, including each split half, rather than source files. */
fun ComicProgress.step(groups: List<List<ComicPanel>>, forward: Boolean): ComicProgress? {
    val group = groups.spreadForSource(itemIndex, viewport) + if (forward) 1 else -1
    val panel = groups.getOrNull(group)?.firstOrNull() ?: return null
    return copy(itemIndex = panel.sourceIndex, offsetPx = 0, viewport = panel.sourceViewport(PageViewport()))
}

fun ComicProgress.sourceFraction(count: Int, direction: ComicReadingDirection): Double {
    require(count > 0)
    val first = if (direction == ComicReadingDirection.RIGHT_TO_LEFT) ComicPagePart.RIGHT else ComicPagePart.LEFT
    val part = viewport?.comicPart
    val completed = if (part == first) .5 else 1.0
    return ((itemIndex + completed) / count).coerceIn(0.0, 1.0)
}

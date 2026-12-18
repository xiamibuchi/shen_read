package io.shenread.core.ui.component

import io.shenread.core.comic.*
import io.shenread.core.model.book.PageViewport

/** Coordinate conversion and page labels for one current presentation of the source pages. */
internal class ComicHostLayout(
    val groups: List<List<ComicPanel>>,
    private val sourceCount: Int,
    private val ratios: Map<Int, Float>,
    private val mappings: MutableMap<ComicPanel, ComicViewportMapping>,
    private val continuous: Boolean,
) {
    fun mapping(index: Int, viewport: PageViewport?): ComicViewportMapping? = mapping(panel(index, viewport))

    private fun mapping(panel: ComicPanel): ComicViewportMapping? = if (continuous) mappings[panel] else null

    fun mapping(panel: ComicPanel, value: ComicViewportMapping) {
        if (continuous) mappings[panel] = value
    }

    fun toSurface(index: Int, viewport: PageViewport?): PageViewport? = viewport?.let {
        val panel = panel(index, viewport)
        // The default whole-page centre selects the first reading half, not the inside seam.
        // This also covers a next-page command issued before the wide image's dimensions arrive.
        val defaultHalf = panel.part != ComicPagePart.WHOLE && it.comicPart == null && it.x == .5f && it.zoom == 1f
        val original = if (defaultHalf) panel.sourceViewport(it) else it
        mapping(panel)?.toSurface(original) ?: panel.panelViewport(original)
    }

    private fun panel(index: Int, viewport: PageViewport?): ComicPanel =
        groups[groups.spreadForSource(index, viewport)].firstOrNull { it.sourceIndex == index } ?: ComicPanel(index)

    fun toPanel(panel: ComicPanel, viewport: PageViewport): PageViewport = mapping(panel)?.toSource(viewport)?.let {
        requireNotNull(panel.panelViewport(it))
    } ?: viewport

    fun wide(index: Int): Boolean = (ratios[index] ?: 0f) > 1f

    fun display(progress: ComicProgress, group: Int, panel: ComicPanel) = ComicPageDisplay(
        progress,
        groups[group].map { it.sourceIndex },
        sourceCount,
        group,
        groups.size,
        panel.part,
    )
}

internal fun commitComicPosition(
    state: ComicHostState,
    layout: ComicHostLayout,
    group: Int,
    panel: ComicPanel?,
    viewport: PageViewport,
    onPosition: (ComicProgress) -> Unit,
    onDisplay: (ComicPageDisplay) -> Unit,
) {
    if (panel == null) return
    val original = layout.toPanel(panel, viewport)
    val savedHalf = state.focused.itemIndex == panel.sourceIndex &&
        state.focused.viewport?.comicPart in setOf(ComicPagePart.LEFT, ComicPagePart.RIGHT)
    state.settled(group, layout.groups, panel, original, layout.wide(panel.sourceIndex) || savedHalf)?.let {
        onPosition(it)
        onDisplay(layout.display(it, group, panel))
    }
}

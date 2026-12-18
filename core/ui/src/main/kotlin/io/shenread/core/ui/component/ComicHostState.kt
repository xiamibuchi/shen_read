package io.shenread.core.ui.component

import androidx.compose.runtime.*
import io.shenread.core.comic.*
import io.shenread.core.model.book.PageViewport

/** Separate the pending screen target from publishing a successfully displayed reading position. */
@Stable
internal class ComicHostState(initial: ComicProgress, consumed: Long?) {
    var focused by mutableStateOf(initial)
        private set
    var navigationRequest by mutableLongStateOf(0)
        private set
    private var consumedNavigation = consumed
    private var pendingNavigation = false

    fun navigate(request: ComicPageNavigation?, groups: List<List<ComicPanel>>) {
        if (request == null || request.serial == consumedNavigation) return
        consumedNavigation = request.serial
        focused.step(groups, request.forward)?.let {
            focused = it
            pendingNavigation = true
            navigationRequest++
        }
    }

    fun selected(group: Int, groups: List<List<ComicPanel>>) {
        if (pendingNavigation || group == groups.spreadForSource(focused.itemIndex, focused.viewport)) return
        val panel = groups.getOrNull(group)?.firstOrNull() ?: return
        focused = focused.copy(itemIndex = panel.sourceIndex, viewport = panel.sourceViewport(PageViewport()))
    }

    fun settled(
        group: Int,
        groups: List<List<ComicPanel>>,
        panel: ComicPanel,
        viewport: PageViewport,
        wide: Boolean,
    ): ComicProgress? {
        if (pendingNavigation && group != groups.spreadForSource(focused.itemIndex, focused.viewport)) return null
        val progress = focused.displayed(panel, viewport, wide)
        focused = progress
        pendingNavigation = false
        return progress
    }
}

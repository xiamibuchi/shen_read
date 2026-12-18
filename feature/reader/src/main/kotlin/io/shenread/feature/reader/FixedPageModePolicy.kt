package io.shenread.feature.reader

import io.shenread.core.model.book.PageViewport
import io.shenread.core.model.settings.ReaderPageTurnEffect

/** A new continuous session and explicit jumps restore zoom; only a displayed paged→scroll change fits. */
internal class FixedPageModePolicy {
    private var displayed: ReaderPageTurnEffect? = null

    fun fitOnEntry(effect: ReaderPageTurnEffect): Boolean =
        effect == ReaderPageTurnEffect.SCROLL && displayed != null && displayed != ReaderPageTurnEffect.SCROLL

    fun markDisplayed(effect: ReaderPageTurnEffect) {
        displayed = effect
    }

    fun entryViewport(viewport: PageViewport?, fit: Boolean): PageViewport? =
        if (fit) viewport?.copy(zoom = 1f) else viewport
}

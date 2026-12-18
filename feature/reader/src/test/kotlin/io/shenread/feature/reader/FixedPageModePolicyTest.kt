package io.shenread.feature.reader

import io.shenread.core.model.book.PageViewport
import io.shenread.core.model.settings.ReaderPageTurnEffect
import org.junit.Assert.*
import org.junit.Test

class FixedPageModePolicyTest {
    @Test fun newSessionAndContinuousJumpsKeepZoomButPagedToScrollFits() {
        val policy = FixedPageModePolicy()
        val viewport = PageViewport(0.4f, 0.7f, 2f)
        assertFalse(policy.fitOnEntry(ReaderPageTurnEffect.SCROLL))
        policy.markDisplayed(ReaderPageTurnEffect.SCROLL)
        assertFalse(policy.fitOnEntry(ReaderPageTurnEffect.SCROLL))
        assertEquals(viewport, policy.entryViewport(viewport, false))
        policy.markDisplayed(ReaderPageTurnEffect.SLIDE)
        assertTrue(policy.fitOnEntry(ReaderPageTurnEffect.SCROLL))
        assertEquals(viewport.copy(zoom = 1f), policy.entryViewport(viewport, true))
    }
}

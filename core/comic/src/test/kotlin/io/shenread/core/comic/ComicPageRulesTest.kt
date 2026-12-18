package io.shenread.core.comic

import io.shenread.core.model.comic.ComicPageRule
import io.shenread.core.model.settings.ComicPageMode
import io.shenread.core.model.settings.ComicSpreadMode
import org.junit.Assert.*
import org.junit.Test

class ComicPageRulesTest {
    @Test fun aWholePanoramaIsAnExceptionInAnOtherwiseSplitScannedBook() {
        val result = comicSpreads(
            4,
            mapOf(0 to .7f, 1 to 1.6f, 2 to 1.7f, 3 to 1.5f),
            ComicReaderSettings(direction = ComicReadingDirection.RIGHT_TO_LEFT, spreadMode = ComicSpreadMode.SPLIT),
            mapOf(2 to ComicPageRule.KEEP),
        )
        assertEquals(listOf(0, 1, 1, 2, 3, 3), result.flatten().map { it.sourceIndex })
        assertEquals(listOf(ComicPanel(2)), result[3])
        assertEquals(ComicPagePart.RIGHT, result[1].single().part)
    }

    @Test fun forceSplitDoesNotRequireALandscapeAspectRatio() {
        val result = comicSpreads(2, mapOf(0 to .9f), ComicReaderSettings(), mapOf(0 to ComicPageRule.SPLIT))
        assertEquals(listOf(ComicPagePart.LEFT, ComicPagePart.RIGHT), result.take(2).flatten().map { it.part })
        assertEquals(1, result.last().single().sourceIndex)
    }

    @Test fun unknownDimensionsWaitBeforeApplyingAForcedSplit() {
        val rules = mapOf(0 to ComicPageRule.SPLIT)
        assertEquals(listOf(listOf(ComicPanel(0))), comicSpreads(1, emptyMap(), ComicReaderSettings(), rules))
        assertEquals(2, comicSpreads(1, mapOf(0 to 1f), ComicReaderSettings(), rules).size)
    }

    @Test fun doublePagePresentationDoesNotPairAHalfWithTheNextSource() {
        val result = comicSpreads(
            5,
            mapOf(2 to .9f),
            ComicReaderSettings(pageMode = ComicPageMode.DOUBLE, coverAlone = false),
            mapOf(2 to ComicPageRule.SPLIT),
        )
        assertEquals(listOf(listOf(0, 1), listOf(2), listOf(3, 4)), result.map { it.map(ComicPanel::sourceIndex) })
        assertTrue(result.flatten().all { it.part == ComicPagePart.WHOLE })
    }

    @Test fun followingTheBookRemovesTheExceptionWithoutChangingSourceOrder() {
        val settings = ComicReaderSettings(spreadMode = ComicSpreadMode.SPLIT)
        val follow = comicSpreads(2, mapOf(1 to 2f), settings, mapOf(1 to ComicPageRule.FOLLOW_BOOK))
        assertEquals(comicSpreads(2, mapOf(1 to 2f), settings), follow)
    }

    @Test fun identitiesAreBoundToOriginalSourcesInsteadOfVisualIndicesOrTemporaryPaths() {
        assertEquals(comicOnlinePageIdentity("chapter", "page-b"), comicOnlinePageIdentity("chapter", "page-b"))
        assertNotEquals(comicOnlinePageIdentity("one", "page"), comicOnlinePageIdentity("two", "page"))
        assertNotEquals(comicLocalPageIdentity("revision-one", 1), comicLocalPageIdentity("revision-two", 1))
        assertTrue(comicLocalPageIdentity("revision", 1).matches(Regex("[a-f0-9]{64}")))
    }
}

package io.shenread.core.comic

import com.google.common.truth.Truth.assertThat
import io.shenread.core.model.book.PageViewport
import io.shenread.core.model.settings.*
import org.junit.Test

class ComicPresentationTest {
    @Test fun coverAndOddTailStaySingleWithoutSkippingPages() {
        val groups = comicSpreads(6, emptyMap(), ComicReaderSettings(pageMode = ComicPageMode.DOUBLE))
        assertThat(groups.map { it.map(ComicPanel::sourceIndex) })
            .containsExactly(listOf(0), listOf(1, 2), listOf(3, 4), listOf(5)).inOrder()
    }

    @Test fun pairingCanStartWithTheFirstPage() {
        val groups =
            comicSpreads(5, emptyMap(), ComicReaderSettings(pageMode = ComicPageMode.DOUBLE, coverAlone = false))
        assertThat(groups.map { it.map(ComicPanel::sourceIndex) })
            .containsExactly(listOf(0, 1), listOf(2, 3), listOf(4)).inOrder()
    }

    @Test fun wideSpreadStaysWholeAndBreaksPortraitPairing() {
        val settings = ComicReaderSettings(pageMode = ComicPageMode.DOUBLE, spreadMode = ComicSpreadMode.SPLIT)
        val groups = comicSpreads(6, mapOf(2 to 1.5f), settings)
        assertThat(groups.map { it.map(ComicPanel::sourceIndex) })
            .containsExactly(listOf(0), listOf(1), listOf(2), listOf(3, 4), listOf(5)).inOrder()
        assertThat(groups.flatten().map { it.part }.toSet()).containsExactly(ComicPagePart.WHOLE)
    }

    @Test fun mangaSplitReadsRightHalfFirstWithoutReversingSourcePages() {
        val groups = comicSpreads(
            3,
            mapOf(1 to 1.5f),
            ComicReaderSettings(direction = ComicReadingDirection.RIGHT_TO_LEFT, spreadMode = ComicSpreadMode.SPLIT),
        )
        assertThat(groups.flatten()).containsExactly(
            ComicPanel(0),
            ComicPanel(1, ComicPagePart.RIGHT),
            ComicPanel(1, ComicPagePart.LEFT),
            ComicPanel(2),
        ).inOrder()
        assertThat(groups.spreadForSource(1, null)).isEqualTo(1)
        assertThat(groups.spreadForSource(1, PageViewport(x = .25f))).isEqualTo(2)
    }

    @Test fun westernSplitReadsLeftHalfFirstAndRestoresTheOtherHalf() {
        val groups = comicSpreads(1, mapOf(0 to 1.5f), ComicReaderSettings(spreadMode = ComicSpreadMode.SPLIT))
        assertThat(groups.flatten().map { it.part }).containsExactly(ComicPagePart.LEFT, ComicPagePart.RIGHT).inOrder()
        assertThat(groups.spreadForSource(0, PageViewport())).isEqualTo(0)
        assertThat(groups.spreadForSource(0, PageViewport(x = .75f))).isEqualTo(1)
    }

    @Test fun continuousModesIgnorePairingButHonorExplicitSplittingInDocumentOrder() {
        listOf(
            ComicLayoutMode.CONTINUOUS_PAGES,
            ComicLayoutMode.HORIZONTAL_CONTINUOUS,
            ComicLayoutMode.WEBTOON,
        ).forEach { layout ->
            val groups = comicSpreads(
                3,
                mapOf(1 to 2f),
                ComicReaderSettings(
                    layout = layout,
                    direction = ComicReadingDirection.RIGHT_TO_LEFT,
                    pageMode = ComicPageMode.DOUBLE,
                    spreadMode = ComicSpreadMode.SPLIT,
                ),
            )
            assertThat(groups.flatten()).containsExactly(
                ComicPanel(0),
                ComicPanel(1, ComicPagePart.RIGHT),
                ComicPanel(1, ComicPagePart.LEFT),
                ComicPanel(2),
            ).inOrder()
            assertThat(groups.all { it.size == 1 }).isTrue()
        }
    }

    @Test fun switchingGroupingKeepsTheSourcePageFocus() {
        val groups = comicSpreads(8, mapOf(3 to 2f), ComicReaderSettings(pageMode = ComicPageMode.DOUBLE))
        assertThat(groups[groups.spreadForSource(5, null)].map { it.sourceIndex }).contains(5)
    }

    @Test fun splitViewportsRoundTripThroughOriginalCoordinates() {
        ComicPagePart.entries.forEach { part ->
            val panel = ComicPanel(0, part)
            val viewport = PageViewport(.2f, .7f, 2f)
            val restored = requireNotNull(panel.panelViewport(panel.sourceViewport(viewport)))
            assertThat(restored.x).isWithin(.00001f).of(viewport.x)
            assertThat(restored.y).isEqualTo(viewport.y)
            assertThat(restored.zoom).isEqualTo(viewport.zoom)
        }
    }

    @Test fun newSettingsReachTheSharedRenderer() {
        val value = ReaderSettings(
            comicPageMode = ComicPageMode.DOUBLE,
            comicCoverAlone = false,
            comicSpreadMode = ComicSpreadMode.SPLIT,
            comicCropBorders = true,
            comicEnhance = true,
            comicBackgroundMode = ComicBackgroundMode.FOLLOW_PAGE,
        ).toComicReaderSettings()
        assertThat(value.pageMode).isEqualTo(ComicPageMode.DOUBLE)
        assertThat(value.coverAlone).isFalse()
        assertThat(value.spreadMode).isEqualTo(ComicSpreadMode.SPLIT)
        assertThat(value.smartCrop).isTrue()
        assertThat(value.enhance).isTrue()
        assertThat(value.backgroundMode).isEqualTo(ComicBackgroundMode.FOLLOW_PAGE)
    }
}

package io.shenread.core.comic

import com.google.common.truth.Truth.assertThat
import io.shenread.core.model.settings.ComicReadingDirection
import io.shenread.core.model.settings.ReaderSettings
import org.junit.Test

class ComicCoreTest {
    @Test
    fun rightToLeftMapsVisualOrderAndNavigation() {
        val direction = ComicReadingDirection.RIGHT_TO_LEFT

        assertThat(direction.sourceIndexForVisual(0, 4)).isEqualTo(3)
        assertThat(direction.visualIndexForSource(1, 4)).isEqualTo(2)
        assertThat(direction.step(0, 4, forward = true)).isEqualTo(1)
        assertThat(direction.step(3, 4, forward = true)).isNull()
        assertThat(direction.step(1, 4, forward = false)).isEqualTo(0)
    }

    @Test
    fun prefetchWindowStaysWithinChapterBounds() {
        val policy = ComicPrefetchPolicy(ahead = 2, behind = 1)

        assertThat(policy.window(centerIndex = 0, itemCount = 5)).containsExactly(0, 1, 2).inOrder()
        assertThat(policy.window(centerIndex = 3, itemCount = 5)).containsExactly(2, 3, 4).inOrder()
    }

    @Test
    fun webtoonIndexSplitsPagesWithoutChangingDocumentOrder() {
        val index = ComicWebtoonIndex.fromPageHeights(listOf(5000, 1000), bandHeightPx = 2048)

        assertThat(index.bands.map { it.pageIndex }).containsExactly(0, 0, 0, 1).inOrder()
        assertThat(index.bands.map { it.heightPx }).containsExactly(2048, 2048, 904, 1000).inOrder()
        assertThat(index.bandAt(4096).pageIndex).isEqualTo(0)
        assertThat(index.bandAt(5000).pageIndex).isEqualTo(1)
    }

    @Test
    fun readerSettingsExposeBoundedLoadingDefaults() {
        val settings = ComicReaderSettings()

        assertThat(settings.layout).isEqualTo(ComicLayoutMode.HORIZONTAL_PAGED)
        assertThat(settings.preloadAhead).isEqualTo(2)
        assertThat(settings.preloadBehind).isEqualTo(1)
        assertThat(settings.maxConcurrentLoads).isEqualTo(2)
    }

    @Test
    fun comicLayoutIsAnExplicitReaderSetting() {
        assertThat(ReaderSettings().effectiveComicLayout()).isEqualTo(ComicLayoutMode.HORIZONTAL_PAGED)
        assertThat(
            ReaderSettings(comicLayout = ComicLayoutMode.VERTICAL_PAGED).effectiveComicLayout(),
        ).isEqualTo(ComicLayoutMode.VERTICAL_PAGED)
    }
}

package io.shenread.feature.reader

import io.shenread.core.model.settings.ComicBackgroundMode
import io.shenread.core.model.settings.ComicLayoutMode
import io.shenread.core.model.settings.ComicPageMode
import io.shenread.core.model.settings.ComicReadingAxis
import io.shenread.core.model.settings.ComicReadingDirection
import io.shenread.core.model.settings.ComicSpreadMode
import io.shenread.core.model.settings.ComicTurnMode
import io.shenread.core.model.settings.ReaderSettings
import io.shenread.core.model.settings.withComicAxis
import io.shenread.core.model.settings.withComicTurnMode
import org.junit.Assert.assertEquals
import org.junit.Test

class ReaderComicSettingsChangesTest {
    @Test fun queuedAxisAndTurnChangesDoNotUndoEachOther() {
        val base = ReaderSettings()
        val axis = base.withComicAxis(ComicReadingAxis.VERTICAL)
        val turn = base.withComicTurnMode(ComicTurnMode.CONTINUOUS)
        assertEquals(ComicLayoutMode.CONTINUOUS_PAGES, axis.applyAppearanceChanges(base, turn).comicLayout)
        assertEquals(ComicLayoutMode.CONTINUOUS_PAGES, turn.applyAppearanceChanges(base, axis).comicLayout)
    }

    @Test
    fun comicSettingsChangesSurviveQueuedAppearanceUpdates() {
        val base = ReaderSettings()
        val updated = base.copy(
            comicDirection = ComicReadingDirection.RIGHT_TO_LEFT,
            comicLayout = ComicLayoutMode.WEBTOON,
            comicPageSpacingDp = 12,
            comicPreloadPages = 5,
            comicPageMode = ComicPageMode.DOUBLE,
            comicCoverAlone = false,
            comicSpreadMode = ComicSpreadMode.SPLIT,
            comicCropBorders = true,
            comicEnhance = true,
            comicBackgroundMode = ComicBackgroundMode.FOLLOW_PAGE,
        )

        val result = ReaderSettings().applyAppearanceChanges(base, updated)

        assertEquals(ComicReadingDirection.RIGHT_TO_LEFT, result.comicDirection)
        assertEquals(ComicLayoutMode.WEBTOON, result.comicLayout)
        assertEquals(12, result.comicPageSpacingDp)
        assertEquals(5, result.comicPreloadPages)
        assertEquals(ComicPageMode.DOUBLE, result.comicPageMode)
        assertEquals(false, result.comicCoverAlone)
        assertEquals(ComicSpreadMode.SPLIT, result.comicSpreadMode)
        assertEquals(true, result.comicCropBorders)
        assertEquals(true, result.comicEnhance)
        assertEquals(ComicBackgroundMode.FOLLOW_PAGE, result.comicBackgroundMode)
    }
}

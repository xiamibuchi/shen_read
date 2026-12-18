package io.shenread.core.model.settings

import org.junit.Assert.assertEquals
import org.junit.Test

class ReaderWindowLayoutTest {
    @Test fun percentMarginsKeepThePortraitWidthAcrossRotation() {
        assertEquals(1080f, readerPortraitWidth(1080f, 2400f))
        assertEquals(1080f, readerPortraitWidth(2400f, 1080f))
        assertEquals(800f, readerPortraitWidth(800f, 800f))
        val settings = ReaderSettings(horizontalMarginPercent = 6f)
        val portrait = settings.horizontalMarginDp(1080, 2400, 2.625f)
        val landscape = settings.horizontalMarginDp(2400, 1080, 2.625f)
        assertEquals(portrait, landscape, 0f)
        assertEquals(1080f * .06f / 2.625f, portrait, .0001f)
    }

    @Test fun textAndFixedPagesUseWindowRulesButOnlyTextNeedsFontClearance() {
        val settings = ReaderSettings(textSizeSp = 32f)
        assertEquals(2, settings.readingColumns(1200f, 800f))
        assertEquals(1, settings.readingColumns(1200f, 800f, fontScale = 1.5f))
        assertEquals(2, settings.readingColumns(1200f, 800f, fixed = true, fontScale = 1.5f))
        assertEquals(1, settings.readingColumns(800f, 1200f))
        assertEquals(1, settings.readingColumns(500f, 800f, fixed = true))
        assertEquals(1, settings.readingColumns(1200f, 800f, vertical = true))
        assertEquals(
            1,
            settings.copy(pageTurnEffect = ReaderPageTurnEffect.SCROLL)
                .readingColumns(1200f, 800f, fixed = true),
        )
        assertEquals(
            2,
            settings.copy(columnMode = ReaderColumnMode.DOUBLE, textSizeSp = 18f)
                .readingColumns(900f, 1200f),
        )
    }
}

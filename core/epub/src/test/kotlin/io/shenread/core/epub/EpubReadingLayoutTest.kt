package io.shenread.core.epub

import io.shenread.core.model.settings.*
import org.junit.Assert.*
import org.junit.Test

class EpubReadingLayoutTest {
    @Test fun autoUsesAvailableWindowAndKeepsPhoneLandscapeAndSplitScreenReadable() {
        val settings = ReaderSettings()
        assertEquals(2, settings.epubColumns(1200f, 800f))
        assertEquals(1, settings.epubColumns(800f, 1200f))
        assertEquals(1, settings.epubColumns(850f, 393f))
        assertEquals(1, settings.epubColumns(600f, 800f))
        assertEquals(1, settings.copy(textSizeSp = 32f).epubColumns(900f, 600f))
    }

    @Test fun manualChoiceStillProtectsScrollVerticalWritingAndNarrowColumns() {
        val settings = ReaderSettings(columnMode = ReaderColumnMode.DOUBLE)
        assertEquals(2, settings.epubColumns(1000f, 1200f))
        assertEquals(1, settings.epubColumns(400f, 800f))
        assertEquals(1, settings.epubColumns(1200f, 800f, vertical = true))
        assertEquals(1, settings.copy(pageTurnEffect = ReaderPageTurnEffect.SCROLL).epubColumns(1200f, 800f))
        assertEquals(1, settings.copy(columnMode = ReaderColumnMode.SINGLE).epubColumns(1200f, 800f))
    }
}

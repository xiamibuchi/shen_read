package io.shenread.core.model.settings

import org.junit.Assert.*
import org.junit.Test

class ReaderDayNightTest {
    @Test fun returningToDayRestoresTheExactBackgroundAndTypography() {
        val backgrounds = ReaderBackgroundPresets.all.filterNot { it.id == "night" } +
            ReaderBackgroundPresets.green.copy(id = "custom", imageId = "a".repeat(64), zoom = 2f)
        for (background in backgrounds) {
            val day = ReaderSettings(background = background, textSizeSp = 24f, fontWeight = 700)
            val night = day.toggleDayNight()
            assertTrue(night.isNightReading())
            assertEquals(background, night.background)
            assertEquals(ReaderBackgroundPresets.night, night.resolvedBackground())
            assertEquals(day, night.toggleDayNight())
        }
    }

    @Test fun legacyDayThemesRestoreAndExistingNightThemesCanReturnToDay() {
        for (theme in listOf(ReaderTheme.PAPER, ReaderTheme.SEPIA)) {
            val day = ReaderSettings(theme = theme)
            assertEquals(day, day.toggleDayNight().toggleDayNight())
        }
        for (night in listOf(
            ReaderSettings(theme = ReaderTheme.DARK),
            ReaderSettings(background = ReaderBackgroundPresets.night),
        )) {
            assertFalse(night.toggleDayNight().isNightReading())
            assertEquals(ReaderBackgroundPresets.white, night.toggleDayNight().resolvedBackground())
        }
    }
}

package io.shenread.core.data.repository

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import io.shenread.core.model.settings.AppAppearance
import io.shenread.core.model.settings.AppTheme
import io.shenread.core.model.settings.ReaderBackgroundPresets
import io.shenread.core.model.settings.ReaderSettings
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Test

class AppReadingBackgroundTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()

    @Test fun allThemesSupplyLightAndDarkReadingBackgrounds() {
        val reader = ReaderSettings(background = ReaderBackgroundPresets.appTheme)
        for (theme in AppTheme.entries) {
            val light = reader.withAppBackground(AppAppearance(theme = theme), false, context)
            val dark = reader.withAppBackground(AppAppearance(theme = theme), true, context)
            assertNotEquals(theme.name, light.background?.backgroundArgb, dark.background?.backgroundArgb)
            assertEquals("app-theme-dark", dark.background?.id)
        }
    }

    @Test fun manuallyChosenBackgroundSurvivesAllThemeChanges() {
        val reader = ReaderSettings(background = ReaderBackgroundPresets.yellow)
        for (theme in AppTheme.entries) {
            assertEquals(reader, reader.withAppBackground(AppAppearance(theme = theme), true, context))
        }
    }

    @Test fun oldCustomBackgroundWithTheSameIdIsNotTreatedAsAutomatic() {
        val manual = ReaderSettings(background = ReaderBackgroundPresets.yellow.copy(id = "app-theme"))
        assertEquals(manual, manual.withAppBackground(AppAppearance(theme = AppTheme.BLUE), true, context))
    }
}

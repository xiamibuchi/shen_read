package io.shenread.core.designsystem.theme

import android.content.Context
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.test.core.app.ApplicationProvider
import io.shenread.core.model.settings.AppTheme
import org.junit.Assert.assertTrue
import org.junit.Test

class AppThemePaletteTest {
    @Test fun textAndControlsRemainReadableInEveryPalette() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        for (theme in AppTheme.entries) {
            for (dark in listOf(false, true)) {
                val colors = resolveShenColors(context, dark, theme)
                assertContrast(theme, dark, colors.text, colors.bg)
                assertContrast(theme, dark, colors.textSecondary, colors.surface)
                assertContrast(theme, dark, colors.onPrimary, colors.primary)
                assertContrast(theme, dark, colors.onPrimarySoft, colors.primarySoft)
                assertContrast(theme, dark, colors.onSecondaryContainer, colors.secondaryContainer)
            }
        }
    }

    private fun assertContrast(theme: AppTheme, dark: Boolean, foreground: Color, background: Color) {
        val first = foreground.luminance()
        val second = background.luminance()
        val ratio = (maxOf(first, second) + .05f) / (minOf(first, second) + .05f)
        assertTrue("$theme dark=$dark contrast=$ratio", ratio >= 4.5f)
    }
}

package io.shenread.feature.settings

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import io.shenread.core.designsystem.theme.ShenReadTheme
import io.shenread.core.model.settings.AppAppearance
import io.shenread.core.model.settings.AppDarkMode
import io.shenread.core.model.settings.AppTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

class AppearancePreviewTest {
    @get:Rule val compose = createComposeRule()

    @Test fun selectedAppearanceChangesThePreview() {
        var appearance by mutableStateOf(AppAppearance(theme = AppTheme.GREEN, darkMode = AppDarkMode.LIGHT))
        compose.setContent {
            ShenReadTheme(darkTheme = appearance.isDark(false), appTheme = appearance.theme) {
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    AppearanceSettingsSection(
                        appearance,
                        { appearance = appearance.copy(darkMode = it) },
                        { appearance = appearance.copy(theme = it) },
                    )
                }
            }
        }
        val lightOption = compose.onNodeWithText("浅色").assertIsSelected().getUnclippedBoundsInRoot()
        assertEquals(48f, (lightOption.bottom - lightOption.top).value, 1f)
        val themeCard = compose.onNodeWithText("墨绿").assertIsSelected().getUnclippedBoundsInRoot()
        assertEquals(64f, (themeCard.bottom - themeCard.top).value, 2f)
        val preview = compose.onNodeWithTag("appearance-preview")
        val lightPixels = preview.performScrollTo().captureToImage().toPixelMap()
        val light = lightPixels[lightPixels.width / 2, 5]
        compose.onNodeWithText("深色").performScrollTo().performClick().assertIsSelected()
        val darkPixels = preview.performScrollTo().captureToImage().toPixelMap()
        val dark = darkPixels[darkPixels.width / 2, 5]
        assertNotEquals(light, dark)
        assertEquals(AppDarkMode.DARK, appearance.darkMode)
        compose.onNodeWithText("海蓝").performScrollTo().performClick().assertIsSelected()
        compose.onNodeWithText("墨绿").assertIsNotSelected()
        assertEquals(AppTheme.BLUE, appearance.theme)
    }

    @Test fun narrowLargeTextWrapsChoicesAndKeepsTheSystemCardFullWidth() {
        compose.setContent {
            ShenReadTheme(darkTheme = true, appTheme = AppTheme.GREEN) {
                val density = LocalDensity.current.density
                CompositionLocalProvider(LocalDensity provides Density(density, fontScale = 1.6f)) {
                    Column(Modifier.width(300.dp).verticalScroll(rememberScrollState())) {
                        AppearanceSettingsSection(AppAppearance(theme = AppTheme.GREEN), {}, {})
                    }
                }
            }
        }
        val system = compose.onNodeWithText("系统取色").performScrollTo().fetchSemanticsNode().boundsInRoot
        val green = compose.onNodeWithText("墨绿").performScrollTo().fetchSemanticsNode().boundsInRoot
        val blue = compose.onNodeWithText("海蓝").fetchSemanticsNode().boundsInRoot
        val purple = compose.onNodeWithText("鸢紫").fetchSemanticsNode().boundsInRoot
        assertEquals(green.top, blue.top, 1f)
        assertEquals(system.left, green.left, 1f)
        assertEquals(system.right, blue.right, 1f)
        assertTrue(purple.top >= green.bottom)
    }
}

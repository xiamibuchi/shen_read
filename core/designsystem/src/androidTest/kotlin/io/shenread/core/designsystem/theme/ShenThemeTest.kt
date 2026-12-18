package io.shenread.core.designsystem.theme

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.test.junit4.createComposeRule
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

class ShenThemeTest {
    @get:Rule
    val compose = createComposeRule()

    @Test
    fun semanticAndMaterialColorsMatchInEveryMode() {
        val mode = mutableStateOf(false to false)
        compose.setContent {
            val (dark, dynamic) = mode.value
            ShenReadTheme(darkTheme = dark, dynamicColor = dynamic) {
                val c = ShenTheme.colors
                val m = MaterialTheme.colorScheme
                assertEquals(c.primary, m.primary)
                assertEquals(c.onPrimary, m.onPrimary)
                assertEquals(c.secondaryContainer, m.secondaryContainer)
                assertEquals(c.onSecondaryContainer, m.onSecondaryContainer)
                assertEquals(c.danger, m.error)
                assertEquals(c.onDangerSoft, m.onErrorContainer)
                assertTrue("primary contrast", contrast(c.primary, c.onPrimary) >= 4.5)
                assertTrue("secondary contrast", contrast(c.secondaryContainer, c.onSecondaryContainer) >= 4.5)
                assertTrue("secondary hover contrast", contrast(c.secondaryHover, c.onSecondaryContainer) >= 4.5)
                assertTrue("secondary pressed contrast", contrast(c.secondaryPressed, c.onSecondaryContainer) >= 4.5)
                assertTrue("text contrast", contrast(c.surface, c.text) >= 4.5)
                assertTrue("secondary text contrast", contrast(c.surface, c.textSecondary) >= 4.5)
                assertTrue("disabled contrast", contrast(c.disabledBg, c.disabledText) >= 3.0)
                assertTrue("error contrast", contrast(c.dangerSoft, c.onDangerSoft) >= 4.5)
                assertTrue("error input contrast", contrast(c.dangerSoft, c.text) >= 4.5)
            }
        }
        for (dark in listOf(false, true)) {
            for (dynamic in listOf(false, true)) {
                compose.runOnIdle { mode.value = dark to dynamic }
                compose.waitForIdle()
            }
        }
    }

    @Test
    fun nestedReaderThemeKeepsTheDynamicColorChoice() {
        compose.setContent {
            val expected = dynamicDarkColorScheme(LocalContext.current).primary
            ShenReadTheme(darkTheme = false, dynamicColor = true) {
                ShenReadTheme(darkTheme = true) {
                    assertEquals(expected, ShenTheme.colors.primary)
                }
            }
        }
        compose.waitForIdle()
    }

    private fun contrast(a: Color, b: Color): Double {
        val light = maxOf(a.luminance(), b.luminance())
        val dark = minOf(a.luminance(), b.luminance())
        return (light + 0.05) / (dark + 0.05)
    }
}

package io.shenread.core.ui.component

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.test.platform.app.InstrumentationRegistry
import io.shenread.core.designsystem.theme.ShenReadTheme
import io.shenread.core.model.settings.ReadAloudSettings
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import java.io.File

class SpeechSettingsSectionTest {
    @get:Rule val compose = createComposeRule()

    @Test fun lightThemeSupportsChoicesRefreshAndSystemSettingsEntry() = verifySettings(dark = false)

    @Test fun darkThemeSupportsLargeTextAndLongVoiceLists() = verifySettings(dark = true)

    private fun verifySettings(dark: Boolean) {
        var refreshes = 0
        compose.setContent {
            ShenReadTheme(darkTheme = dark) {
                val density = LocalDensity.current.density
                CompositionLocalProvider(LocalDensity provides Density(density, if (dark) 1.4f else 1f)) {
                    var settings by remember { mutableStateOf(ReadAloudSettings()) }
                    var choosing by remember { mutableStateOf<String?>(null) }
                    var loading by remember { mutableStateOf(false) }
                    val engines = listOf("fixture" to "测试语音引擎")
                    val voices = (1..40).map { "voice-$it" to "中文音色 $it" }
                    Column(Modifier.width(320.dp)) {
                        SpeechSettingsSection(
                            settings,
                            engines,
                            voices,
                            loading,
                            null,
                            { choosing = "engine" },
                            { choosing = "voice" },
                            {
                                refreshes++
                                loading = true
                            },
                        )
                    }
                    choosing?.let { type ->
                        val engine = type == "engine"
                        SpeechChoiceDialog(
                            if (engine) "语音引擎" else "选择音色",
                            if (engine) engines else voices,
                            if (engine) settings.engine else settings.voice,
                            loading,
                            {
                                settings =
                                    if (engine) settings.copy(engine = it, voice = "") else settings.copy(voice = it)
                            },
                            { choosing = null },
                        )
                    }
                }
            }
        }
        compose.onNodeWithTag("read-aloud-engine").performTouchInput { click() }
        compose.onNodeWithText("测试语音引擎").performTouchInput { click() }
        compose.onNodeWithText("测试语音引擎").assertIsDisplayed()
        compose.onNodeWithTag("read-aloud-voice").performTouchInput { click() }
        compose.onNodeWithText("中文音色 40").performScrollTo().performTouchInput { click() }
        compose.onNodeWithText("中文音色 40").assertIsDisplayed()
        compose.onNodeWithTag("read-aloud-system-settings").assertIsDisplayed().assertHasClickAction()
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val screenshot = instrumentation.uiAutomation.takeScreenshot()
        File(instrumentation.targetContext.getExternalFilesDir("screenshots"), "speech-settings-$dark.png")
            .outputStream().use { screenshot.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it) }
        screenshot.recycle()
        compose.onNodeWithTag("read-aloud-refresh").performTouchInput { click() }
        compose.runOnIdle { assertEquals(1, refreshes) }
        compose.onNodeWithTag("read-aloud-refresh").assertIsNotEnabled()
        compose.onNodeWithTag("read-aloud-voice").assertIsNotEnabled()
        compose.onNodeWithTag("read-aloud-system-settings").assertIsEnabled()
    }
}

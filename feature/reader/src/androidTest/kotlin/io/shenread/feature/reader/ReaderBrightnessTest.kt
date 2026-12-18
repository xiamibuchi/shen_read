package io.shenread.feature.reader

import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.width
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.unit.dp
import io.shenread.core.designsystem.component.LocalReadingBrightnessPreview
import io.shenread.core.designsystem.component.ReadingBrightnessOwners
import io.shenread.core.model.settings.ReaderSettings
import io.shenread.core.ui.component.ReaderBrightnessControl
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test

class ReaderBrightnessTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    @Test fun narrowControlDragsIntoManualModeAndCanReturnToSystem() {
        var settings by mutableStateOf(ReaderSettings())
        var preview: Float? = null
        compose.setContent {
            MaterialTheme {
                CompositionLocalProvider(LocalReadingBrightnessPreview provides { preview = it }) {
                    Box(Modifier.width(280.dp)) { ReaderBrightnessControl(settings) { settings = it } }
                }
            }
        }
        compose.onNodeWithTag("reader-brightness-system").assertIsOn().assertIsDisplayed()
        compose.onNodeWithTag("reader-brightness").performSemanticsAction(SemanticsActions.SetProgress) { it(.3f) }
        compose.runOnIdle {
            assertFalse(settings.followSystemBrightness)
            assertEquals(.3f, settings.brightness, .001f)
            assertEquals(.3f, requireNotNull(preview), .001f)
        }
        compose.onNodeWithTag("reader-brightness-system").assertIsOff().performClick()
        compose.runOnIdle {
            assertTrue(settings.followSystemBrightness)
            assertEquals(-1f, requireNotNull(preview), 0f)
            assertEquals(.3f, settings.brightness, .001f)
        }
    }

    @Test fun overlappingReadersRestoreOnlyTheirOwnWindowOverride() {
        compose.runOnIdle {
            val window = compose.activity.window
            val original = window.attributes.screenBrightness
            val a = Any()
            val b = Any()
            try {
                ReadingBrightnessOwners.add(window, a)
                ReadingBrightnessOwners.update(window, a, .2f)
                ReadingBrightnessOwners.add(window, b)
                ReadingBrightnessOwners.update(window, b, .7f)
                ReadingBrightnessOwners.remove(window, a)
                assertEquals(.7f, window.attributes.screenBrightness, 0f)
                ReadingBrightnessOwners.update(window, b, -1f)
                assertEquals(-1f, window.attributes.screenBrightness, 0f)
                ReadingBrightnessOwners.update(window, b, null)
                assertEquals(original, window.attributes.screenBrightness, 0f)
            } finally {
                ReadingBrightnessOwners.remove(window, a)
                ReadingBrightnessOwners.remove(window, b)
            }
            assertEquals(original, window.attributes.screenBrightness, 0f)
        }
    }
}

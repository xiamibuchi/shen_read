@file:Suppress("MagicNumber")

package io.shenread.core.designsystem.component

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertTouchHeightIsEqualTo
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeRight
import androidx.compose.ui.unit.dp
import io.shenread.core.designsystem.theme.ShenReadTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

class ShenSliderTest {
    @get:Rule
    val compose = createComposeRule()

    @Test
    fun externalValueRangeAndStepChangesUpdateTheSlider() {
        var value by mutableFloatStateOf(0.25f)
        var range by mutableStateOf(0f..1f)
        var steps by mutableIntStateOf(0)
        compose.setContent {
            ShenReadTheme {
                Slider(value, { value = it }, Modifier.testTag("slider"), valueRange = range, steps = steps)
            }
        }
        assertProgress(0.25f, 0f..1f, 0)
        compose.runOnIdle { value = 0.75f }
        assertProgress(0.75f, 0f..1f, 0)
        compose.runOnIdle {
            range = 0f..100f
            steps = 3
            value = 50f
        }
        assertProgress(50f, 0f..100f, 3)
        compose.onNodeWithTag("slider").performSemanticsAction(SemanticsActions.SetProgress) { it(90f) }
        compose.runOnIdle { assertEquals(100f, value, 0f) }
    }

    @Test
    fun draggingUpdatesTheControlledValueAndFinishesOnce() {
        var value by mutableFloatStateOf(0.2f)
        var finished = 0
        compose.setContent {
            ShenReadTheme {
                Slider(value, { value = it }, Modifier.testTag("slider"), onValueChangeFinished = { finished++ })
            }
        }
        compose.onNodeWithTag("slider").assertTouchHeightIsEqualTo(48.dp).performTouchInput { swipeRight() }
        compose.runOnIdle {
            assertTrue(value > 0.8f)
            assertEquals(1, finished)
        }
        assertProgress(value, 0f..1f, 0)
    }

    @Test
    fun disabledSliderIgnoresDragging() {
        var changes = 0
        compose.setContent {
            ShenReadTheme {
                Slider(0.25f, { changes++ }, Modifier.testTag("slider"), enabled = false)
            }
        }
        compose.onNodeWithTag("slider").assertIsNotEnabled().performTouchInput { swipeRight() }
        compose.runOnIdle { assertEquals(0, changes) }
        assertProgress(0.25f, 0f..1f, 0)
    }

    private fun assertProgress(value: Float, range: ClosedFloatingPointRange<Float>, steps: Int) {
        compose.onNodeWithTag("slider").assert(
            SemanticsMatcher.expectValue(
                SemanticsProperties.ProgressBarRangeInfo,
                ProgressBarRangeInfo(value, range, steps),
            ),
        )
    }
}

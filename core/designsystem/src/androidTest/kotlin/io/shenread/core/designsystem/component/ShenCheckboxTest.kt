package io.shenread.core.designsystem.component

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.dp
import io.shenread.core.designsystem.theme.ShenReadTheme
import org.junit.Rule
import org.junit.Test

class ShenCheckboxTest {
    @get:Rule
    val compose = createComposeRule()

    @Test
    fun checkboxHasAccessibleRoleAndMinimumTouchSize() {
        compose.setContent {
            ShenReadTheme {
                var checked by remember { mutableStateOf(false) }
                Checkbox(checked, { checked = it }, Modifier.testTag("check"))
            }
        }
        val check = compose.onNodeWithTag("check")
        check.assertHeightIsAtLeast(48.dp).assertIsOff()
        check.assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Checkbox))
        check.performClick().assertIsOn()
    }

    @Test
    fun disabledCheckboxIsNotClickable() {
        compose.setContent {
            ShenReadTheme { Checkbox(true, {}, Modifier.testTag("disabled-check"), enabled = false) }
        }
        compose.onNodeWithTag("disabled-check").assertIsOn().assertIsNotEnabled()
    }
}

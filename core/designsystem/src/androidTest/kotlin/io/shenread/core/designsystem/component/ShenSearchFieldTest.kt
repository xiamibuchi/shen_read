package io.shenread.core.designsystem.component

import androidx.compose.foundation.layout.width
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import io.shenread.core.designsystem.theme.ShenReadTheme
import org.junit.Rule
import org.junit.Test

class ShenSearchFieldTest {
    @get:Rule
    val compose = createComposeRule()

    @Test
    fun searchRetainsItsAccessibleNameAndAcceptsInputWithLargeText() {
        compose.setContent {
            val density = LocalDensity.current.density
            CompositionLocalProvider(LocalDensity provides Density(density, 1.6f)) {
                ShenReadTheme(darkTheme = true) {
                    var value by remember { mutableStateOf("") }
                    ShenSearchField(value, { value = it }, "搜索书名", Modifier.width(280.dp))
                }
            }
        }
        val field = compose.onNodeWithContentDescription("搜索书名")
        field.assertHeightIsAtLeast(48.dp)
        field.performTextInput("ShenRead")
        field.assertIsFocused().assertTextContains("ShenRead")
        compose.onNodeWithContentDescription("搜索书名").assertExists()
    }

    @Test
    fun invalidFieldExposesItsErrorToAccessibilityServices() {
        compose.setContent {
            ShenReadTheme {
                FilledTextField("invalid", {}, "地址", errorMessage = "地址不正确")
            }
        }
        compose.onNodeWithContentDescription("地址")
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.Error, "地址不正确"))
    }
}

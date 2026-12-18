package io.shenread.core.designsystem.component

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Text
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.unit.dp
import io.shenread.core.designsystem.theme.ShenReadTheme
import io.shenread.core.designsystem.window.ShenWindowSizeProvider
import org.junit.Rule
import org.junit.Test

class AdaptiveActionMenuTest {
    @get:Rule
    val compose = createComposeRule()

    @Test
    fun actionMenuMovesFromSheetToAnchorWhenWindowWidens() {
        val width = mutableStateOf(320.dp)
        compose.setContent {
            ShenReadTheme {
                Box(Modifier.requiredSize(width.value, 600.dp)) {
                    ShenWindowSizeProvider {
                        var expanded by remember { mutableStateOf(false) }
                        MoreMenu(
                            expanded = expanded,
                            onDismiss = { expanded = false },
                            sheetOnCompact = true,
                            trigger = { TextButton(onClick = { expanded = true }) { Text("打开") } },
                        ) { Text("菜单操作") }
                    }
                }
            }
        }
        compose.onNodeWithText("打开").performClick()
        compose.onNodeWithTag("edge-sheet-surface").assertExists()
        compose.onNodeWithText("菜单操作").assertIsDisplayed()
        compose.runOnIdle { width.value = 900.dp }
        compose.onNodeWithTag("more-menu-panel").assertExists()
        compose.onNodeWithText("菜单操作").assertIsDisplayed()
    }

    @Test
    fun longAnchoredMenuScrollsToLastAction() {
        compose.setContent {
            ShenReadTheme {
                var expanded by remember { mutableStateOf(true) }
                MoreMenu(expanded, { expanded = false }, trigger = {}) {
                    repeat(40) { index ->
                        DropdownMenuItem(text = { Text("操作 $index") }, onClick = {})
                    }
                }
            }
        }
        compose.onNodeWithText("操作 39").performScrollTo().assertIsDisplayed()
    }
}

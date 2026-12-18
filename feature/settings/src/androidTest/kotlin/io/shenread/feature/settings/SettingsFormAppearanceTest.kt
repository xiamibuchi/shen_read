package io.shenread.feature.settings

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import io.shenread.core.designsystem.theme.ShenReadTheme
import io.shenread.core.model.book.ProgressSyncSettings
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test

class SettingsFormAppearanceTest {
    @get:Rule val compose = createComposeRule()

    @Test fun fieldsKeepTheirHeightAndAccessibleNameWhenTyping() {
        compose.setContent {
            ShenReadTheme {
                var draft by remember { mutableStateOf(ProgressSyncSettings()) }
                var password by remember { mutableStateOf("") }
                Column(Modifier.width(320.dp)) {
                    WebDavCredentials(draft, { draft = it }, password, { password = it })
                }
            }
        }
        val address = compose.onNodeWithContentDescription("WebDAV 已有目录地址（HTTPS）")
        address.assertHeightIsEqualTo(48.dp)
        val idlePixels = address.captureToImage().toPixelMap()
        val idleBackground = idlePixels[2, idlePixels.height / 2]
        address.performTextInput("https://example.com/books")
        address.assertIsFocused().assertHeightIsEqualTo(48.dp)
        val focusedPixels = address.captureToImage().toPixelMap()
        assertEquals(idleBackground, focusedPixels[2, focusedPixels.height / 2])
        compose.onAllNodesWithText("WebDAV 已有目录地址（HTTPS）").assertCountEquals(0)
        val password = compose.onNodeWithContentDescription("密码 / 应用专用密码")
        password.performTextInput("test-password")
        password.assert(SemanticsMatcher.keyIsDefined(SemanticsProperties.Password))
        compose.onAllNodesWithText("密码 / 应用专用密码").assertCountEquals(0)
    }

    @Test fun localHttpCheckboxCentersWithWrappedTextAndTheWholeRowToggles() {
        compose.setContent {
            ShenReadTheme(darkTheme = true) {
                val density = LocalDensity.current.density
                CompositionLocalProvider(LocalDensity provides Density(density, fontScale = 1.6f)) {
                    var draft by remember { mutableStateOf(ProgressSyncSettings()) }
                    Column(Modifier.width(280.dp)) { WebDavCredentials(draft, { draft = it }, "", {}) }
                }
            }
        }
        val text = compose.onNodeWithText("允许局域网 HTTP（凭据将明文传输）")
        val labelBounds = text.fetchSemanticsNode().boundsInRoot
        val checkBounds = compose.onNodeWithTag("sync-local-http-check", useUnmergedTree = true)
            .fetchSemanticsNode().boundsInRoot
        assertEquals(labelBounds.center.y, checkBounds.center.y, 1f)
        compose.onNode(isToggleable()).assertIsOff()
        text.performClick()
        compose.onNode(isToggleable()).assertIsOn()
        compose.onNodeWithTag("sync-local-http-check", useUnmergedTree = true).performTouchInput { click() }
        compose.onNode(isToggleable()).assertIsOff()
    }
}

package io.shenread.app

import androidx.activity.compose.setContent
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.lifecycle.ViewModelProvider
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import dagger.hilt.android.testing.HiltAndroidRule
import dagger.hilt.android.testing.HiltAndroidTest
import io.shenread.core.datastore.SourceSubscriptionStore
import io.shenread.core.designsystem.theme.ShenReadTheme
import io.shenread.feature.source.SourceScreen
import io.shenread.feature.source.SourceViewModel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test

@HiltAndroidTest
class SourceSubscriptionSettingsWorkflowTest {
    @get:Rule(order = 0)
    val hilt = HiltAndroidRule(this)

    @get:Rule(order = 1)
    val compose = createEmptyComposeRule()

    @Test fun automaticUpdateSettingsPersistThroughTheActualSubscriptionDialog() = runBlocking {
        hilt.inject()
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        initializeTestWorkManager(context)
        val store = SourceSubscriptionStore(context)
        val original = store.autoSettings.first()
        try {
            store.saveAutoSettings(io.shenread.core.model.source.SourceSubscriptionAutoSettings())
            ActivityScenario.launch(MainActivity::class.java).use { scenario ->
                scenario.onActivity { activity ->
                    val source = ViewModelProvider(activity)[SourceViewModel::class.java]
                    activity.setContent { ShenReadTheme { SourceScreen({}, {}, viewModel = source) } }
                }
                click("订阅管理")
                compose.onNodeWithTag("source-subscription-auto").assertIsOff().performClick()
                click("更新周期：24 小时")
                click("6 小时")
                compose.onNodeWithTag("source-subscription-wifi").performScrollTo().performClick()
                compose.waitUntil(5000) {
                    runBlocking {
                        store.autoSettings.first().let { it.enabled && it.intervalHours == 6L && !it.wifiOnly }
                    }
                }
                click("关闭")
                click("订阅管理")
                compose.onNodeWithTag("source-subscription-auto").assertIsOn()
                compose.onNodeWithTag("source-subscription-wifi").assertIsOff()
                assertEquals(6L, SourceSubscriptionStore(context).autoSettings.first().intervalHours)
                compose.onNodeWithTag("source-subscription-auto").performScrollTo().performClick()
                compose.waitUntil(5000) { runBlocking { !store.autoSettings.first().enabled } }
                click("关闭")
            }
        } finally {
            store.saveAutoSettings(original)
        }
    }

    private fun click(text: String) {
        compose.waitUntil(10_000) { compose.onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty() }
        val node = compose.onNode(hasText(text) and hasClickAction())
        runCatching { node.performScrollTo() }
        node.performClick()
    }
}

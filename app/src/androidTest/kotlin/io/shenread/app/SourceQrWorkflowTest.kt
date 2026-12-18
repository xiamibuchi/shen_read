@file:Suppress("MagicNumber")

package io.shenread.app

import androidx.activity.compose.setContent
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.lifecycle.ViewModelProvider
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import dagger.hilt.android.EntryPointAccessors
import dagger.hilt.android.testing.HiltAndroidRule
import dagger.hilt.android.testing.HiltAndroidTest
import io.shenread.core.designsystem.theme.ShenReadTheme
import io.shenread.feature.source.SourceQrViewModel
import io.shenread.feature.source.SourceScreen
import io.shenread.feature.source.SourceViewModel
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

@HiltAndroidTest
class SourceQrWorkflowTest {
    @get:Rule(order = 0)
    val hilt = HiltAndroidRule(this)

    @get:Rule(order = 1)
    val compose = createEmptyComposeRule()

    @Test fun decodedPayloadUsesImportPreviewAndSelectedSourceProducesAVisibleQrImage() = runBlocking {
        hilt.inject()
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        initializeTestWorkManager(context)
        val sources = EntryPointAccessors.fromApplication(context, FeatureWorkflowDependencies::class.java).sources()
        val url = "https://qr-workflow.test"
        try {
            sources.delete(url)
            ActivityScenario.launch(MainActivity::class.java).use { scenario ->
                lateinit var qr: SourceQrViewModel
                scenario.onActivity { activity ->
                    qr = ViewModelProvider(activity)[SourceQrViewModel::class.java]
                    val source = ViewModelProvider(activity)[SourceViewModel::class.java]
                    activity.setContent { ShenReadTheme { SourceScreen({}, {}, viewModel = source, qrViewModel = qr) } }
                }
                waitText("书源管理")
                qr.accept("""{"bookSourceUrl":"$url","bookSourceName":"二维码验收"}""")
                waitText("导入冲突预览")
                assertNull(sources.getSource(url))
                click("确认导入 1 个")
                waitText("二维码验收")
                assertEquals("二维码验收", sources.getSource(url)?.name)
                compose.onNode(hasSetTextAction()).performTextInput("二维码验收")
                click("操作")
                click("分享二维码")
                compose.waitUntil(10_000) {
                    runCatching { compose.onNodeWithContentDescription("书源分享二维码").fetchSemanticsNode() }.isSuccess
                }
                val exported = CompletableDeferred<android.net.Uri>()
                qr.shareImage { exported.complete(it) }
                val shared = withTimeout(5000) { exported.await() }
                assertEquals("content", shared.scheme)
                val signature = ByteArray(8)
                context.contentResolver.openInputStream(shared)!!.use {
                    java.io.DataInputStream(it).readFully(signature)
                }
                assertTrue(signature.contentEquals(byteArrayOf(-119, 80, 78, 71, 13, 10, 26, 10)))
                click("关闭")
            }
        } finally {
            sources.delete(url)
        }
    }

    private fun click(text: String) {
        waitText(text)
        val node = compose.onNode(hasText(text) and hasClickAction())
        runCatching { node.performScrollTo() }
        node.performClick()
    }
    private fun waitText(text: String) {
        compose.waitUntil(10_000) { compose.onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty() }
    }
}

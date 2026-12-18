@file:Suppress("MagicNumber")

package io.shenread.app

import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import dagger.hilt.android.EntryPointAccessors
import dagger.hilt.android.testing.HiltAndroidRule
import dagger.hilt.android.testing.HiltAndroidTest
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test

@HiltAndroidTest
class SourceAdvancedWorkflowTest {
    @get:Rule(order = 0)
    val hilt = HiltAndroidRule(this)

    @get:Rule(order = 1)
    val compose = createEmptyComposeRule()

    @Test fun importPreviewAndSessionValuesReachDebugThroughRealUi() = runBlocking {
        hilt.inject()
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        initializeTestWorkManager(context)
        val sources = EntryPointAccessors.fromApplication(context, FeatureWorkflowDependencies::class.java).sources()
        val url = "https://advanced-workflow.test"
        try {
            sources.import("""{"bookSourceUrl":"https://advanced-workflow.test","bookSourceName":"进阶验收旧名"}""")
            ActivityScenario.launch(MainActivity::class.java).use {
                compose.onNodeWithContentDescription("更多操作").performClick()
                click("书源")
                waitText("书源管理")
                click("更多")
                click("粘贴")
                compose.onAllNodes(hasSetTextAction()).onLast().performTextInput(
                    """
                    {"bookSourceUrl":"https://advanced-workflow.test","bookSourceName":"进阶验收新名"}
                """,
                )
                click("导入")
                waitText("导入冲突预览")
                assertEquals("进阶验收旧名", sources.getSource(url)!!.name)
                click("确认导入 1 个")
                waitText("进阶验收新名")
                compose.onNode(hasSetTextAction()).performTextInput("进阶验收新名")
                click("操作")
                click("变量管理")
                field("变量 JSON").performTextReplacement("""{"token":"ui-value","source":"ui-source"}""")
                click("保存")
                click("操作")
                click("Cookie 管理")
                field(
                    "Cookie 内容",
                ).performTextReplacement("https://advanced-workflow.test/ | token=cookie-value; Path=/; Secure")
                click("保存")
                click("操作")
                click("规则调试")
                click("阶段：搜索")
                click("自定义规则")
                field("待调试规则（支持 @js:）").performTextInput(
                    "@js:java.getVariable('token') + ':' + source.getVariable() + ':' + cookie.getCookie('https://advanced-workflow.test/')",
                )
                field("测试 HTML／JSON（可选，留空请求网址）").performTextInput("fixture")
                click("运行调试")
                waitText("ui-value:ui-source:token=cookie-value")
                click("关闭")
                click("操作")
                click("有效性检查")
                click("开始检查")
                waitText("检查完成")
                compose.onNodeWithText("未配置搜索地址", substring = true).assertExists()
                click("关闭")
            }
        } finally {
            sources.delete(url)
            context.getSharedPreferences("source_sessions", android.content.Context.MODE_PRIVATE).edit()
                .remove("variables:$url").remove("check:$url").commit()
            io.shenread.core.data.source.CookieStore.clear(url)
        }
    }

    private fun field(label: String) = compose.onNode(hasSetTextAction() and hasText(label))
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

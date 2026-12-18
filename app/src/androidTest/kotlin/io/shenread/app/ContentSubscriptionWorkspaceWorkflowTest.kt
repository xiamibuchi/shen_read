@file:Suppress("MagicNumber", "LongMethod")

package io.shenread.app

import androidx.activity.compose.setContent
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.test.core.app.ActivityScenario
import androidx.test.espresso.Espresso
import androidx.test.platform.app.InstrumentationRegistry
import dagger.hilt.android.EntryPointAccessors
import dagger.hilt.android.testing.HiltAndroidRule
import dagger.hilt.android.testing.HiltAndroidTest
import io.shenread.core.designsystem.theme.ShenReadTheme
import io.shenread.core.model.source.groups
import io.shenread.feature.source.subscription.SubscriptionsScreen
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

@HiltAndroidTest
class ContentSubscriptionWorkspaceWorkflowTest {
    @get:Rule(order = 0)
    val hilt = HiltAndroidRule(this)

    @get:Rule(order = 1)
    val compose = createEmptyComposeRule()

    @Test fun sourceFiltersCombineAndClearWithoutResettingSearchOrSort(): Unit = runBlocking {
        hilt.inject()
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        initializeTestWorkManager(context)
        val deps = EntryPointAccessors.fromApplication(context, ContentWorkflowDependencies::class.java)
        AssetFixtureServer().use { server ->
            val source = server.base + "/source-filters"
            val name = "筛选验收订阅源"
            try {
                deps.contents().import(
                    org.json.JSONObject()
                        .put("sourceUrl", source).put("sourceName", name).put("enabled", false)
                        .put("sourceGroup", "筛选验收分组").toString(),
                )
                ActivityScenario.launch(MainActivity::class.java).use { scenario ->
                    scenario.onActivity { it.setContent { ShenReadTheme { SubscriptionsScreen({}, {}) } } }
                    waitText("订阅源")
                    compose.onNodeWithText("订阅源").performClick()
                    waitText(name)
                    val search = compose.onNodeWithContentDescription("搜索订阅源名称或地址")
                    search.performTextInput(name)
                    Espresso.closeSoftKeyboard()
                    action("手动", "名称")
                    compose.onNodeWithContentDescription("筛选").performClick()
                    compose.onNodeWithText("已启用").performScrollTo().performClick()
                    compose.onNodeWithText("筛选验收分组").performScrollTo().performClick()
                    compose.onNodeWithContentDescription("关闭筛选").performClick()
                    compose.onNodeWithTag("content-source:$source").assertDoesNotExist()
                    compose.onNodeWithContentDescription("筛选").performClick()
                    compose.onNodeWithText("已启用").performScrollTo().assertIsSelected()
                    compose.onNodeWithText("筛选验收分组").performScrollTo().assertIsSelected()
                    compose.onNodeWithText("清除筛选").performClick()
                    compose.onNodeWithText("全部分组").performScrollTo().assertIsSelected()
                    compose.onNodeWithContentDescription("关闭筛选").performClick()
                    waitText(name)
                    compose.onNodeWithTag("content-source:$source").assertIsDisplayed()
                    search.assertTextContains(name)
                    compose.onNodeWithText("名称").assertIsDisplayed()
                }
            } finally {
                deps.contents().remove(source)
            }
        }
    }

    @Test fun bodySearchBatchMembershipAndAllFiveLayoutsUseTheVisibleWorkspace() = runBlocking {
        hilt.inject()
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        initializeTestWorkManager(context)
        val deps = EntryPointAccessors.fromApplication(context, ContentWorkflowDependencies::class.java)
        AssetFixtureServer().use { server ->
            val source = server.base + "/workspace"
            try {
                deps.contents().import(
                    org.json.JSONObject().apply {
                        put("sourceUrl", source)
                        put("sourceName", "共享工作区验收")
                        put("enabled", false)
                        put("sourceGroup", "技术,阅读")
                        put("singleUrl", true)
                        put("cacheFirst", true)
                        put("articleStyle", 2)
                        put("startHtml", "<p>正文独有检索词</p>")
                    }.toString(),
                )
                val id = deps.contents().refresh(source).articles.single().id
                deps.contents().loadArticle(id)
                ActivityScenario.launch(MainActivity::class.java).use { scenario ->
                    scenario.onActivity { it.setContent { ShenReadTheme { SubscriptionsScreen({}, {}) } } }
                    waitText("共享工作区验收")
                    compose.onNodeWithContentDescription("搜索已保存文章").performTextInput("正文独有检索词")
                    waitText("共享工作区验收")
                    compose.onNodeWithText("共享工作区验收").assertIsDisplayed()
                    compose.onNodeWithContentDescription("搜索已保存文章").performTextClearance()
                    compose.onNodeWithText("订阅源").performClick()
                    waitText("共享工作区验收")
                    compose.onNodeWithText("共享工作区验收").performTouchInput { longClick() }
                    action("操作", "添加分组")
                    compose.onNodeWithContentDescription("多个分组用逗号分隔，留空清除分组").performTextInput("稍后阅读")
                    compose.onNodeWithText("保存").performClick()
                    compose.waitUntil(5000) {
                        runBlocking {
                            deps.contents().observeSources().first().find {
                                it.sourceUrl == source
                            }?.groups()?.contains("稍后阅读") ==
                                true
                        }
                    }
                    action("操作", "移除分组")
                    compose.onNodeWithContentDescription("多个分组用逗号分隔，留空清除分组").performTextInput("阅读")
                    compose.onNodeWithText("保存").performClick()
                    compose.waitUntil(5000) {
                        runBlocking {
                            deps.contents().observeSources().first().find {
                                it.sourceUrl == source
                            }?.groups()?.contains("阅读") ==
                                false
                        }
                    }
                    assertTrue(
                        deps.contents().observeSources().first().single {
                            it.sourceUrl == source
                        }.groups().contains("技术"),
                    )
                    action("操作", "更新间隔")
                    compose.onNodeWithText("每 6 小时").performClick()
                    compose.waitUntil(5000) {
                        runBlocking {
                            deps.contents().observeSources().first().find { it.sourceUrl == source }?.intervalHours == 6
                        }
                    }
                    compose.onNodeWithText("取消 1").performClick()
                    compose.onNodeWithText("共享工作区验收").performClick()
                    for ((index, layout) in listOf("图文列表", "大图列表", "网格卡片", "瀑布流", "紧凑大图").withIndex()) {
                        action("显示", layout)
                        compose.waitUntil(5000) {
                            compose.onAllNodesWithTag(
                                "subscription-article-layout:$index",
                            ).fetchSemanticsNodes().isNotEmpty()
                        }
                    }
                }
            } finally {
                deps.contents().remove(source)
                deps.contents().deleteArticles(deps.contents().observeArticles(source).first().map { it.id })
            }
        }
    }

    @Test fun favoriteGroupMaintenanceAndOfflineCleanupBackupPagesAreReachable() = runBlocking {
        hilt.inject()
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        initializeTestWorkManager(context)
        val deps = EntryPointAccessors.fromApplication(context, ContentWorkflowDependencies::class.java)
        try {
            ActivityScenario.launch(MainActivity::class.java).use { scenario ->
                scenario.onActivity { it.setContent { ShenReadTheme { SubscriptionsScreen({}, {}) } } }
                waitText("订阅源")
                action("更多", "收藏分组管理")
                compose.onNodeWithText("新建分组").performClick()
                compose.onNodeWithContentDescription("分组名称").performTextInput("UI收藏组A")
                compose.onNodeWithText("保存").performClick()
                waitText("UI收藏组A")
                groupAction("UI收藏组A", "重命名")
                compose.onNodeWithContentDescription("分组名称").performTextReplacement("UI收藏组B")
                compose.onNodeWithText("保存").performClick()
                waitText("UI收藏组B")
                compose.onNodeWithText("新建分组").performClick()
                compose.onNodeWithContentDescription("分组名称").performTextInput("UI收藏组C")
                compose.onNodeWithText("保存").performClick()
                waitText("UI收藏组C")
                groupAction("UI收藏组B", "合并到")
                compose.onNodeWithText("UI收藏组C").performClick()
                compose.waitUntil(5000) {
                    compose.onAllNodesWithTag("subscription-favorite-group:UI收藏组B").fetchSemanticsNodes().isEmpty()
                }
                groupAction("UI收藏组C", "删除分组")
                compose.onAllNodesWithText("删除分组").onLast().performClick()
                compose.waitUntil(5000) {
                    compose.onAllNodesWithTag("subscription-favorite-group:UI收藏组C").fetchSemanticsNodes().isEmpty()
                }
                Espresso.pressBack()
                action("更多", "离线任务")
                waitText("重试全部失败项")
                Espresso.pressBack()
                action("更多", "文章清理")
                waitText("同时删除遗留收藏")
                Espresso.pressBack()
                action("更多", "备份与同步")
                waitText("创建并导出完整备份")
                waitText("配置同步账号")
            }
        } finally {
            listOf("UI收藏组A", "UI收藏组B", "UI收藏组C").forEach { deps.contents().editFavoriteGroup(it, null) }
        }
    }
    private fun groupAction(group: String, text: String) {
        compose.onNode(
            hasText(text) and hasAnyAncestor(hasTestTag("subscription-favorite-group:$group")),
        ).performClick()
    }
    private fun action(menu: String, text: String) {
        compose.onNode(hasText(menu) and hasClickAction()).performClick()
        compose.onNodeWithText(text).performScrollTo().performClick()
    }
    private fun waitText(text: String) = compose.waitUntil(10_000) {
        compose.onAllNodesWithText(text, substring = true).fetchSemanticsNodes().isNotEmpty()
    }
}

package io.shenread.app

import android.view.View
import android.view.ViewGroup
import android.webkit.WebView
import androidx.activity.compose.setContent
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import dagger.hilt.EntryPoint
import dagger.hilt.InstallIn
import dagger.hilt.android.EntryPointAccessors
import dagger.hilt.android.testing.HiltAndroidRule
import dagger.hilt.android.testing.HiltAndroidTest
import dagger.hilt.components.SingletonComponent
import io.shenread.core.contracts.repository.ContentSubscriptions
import io.shenread.core.database.ShenReadDatabase
import io.shenread.core.designsystem.theme.ShenReadTheme
import io.shenread.feature.source.subscription.SubscriptionsScreen
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import java.net.ServerSocket
import java.util.concurrent.atomic.AtomicReference
import kotlin.concurrent.thread

@EntryPoint
@InstallIn(SingletonComponent::class)
interface ContentWorkflowDependencies {
    fun contents(): ContentSubscriptions
    fun database(): ShenReadDatabase
    fun readAloudSettings(): io.shenread.core.data.repository.ReadAloudSettingsRepository
}

@HiltAndroidTest
class ContentSubscriptionWorkflowTest {
    @get:Rule(order = 0)
    val hilt = HiltAndroidRule(this)

    @get:Rule(order = 1)
    val compose = createEmptyComposeRule()

    @Test fun categoriesSearchAndWebArticleRenderThroughTheVisibleSubscriptionScreen() = runBlocking {
        hilt.inject()
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        initializeTestWorkManager(context)
        val deps = EntryPointAccessors.fromApplication(context, ContentWorkflowDependencies::class.java)
        FeedFixture().use { server ->
            try {
                deps.contents().import(
                    org.json.JSONObject().apply {
                        put("sourceUrl", server.url)
                        put("sourceName", "资讯流程验收")
                        put("enabled", false)
                        put("sortUrl", """[{"name":"新闻","url":"/news"},{"name":"科技","url":"/tech"}]""")
                        put("searchUrl", "/search?q={{key}}&page={{page}}")
                        put("ruleArticles", "li")
                        put("ruleTitle", "a@text")
                        put("ruleLink", "a@href")
                        put("ruleContent", "article@html")
                    }.toString(),
                )
                ActivityScenario.launch(MainActivity::class.java).use { scenario ->
                    scenario.onActivity { activity ->
                        activity.setContent { ShenReadTheme { SubscriptionsScreen({}, {}) } }
                    }
                    waitText("订阅源")
                    compose.onNodeWithText("订阅源").performClick()
                    waitText("资讯流程验收")
                    compose.onNodeWithText("资讯流程验收").performClick()
                    waitText("新闻条目")
                    compose.onNode(hasText("分类") and hasClickAction()).performClick()
                    compose.onNode(hasText("科技") and hasClickAction()).performClick()
                    waitText("科技条目")
                    compose.onNodeWithContentDescription("搜索已保存文章").performTextInput("AI")
                    compose.onNode(hasText("搜索此来源") and hasClickAction()).performClick()
                    waitText("搜索条目")
                    compose.onNodeWithText("科技条目").assertDoesNotExist()
                    capture(context, "content-subscription-workflow.png")
                    compose.onNodeWithText("搜索条目").performClick()
                    waitText("收藏")
                    val body = AtomicReference("")
                    compose.waitUntil(15_000) {
                        scenario.onActivity { activity ->
                            webView(activity.window.decorView)?.evaluateJavascript("document.body.innerText") {
                                body.set(it)
                            }
                        }
                        body.get().contains("网页正文")
                    }
                    assertTrue(body.get().contains("网页正文"))
                    compose.onNodeWithText("收藏").performClick()
                    compose.waitUntil(5000) {
                        runBlocking {
                            deps.contents().observeArticles(server.url).first().find { it.title == "搜索条目" }?.starred ==
                                true
                        }
                    }
                    scenario.onActivity { it.onBackPressedDispatcher.onBackPressed() }
                    compose.onNode(hasText("全部") and hasClickAction()).performClick()
                    compose.onNodeWithText("收藏").performClick()
                    waitText("★ 搜索条目")
                    compose.onNode(hasText("收藏") and hasClickAction()).performClick()
                    compose.onNodeWithText("离线").performClick()
                    waitText("★ 搜索条目")
                    waitText("资讯流程验收 · 仅正文")
                }
            } finally {
                deps.contents().remove(server.url)
                deps.database().subscriptionDao().clearArticles(server.url)
            }
        }
    }

    @Test fun manageGroupsAndDebugUnsavedRulesWithoutCreatingArticles() = runBlocking {
        hilt.inject()
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        initializeTestWorkManager(context)
        val deps = EntryPointAccessors.fromApplication(context, ContentWorkflowDependencies::class.java)
        FeedFixture().use { server ->
            try {
                deps.contents().import(
                    org.json.JSONObject().apply {
                        put("sourceUrl", server.url)
                        put("sourceName", "订阅管理验收")
                        put("enabled", false)
                        put("ruleArticles", "li")
                        put("ruleTitle", "a@text")
                        put("ruleLink", "a@href")
                        put("unknownField", "保留")
                    }.toString(),
                )
                val dark = androidx.compose.runtime.mutableStateOf(false)
                ActivityScenario.launch(MainActivity::class.java).use { scenario ->
                    scenario.onActivity { activity ->
                        activity.setContent {
                            ShenReadTheme(darkTheme = dark.value, dynamicColor = false) { SubscriptionsScreen({}, {}) }
                        }
                    }
                    waitText("订阅源")
                    compose.onNodeWithText("订阅源").performClick()
                    waitText("订阅管理验收")
                    compose.onNodeWithText("订阅管理验收").performTouchInput { longClick() }
                    compose.onNodeWithText("操作").performClick()
                    compose.onNodeWithText("替换分组").performClick()
                    compose.onNodeWithContentDescription("多个分组用逗号分隔，留空清除分组").performTextReplacement("稍后阅读")
                    compose.onNodeWithText("保存").performClick()
                    compose.waitUntil(5000) {
                        runBlocking {
                            deps.contents().observeSources().first().find {
                                it.sourceUrl ==
                                    server.url
                            }?.group ==
                                "稍后阅读"
                        }
                    }
                    compose.onNodeWithText("取消 1").performClick()
                    scenario.onActivity { dark.value = true }
                    compose.waitForIdle()
                    capture(context, "content-subscription-manager-dark.png")
                    compose.onNode(
                        hasText("更多") and hasAnyAncestor(hasTestTag("content-source:${server.url}")),
                    ).performClick()
                    compose.onNodeWithText("编辑").performClick()
                    compose.onNodeWithContentDescription("名称").performTextReplacement("已编辑资讯")
                    compose.onNodeWithText("更多").performClick()
                    compose.onNodeWithText("调试").performClick()
                    compose.onNodeWithText("测试列表").performClick()
                    compose.waitUntil(15_000) {
                        compose.onAllNodes(hasText("保留 1 篇文章", substring = true)).fetchSemanticsNodes().isNotEmpty()
                    }
                    assertTrue(deps.contents().observeArticles(server.url).first().isEmpty())
                    compose.onNode(hasText("保留 1 篇文章", substring = true)).performScrollTo()
                    capture(context, "content-subscription-debug.png")
                    scenario.onActivity { it.onBackPressedDispatcher.onBackPressed() }
                    compose.onNodeWithText("保存").performClick()
                    waitText("已编辑资讯")
                    assertTrue(deps.contents().export().contains("unknownField"))
                    if (InstrumentationRegistry.getArguments().getString("wide") ==
                        "true"
                    ) {
                        checkWideReader(scenario, context)
                    }
                }
            } finally {
                deps.contents().remove(server.url)
                deps.database().subscriptionDao().clearArticles(server.url)
            }
        }
    }

    private fun checkWideReader(scenario: ActivityScenario<MainActivity>, context: android.content.Context) {
        compose.waitUntil(10_000) {
            var wide = false
            scenario.onActivity { wide = it.resources.configuration.screenWidthDp >= 840 }
            wide
        }
        scenario.onActivity { activity ->
            activity.setContent {
                ShenReadTheme(darkTheme = true, dynamicColor = false) { SubscriptionsScreen({}, {}) }
            }
        }
        if (compose.onAllNodesWithText("已编辑资讯").fetchSemanticsNodes().isEmpty()) {
            compose.onNode(hasText("订阅源", substring = true) and hasClickAction()).performClick()
        }
        waitText("已编辑资讯")
        compose.onNodeWithText("已编辑资讯").performClick()
        waitText("新闻条目")
        compose.onNodeWithText("新闻条目").performClick()
        waitText("收藏")
        compose.onNodeWithTag("subscription-article-list").assertIsDisplayed()
        val listBounds = compose.onNodeWithTag("subscription-article-list").fetchSemanticsNode().boundsInWindow
        val favoriteBounds = compose.onNode(hasText("收藏") and hasClickAction()).fetchSemanticsNode().boundsInWindow
        assertTrue("List must have a readable width: $listBounds", listBounds.width > 600)
        val body = AtomicReference("")
        compose.waitUntil(10_000) {
            scenario.onActivity { activity ->
                webView(activity.window.decorView)?.evaluateJavascript("document.body.innerText") { body.set(it) }
            }
            body.get().contains("网页正文")
        }
        val committed = java.util.concurrent.CountDownLatch(1)
        scenario.onActivity {
            it.window.decorView.viewTreeObserver.registerFrameCommitCallback { committed.countDown() }
            it.window.decorView.postInvalidate()
        }
        assertTrue(committed.await(5, java.util.concurrent.TimeUnit.SECONDS))
        compose.waitForIdle()
        capture(context, "content-subscription-wide.png", favoriteBounds)
    }

    private fun capture(
        context: android.content.Context,
        name: String,
        visibleText: androidx.compose.ui.geometry.Rect? = null,
    ) {
        InstrumentationRegistry.getInstrumentation().uiAutomation.waitForIdle(100, 5000)
        val screenshot = InstrumentationRegistry.getInstrumentation().uiAutomation.takeScreenshot()
        if (visibleText != null) {
            val colors = mutableSetOf<Int>()
            for (y in visibleText.top.toInt().coerceAtLeast(0) until
                visibleText.bottom.toInt().coerceAtMost(screenshot.height)) {
                for (x in visibleText.left.toInt().coerceAtLeast(0) until
                    visibleText.right.toInt().coerceAtMost(screenshot.width)) {
                    colors += screenshot.getPixel(x, y)
                }
            }
            assertTrue(
                "The favorite button must be painted at $visibleText; found ${colors.size} colors",
                colors.size > 2,
            )
        }
        java.io.File(context.getExternalFilesDir(null), name).outputStream().use {
            screenshot.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it)
        }
        screenshot.recycle()
        val automation = InstrumentationRegistry.getInstrumentation().uiAutomation
        automation.executeShellCommand("mkdir -p /data/local/tmp/shenread-subscription-captures").use { descriptor ->
            android.os.ParcelFileDescriptor.AutoCloseInputStream(descriptor).use { it.readBytes() }
        }
        automation.executeShellCommand(
            "cp ${java.io.File(
                context.getExternalFilesDir(null),
                name,
            ).absolutePath} /data/local/tmp/shenread-subscription-captures/$name",
        ).use { descriptor -> android.os.ParcelFileDescriptor.AutoCloseInputStream(descriptor).use { it.readBytes() } }
    }

    private fun waitText(text: String) = compose.waitUntil(15_000) {
        compose.onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty()
    }
    private fun webView(view: View): WebView? = when (view) {
        is WebView -> view
        is ViewGroup -> (0 until view.childCount).firstNotNullOfOrNull { webView(view.getChildAt(it)) }
        else -> null
    }

    private class FeedFixture : AutoCloseable {
        private val server = ServerSocket(0)
        val url = "http://127.0.0.1:${server.localPort}"
        private val worker = thread(isDaemon = true) {
            while (!server.isClosed) {
                val socket = runCatching { server.accept() }.getOrNull() ?: break
                socket.use {
                    it.soTimeout = 5000
                    val reader = it.getInputStream().bufferedReader()
                    val first = reader.readLine().orEmpty()
                    while (!reader.readLine().isNullOrEmpty()) { /* headers */ }
                    val code = when {
                        first.contains("/tech") -> "tech"
                        first.contains("/search") -> "search"
                        else -> "news"
                    }
                    val name = mapOf("tech" to "科技条目", "search" to "搜索条目").getOrDefault(code, "新闻条目")
                    val html = if (first.contains("/article")) {
                        "<article>网页正文</article>"
                    } else {
                        "<ul><li><a href='/article?kind=$code'>$name</a></li></ul>"
                    }
                    val bytes = html.toByteArray()
                    runCatching {
                        it.getOutputStream().write(
                            (
                                "HTTP/1.1 200 OK\r\n" +
                                    "Content-Type: text/html; charset=UTF-8\r\nContent-Length: ${bytes.size}\r\n" +
                                    "Connection: close\r\n\r\n"
                                ).toByteArray() + bytes,
                        )
                    }
                }
            }
        }
        override fun close() {
            server.close()
            worker.join(5000)
        }
    }
}

@file:Suppress("MagicNumber", "LongMethod")

package io.shenread.app

import android.graphics.Bitmap
import android.os.ParcelFileDescriptor
import androidx.activity.compose.setContent
import androidx.compose.runtime.*
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.viewModelScope
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import androidx.navigation.toRoute
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import dagger.hilt.android.testing.HiltAndroidRule
import dagger.hilt.android.testing.HiltAndroidTest
import io.shenread.app.navigation.PageNavHost
import io.shenread.core.contracts.repository.BookSourcePurpose
import io.shenread.core.contracts.repository.BookSourceRepository
import io.shenread.core.contracts.repository.PrivacyRepository
import io.shenread.core.contracts.source.SourceParser
import io.shenread.core.datastore.ExploreFavoritesStore
import io.shenread.core.designsystem.theme.ShenReadTheme
import io.shenread.core.domain.usecase.AddSearchHitToShelfUseCase
import io.shenread.core.model.source.BookSource
import io.shenread.feature.bookshelf.navigation.BookshelfRoute
import io.shenread.feature.explore.*
import io.shenread.feature.explore.navigation.ExploreBooksRoute
import io.shenread.feature.explore.navigation.ExploreRoute
import io.shenread.feature.search.SearchScreen
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import java.io.Closeable
import java.io.File
import java.net.ServerSocket
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicBoolean
import javax.inject.Inject

/** Source fixtures are in memory. The user's source table and books remain untouched. */
@HiltAndroidTest
class ExploreWorkflowTest {
    @get:Rule(order = 0)
    val hilt = HiltAndroidRule(this)

    @get:Rule(order = 1)
    val compose = createEmptyComposeRule()

    @Inject lateinit var repository: BookSourceRepository

    @Inject lateinit var privacy: PrivacyRepository

    @Inject lateinit var favorites: ExploreFavoritesStore

    @Inject lateinit var parser: SourceParser

    @Inject lateinit var addToShelf: AddSearchHitToShelfUseCase

    @Inject lateinit var prepareReading: io.shenread.core.domain.usecase.PrepareSearchHitForReadingUseCase
    private val instrumentation get() = InstrumentationRegistry.getInstrumentation()

    @Test fun searchTabsKeepStateAcrossTapAndSwipe() = withDiscovery(withSearch = true) { _, _, _ ->
        val tab = SemanticsMatcher.keyIsDefined(SemanticsProperties.Selected)
        val discovery = compose.onNode(tab and hasText("发现"))
        val search = compose.onNode(tab and hasText("搜索"))
        discovery.assertIsSelected()
        click("正常源")
        waitText("男生分类")

        search.performClick().assertIsSelected()
        val keyword = compose.onNodeWithContentDescription("书名、作者或书籍网址")
        keyword.performTextInput("剑来")
        compose.onNodeWithTag("explore-pages").performTouchInput { swipeRight() }
        discovery.assertIsSelected()
        compose.onNodeWithText("男生分类").assertIsDisplayed()

        compose.onNodeWithTag("explore-pages").performTouchInput { swipeLeft() }
        search.assertIsSelected()
        keyword.assertTextContains("剑来").assertIsDisplayed()
    }

    @Test fun listKeepsCategoriesAndSourceActionsAccessible() = withDiscovery { _, home, _ ->
        compose.onNodeWithContentDescription("筛选").assertIsDisplayed()
        compose.onNodeWithContentDescription("刷新发现分类").assertIsDisplayed()
        compose.onNodeWithText("书源").assertDoesNotExist()
        click("正常源")
        waitText("男生分类")
        val sourceUrl = requireNotNull((home.uiState.value as ExploreUiState.Ready).expandedSource)
        val title = compose.onNodeWithTag("explore-source:$sourceUrl").getUnclippedBoundsInRoot()
        val categories = compose.onNodeWithTag("explore-kinds").getUnclippedBoundsInRoot()
        assertTrue(title.bottom < categories.top)
        assertEquals(title.left.value, categories.left.value, 1f)
        assertEquals(title.right.value, categories.right.value, 1f)
        compose.onNodeWithContentDescription("更多操作").performClick()
        compose.onNodeWithText("切换为分列").assertDoesNotExist()
        compose.onNodeWithText("书源管理").assertIsDisplayed()
        androidx.test.espresso.Espresso.pressBack()
        waitText("男生分类")
        compose.onNodeWithContentDescription("管理 正常源").performClick()
        compose.onNodeWithText("管理书源").assertIsDisplayed()
        compose.onNodeWithText("诊断书源").assertIsDisplayed()
        compose.onNodeWithText("停用发现").assertIsDisplayed()
    }

    @Test fun favoriteCategoryReopensFromDiscoveryAndCanBeRemoved() = withDiscovery { _, _, _ ->
        click("正常源")
        waitText("男生分类")
        compose.onNodeWithTag("explore-kind:1").performScrollTo().performClick()
        waitText("发现图书1")
        compose.onNodeWithContentDescription("加入常用分类").performClick()
        compose.waitUntil(5_000) { compose.onNodeWithContentDescription("移出常用分类").isDisplayed() }
        compose.onNodeWithContentDescription("返回发现").performClick()
        waitText("常用分类")
        val manage = compose.onNodeWithContentDescription("管理常用分类 玄幻")
        manage.assertIsDisplayed()
        compose.onNode(hasText("玄幻") and hasText("正常源")).performClick()
        waitText("发现图书1")
        compose.onNodeWithContentDescription("移出常用分类").performClick()
        compose.waitUntil(5_000) { compose.onNodeWithContentDescription("加入常用分类").isDisplayed() }
        compose.onNodeWithContentDescription("返回发现").performClick()
        compose.onNodeWithText("常用分类").assertDoesNotExist()
    }

    @Test fun categoriesControlsPaginationRetryAndBackRestoreWorkTogether() = withDiscovery { server, home, books ->
        click("正常源")
        waitText("男生分类")
        val first = compose.onNodeWithTag("explore-kind:1").getUnclippedBoundsInRoot()
        val fourth = compose.onNodeWithTag("explore-kind:4").getUnclippedBoundsInRoot()
        assertEquals(first.top.value, fourth.top.value, 1f)
        assertTrue(fourth.left > first.left)
        val select = compose.onNodeWithTag("explore-kind:6").getUnclippedBoundsInRoot()
        val toggle = compose.onNodeWithTag("explore-kind:7").getUnclippedBoundsInRoot()
        assertEquals((select.top.value + select.bottom.value) / 2, (toggle.top.value + toggle.bottom.value) / 2, 1f)
        assertTrue(toggle.left > select.left)
        screenshot("categories")
        compose.onNodeWithTag("explore-kind:5").performTextInput("剑来")
        compose.onNodeWithText("排序：热门").performClick()
        click("最新")
        click("未完完结")
        compose.onNodeWithText("刷新次数").performClick()
        waitText("刷新次数：1")
        screenshot("controls")
        compose.onNodeWithTag("explore-kind:1").performScrollTo().performClick()
        waitText("发现图书1")
        compose.onNodeWithTag("explore-home").assertDoesNotExist()
        assertTrue(server.requests.any { it.contains("q=%E5%89%91%E6%9D%A5") && it.contains("sort=") })
        compose.onNodeWithTag("explore-books-list").performScrollToIndex(11)
        waitText("请求失败：HTTP 503")
        assertEquals(12, books.last().uiState.value.items.size)
        assertEquals(1, books.last().uiState.value.page)
        server.failSecondPage.set(false)
        click("重试")
        compose.waitUntil(10_000) { books.last().uiState.value.page == 2 }
        assertEquals(24, books.last().uiState.value.items.size)
        compose.onNodeWithTag("explore-books-list").performScrollToIndex(24)
        waitText("已加载全部内容")
        screenshot("pagination")
        server.failFirstPage.set(true)
        compose.onNodeWithContentDescription("更多操作").performClick()
        click("刷新书单")
        waitText("请求失败：HTTP 404")
        assertEquals(24, books.last().uiState.value.items.size)
        server.failFirstPage.set(false)
        click("重试")
        compose.waitUntil(10_000) { books.last().uiState.value.error == null && !books.last().uiState.value.isLoading }
        compose.onNodeWithContentDescription("返回发现").performClick()
        waitText("男生分类")
        assertEquals("正常源", (home.uiState.value as ExploreUiState.Ready).source?.name)
        assertEquals("剑来", (home.uiState.value as ExploreUiState.Ready).kinds.values["关键词"])
        waitText("刷新次数：1")
        screenshot("restored")
    }

    @Test fun homeFiltersCombineWithSearchAndClearWithoutFetchingSources() = withDiscovery { server, _, _ ->
        compose.onNodeWithContentDescription("搜索发现书源").performClick()
        val search = compose.onNodeWithContentDescription("搜索书源")
        search.performTextInput("慢")
        androidx.test.espresso.Espresso.closeSoftKeyboard()
        compose.onNodeWithContentDescription("筛选").performClick()
        compose.onNode(hasText("漫画") and SemanticsMatcher.keyIsDefined(SemanticsProperties.Selected))
            .performScrollTo().performClick().assertIsSelected()
        compose.onNode(hasText("常用") and SemanticsMatcher.keyIsDefined(SemanticsProperties.Selected))
            .performScrollTo().performClick().assertIsSelected()
        compose.onNodeWithContentDescription("关闭筛选").performClick()
        waitText("没有匹配的书源")
        compose.onNodeWithContentDescription("筛选").performClick()
        compose.onNodeWithText("精选").performScrollTo().performClick()
        compose.onNodeWithContentDescription("关闭筛选").performClick()
        waitText("慢脚本源")
        compose.onNodeWithContentDescription("筛选").performClick()
        click("清除筛选")
        compose.onNodeWithText("全部类型").performScrollTo().assertIsSelected()
        compose.onNodeWithText("全部分组").performScrollTo().assertIsSelected()
        compose.onNodeWithContentDescription("关闭筛选").performClick()
        search.assertTextContains("慢")
        compose.onNodeWithText("正常源").assertDoesNotExist()
        assertTrue(server.requests.isEmpty())
    }

    @Test fun aSlowDynamicSourceNeverBlocksAnotherSourceOrPublishesItsLateResult() = withDiscovery { server, home, _ ->
        click("慢脚本源")
        compose.waitUntil(10_000) { server.slowStarted.get() }
        click("正常源")
        waitText("男生分类")
        assertFalse(server.releaseSlow.isCompleted)
        server.releaseSlow.complete(Unit)
        compose.waitForIdle()
        assertEquals("正常源", (home.uiState.value as ExploreUiState.Ready).source?.name)
        compose.onNodeWithText("慢源分类").assertDoesNotExist()
        click("网络故障源")
        waitText("发现分类脚本没有返回结果")
        click("正常源")
        waitText("男生分类")
    }

    @Test fun darkThemeKeepsDiscoveryControlsUsable() = withDiscovery(darkTheme = true) { _, home, _ ->
        click("正常源")
        waitText("男生分类")
        click("未完完结")
        waitText("已完完结")
        assertEquals("已完", (home.uiState.value as ExploreUiState.Ready).kinds.values["完结"])
        screenshot("dark-controls")
    }

    @SpecialDeviceTest
    @Test fun installedSourcesDiscoveryReport(): Unit = runBlocking {
        assumeTrue(InstrumentationRegistry.getArguments().getString("exploreSourceReport") == "true")
        hilt.inject()
        val report = JSONArray()
        repository.observeAll().first().filter {
            it.enabledExplore && !it.exploreUrl.isNullOrBlank()
        }.take(3).forEach { source ->
            val row = JSONObject().put("source", source.name)
            try {
                withTimeout(30_000) {
                    val kinds = parser.exploreKinds(source).items.filter { it.isLink }
                    row.put("categories", kinds.size)
                    val group = kinds.first()
                    val books = parser.explore(source, group.url.orEmpty())
                    row.put("group", group.title).put("count", books.size)
                        .put("firstBook", books.firstOrNull()?.name.orEmpty())
                }
            } catch (error: Exception) {
                row.put("error", error.message ?: error.javaClass.simpleName)
            }
            report.put(row)
        }
        File(instrumentation.targetContext.cacheDir, "explore-source-report.json").writeText(report.toString(2))
        android.util.Log.i("ExploreWorkflow", report.toString())
    }

    private fun withDiscovery(
        darkTheme: Boolean = false,
        withSearch: Boolean = false,
        action: (ExploreFixtureServer, ExploreViewModel, List<ExploreBooksViewModel>) -> Unit,
    ) {
        hilt.inject()
        listOf("input keyevent KEYCODE_WAKEUP", "wm dismiss-keyguard").forEach { command ->
            ParcelFileDescriptor.AutoCloseInputStream(instrumentation.uiAutomation.executeShellCommand(command))
                .use { it.readBytes() }
        }
        initializeTestWorkManager(instrumentation.targetContext)
        ExploreFixtureServer().use { server ->
            val sources = server.sources()
            val fixture = object : BookSourceRepository by repository {
                override fun observeAll() = flowOf(sources)
                override fun observeVisible() = observeAll()
                override suspend fun getSource(sourceUrl: String) = sources.firstOrNull { it.url == sourceUrl }
                override suspend fun resolveSource(candidate: BookSource, purpose: BookSourcePurpose): BookSource =
                    requireNotNull(getSource(candidate.url))
            }
            val books = mutableListOf<ExploreBooksViewModel>()
            lateinit var home: ExploreViewModel
            ActivityScenario.launch(MainActivity::class.java).use { scenario ->
                scenario.onActivity { host ->
                    home =
                        ExploreViewModel(
                            fixture,
                            parser,
                            SavedStateHandle(),
                            privacy = privacy,
                            favoritesStore = favorites,
                        )
                    host.setContent {
                        ShenReadTheme(darkTheme = darkTheme) {
                            val nav = rememberNavController()
                            PageNavHost(nav) {
                                composable<BookshelfRoute> {
                                    LaunchedEffect(Unit) {
                                        nav.navigate(ExploreRoute) {
                                            popUpTo<BookshelfRoute> {
                                                inclusive =
                                                    true
                                            }
                                        }
                                    }
                                }
                                composable<ExploreRoute> {
                                    ExploreScreen(
                                        onBack = {},
                                        viewModel = home,
                                        onOpenCategory = { source, title, url ->
                                            nav.navigate(ExploreBooksRoute(source, title, url))
                                        },
                                        searchContent = if (withSearch) {
                                            { active -> SearchScreen(active = active) }
                                        } else {
                                            null
                                        },
                                    )
                                }
                                composable<ExploreBooksRoute> { entry ->
                                    val route = entry.toRoute<ExploreBooksRoute>()
                                    val model = remember(entry) {
                                        ExploreBooksViewModel(
                                            fixture,
                                            parser,
                                            addToShelf,
                                            SavedStateHandle(
                                                mapOf(
                                                    "sourceUrl" to route.sourceUrl,
                                                    "title" to route.title,
                                                    "groupUrl" to route.groupUrl,
                                                ),
                                            ),
                                            prepareReading = prepareReading,
                                            privacy = privacy,
                                            favoritesStore = favorites,
                                        ).also { books += it }
                                    }
                                    DisposableEffect(model) { onDispose { model.viewModelScope.cancel() } }
                                    ExploreBooksScreen(onBack = { nav.popBackStack() }, viewModel = model)
                                }
                            }
                        }
                    }
                }
                try {
                    waitText("正常源")
                    action(server, home, books)
                } finally {
                    instrumentation.runOnMainSync {
                        home.viewModelScope.cancel()
                        books.forEach { it.viewModelScope.cancel() }
                    }
                }
            }
        }
    }

    private fun click(text: String) {
        val node = compose.onNodeWithText(text)
        if (!node.isDisplayed()) node.performScrollTo()
        node.performClick()
    }
    private fun waitText(text: String) {
        compose.waitUntil(15_000) { compose.onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty() }
        compose.onAllNodesWithText(text).onFirst().assertExists()
    }
    private fun screenshot(name: String) {
        val file = File(instrumentation.targetContext.cacheDir, "explore-$name.png")
        instrumentation.uiAutomation.takeScreenshot().let { bitmap ->
            file.outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
            bitmap.recycle()
        }
    }
}

private class ExploreFixtureServer : Closeable {
    private val socket = ServerSocket(0)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    val base = "http://127.0.0.1:${socket.localPort}"
    val requests = CopyOnWriteArrayList<String>()
    val slowStarted = AtomicBoolean(false)
    val releaseSlow = CompletableDeferred<Unit>()
    val failSecondPage = AtomicBoolean(true)
    val failFirstPage = AtomicBoolean(false)

    fun sources(): List<BookSource> {
        val normal = BookSource(
            url = "$base/source/normal",
            name = "正常源",
            group = "精选；常用",
            exploreUrl = """[
                {"title":"男生分类","style":{"layout_flexBasisPercent":1,"layout_wrapBefore":true}},
                {"title":"玄幻","icon":"bookmark",
                    "url":"/ok/list/{{page}}?q={{infoMap.get('关键词')||''}}&sort={{infoMap.get('排序')}}",
                    "style":{"layout_flexBasisPercent":0.25,"layout_flexGrow":1}},
                {"title":"都市","icon":"🌃","url":"/ok/list/{{page}}","style":{"layout_flexBasisPercent":0.25}},
                {"title":"仙侠","url":"/ok/list/{{page}}","style":{"layout_flexBasisPercent":0.25}},
                {"title":"历史","url":"/ok/list/{{page}}","style":{"layout_flexBasisPercent":0.25}},
                {"title":"关键词","type":"text","style":{"layout_flexBasisPercent":1}},
                {"title":"排序","type":"select","chars":["热门","最新"],"style":{"layout_flexBasisPercent":0.5}},
                {"title":"完结","type":"toggle","chars":["未完","已完"],"style":{"layout_flexBasisPercent":0.5}},
                {"title":"刷新次数","type":"button","action":"infoMap.put('count',String(Number(infoMap.get('count')||0)+1));java.refreshExplore();"},
                {"title":"次数","viewName":"'刷新次数：'+(infoMap.get('count')||'0')","style":{"layout_flexBasisPercent":1}}
            ]""",
            ruleSearch = BookSource.SearchRule("li", "a@text", ".author@text", "a@href", intro = "p@text"),
        )
        return listOf(
            normal,
            normal.copy(
                url = "$base/source/slow",
                name = "慢脚本源",
                type = io.shenread.core.model.book.BookType.IMAGE.sourceValue,
                group = "精选",
                exploreUrl = "@js:java.ajax('$base/helper')",
            ),
            normal.copy(
                url = "$base/source/network",
                name = "网络故障源",
                group = null,
                exploreUrl = "@js:java.ajax('$base/disconnect')",
            ),
        )
    }

    init {
        scope.launch {
            while (isActive) {
                val connection = runCatching { socket.accept() }.getOrNull() ?: break
                launch {
                    runCatching {
                        connection.use { client ->
                            val input = client.getInputStream().bufferedReader()
                            val path = input.readLine().orEmpty().substringAfter(' ').substringBefore(' ')
                            while (!input.readLine().isNullOrEmpty()) { /* consume headers */ }
                            requests += path
                            if (path == "/disconnect") return@use
                            if (path == "/helper") {
                                slowStarted.set(true)
                                releaseSlow.await()
                            }
                            val page = path.substringBefore('?').substringAfterLast('/').toIntOrNull() ?: 0
                            val status = when {
                                page == 1 && failFirstPage.get() -> "404 Not Found"
                                page == 2 && failSecondPage.get() -> "503 Service Unavailable"
                                else -> "200 OK"
                            }
                            val html = when {
                                path == "/helper" -> """[{"title":"慢源分类","url":"/ok/list/1"}]"""

                                page in 1..2 -> (1..12).joinToString("") { index ->
                                    val book = (page - 1) * 12 + index
                                    "<li><a href='/book/$book'>发现图书$book</a><span class='author'>作者</span><p>简介$book</p></li>"
                                }

                                else -> ""
                            }
                            val body = html.toByteArray()
                            val headers = "HTTP/1.1 $status\r\nContent-Type: text/html; charset=utf-8\r\n" +
                                "Content-Length: ${body.size}\r\nConnection: close\r\n\r\n"
                            client.getOutputStream().apply {
                                write(headers.toByteArray())
                                write(body)
                                flush()
                            }
                        }
                    }
                }
            }
        }
    }
    override fun close() {
        releaseSlow.complete(Unit)
        socket.close()
        scope.cancel()
    }
}

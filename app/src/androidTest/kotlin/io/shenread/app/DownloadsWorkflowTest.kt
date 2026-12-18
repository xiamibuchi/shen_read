package io.shenread.app

import android.graphics.Bitmap
import androidx.activity.compose.setContent
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.workDataOf
import dagger.hilt.EntryPoint
import dagger.hilt.InstallIn
import dagger.hilt.android.EntryPointAccessors
import dagger.hilt.android.testing.HiltAndroidRule
import dagger.hilt.android.testing.HiltAndroidTest
import dagger.hilt.components.SingletonComponent
import io.shenread.core.contracts.repository.BookRepository
import io.shenread.core.contracts.repository.ChapterRepository
import io.shenread.core.data.download.DownloadFiles
import io.shenread.core.database.ShenReadDatabase
import io.shenread.core.datastore.DownloadTaskStore
import io.shenread.core.designsystem.theme.ShenReadTheme
import io.shenread.core.model.book.Book
import io.shenread.core.model.book.BookChapter
import io.shenread.core.model.book.BookId
import io.shenread.feature.bookshelf.downloads.DownloadsScreen
import io.shenread.sync.work.BookDownloadQueue
import io.shenread.sync.work.DownloadBookWorker
import io.shenread.sync.work.DownloadState
import io.shenread.sync.work.FollowDownloadScopes
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import java.io.File
import java.util.concurrent.TimeUnit
import kotlin.math.ceil

@EntryPoint
@InstallIn(SingletonComponent::class)
interface DownloadsWorkflowDependencies {
    fun books(): BookRepository
    fun chapters(): ChapterRepository
    fun queue(): BookDownloadQueue
    fun taskStore(): DownloadTaskStore
    fun database(): ShenReadDatabase
}

@HiltAndroidTest
class DownloadsWorkflowTest {
    @get:Rule(order = 0)
    val hilt = HiltAndroidRule(this)

    @get:Rule(order = 1)
    val compose = createEmptyComposeRule()

    @Test fun filtersCanBeCombinedAndClearedWithoutResettingSort() {
        hilt.inject()
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        initializeTestWorkManager(context)
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            scenario.onActivity { it.setContent { ShenReadTheme { DownloadsScreen(onBack = {}) } } }
            val title = compose.onNodeWithText("下载管理").fetchSemanticsNode().boundsInRoot
            val actions = listOf("筛选", "排序", "更多操作").map {
                compose.onNodeWithContentDescription(it).fetchSemanticsNode().boundsInRoot
            }
            assertTrue(actions.all { it.left >= title.right && it.center.y in title.top..title.bottom })
            assertTrue(actions.zipWithNext().all { (first, second) -> first.right <= second.left })
            val image = compose.onRoot().captureToImage().asAndroidBitmap()
            val height = ceil(actions.maxOf { it.bottom }).toInt().coerceIn(1, image.height)
            val toolbar = Bitmap.createBitmap(image, 0, 0, image.width, height)
            File(context.getExternalFilesDir(null), "downloads-toolbar.png").outputStream().use {
                toolbar.compress(Bitmap.CompressFormat.PNG, 100, it)
            }
            compose.onNodeWithContentDescription("排序").performClick()
            compose.onNodeWithText("最新添加").assertIsSelected()
            click("已下载降序")
            compose.onNodeWithContentDescription("筛选").performClick()
            compose.onNodeWithText("文件").performScrollTo().performClick().assertIsSelected()
            compose.onNodeWithText("已完成").performScrollTo().performClick().assertIsSelected()
            compose.onNodeWithContentDescription("关闭筛选").performClick()
            compose.onNodeWithContentDescription("筛选")
                .assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, "已启用 2 组筛选"))
                .performClick()
            click("清除筛选")
            compose.onNodeWithText("全部").performScrollTo().assertIsSelected()
            compose.onNodeWithText("全部资源").performScrollTo().assertIsSelected()
            compose.onNodeWithContentDescription("关闭筛选").performClick()
            compose.onNodeWithContentDescription("排序")
                .assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, "已下载降序"))
                .performClick()
            compose.onNodeWithText("已下载降序").assertIsSelected()
        }
    }

    @Test fun pauseSurvivesRecreationResumeUsesCacheAndBatchCancelRetainsContent() = runBlocking {
        hilt.inject()
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        initializeTestWorkManager(context)
        val deps = EntryPointAccessors.fromApplication(context, DownloadsWorkflowDependencies::class.java)
        val manager = WorkManager.getInstance(context)
        val first = BookId("download-workflow-a")
        val second = BookId("download-workflow-b")
        val cachedSize = "已经缓存的章节正文，继续下载应当直接复用这份内容。".toByteArray(Charsets.UTF_8).size * 2
        try {
            for ((id, name) in listOf(first to "下载验收甲", second to "下载验收乙")) {
                deps.books().upsert(Book(id, name, "验收作者", "missing-source", null, null, 0, 2, null, null, 0))
                deps.chapters().cacheChapters(id, (0..1).map { BookChapter(id, it, "第${it + 1}章") })
                for (index in 0..1) deps.chapters().cacheContent(id, index, "已经缓存的章节正文，继续下载应当直接复用这份内容。")
                val delayed = delayedRequest(id)
                manager.enqueueUniqueWork(
                    DownloadBookWorker.uniqueWorkName(id.value),
                    ExistingWorkPolicy.REPLACE,
                    delayed,
                )
                    .result.get(10, TimeUnit.SECONDS)
            }
            ActivityScenario.launch(MainActivity::class.java).use { activity ->
                compose.onNodeWithContentDescription("更多操作").performClick()
                click("下载管理")
                waitText("下载验收甲")
                waitText("章节：已完成 0 / 共 2 章")
                waitText("已缓存：$cachedSize B · 总大小未知")
                waitText("速度：— · 剩余时间：等待下载")
                clickTaskAction("暂停下载：下载验收甲")
                waitText("已暂停")
                waitText("速度：— · 剩余时间：已暂停")
                val paused = deps.queue().tasks.first().first { it.bookUrl == first.value }
                assertEquals(DownloadState.PAUSED, paused.state)
                assertTrue(deps.taskStore().stopped.first().getValue(paused.id.toString()).paused)
                activity.recreate()
                waitText("已暂停")
                // A fresh coordinator also sees the durable pause record.
                assertEquals(
                    DownloadState.PAUSED,
                    BookDownloadQueue(manager, deps.taskStore(), FollowDownloadScopes(context), deps.chapters())
                        .tasks.first()
                        .first { it.bookUrl == first.value }.state,
                )
                clickTaskAction("继续下载：下载验收甲")
                compose.waitUntil(20_000) {
                    runBlocking {
                        deps.queue().tasks.first().first { it.bookUrl == first.value }.state == DownloadState.COMPLETED
                    }
                }
                waitText("已完成")
                waitText("章节：已完成 2 / 共 2 章")
                waitText("总大小：$cachedSize B（当前缓存）")
                assertNotNull(deps.chapters().getContent(first, 0))
                // Pause the other task so batch cancellation covers a durable paused task too.
                clickTaskAction("暂停下载：下载验收乙")
                waitText("已暂停")
                manager.enqueueUniqueWork(
                    DownloadBookWorker.uniqueWorkName(first.value),
                    ExistingWorkPolicy.KEEP,
                    delayedRequest(first),
                ).result.get(10, TimeUnit.SECONDS)
                waitText("等待下载（网络或系统调度）")
                compose.onNodeWithText("批量取消").assertDoesNotExist()
                compose.onNodeWithContentDescription("更多操作").performClick()
                click("多选")
                click("全选")
                waitText("已选 2 个任务")
                click("批量取消")
                click("确认取消")
                waitText("已取消")
                compose.waitUntil(20_000) {
                    runBlocking {
                        val current = deps.queue().tasks.first().filter {
                            it.bookUrl in setOf(first.value, second.value)
                        }
                        current.size == 2 && current.all { it.state == DownloadState.CANCELLED }
                    }
                }
                assertEquals(
                    DownloadState.CANCELLED,
                    deps.queue().tasks.first().first {
                        it.bookUrl == first.value
                    }.state,
                )
                assertEquals(
                    DownloadState.CANCELLED,
                    deps.queue().tasks.first().first {
                        it.bookUrl == second.value
                    }.state,
                )
                assertNotNull(deps.chapters().getContent(second, 0))
            }
        } finally {
            for (id in listOf(first, second)) {
                manager.cancelUniqueWork(DownloadBookWorker.uniqueWorkName(id.value)).result.get(10, TimeUnit.SECONDS)
                deps.books().remove(id)
            }
        }
    }

    private fun delayedRequest(id: BookId) = OneTimeWorkRequestBuilder<DownloadBookWorker>()
        .addTag(DownloadBookWorker.DOWNLOAD_TAG)
        .addTag("shelf-book:${id.value}")
        .addTag("shelf-start:${System.currentTimeMillis()}")
        .setInputData(workDataOf(DownloadBookWorker.KEY_BOOK_URL to id.value))
        .setInitialDelay(1, TimeUnit.DAYS).build()

    private fun waitText(text: String) {
        compose.waitUntil(20_000) {
            compose.onAllNodesWithText(text).fetchSemanticsNodes(atLeastOneRootRequired = false).isNotEmpty()
        }
    }
    private fun clickTaskAction(description: String) {
        compose.onNode(hasScrollToIndexAction()).performScrollToNode(hasContentDescription(description))
        compose.onNodeWithContentDescription(description).performClick()
    }

    private fun clickDeleteTask(title: String) {
        val action = hasContentDescription("删除下载任务：$title")
        compose.onNode(hasScrollToIndexAction()).performScrollToNode(action)
        compose.waitUntil(10_000) {
            compose.onAllNodes(action and isEnabled()).fetchSemanticsNodes(atLeastOneRootRequired = false).isNotEmpty()
        }
        compose.onNode(action and isEnabled()).performClick()
        waitText("删除下载任务？")
    }

    private fun click(text: String) {
        waitText(text)
        compose.onNodeWithText(text).performClick()
    }
}

package io.shenread.app

import android.net.Uri
import android.view.KeyEvent
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import dagger.hilt.android.EntryPointAccessors
import dagger.hilt.android.testing.HiltAndroidRule
import dagger.hilt.android.testing.HiltAndroidTest
import io.shenread.core.model.book.BookId
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import java.io.File

/** Exercise actual navigation and reader construction, not just substituted callbacks. */
@HiltAndroidTest
class BookshelfFolderNavigationWorkflowTest {
    @get:Rule(order = 0)
    val hilt = HiltAndroidRule(this)

    @get:Rule(order = 1)
    val compose = createEmptyComposeRule()

    @Test fun detailsAndBothReadingEntrancesReturnToTheOpenFolder() = runBlocking {
        hilt.inject()
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        initializeTestWorkManager(context)
        val deps = EntryPointAccessors.fromApplication(context, BookSearchWorkflowDependencies::class.java)
        val previousGroup = deps.groups().selectedGroup.first()
        val title = "文件夹导航${System.nanoTime()}"
        val source = File(context.cacheDir, "$title.txt").apply {
            writeText("第一章 返回文件夹\n" + "从文件夹进入详情和阅读后，应保留原文件夹。\n".repeat(80))
        }
        val group = deps.groups().create(title)
        var bookId: BookId? = null
        try {
            deps.groups().selectGroup(0)
            val id = deps.publications().commit(
                deps.publications().prepare(Uri.fromFile(source).toString()),
                null,
            ).bookId
            bookId = id
            deps.groups().moveBooks(listOf(id), group)
            ActivityScenario.launch(MainActivity::class.java).use { activity ->
                await(hasTestTag("shelf-folder:$group"))
                compose.onNodeWithTag("shelf-folder:$group").performClick()
                await(hasTestTag("folder-panel"))
                compose.onNodeWithContentDescription("管理$title").performClick()
                compose.onNodeWithText("图书详情").performClick()
                await(hasText("书籍详情"))
                assertEquals(group, deps.groups().selectedGroup.first())
                instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_BACK)
                await(hasTestTag("folder-panel"))
                compose.onNodeWithTag("folder-panel").assertIsDisplayed()

                compose.onNodeWithContentDescription("管理$title").performClick()
                compose.onNodeWithText("图书详情").performClick()
                await(hasText("书籍详情"))
                compose.onNodeWithText("开始阅读").performScrollTo().performClick()
                awaitReader()
                assertEquals(group, deps.groups().selectedGroup.first())
                instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_BACK)
                await(hasText("书籍详情"))
                instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_BACK)
                await(hasTestTag("folder-panel"))
                compose.onNodeWithTag("folder-panel").assertIsDisplayed()

                compose.onNode(hasTestTag("shelf-book:${id.value}") and hasAnyAncestor(isDialog())).performClick()
                awaitReader()
                assertEquals(group, deps.groups().selectedGroup.first())
                instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_BACK)
                await(hasTestTag("folder-panel"))
                compose.onNodeWithTag("folder-panel").assertIsDisplayed()
                activity.recreate()
                await(hasTestTag("folder-panel"))
                assertEquals(group, deps.groups().selectedGroup.first())
            }
        } finally {
            bookId?.let { deps.books().remove(it) }
            if (deps.groups().observeGroups().first().any { it.id == group }) deps.groups().delete(group)
            deps.groups().selectGroup(previousGroup)
            source.delete()
        }
    }

    private fun awaitReader() = await(hasTestTag("book-reader-text") or hasTestTag("text-continuous-ready"))

    private fun await(matcher: SemanticsMatcher) = compose.waitUntil(20_000) {
        compose.onAllNodes(matcher).fetchSemanticsNodes(atLeastOneRootRequired = false).isNotEmpty()
    }
}

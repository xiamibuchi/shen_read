package io.shenread.app

import android.graphics.Bitmap
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import dagger.hilt.android.EntryPointAccessors
import dagger.hilt.android.testing.HiltAndroidRule
import dagger.hilt.android.testing.HiltAndroidTest
import io.shenread.core.model.book.Book
import io.shenread.core.model.book.BookId
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import java.io.File

@HiltAndroidTest
class BookshelfUnifiedSelectionWorkflowTest {
    @get:Rule(order = 0)
    val hilt = HiltAndroidRule(this)

    @get:Rule(order = 1)
    val compose = createEmptyComposeRule()

    @Test fun selectionIsSharedAcrossFoldersWithScopedControlsAndOneExternalBottomBar(): Unit = runBlocking {
        hilt.inject()
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        initializeTestWorkManager(context)
        val deps = EntryPointAccessors.fromApplication(context, BookshelfWorkflowDependencies::class.java)
        val previous = deps.groups().selectedGroup.first()
        val list = deps.shelfSettings().listMode.first()
        val prefix = "统一选择${System.nanoTime()}"
        val group = deps.groups().create(prefix)
        val ids = listOf("a", "b", "root").map { BookId("$prefix-$it") }
        try {
            deps.groups().selectGroup(0)
            deps.shelfSettings().setListMode(false)
            ids.forEachIndexed { index, id ->
                deps.books().upsert(
                    Book(
                        id, "$prefix $index", "作者", "missing-fixture", null, null,
                        if (index < 2) group else 0, 0, null, null, 0,
                    ),
                )
            }
            ActivityScenario.launch(MainActivity::class.java).use {
                await(hasContentDescription("搜索书架"))
                compose.onNodeWithContentDescription("搜索书架").performClick()
                compose.onNodeWithTag("shelf-search").performTextInput(prefix)
                await(hasTestTag("shelf-book:${ids[2].value}"))
                rootBook(ids[2]).performTouchInput { longClick() }
                compose.onNodeWithContentDescription("选择$prefix 2", useUnmergedTree = true).assertIsOn()
                compose.onNodeWithTag("shelf-folder:$group").performClick()
                await(hasTestTag("folder-panel"))
                folderBook(ids[0]).performClick()
                assertSingleBottomBarOutsidePanel()
                compose.onNodeWithText("更多").performClick()
                compose.onNodeWithText("标记读完").assertIsDisplayed()
                InstrumentationRegistry.getInstrumentation().sendKeyDownUpSync(android.view.KeyEvent.KEYCODE_BACK)
                screenshot("unified-folder-partial.png")
                closeFolder()
                val checkbox = compose.onNodeWithContentDescription("选择分组$prefix", useUnmergedTree = true)
                checkbox.assert(
                    SemanticsMatcher.expectValue(
                        SemanticsProperties.ToggleableState,
                        ToggleableState.Indeterminate,
                    ),
                )
                screenshot("unified-root-partial.png")
                checkbox.performClick().assertIsOn()
                checkbox.performClick().assertIsOff()
                compose.onNodeWithContentDescription("选择$prefix 2", useUnmergedTree = true).assertIsOn()
                compose.onNodeWithTag("shelf-folder:$group").performClick()
                await(hasTestTag("folder-panel"))
                folderAction("全选").performClick()
                compose.onNodeWithContentDescription("选择$prefix 0", useUnmergedTree = true).assertIsOn()
                compose.onNodeWithContentDescription("选择$prefix 1", useUnmergedTree = true).assertIsOn()
                folderAction("反选").performClick()
                folderBook(ids[1]).performClick()
                folderBook(ids[0]).performClick()
                folderAction("区间").performClick()
                assertSingleBottomBarOutsidePanel()
                folderAction("取消").performClick()
                closeFolder()
                checkbox.assertIsOff()
                compose.onNodeWithContentDescription("选择$prefix 2", useUnmergedTree = true).assertIsOn()
            }
        } finally {
            deps.shelfManagement().deleteBooks(ids)
            if (deps.groups().observeGroups().first().any { it.id == group }) deps.groups().delete(group)
            deps.groups().selectGroup(previous)
            deps.shelfSettings().setListMode(list)
        }
    }

    private fun assertSingleBottomBarOutsidePanel() {
        compose.onAllNodesWithTag("shelf-global-batch-bar").assertCountEquals(1)
        val panel = compose.onNodeWithTag("folder-panel").fetchSemanticsNode().boundsInRoot
        val bar = compose.onNodeWithTag("shelf-global-batch-bar").fetchSemanticsNode().boundsInRoot
        assertTrue("The folder must leave the global bottom actions exposed", panel.bottom < bar.top)
        compose.onAllNodes(hasTestTag("shelf-global-batch-bar") and hasAnyAncestor(hasTestTag("folder-panel")))
            .assertCountEquals(0)
    }

    private fun screenshot(name: String) {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        instrumentation.uiAutomation.waitForIdle(250, 5_000)
        File(instrumentation.targetContext.getExternalFilesDir(null), name).outputStream().use {
            instrumentation.uiAutomation.takeScreenshot().compress(Bitmap.CompressFormat.PNG, 100, it)
        }
    }

    private fun closeFolder() {
        compose.onNodeWithTag("folder-dismiss-area").performTouchInput { click(Offset(2f, 2f)) }
        compose.waitUntil(10_000) { compose.onAllNodesWithTag("folder-panel").fetchSemanticsNodes().isEmpty() }
    }
    private fun folderAction(text: String) = compose.onNode(hasText(text) and hasAnyAncestor(isDialog()))
    private fun rootBook(id: BookId) = compose.onNode(
        hasTestTag("shelf-book:${id.value}") and hasAnyAncestor(hasTestTag("shelf-books")) and
            !hasAnyAncestor(isDialog()),
    )
    private fun folderBook(id: BookId) =
        compose.onNode(hasTestTag("shelf-book:${id.value}") and hasAnyAncestor(isDialog()))
    private fun await(matcher: SemanticsMatcher) = compose.waitUntil(15_000) {
        compose.onAllNodes(matcher).fetchSemanticsNodes(atLeastOneRootRequired = false).isNotEmpty()
    }
}

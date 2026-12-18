@file:Suppress("MagicNumber")

package io.shenread.app

import android.net.Uri
import android.view.View
import android.view.ViewGroup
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
import io.shenread.core.data.repository.BookCorrectionRepository
import io.shenread.core.model.book.*
import io.shenread.feature.reader.page.PaginatedTextView
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import java.io.File
import java.util.UUID
import java.util.zip.ZipFile

@EntryPoint
@InstallIn(SingletonComponent::class)
interface CorrectionWorkflowDependencies : EpubWorkflowDependencies {
    fun corrections(): BookCorrectionRepository
}

@HiltAndroidTest
class CorrectionWorkflowTest {
    @get:Rule(order = 0)
    val hilt = HiltAndroidRule(this)

    @get:Rule(order = 1)
    val compose = createEmptyComposeRule()

    @Test fun txtChapterEditorSavesReopensUndoesAndExports() = runBlocking {
        hilt.inject()
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        initializeTestWorkManager(context)
        val deps = EntryPointAccessors.fromApplication(context, CorrectionWorkflowDependencies::class.java)
        val title = "TXT精校-" + UUID.randomUUID()
        val original = "第一章 开始\n正文有错字，需要精校。😀\n第二章 后续\n后续正文"
        val source = File(context.cacheDir, "$title.txt").apply { writeText(original) }
        val exported = File(context.cacheDir, "$title-export.txt")
        val id = deps.publications().commit(
            deps.publications().prepare(Uri.fromFile(source).toString()),
            "UTF-8",
        ).bookId
        try {
            ActivityScenario.launch(MainActivity::class.java).use { activity ->
                waitText(title)
                compose.onNode(hasText(title) and hasClickAction()).performClick()
                openTxtMenu()
                click("编辑本章")
                waitText("保存并继续阅读")
                compose.onNode(hasSetTextAction()).performTextReplacement("第一章 开始\n正文已校正，需要精校。😀\n")
                click("保存并继续阅读")
                compose.waitUntil(20_000) { runBlocking { txt(deps, id).contains("正文已校正") } }
                waitEditorClosed()
                activity.recreate()
                openTxtMenu()
                click("撤销上次校订")
                compose.waitUntil(20_000) { runBlocking { txt(deps, id) == original } }
                deps.corrections().export(id, Uri.fromFile(exported).toString())
                assertEquals(original, exported.readText())
                compose.waitUntil(20_000) {
                    var restored = false
                    activity.onActivity { restored = findReader(it.window.decorView)?.text?.contains("错字") == true }
                    restored
                }
                // Deliver the native reader's completed selection and exercise its visible action bar.
                activity.onActivity { owner ->
                    val view = requireNotNull(findReader(owner.window.decorView))
                    val start = view.text.indexOf("错字")
                    view.onSelectionConfirmed?.invoke(start until start + 2)
                }
                click("修改")
                waitText("保存并继续阅读")
                compose.onNode(hasSetTextAction()).assertTextContains("错字").performTextReplacement("校正")
                click("保存并继续阅读")
                compose.waitUntil(20_000) { runBlocking { txt(deps, id) == original.replace("错字", "校正") } }
            }
        } finally {
            deps.books().remove(id)
            source.delete()
            exported.delete()
        }
    }

    @Test fun epubChapterEditorKeepsReadingResourceAndOriginalThenUndoAfterRecreation() = runBlocking {
        hilt.inject()
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        initializeTestWorkManager(context)
        val deps = EntryPointAccessors.fromApplication(context, CorrectionWorkflowDependencies::class.java)
        val title = "EPUB精校-" + UUID.randomUUID()
        val source = epubFixture(File(context.cacheDir, "$title.epub"), title)
        val original = source.readBytes()
        val exported = File(context.cacheDir, "$title-corrected.epub")
        val raw = File(context.cacheDir, "$title-original.epub")
        val id = deps.publications().commit(deps.publications().prepare(Uri.fromFile(source).toString()), null).bookId
        try {
            ActivityScenario.launch(MainActivity::class.java).use { activity ->
                waitText(title)
                compose.onNode(hasText(title) and hasClickAction()).performClick()
                compose.waitUntil(25_000) { runBlocking { deps.positions().position(id)?.epub != null } }
                click("目录")
                click("第二节锚点")
                compose.waitUntil(25_000) {
                    runBlocking {
                        val position = deps.positions().position(id)
                        position?.chapterIndex == 1 && (position.epub?.progression ?: 0.0) > 0.1
                    }
                }
                val before = deps.publications().epub(id)!!
                click("更多")
                click("编辑本章")
                waitText("保存并继续阅读")
                compose.onAllNodes(hasSetTextAction())[0].performTextReplacement("正文已精校")
                click("保存并继续阅读")
                compose.waitUntil(25_000) { runBlocking { deps.publications().epub(id)?.revision != before.revision } }
                waitEditorClosed()
                deps.corrections().export(id, Uri.fromFile(exported).toString())
                ZipFile(exported).use { zip ->
                    assertTrue(
                        zip.getInputStream(zip.getEntry("OEBPS/ch2.xhtml")).reader().readText().contains("正文已精校"),
                    )
                    assertNotNull(zip.getEntry("OEBPS/picture.png"))
                }
                deps.publications().exportOriginal(id, Uri.fromFile(raw).toString())
                assertArrayEquals(original, raw.readBytes())
                activity.recreate()
                compose.waitUntil(25_000) {
                    runBlocking {
                        val position = deps.positions().position(id)
                        position?.revision == deps.publications().epub(id)?.revision &&
                            position?.epub?.href == "OEBPS/ch2.xhtml" &&
                            (position.epub?.progression ?: 0.0) > 0.1
                    }
                }
                click("更多")
                click("撤销上次校订")
                compose.waitUntil(25_000) { runBlocking { deps.publications().epub(id)?.revision == before.revision } }
            }
        } finally {
            deps.books().remove(id)
            source.delete()
            exported.delete()
            raw.delete()
        }
    }

    private suspend fun txt(deps: CorrectionWorkflowDependencies, id: BookId): String {
        val revision = deps.positions().locateFraction(id, 0.0)!!.revision
        return deps.positions().textRange(id, revision, 0, deps.positions().length(id)!!)
    }

    private fun findReader(view: View): PaginatedTextView? {
        if (view is PaginatedTextView) return view
        if (view is ViewGroup) {
            for (index in 0 until view.childCount) {
                findReader(view.getChildAt(index))?.let { return it }
            }
        }
        return null
    }

    private fun openTxtMenu() {
        compose.waitUntil(20_000) {
            compose.onAllNodes(
                hasText("第一章 开始", substring = true) and hasClickAction(),
            ).fetchSemanticsNodes().isNotEmpty()
        }
        compose.onNode(hasText("第一章 开始", substring = true) and hasClickAction()).performTouchInput { longClick() }
        waitText("编辑本章")
    }

    private fun click(text: String) {
        waitText(text)
        compose.onNodeWithText(text).performClick()
    }

    private fun waitText(text: String) = compose.waitUntil(25_000) {
        compose.onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty()
    }

    private fun waitEditorClosed() = compose.waitUntil(25_000) {
        compose.onAllNodesWithText("保存并继续阅读").fetchSemanticsNodes().isEmpty()
    }
}

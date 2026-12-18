package io.shenread.app

import android.graphics.Rect
import android.net.Uri
import android.os.SystemClock
import android.text.Layout
import android.view.InputDevice
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import dagger.hilt.android.EntryPointAccessors
import dagger.hilt.android.testing.HiltAndroidRule
import dagger.hilt.android.testing.HiltAndroidTest
import io.shenread.core.model.book.BookId
import io.shenread.core.model.settings.ReaderColumnMode
import io.shenread.core.model.settings.ReaderPageTurnEffect
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import java.io.File
import java.util.UUID

/** Real cross-line long-press drag, including the Compose action-menu handoff after release. */
@HiltAndroidTest
class TextSelectionDragWorkflowTest {
    @get:Rule(order = 0)
    val hilt = HiltAndroidRule(this)

    @get:Rule(order = 1)
    val compose = createEmptyComposeRule()

    @Test fun pagedTextKeepsExpandedSelectionAfterRelease() = exercise(ReaderPageTurnEffect.COVER)

    @Test fun scrollingTextKeepsExpandedSelectionAfterRelease() = exercise(ReaderPageTurnEffect.SCROLL)

    private fun exercise(effect: ReaderPageTurnEffect) = runBlocking<Unit> {
        hilt.inject()
        wakeReaderTestDevice()
        val instrument = InstrumentationRegistry.getInstrumentation()
        val context = instrument.targetContext
        initializeTestWorkManager(context)
        val deps = EntryPointAccessors.fromApplication(context, BookSearchWorkflowDependencies::class.java)
        val speech = EntryPointAccessors.fromApplication(context, SpeechWorkflowDependencies::class.java)
        val originalSpeech = speech.speechSettings().settings.first()
        val abandoned = context.cacheDir.listFiles().orEmpty().filter {
            it.name.startsWith("TXT 拖选验收 ") && it.extension == "txt" &&
                it.inputStream().bufferedReader().use { reader -> reader.readLine().orEmpty().startsWith("第一章 选文") }
        }
        val shelf = deps.books().observeBookshelf().first()
        for (file in abandoned) {
            shelf.firstOrNull { it.name == file.nameWithoutExtension && it.isLocal }?.let { deps.books().remove(it.id) }
            file.delete()
        }
        val appearance = EntryPointAccessors.fromApplication(
            context,
            ReaderAppearanceWorkflowDependencies::class.java,
        ).settings()
        val original = appearance.settings.first()
        val group = deps.groups().selectedGroup.first()
        val title = "TXT 拖选验收 " + UUID.randomUUID().toString().take(6)
        val source = File(context.cacheDir, "$title.txt").apply {
            writeText(
                "第一章 选文 $title\n" + (1..20).joinToString("\n") {
                    "第 $it 段。" + "连续选择文字应在松手后保留，复制与其他选文操作仍可使用。".repeat(10)
                },
            )
        }
        var id: BookId? = null
        try {
            appearance.update(original.copy(pageTurnEffect = effect, columnMode = ReaderColumnMode.SINGLE))
            speech.speechSettings().update(
                io.shenread.core.model.settings.ReadAloudSettings("io.shenread.feature.reader.test", "fixture.zh"),
            )
            deps.groups().selectGroup(0)
            ActivityScenario.launch(MainActivity::class.java).use { scenario ->
                deps.imports().start(Uri.fromFile(source).toString())
                compose.waitUntil(20_000) {
                    runBlocking { deps.books().observeBookshelf().first().any { it.name == title } }
                }
                val book = deps.books().observeBookshelf().first().first { it.name == title }.id.also { id = it }
                compose.waitUntil(10_000) {
                    compose.onAllNodesWithTag("shelf-book:${book.value}").fetchSemanticsNodes().isNotEmpty()
                }
                compose.onNodeWithTag("shelf-book:${book.value}").performClick()
                compose.waitUntil(30_000) { runBlocking { deps.positions().position(book) != null } }
                compose.waitUntil(30_000) {
                    compose.onAllNodesWithTag("reader-loading").fetchSemanticsNodes().isEmpty()
                }
                compose.waitForIdle()
                var target: DragTarget? = null
                compose.waitUntil(30_000) {
                    scenario.onActivity {
                        target = if (it.window.decorView.hasWindowFocus()) dragTarget(it.window.decorView) else null
                    }
                    target != null
                }
                val drag = requireNotNull(target)
                var down = SystemClock.uptimeMillis()
                fun send(action: Int, x: Float, y: Float) {
                    val event = MotionEvent.obtain(down, SystemClock.uptimeMillis(), action, x, y, 0)
                        .apply { this.source = InputDevice.SOURCE_TOUCHSCREEN }
                    try {
                        instrument.sendPointerSync(event)
                    } finally {
                        event.recycle()
                    }
                }
                suspend fun selectAgain() {
                    down = SystemClock.uptimeMillis()
                    send(MotionEvent.ACTION_DOWN, drag.x1, drag.y1)
                    delay(android.view.ViewConfiguration.getLongPressTimeout().toLong() + 300)
                    for (step in 1..16) {
                        send(
                            MotionEvent.ACTION_MOVE,
                            drag.x1 + (drag.x2 - drag.x1) * step / 16,
                            drag.y1 + (drag.y2 - drag.y1) * step / 16,
                        )
                        delay(40)
                    }
                    send(MotionEvent.ACTION_UP, drag.x2, drag.y2)
                    compose.waitUntil(5_000) {
                        compose.onAllNodesWithTag("reader-selection-menu").fetchSemanticsNodes().isNotEmpty()
                    }
                }
                selectAgain()
                var selected: IntRange? = null
                scenario.onActivity { selected = selection(drag.view) }
                val expected = requireNotNull(selected) { "$effect 拖动松手后 TXT 选区已消失" }
                assertTrue("应选中多行文字：$expected", expected.last - expected.first > 8)
                repeat(20) {
                    delay(100)
                    scenario.onActivity { assertEquals("$effect TXT 选区不应自动清空", expected, selection(drag.view)) }
                }
                lateinit var handle: android.graphics.PointF
                scenario.onActivity {
                    @Suppress("UNCHECKED_CAST")
                    val handles = drag.view.javaClass.getDeclaredMethod(
                        "selectionHandleCenters",
                    ).invoke(drag.view) as List<android.graphics.PointF>
                    val origin = IntArray(2).also(drag.view::getLocationOnScreen)
                    handle = handles.last().let { android.graphics.PointF(it.x + origin[0], it.y + origin[1]) }
                }
                down = SystemClock.uptimeMillis()
                send(MotionEvent.ACTION_DOWN, handle.x, handle.y)
                for (step in 1..16) {
                    send(MotionEvent.ACTION_MOVE, handle.x, handle.y + step * 8f)
                    delay(30)
                }
                send(MotionEvent.ACTION_UP, handle.x, handle.y + 128f)
                scenario.onActivity { selected = selection(drag.view) }
                assertEquals("调整结束手柄应保留起点", expected.first, selected!!.first)
                assertTrue("松手后应能继续通过手柄扩大 TXT 选区：$expected -> $selected", selected!!.last > expected.last)
                compose.onNodeWithText("复制").assertExists()
                val file = File(context.filesDir, "text-selection/$effect.png").apply { parentFile?.mkdirs() }
                instrument.uiAutomation.takeScreenshot()?.let { bitmap ->
                    file.outputStream().use { bitmap.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it) }
                    bitmap.recycle()
                }
                listOf("复制", "全选", "开始朗读", "标注", "查词").forEach { compose.onNodeWithText(it).assertIsDisplayed() }
                var markedText = ""
                scenario.onActivity { markedText = text(drag.view).substring(selected!!.first, selected!!.last + 1) }
                compose.onNodeWithText("标注").performClick()
                val noteInput = compose.onNode(hasSetTextAction() and hasAnyAncestor(hasTestTag("highlight-editor")))
                noteInput.performTextInput("这段文字的阅读想法")
                compose.onNodeWithText("保存标注").performClick()
                compose.waitUntil(5_000) {
                    compose.onAllNodesWithTag("highlight-editor").fetchSemanticsNodes().isEmpty()
                }
                scenario.onActivity {
                    it.window.decorView.windowInsetsController?.hide(android.view.WindowInsets.Type.ime())
                }
                compose.waitForIdle()
                compose.waitUntil(5_000) { runBlocking { speech.highlights().getByBook(book).size == 1 } }
                val mark = speech.highlights().getByBook(book).single()
                val anchor = requireNotNull(mark.locator)
                assertEquals("这段文字的阅读想法", mark.note)
                assertEquals(
                    "TXT 标注应保存真实选文范围",
                    markedText,
                    deps.positions().textRange(book, anchor.revision, anchor.offset, requireNotNull(anchor.endOffset)),
                )
                selectAgain()
                compose.onNodeWithText("编辑标注").assertExists().performClick()
                compose.onNodeWithText("删除标注").assertExists()
                noteInput.performTextReplacement("选文中修改的想法")
                compose.onNodeWithText("保存标注").performClick()
                compose.waitUntil(5_000) {
                    compose.onAllNodesWithTag("highlight-editor").fetchSemanticsNodes().isEmpty()
                }
                scenario.onActivity {
                    it.window.decorView.windowInsetsController?.hide(android.view.WindowInsets.Type.ime())
                }
                compose.waitForIdle()
                assertEquals(mark.id, speech.highlights().getByBook(book).single().id)
                assertEquals("选文中修改的想法", speech.highlights().getByBook(book).single().note)
                selectAgain()
                compose.onNodeWithText("全选").performClick()
                compose.onNodeWithTag("reader-selection-menu").assertExists()
                compose.onNodeWithText("复制").performClick()
                val document = requireNotNull(deps.chapters().getContent(book, mark.chapterIndex))
                var copied = ""
                compose.waitUntil(5_000) {
                    scenario.onActivity {
                        copied = it.getSystemService(android.content.ClipboardManager::class.java)
                            .primaryClip?.getItemAt(0)?.text?.toString().orEmpty()
                    }
                    copied == document.text
                }
                assertEquals("全选后复制应覆盖当前整章正文", document.text, copied)
                selectAgain()
                compose.onNodeWithContentDescription("更多选文操作").performClick()
                compose.onNodeWithText("修改").assertExists()
                compose.onNodeWithText("分享").assertExists()
                compose.onNodeWithContentDescription("更多选文操作").performClick()
                scenario.onActivity { selected = selection(drag.view) }
                assertEquals("重新选中同一位置应保留起点", expected.first, selected!!.first)
                compose.onNodeWithText("开始朗读").performClick()
                compose.waitUntil(20_000) {
                    io.shenread.feature.reader.aloud.ReadAloudStateHolder.state.value.let {
                        it.isPlaying && !it.isLoading && it.bookId == book.value && it.locator != null
                    }
                }
                io.shenread.feature.reader.aloud.ReadAloudService.pause(context)
                compose.waitUntil(5_000) { io.shenread.feature.reader.aloud.ReadAloudStateHolder.state.value.isPaused }
                val spoken = requireNotNull(io.shenread.feature.reader.aloud.ReadAloudStateHolder.state.value.locator)
                assertEquals(mark.chapterIndex, spoken.chapterIndex)
                val expectedOffset = requireNotNull(anchor.offsetInChapter)
                assertTrue(
                    "TXT 菜单起读必须使用选区起点：$spoken，预期 $expectedOffset",
                    requireNotNull(spoken.offsetInChapter) in expectedOffset..expectedOffset + 4,
                )
                io.shenread.feature.reader.aloud.ReadAloudService.stop(context)
                compose.waitUntil(5_000) {
                    io.shenread.feature.reader.aloud.ReadAloudStateHolder.state.value.let {
                        !it.isPlaying &&
                            !it.isPaused
                    }
                }
                fun openAnnotations() {
                    val viewport = if (effect ==
                        ReaderPageTurnEffect.SCROLL
                    ) {
                        "text-continuous-ready"
                    } else {
                        "book-reader-text"
                    }
                    compose.onNodeWithTag(viewport).performTouchInput {
                        click(androidx.compose.ui.geometry.Offset(width * .5f, height * .4f))
                    }
                    compose.waitUntil(5_000) { compose.onAllNodesWithText("目录").fetchSemanticsNodes().isNotEmpty() }
                    compose.onNodeWithText("目录").performClick()
                    compose.onNodeWithTag("reader-navigation-tab-2").performClick()
                }
                openAnnotations()
                compose.onNodeWithText("编辑想法").performClick()
                noteInput.performTextReplacement("重新编辑后的阅读想法")
                compose.onNodeWithText("保存标注").performClick()
                compose.waitUntil(5_000) {
                    runBlocking {
                        speech.highlights().getByBook(book).single().note ==
                            "重新编辑后的阅读想法"
                    }
                }
                assertEquals(mark.locator, speech.highlights().getByBook(book).single().locator)
                compose.onNodeWithTag("reader-highlight-${mark.id}").assertIsDisplayed().performClick()
                compose.waitUntil(5_000) {
                    compose.onAllNodesWithTag("reader-toc-overlay").fetchSemanticsNodes().isEmpty()
                }
                openAnnotations()
                compose.onNodeWithTag("reader-highlight-remove-${mark.id}").performClick()
                compose.waitUntil(5_000) { runBlocking { speech.highlights().getByBook(book).isEmpty() } }
                scenario.onActivity { it.onBackPressedDispatcher.onBackPressed() }
            }
        } finally {
            io.shenread.feature.reader.aloud.ReadAloudService.stop(context)
            speech.speechSettings().update(originalSpeech)
            appearance.update(original)
            deps.groups().selectGroup(group)
            id?.let { deps.books().remove(it) }
            source.delete()
        }
    }

    private fun selection(view: View) = view.javaClass.getDeclaredField("selection").apply {
        isAccessible = true
    }.get(view) as? IntRange

    private fun text(view: View): String = view.javaClass.getDeclaredField(
        if (view.javaClass.simpleName == "PaginatedTextView") "text" else "content",
    ).apply { isAccessible = true }.get(view) as String

    private fun dragTarget(root: View): DragTarget? {
        for (view in views(root)) {
            if (view.javaClass.simpleName !in listOf("PaginatedTextView", "ContinuousTextBlockView") ||
                !view.isShown
            ) {
                continue
            }
            val rect = Rect()
            if (!view.getGlobalVisibleRect(rect) || rect.height() < 200) continue
            val layout =
                view.javaClass.getDeclaredField("layout").apply { isAccessible = true }.get(view) as? Layout ?: continue
            val origin = IntArray(2).also(view::getLocationOnScreen)
            val line = layout.getLineForVertical(
                (rect.top - origin[1] - view.paddingTop + rect.height() / 5).coerceAtLeast(0),
            )
            val last = (line + 2).coerceAtMost(layout.lineCount - 1)
            val y1 = origin[1] + view.paddingTop + layout.getLineBaseline(line) - layout.paint.textSize / 3
            val y2 = origin[1] + view.paddingTop + layout.getLineBaseline(last) - layout.paint.textSize / 3
            if (y2 >= rect.bottom) continue
            return DragTarget(
                view,
                origin[0] + view.paddingLeft + layout.width * .35f,
                y1,
                origin[0] + view.paddingLeft + layout.width * .7f,
                y2,
            )
        }
        return null
    }

    private fun views(view: View): Sequence<View> = sequence {
        yield(view)
        if (view is ViewGroup) for (i in 0 until view.childCount) yieldAll(views(view.getChildAt(i)))
    }
    private data class DragTarget(val view: View, val x1: Float, val y1: Float, val x2: Float, val y2: Float)
}

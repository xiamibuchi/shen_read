package io.shenread.app

import android.net.Uri
import android.os.SystemClock
import android.view.InputDevice
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.webkit.WebView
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
import io.shenread.core.data.translation.TranslationServiceSettingsStore
import io.shenread.core.model.book.BookId
import io.shenread.core.model.settings.ReaderColumnMode
import io.shenread.core.model.settings.ReaderPageTurnEffect
import io.shenread.core.model.translation.TranslationProviderKind
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.first
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import java.io.File
import java.util.UUID

@EntryPoint
@InstallIn(SingletonComponent::class)
interface EpubTranslationTestSettings {
    fun translationSettings(): TranslationServiceSettingsStore
}

/** Native long-press input, not JS-created selection or a directly invoked selection callback. */
@HiltAndroidTest
class EpubTextSelectionWorkflowTest {
    @get:Rule(order = 0)
    val hilt = HiltAndroidRule(this)

    @get:Rule(order = 1)
    val compose = createEmptyComposeRule()

    @Test fun pagedTextCanBeSelectedByLongPress() = exercise(ReaderPageTurnEffect.COVER)

    @Test fun scrollingTextCanBeSelectedByLongPress() = exercise(ReaderPageTurnEffect.SCROLL, verifyLookup = true)

    @Test fun pagedSelectionHandleKeepsExpandedRange() = exercise(ReaderPageTurnEffect.COVER, handles = true)

    @Test fun scrollingSelectionHandleKeepsExpandedRange() = exercise(ReaderPageTurnEffect.SCROLL, handles = true)

    @Test fun pagedAnnotationPersistsAndSpeechStartsAtTheRealSelection() =
        exercise(ReaderPageTurnEffect.COVER, actions = true)

    @Test fun scrollingAnnotationPersistsAndSpeechStartsAtTheRealSelection() =
        exercise(ReaderPageTurnEffect.SCROLL, actions = true)

    @Test fun pagedSelectAllCopiesTheWholeResource() = exercise(ReaderPageTurnEffect.COVER, selectAll = true)

    @Test fun scrollingSelectAllCopiesTheWholeResource() = exercise(ReaderPageTurnEffect.SCROLL, selectAll = true)

    @Test fun selectionTranslationFailureKeepsTheReaderAtTheSamePlace() =
        exercise(ReaderPageTurnEffect.SCROLL, verifyTranslation = true)

    private fun verifyDictionaryLookup(selected: String) {
        compose.onNodeWithText("查词").performClick()
        compose.waitUntil(30_000) {
            compose.onAllNodesWithTag("dictionary-popover").fetchSemanticsNodes().isNotEmpty() &&
                compose.onAllNodesWithText("正在查找本地词典…").fetchSemanticsNodes().isEmpty()
        }
        val panel = hasAnyAncestor(hasTestTag("dictionary-popover"))
        compose.onNode(hasText(selected.trim()) and panel).assertIsDisplayed()
        compose.onNode(hasText("本地词典读取失败") and panel).assertDoesNotExist()
    }

    private fun exercise(
        effect: ReaderPageTurnEffect,
        handles: Boolean = false,
        actions: Boolean = false,
        selectAll: Boolean = false,
        verifyTranslation: Boolean = false,
        verifyLookup: Boolean = false,
    ) = runBlocking<Unit> {
        hilt.inject()
        wakeReaderTestDevice()
        val instrument = InstrumentationRegistry.getInstrumentation()
        val context = instrument.targetContext
        initializeTestWorkManager(context)
        val deps = EntryPointAccessors.fromApplication(context, BookSearchWorkflowDependencies::class.java)
        val abandoned = context.cacheDir.listFiles().orEmpty().filter { file ->
            file.name.startsWith("EPUB 选文验收 ") && file.extension == "epub" && runCatching {
                java.util.zip.ZipFile(file).use { zip ->
                    zip.getInputStream(zip.getEntry("OEBPS/ch1.xhtml")).bufferedReader().use { reader ->
                        val prefix = CharArray(4096)
                        val size = reader.read(prefix)
                        size > 0 && String(prefix, 0, size).contains("这是用于验证字号变化和翻页后续读的正文。")
                    }
                }
            }.getOrDefault(false)
        }
        val shelf = deps.books().observeBookshelf().first()
        for (file in abandoned) {
            shelf.firstOrNull { it.isLocal && it.name == file.nameWithoutExtension }?.let { deps.books().remove(it.id) }
            file.delete()
        }
        val speechDeps = EntryPointAccessors.fromApplication(context, SpeechWorkflowDependencies::class.java)
        val originalSpeech = if (actions) speechDeps.speechSettings().settings.first() else null
        val settings = EntryPointAccessors.fromApplication(
            context,
            ReaderAppearanceWorkflowDependencies::class.java,
        ).settings()
        val original = settings.settings.first()
        val translationSettings = if (verifyTranslation) {
            EntryPointAccessors.fromApplication(context, EpubTranslationTestSettings::class.java).translationSettings()
        } else {
            null
        }
        val originalTranslation = translationSettings?.settings?.first()
        val group = deps.groups().selectedGroup.first()
        val title = "EPUB 选文验收 " + UUID.randomUUID().toString().take(6)
        val source = epubFixture(File(context.cacheDir, "$title.epub"), title)
        var id: BookId? = null
        try {
            originalTranslation?.let {
                translationSettings?.update(
                    it.copy(
                        provider = TranslationProviderKind.OPENAI_COMPATIBLE,
                        baseUrl = "http://127.0.0.1:1/v1",
                        apiKey = "local-epub-test",
                    ),
                )
            }
            settings.update(original.copy(pageTurnEffect = effect, columnMode = ReaderColumnMode.SINGLE))
            deps.groups().selectGroup(0)
            if (actions) {
                speechDeps.speechSettings().update(
                    io.shenread.core.model.settings.ReadAloudSettings("io.shenread.feature.reader.test", "fixture.zh"),
                )
            }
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
                compose.waitUntil(30_000) {
                    compose.onAllNodesWithTag("epub-reader-viewport").fetchSemanticsNodes().isNotEmpty()
                }
                compose.waitUntil(30_000) { runBlocking { deps.positions().position(book)?.epub != null } }
                compose.waitUntil(30_000) {
                    compose.onAllNodesWithTag("reader-loading").fetchSemanticsNodes().isEmpty()
                }
                if (actions) {
                    repeat(2) {
                        compose.onNodeWithTag("epub-reader-viewport").performTouchInput {
                            if (effect == ReaderPageTurnEffect.SCROLL) {
                                swipeUp()
                            } else {
                                swipe(
                                    androidx.compose.ui.geometry.Offset(width * .8f, height * .5f),
                                    androidx.compose.ui.geometry.Offset(width * .2f, height * .5f),
                                    400,
                                )
                            }
                        }
                        delay(500)
                    }
                }
                val (web, point) = visibleGlyph(scenario)
                var down = SystemClock.uptimeMillis()
                fun send(action: Int, x: Float = point.first, y: Float = point.second) {
                    val event = MotionEvent.obtain(down, SystemClock.uptimeMillis(), action, x, y, 0)
                        .apply { this.source = InputDevice.SOURCE_TOUCHSCREEN }
                    try {
                        instrument.sendPointerSync(event)
                    } finally {
                        event.recycle()
                    }
                }
                send(MotionEvent.ACTION_DOWN)
                delay(android.view.ViewConfiguration.getLongPressTimeout().toLong() + 300)
                val beforeDrag = javascript(scenario, web, "String(getSelection())")
                val target = if (actions) point else selectionTarget(scenario, web)
                val from = if (handles) {
                    send(MotionEvent.ACTION_UP)
                    delay(200)
                    val handle = selectionHandle(scenario, web)
                    down = SystemClock.uptimeMillis()
                    send(MotionEvent.ACTION_DOWN, handle.first, handle.second)
                    handle
                } else {
                    point
                }
                for (step in 1..if (actions) 0 else 16) {
                    send(
                        MotionEvent.ACTION_MOVE,
                        from.first + (target.first - from.first) * step / 16,
                        from.second + (target.second - from.second) * step / 16,
                    )
                    delay(40)
                }
                send(MotionEvent.ACTION_UP, target.first, target.second)
                var selected = ""
                try {
                    withTimeout(6_000) {
                        while (selected.isBlank()) {
                            selected = javascript(scenario, web, "window.getSelection().toString()")
                                .let { org.json.JSONTokener(it).nextValue() as? String }.orEmpty()
                            if (selected.isBlank()) delay(100)
                        }
                    }
                } catch (error: TimeoutCancellationException) {
                    val diagnostic =
                        javascript(
                            scenario,
                            web,
                            "JSON.stringify({selection:String(getSelection()),focus:document.hasFocus(),active:document.activeElement.tagName,select:getComputedStyle(document.querySelector('p')).webkitUserSelect})",
                        )
                    throw AssertionError("$effect 真实长按未选中文字：$diagnostic", error)
                } finally {
                    screenshot(effect.name)
                }
                assertTrue("应选中实际正文", selected.isNotBlank())
                compose.waitUntil(5_000) {
                    compose.onAllNodesWithTag("reader-selection-menu").fetchSemanticsNodes().isNotEmpty()
                }
                listOf("复制", "全选", "开始朗读", "标注", "查词").forEach { compose.onNodeWithText(it).assertIsDisplayed() }
                if (!actions) assertTrue("$effect 拖动后应扩大选区：初始=$beforeDrag，结果=$selected", selected.length > 8)
                repeat(20) {
                    delay(100)
                    val retained = javascript(scenario, web, "String(getSelection())")
                        .let { org.json.JSONTokener(it).nextValue() as? String }.orEmpty()
                    assertEquals("$effect 扩大选区后不应自行消失", selected, retained)
                }
                screenshot(effect.name)
                if (verifyLookup) {
                    verifyDictionaryLookup(selected)
                } else if (verifyTranslation) {
                    val scroll = "JSON.stringify([location.pathname,scrollX,scrollY])"
                    val originalScroll = javascript(scenario, web, scroll)
                    val failed = "翻译失败，请检查网络或翻译服务设置后重试。"
                    compose.onNodeWithText("翻译").assertDoesNotExist()
                    compose.onNodeWithText("查词").performClick()
                    val translate = compose.onNodeWithText("翻译").assertIsDisplayed()
                    screenshot("lookup-translation")
                    translate.performClick()
                    compose.waitUntil(10_000) { compose.onAllNodesWithText(failed).fetchSemanticsNodes().isNotEmpty() }
                    compose.onNodeWithText(selected.trim()).assertExists()
                    compose.onNodeWithText("重试").assertExists()
                    compose.onNodeWithText("关闭").performClick()
                    compose.onNodeWithTag("reader-selection-translation").assertDoesNotExist()
                    compose.onNodeWithTag("epub-reader-viewport").assertExists()
                    assertEquals(originalScroll, javascript(scenario, web, scroll))
                } else if (actions) {
                    val expectedOffset = JSONObject(
                        javascript(
                            scenario,
                            web,
                            "(()=>{const r=getSelection().getRangeAt(0)," +
                                "p=r.startContainer.parentElement.closest('p'),b=document.createRange();" +
                                "b.selectNodeContents(p);b.setEnd(r.startContainer,r.startOffset);" +
                                "return {offset:b.toString().length,selector:'#'+p.id," +
                                "inside:p.contains(r.startContainer)};})()",
                        ),
                    )
                    assertTrue(expectedOffset.getBoolean("inside"))
                    compose.onNodeWithText("标注").performClick()
                    compose.onNodeWithText("写下想法（可选）").performTextInput("这段文字的阅读想法")
                    compose.onNodeWithText("保存标注").performClick()
                    compose.waitUntil(5_000) {
                        compose.onAllNodesWithTag("highlight-editor").fetchSemanticsNodes().isEmpty()
                    }
                    scenario.onActivity {
                        it.window.decorView.windowInsetsController?.hide(android.view.WindowInsets.Type.ime())
                    }
                    compose.waitForIdle()
                    compose.waitUntil(5_000) { runBlocking { speechDeps.highlights().getByBook(book).size == 1 } }
                    val mark = speechDeps.highlights().getByBook(book).single()
                    assertEquals("这段文字的阅读想法", mark.note)
                    val expectedSelector = expectedOffset.getString("selector")
                    assertEquals(expectedSelector, mark.locator!!.epub!!.cssSelector)
                    assertEquals(expectedOffset.getInt("offset"), mark.locator!!.epub!!.textOffset)
                    waitDecoration(scenario, web, 1)
                    openAnnotations()
                    compose.onNodeWithTag("reader-highlight-${mark.id}").assertIsDisplayed().performClick()
                    compose.waitUntil(5_000) {
                        compose.onAllNodesWithTag("reader-toc-overlay").fetchSemanticsNodes().isEmpty()
                    }
                    scenario.onActivity { it.onBackPressedDispatcher.onBackPressed() }
                    compose.waitUntil(10_000) {
                        compose.onAllNodesWithTag("shelf-book:${book.value}").fetchSemanticsNodes().isNotEmpty()
                    }
                    compose.onNodeWithTag("shelf-book:${book.value}").performClick()
                    compose.waitUntil(30_000) {
                        compose.onAllNodesWithTag("epub-reader-viewport").fetchSemanticsNodes().isNotEmpty()
                    }
                    compose.waitUntil(30_000) {
                        compose.onAllNodesWithTag("reader-loading").fetchSemanticsNodes().isEmpty()
                    }
                    val (reopened, again) = visibleGlyph(scenario, expectedSelector, mark.locator!!.epub!!.textOffset)
                    waitDecoration(scenario, reopened, 1)
                    down = SystemClock.uptimeMillis()
                    send(MotionEvent.ACTION_DOWN, again.first, again.second)
                    delay(android.view.ViewConfiguration.getLongPressTimeout().toLong() + 300)
                    send(MotionEvent.ACTION_UP, again.first, again.second)
                    compose.waitUntil(5_000) {
                        compose.onAllNodesWithTag("reader-selection-menu").fetchSemanticsNodes().isNotEmpty()
                    }
                    val reselected = javascript(
                        scenario,
                        reopened,
                        "(()=>{const r=getSelection().getRangeAt(0),p=r.startContainer.parentElement.closest('p'),b=document.createRange();b.selectNodeContents(p);b.setEnd(r.startContainer,r.startOffset);return {selector:'#'+p.id,offset:b.toString().length,text:String(getSelection())};})()",
                    )
                    assertTrue(
                        "重新选中已有标注应显示编辑：保存=${mark.locator}，选中=$reselected",
                        compose.onAllNodesWithText("编辑标注").fetchSemanticsNodes().isNotEmpty(),
                    )
                    compose.onNodeWithText("编辑标注").performClick()
                    compose.onNodeWithText("删除标注").assertExists()
                    compose.onNodeWithText("写下想法（可选）").performTextReplacement("EPUB 选文内编辑")
                    compose.onNodeWithText("保存标注").performClick()
                    compose.waitUntil(5_000) {
                        compose.onAllNodesWithTag("highlight-editor").fetchSemanticsNodes().isEmpty()
                    }
                    scenario.onActivity {
                        it.window.decorView.windowInsetsController?.hide(android.view.WindowInsets.Type.ime())
                    }
                    compose.waitForIdle()
                    assertEquals(mark.id, speechDeps.highlights().getByBook(book).single().id)
                    assertEquals("EPUB 选文内编辑", speechDeps.highlights().getByBook(book).single().note)
                    down = SystemClock.uptimeMillis()
                    send(MotionEvent.ACTION_DOWN, again.first, again.second)
                    delay(android.view.ViewConfiguration.getLongPressTimeout().toLong() + 300)
                    send(MotionEvent.ACTION_UP, again.first, again.second)
                    compose.waitUntil(5_000) {
                        compose.onAllNodesWithTag("reader-selection-menu").fetchSemanticsNodes().isNotEmpty()
                    }
                    val expectedStart = JSONObject(
                        javascript(
                            scenario,
                            reopened,
                            "(()=>{const r=getSelection().getRangeAt(0);return {offset:r.startOffset,selector:r.startContainer.parentElement.closest('p').id};})()",
                        ),
                    )
                    assertEquals(expectedSelector, "#" + expectedStart.getString("selector"))
                    compose.onNodeWithText("开始朗读").performClick()
                    compose.waitUntil(20_000) {
                        io.shenread.feature.reader.aloud.ReadAloudStateHolder.state.value.let {
                            it.isPlaying &&
                                !it.isLoading &&
                                it.bookId == book.value
                        }
                    }
                    io.shenread.feature.reader.aloud.ReadAloudService.pause(context)
                    compose.waitUntil(5_000) {
                        io.shenread.feature.reader.aloud.ReadAloudStateHolder.state.value.isPaused
                    }
                    val spoken =
                        requireNotNull(io.shenread.feature.reader.aloud.ReadAloudStateHolder.state.value.locator?.epub)
                    assertEquals(expectedSelector, spoken.cssSelector)
                    assertTrue(
                        "起读位置应在刚选中的文字：$spoken，预期 $expectedStart",
                        spoken.textOffset!! in expectedStart.getInt("offset")..expectedStart.getInt("offset") + 4,
                    )
                    io.shenread.feature.reader.aloud.ReadAloudService.stop(context)
                    compose.waitUntil(5_000) {
                        io.shenread.feature.reader.aloud.ReadAloudStateHolder.state.value.let {
                            !it.isPlaying &&
                                !it.isPaused
                        }
                    }
                    val (deleteWeb, deletePoint) = visibleGlyph(
                        scenario,
                        expectedSelector,
                        mark.locator!!.epub!!.textOffset,
                    )
                    down = SystemClock.uptimeMillis()
                    send(MotionEvent.ACTION_DOWN, deletePoint.first, deletePoint.second)
                    delay(android.view.ViewConfiguration.getLongPressTimeout().toLong() + 300)
                    send(MotionEvent.ACTION_UP, deletePoint.first, deletePoint.second)
                    try {
                        compose.waitUntil(5_000) {
                            compose.onAllNodesWithText("编辑标注").fetchSemanticsNodes().isNotEmpty()
                        }
                    } catch (error: Throwable) {
                        throw AssertionError(
                            "听书停止后选中标注应可编辑：位置=$deletePoint，DOM=" + javascript(
                                scenario,
                                deleteWeb,
                                "(()=>{const s=getSelection();return {text:String(s),offset:s.anchorOffset,html:s.anchorNode?.parentElement?.outerHTML,scrollY};})()",
                            ),
                            error,
                        )
                    }
                    compose.onNodeWithText("编辑标注").performClick()
                    compose.onNodeWithText("删除标注").performClick()
                    compose.waitUntil(5_000) { runBlocking { speechDeps.highlights().getByBook(book).isEmpty() } }
                } else if (selectAll) {
                    compose.onNodeWithText("全选").performClick()
                    var coverage = JSONObject()
                    try {
                        withTimeout(5_000) {
                            do {
                                coverage = JSONObject(
                                    javascript(
                                        scenario,
                                        web,
                                        """
                                (()=>{const s=getSelection();if(!s.rangeCount)return {empty:true};const r=s.getRangeAt(0),a=document.createRange(),b=document.createRange();
                                a.selectNodeContents(document.body);a.setEnd(r.startContainer,r.startOffset);
                                b.selectNodeContents(document.body);b.setStart(r.endContainer,r.endOffset);
                                return {prefix:a.toString().trim().length,suffix:b.toString().trim().length,length:String(s).length};})()
                                        """.trimIndent(),
                                    ),
                                )
                                if (coverage.optInt("prefix", -1) != 0 || coverage.optInt("suffix", -1) != 0) delay(100)
                            } while (coverage.optInt("prefix", -1) != 0 || coverage.optInt("suffix", -1) != 0)
                        }
                    } catch (error: TimeoutCancellationException) {
                        throw AssertionError("EPUB 全选未覆盖章节首尾：$coverage", error)
                    }
                    val expectedText = org.json.JSONTokener(
                        javascript(scenario, web, "String(getSelection())"),
                    ).nextValue() as String
                    assertTrue("全选应包含整节而非原选词", expectedText.length > selected.length * 10)
                    repeat(20) {
                        delay(100)
                        assertTrue(
                            "EPUB 全选后不应缩回原词或丢失选区",
                            expectedText ==
                                org.json.JSONTokener(javascript(scenario, web, "String(getSelection())")).nextValue(),
                        )
                    }
                    compose.onNodeWithTag("reader-selection-menu").assertExists()
                    scenario.onActivity {
                        it.getSystemService(android.content.ClipboardManager::class.java).clearPrimaryClip()
                    }
                    compose.onNodeWithText("复制").performClick()
                    var copied = ""
                    compose.waitUntil(5_000) {
                        scenario.onActivity {
                            copied = it.getSystemService(android.content.ClipboardManager::class.java)
                                .primaryClip?.getItemAt(0)?.text?.toString().orEmpty()
                        }
                        copied.isNotEmpty()
                    }
                    assertTrue(
                        "EPUB 全选复制应与屏幕选文一致，保留段落分隔：选文 ${expectedText.length} 字，剪贴板 ${copied.length} 字",
                        expectedText == copied,
                    )
                    compose.onNodeWithTag("reader-selection-menu").assertDoesNotExist()
                    assertEquals("复制后应清空 EPUB 选区", "\"\"", javascript(scenario, web, "String(getSelection())"))
                } else {
                    compose.waitUntil(5_000) {
                        var present = false
                        scenario.onActivity { host -> present = hasSelectionMode(host.supportFragmentManager) }
                        present
                    }
                    scenario.onActivity { it.onBackPressedDispatcher.onBackPressed() }
                    withTimeout(5_000) {
                        while (javascript(scenario, web, "String(getSelection())") !=
                            "\"\""
                        ) {
                            delay(100)
                        }
                    }
                    compose.onNodeWithTag("epub-reader-viewport").assertExists()
                }
            }
        } finally {
            originalTranslation?.let { translationSettings?.update(it) }
            if (originalSpeech != null) {
                io.shenread.feature.reader.aloud.ReadAloudService.stop(context)
                speechDeps.speechSettings().update(originalSpeech)
            }
            settings.update(original)
            deps.groups().selectGroup(group)
            id?.let { deps.books().remove(it) }
            source.delete()
        }
    }

    private fun openAnnotations() {
        compose.onNodeWithTag("epub-reader-viewport").performTouchInput {
            click(androidx.compose.ui.geometry.Offset(width * .5f, height * .4f))
        }
        compose.waitUntil(5_000) { compose.onAllNodesWithText("目录").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithText("目录").performClick()
        compose.waitUntil(5_000) {
            compose.onAllNodesWithTag("reader-navigation-tab-2").fetchSemanticsNodes().isNotEmpty()
        }
        compose.onNodeWithTag("reader-navigation-tab-2").performClick()
    }

    private fun screenshot(name: String) {
        val instrument = InstrumentationRegistry.getInstrumentation()
        val file = File(instrument.targetContext.filesDir, "epub-selection/$name.png").apply { parentFile?.mkdirs() }
        instrument.uiAutomation.takeScreenshot()?.let { bitmap ->
            file.outputStream().use { bitmap.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it) }
            bitmap.recycle()
        }
    }

    private suspend fun waitDecoration(scenario: ActivityScenario<MainActivity>, web: WebView, expected: Int) {
        withTimeout(10_000) {
            while (javascript(scenario, web, "readium.getDecorations('shenread.annotations').items.length") !=
                expected.toString()
            ) {
                delay(100)
            }
        }
    }

    private suspend fun selectionHandle(scenario: ActivityScenario<MainActivity>, web: WebView): Pair<Float, Float> {
        val data = JSONObject(
            javascript(
                scenario,
                web,
                """
            (()=>{const s=getSelection(),r=s.getRangeAt(0),q=[...r.getClientRects()].at(-1);
              return {x:q.right+10,y:q.bottom+10,width:innerWidth};})()
                """.trimIndent(),
            ),
        )
        return screenPoint(scenario, web, data)
    }

    private suspend fun selectionTarget(scenario: ActivityScenario<MainActivity>, web: WebView): Pair<Float, Float> {
        val raw = javascript(
            scenario,
            web,
            """
            (()=>{const s=getSelection();if(!s.rangeCount)throw Error('没有起始选区');
              const n=s.focusNode;if(n.nodeType!==3)throw Error('不是正文文字');
              const i=Math.min(n.length-1,s.focusOffset+35),r=document.createRange();
              r.setStart(n,i);r.setEnd(n,i+1);const q=r.getBoundingClientRect();
              return {x:(q.left+q.right)/2,y:(q.top+q.bottom)/2,width:innerWidth};})()
            """.trimIndent(),
        )
        val data = JSONObject(raw)
        return screenPoint(scenario, web, data)
    }

    private suspend fun screenPoint(
        scenario: ActivityScenario<MainActivity>,
        web: WebView,
        data: JSONObject,
    ): Pair<Float, Float> {
        val point = CompletableDeferred<Pair<Float, Float>>()
        scenario.onActivity {
            val origin = IntArray(2).also(web::getLocationOnScreen)
            val scale = web.width / data.getDouble("width")
            point.complete(
                (origin[0] + data.getDouble("x") * scale).toFloat() to
                    (origin[1] + data.getDouble("y") * scale).toFloat(),
            )
        }
        return point.await()
    }

    private fun hasSelectionMode(manager: androidx.fragment.app.FragmentManager): Boolean =
        manager.fragments.any { fragment ->
            val selected = when (fragment.javaClass.simpleName) {
                "EpubFlowChapterFragment" -> fragment.javaClass.getDeclaredField("selection").apply {
                    isAccessible = true
                }.get(fragment) !=
                    null

                "EpubHostFragment" -> fragment.view?.let { view ->
                    view.javaClass.getDeclaredField("selectionActive").apply { isAccessible = true }.getBoolean(view)
                } == true

                else -> false
            }
            selected || hasSelectionMode(fragment.childFragmentManager)
        }

    private suspend fun javascript(scenario: ActivityScenario<MainActivity>, web: WebView, script: String): String {
        val result = CompletableDeferred<String>()
        scenario.onActivity { web.evaluateJavascript(script, result::complete) }
        return withTimeout(5_000) { result.await() }
    }

    private suspend fun visibleGlyph(
        scenario: ActivityScenario<MainActivity>,
        selector: String? = null,
        textOffset: Int? = null,
    ): Pair<WebView, Pair<Float, Float>> {
        var diagnostic = ""
        try {
            return withTimeout(15_000) {
                while (true) {
                    var candidates = emptyList<WebView>()
                    scenario.onActivity { host ->
                        candidates =
                            views(host.window.decorView).filterIsInstance<WebView>().filter { it.isShown }.toList()
                    }
                    for (web in candidates) {
                        val visible = android.graphics.Rect()
                        val origin = IntArray(2)
                        var shown = false
                        scenario.onActivity {
                            shown = web.getGlobalVisibleRect(visible)
                            web.getLocationOnScreen(origin)
                        }
                        if (!shown || visible.height() < 100) continue
                        // Continuous resources can be taller than the screen: use the clipped screen region.
                        val raw = javascript(
                            scenario,
                            web,
                            """
                        (()=>{const root=${if (selector == null) {
                                "document.body"
                            } else {
                                "document.querySelector(" + JSONObject.quote(
                                    selector,
                                ) + ")"
                            }};if(!root)return {};
                        const scale=${web.width}/innerWidth,lo=(${visible.top - origin[1]}+${if (selector == null) visible.height() * .2 else 1})/scale,
                        hi=(${visible.bottom - origin[1]}-${if (selector == null) visible.height() * .3 else 1})/scale;
                        const w=document.createTreeWalker(root,NodeFilter.SHOW_TEXT);let n,total=0;
                        while(n=w.nextNode()){const base=total;total+=n.length;if(!n.textContent.trim())continue;
                          for(let i=0;i<Math.min(n.length,10000);i++){if(!/[^\s]/.test(n.textContent[i]))continue;
                            if(${textOffset ?: -1}>=0&&base+i!==${textOffset ?: -1})continue;
                            const r=document.createRange();r.setStart(n,i);r.setEnd(n,i+1);const q=r.getBoundingClientRect();
                            if(q.width>2&&q.left>innerWidth*${if (textOffset == null) ".3" else "0"}&&q.right<innerWidth*${if (textOffset == null) ".7" else "1"}&&q.bottom>lo+4&&q.top<hi-4)
                              return {x:(q.left+q.right)/2,y:Math.max(lo+2,Math.min(hi-2,(q.top+q.bottom)/2)),width:innerWidth};}}
                        const q=root.getBoundingClientRect();return {diagnostic:{selector:${JSONObject.quote(
                                selector.orEmpty(),
                            )},top:q.top,bottom:q.bottom,left:q.left,right:q.right,lo,hi,scrollX,scrollY,width:innerWidth,height:innerHeight}};})()
                            """.trimIndent(),
                        )
                        val data = JSONObject(raw)
                        if (!data.has("width")) {
                            diagnostic = raw
                            continue
                        }
                        val scale = web.width / data.getDouble("width")
                        return@withTimeout web to
                            (
                                (origin[0] + data.getDouble("x") * scale).toFloat() to
                                    (origin[1] + data.getDouble("y") * scale).toFloat()
                                )
                    }
                    delay(100)
                }
                @Suppress("UNREACHABLE_CODE")
                error("No visible text")
            }
        } catch (error: TimeoutCancellationException) {
            throw AssertionError("未找到可触摸的正文 $selector：$diagnostic", error)
        }
    }

    private fun views(view: View): Sequence<View> = sequence {
        yield(view)
        if (view is ViewGroup) for (i in 0 until view.childCount) yieldAll(views(view.getChildAt(i)))
    }
}

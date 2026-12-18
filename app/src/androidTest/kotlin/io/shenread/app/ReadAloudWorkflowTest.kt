package io.shenread.app

import android.net.Uri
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
import io.shenread.core.data.repository.ReadAloudSettingsRepository
import io.shenread.core.datastore.AppearanceSettingsStore
import io.shenread.core.model.book.*
import io.shenread.core.model.settings.ReadAloudSettings
import io.shenread.feature.reader.aloud.ReadAloudService
import io.shenread.feature.reader.aloud.ReadAloudStateHolder
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import java.io.File
import java.util.UUID

@EntryPoint
@InstallIn(SingletonComponent::class)
interface SpeechWorkflowDependencies {
    fun speechSettings(): ReadAloudSettingsRepository
    fun bookmarks(): io.shenread.core.data.repository.BookmarkRepository
    fun highlights(): io.shenread.core.data.repository.HighlightRepository
    fun appearance(): AppearanceSettingsStore
}

/** Real service, real framework TTS callbacks (silent fixture engine), real reader and player UI. */
@HiltAndroidTest
class ReadAloudWorkflowTest {
    @get:Rule(order = 0)
    val hilt = HiltAndroidRule(this)

    @get:Rule(order = 1)
    val compose = createEmptyComposeRule()

    @Test fun epubSelectionAnchorPlayerVoicesPauseAndBackStop() =
        workflow(epub = true, mode = io.shenread.core.model.settings.ReaderPageTurnEffect.SCROLL)

    @Test fun epubPagedSpokenParagraphAndSelectionStayIndependent() =
        workflow(epub = true, mode = io.shenread.core.model.settings.ReaderPageTurnEffect.COVER)

    @Test fun textSelectionOffsetPlayerVoicesPauseAndBackStop() = workflow(epub = false)

    @Test fun textPlayerKeepsTransportVisibleInLandscape() = workflow(epub = false, landscape = true)

    @Test fun systemSpeechUsesTheSameTuckingPlaybackBubble() = runBlocking {
        hilt.inject()
        wakeReaderTestDevice()
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        initializeTestWorkManager(context)
        val deps = EntryPointAccessors.fromApplication(context, BookSearchWorkflowDependencies::class.java)
        val speechDeps = EntryPointAccessors.fromApplication(context, SpeechWorkflowDependencies::class.java)
        val settings = speechDeps.speechSettings()
        val dynamicColor = speechDeps.appearance().dynamicColor.first()
        val previous = settings.settings.first()
        val title = "贴边朗读验收 ${UUID.randomUUID().toString().take(4)}"
        val file = File(context.cacheDir, "$title.txt").apply {
            writeText("第一章 贴边朗读\n" + "后台朗读继续播放。这是一段用于测试的正文。\n".repeat(200))
        }
        var imported: BookId? = null
        try {
            settings.update(ReadAloudSettings())
            ActivityScenario.launch(MainActivity::class.java).use {
                deps.imports().start(Uri.fromFile(file).toString())
                compose.waitUntil(20_000) {
                    runBlocking { deps.books().observeBookshelf().first().any { book -> book.name == title } }
                }
                val id = deps.books().observeBookshelf().first().first { it.name == title }.id.also { imported = it }
                ReadAloudService.start(context, id.value, 0, 0)
                compose.waitUntil(15_000) { ReadAloudStateHolder.state.value.isPlaying }
                compose.waitUntil(10_000) {
                    val session = activePlaybackNotification(context, "read_aloud")
                    val metadata = session?.metadata
                    metadata?.description?.title?.toString() == title &&
                        metadata.description.subtitle?.toString()?.contains("贴边朗读") == true &&
                        metadata.description.iconBitmap.matchesPlaybackTheme(context, dynamicColor) &&
                        session?.playbackState?.customActions?.any { it.name.toString() == "停止朗读" } == true
                }
                val tucked = hasTestTag("playback-bubble") and SemanticsMatcher.expectValue(
                    androidx.compose.ui.semantics.SemanticsProperties.StateDescription,
                    "已贴边收起",
                )
                compose.waitUntil(10_000) { compose.onNode(tucked).isDisplayed() }
                compose.mainClock.advanceTimeBy(300)
                screenshot("speech-bubble-tucked")
                compose.onNode(tucked).performClick()
                compose.onNodeWithTag("playback-mini").assertIsDisplayed()
                compose.onNodeWithContentDescription("停止播放").performClick()
                compose.waitUntil(10_000) { !ReadAloudStateHolder.state.value.isPlaying }
                compose.onNodeWithTag("playback-bubble").assertDoesNotExist()
            }
        } finally {
            ReadAloudService.stop(context)
            settings.update(previous)
            imported?.let { deps.books().remove(it) }
            file.delete()
        }
    }

    private fun workflow(
        epub: Boolean,
        mode: io.shenread.core.model.settings.ReaderPageTurnEffect? = null,
        landscape: Boolean = false,
    ) = runBlocking<Unit> {
        hilt.inject()
        wakeReaderTestDevice()
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        initializeTestWorkManager(context)
        val deps = EntryPointAccessors.fromApplication(context, BookSearchWorkflowDependencies::class.java)
        val speechDeps = EntryPointAccessors.fromApplication(context, SpeechWorkflowDependencies::class.java)
        val speech = speechDeps.speechSettings()
        val original = speech.settings.first()
        val appearance = EntryPointAccessors.fromApplication(
            context,
            ReaderAppearanceWorkflowDependencies::class.java,
        ).settings()
        val originalAppearance = appearance.settings.first()
        val group = deps.groups().selectedGroup.first()
        val title = "听书验收 ${if (epub) "EPUB" else "TXT"} ${UUID.randomUUID().toString().take(4)}"
        val source = File(context.cacheDir, title + if (epub) ".epub" else ".txt")
        if (epub) epubFixture(source, title) else source.writeText("第一章 听书\n" + "正文试听。下一句话。继续听书验收。\n".repeat(200))
        var id: BookId? = null
        try {
            mode?.let { appearance.update(originalAppearance.copy(pageTurnEffect = it)) }
            speech.update(ReadAloudSettings("io.shenread.feature.reader.test", "fixture.zh"))
            deps.groups().selectGroup(0)
            ActivityScenario.launch(MainActivity::class.java).use { activity ->
                deps.imports().start(Uri.fromFile(source).toString())
                compose.waitUntil(20_000) {
                    runBlocking { deps.books().observeBookshelf().first().any { it.name == title } }
                }
                val book = deps.books().observeBookshelf().first().first { it.name == title }.id.also { id = it }
                waitTag("shelf-book:" + book.value)
                compose.onNodeWithTag("shelf-book:" + book.value).performClick()
                dismissSystemTutorial()
                val viewport = if (epub) "epub-reader-viewport" else "book-reader-text"
                if (epub) {
                    waitTag(viewport)
                } else {
                    compose.waitUntil(30_000) {
                        compose.onAllNodesWithTag(
                            viewport,
                        ).fetchSemanticsNodes(atLeastOneRootRequired = false).isNotEmpty() ||
                            compose.onAllNodesWithTag(
                                "text-continuous-ready",
                            ).fetchSemanticsNodes(atLeastOneRootRequired = false).isNotEmpty()
                    }
                }
                compose.waitUntil(30_000) { runBlocking { deps.positions().position(book) != null } }
                val beforeSpeechBody = if (epub ||
                    compose.onAllNodesWithTag(viewport).fetchSemanticsNodes().isNotEmpty()
                ) {
                    viewport
                } else {
                    "text-continuous-ready"
                }
                compose.onNodeWithTag(beforeSpeechBody).performTouchInput {
                    click(androidx.compose.ui.geometry.Offset(width * .5f, height * .4f))
                }
                compose.waitUntil(5_000) { compose.onAllNodesWithText("听书·自动").fetchSemanticsNodes().isNotEmpty() }
                compose.onNodeWithText("听书·自动").performClick()
                compose.onNodeWithText("听书").performClick()
                waitTag("read-aloud-player")
                if (!epub && !landscape) {
                    repeat(3) { compose.onNodeWithTag("read-aloud-content").performTouchInput { swipeUp() } }
                    compose.onNodeWithTag("read-aloud-engine").assertIsDisplayed().performTouchInput { click() }
                    compose.onNodeWithTag("read-aloud-drawer-done").performClick()
                }
                compose.onNodeWithTag("read-aloud-bookmarks").performScrollTo().performClick()
                compose.onNodeWithTag("read-aloud-bookmark-toggle").assertIsEnabled().performClick()
                compose.waitUntil(5_000) {
                    runBlocking { speechDeps.bookmarks().observeByBook(book).first().size == 1 }
                }
                compose.onNodeWithTag("read-aloud-bookmark-toggle").performClick()
                compose.waitUntil(5_000) {
                    runBlocking { speechDeps.bookmarks().observeByBook(book).first().isEmpty() }
                }
                InstrumentationRegistry.getInstrumentation().sendKeyDownUpSync(android.view.KeyEvent.KEYCODE_BACK)
                compose.onNodeWithTag("read-aloud-collapse").performClick()
                if (epub) {
                    ReadAloudService.startEpub(
                        context,
                        book.value,
                        0,
                        EpubLocation("OEBPS/ch1.xhtml", cssSelector = "#p15", highlight = "第 1 节，第 15 段。"),
                    )
                } else {
                    ReadAloudService.start(context, book.value, 0, 12)
                }
                try {
                    compose.waitUntil(20_000) {
                        ReadAloudStateHolder.state.value.let {
                            it.isPlaying && !it.isLoading &&
                                it.locator != null
                        }
                    }
                } catch (error: ComposeTimeoutException) {
                    throw AssertionError("朗读未启动：${ReadAloudStateHolder.state.value}", error)
                }
                val anchor = requireNotNull(ReadAloudStateHolder.state.value.locator)
                if (epub) {
                    assertEquals("epub-v1", anchor.resource)
                    assertTrue("应从选中的第 15 段开始：$anchor", anchor.epub!!.cssSelector.orEmpty().contains("p15"))
                    waitSpokenParagraph(activity, "p15")
                    waitVisibleSpeechHighlight()
                    screenshot("epub-spoken-${mode ?: originalAppearance.pageTurnEffect}")
                    ReadAloudService.startEpub(
                        context,
                        book.value,
                        0,
                        EpubLocation("OEBPS/ch1.xhtml", cssSelector = "#p16", highlight = "第 1 节，第 16 段。"),
                    )
                    waitSpokenParagraph(activity, "p16")
                } else {
                    assertTrue((anchor.offsetInChapter ?: anchor.offset) >= 12)
                }
                showSpeechPanel()
                screenshot(if (epub) "epub-mini" else "text-mini")
                compose.onNodeWithContentDescription("暂停朗读").performClick()
                compose.waitUntil(5_000) { ReadAloudStateHolder.state.value.isPaused }
                if (epub) {
                    waitSpokenParagraph(activity, "p16")
                    waitVisibleSpeechHighlight()
                }
                compose.onNodeWithText("朗读").performClick()
                waitTag("read-aloud-player")
                if (landscape) {
                    activity.onActivity {
                        it.requestedOrientation =
                            android.content.pm.ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE
                    }
                    compose.waitUntil(10_000) {
                        val bounds = compose.onAllNodesWithTag("read-aloud-player")
                            .fetchSemanticsNodes(atLeastOneRootRequired = false).firstOrNull()?.boundsInRoot
                        bounds != null && bounds.width > bounds.height
                    }
                    compose.onNodeWithTag("read-aloud-play").assertIsDisplayed()
                    screenshot("text-player-landscape")
                }
                screenshot(if (epub) "epub-player" else "text-player")
                compose.onNodeWithTag("read-aloud-play").performScrollTo()
                val playbackBounds = compose.onNodeWithTag("read-aloud-play").getUnclippedBoundsInRoot()
                val contentsBounds = compose.onNodeWithTag("read-aloud-contents").getUnclippedBoundsInRoot()
                val stopBounds = compose.onNodeWithTag("read-aloud-player-stop").getUnclippedBoundsInRoot()
                assertTrue(contentsBounds.left < playbackBounds.left && stopBounds.right > playbackBounds.right)
                assertTrue(
                    kotlin.math.abs(
                        (
                            contentsBounds.top.value + contentsBounds.bottom.value - playbackBounds.top.value -
                                playbackBounds.bottom.value
                            ) /
                            2,
                    ) <
                        2,
                )
                assertTrue(
                    kotlin.math.abs(
                        (
                            stopBounds.top.value + stopBounds.bottom.value - playbackBounds.top.value -
                                playbackBounds.bottom.value
                            ) /
                            2,
                    ) <
                        2,
                )
                val settingsBounds = compose.onNodeWithTag("read-aloud-settings").getUnclippedBoundsInRoot()
                assertTrue(settingsBounds.top > playbackBounds.bottom)
                compose.onNodeWithTag("read-aloud-play").performScrollTo().performClick()
                compose.waitUntil(10_000) {
                    ReadAloudStateHolder.state.value.isPlaying &&
                        !ReadAloudStateHolder.state.value.isLoading
                }
                assertEquals(playbackBounds, compose.onNodeWithTag("read-aloud-play").getUnclippedBoundsInRoot())
                compose.onNodeWithTag("read-aloud-play").performScrollTo().performClick()
                compose.waitUntil(5_000) { ReadAloudStateHolder.state.value.isPaused }
                assertEquals(playbackBounds, compose.onNodeWithTag("read-aloud-play").getUnclippedBoundsInRoot())
                compose.onNodeWithTag("read-aloud-timer").performScrollTo().performClick()
                waitTag("read-aloud-timer-drawer")
                compose.onNodeWithTag(
                    "read-aloud-timer-minutes",
                ).performSemanticsAction(androidx.compose.ui.semantics.SemanticsActions.SetProgress) {
                    it(15f)
                }
                screenshot(if (epub) "epub-timer" else "text-timer")
                compose.onNodeWithTag("read-aloud-timer-apply").performClick()
                compose.waitUntil(5_000) { ReadAloudStateHolder.state.value.sleepRemainingSeconds > 0 }
                compose.onNodeWithTag("read-aloud-timer").performScrollTo().performClick()
                compose.onNodeWithText("关闭定时").performClick()
                compose.waitUntil(5_000) { ReadAloudStateHolder.state.value.sleepRemainingSeconds == 0L }
                compose.onNodeWithTag("read-aloud-rate").performScrollTo().performClick()
                waitTag("read-aloud-rate-drawer")
                compose.onNodeWithTag(
                    "read-aloud-rate-slider",
                ).performSemanticsAction(androidx.compose.ui.semantics.SemanticsActions.SetProgress) {
                    it(1.2f)
                }
                compose.waitUntil(5_000) { runBlocking { speech.settings.first().rate == 1.2f } }
                assertTrue(ReadAloudStateHolder.state.value.isPaused)
                screenshot(if (epub) "epub-rate" else "text-rate")
                compose.onNodeWithTag("read-aloud-drawer-done").performClick()
                compose.onNodeWithTag("read-aloud-bookmarks").performScrollTo().performClick()
                waitTag("read-aloud-bookmarks-drawer")
                compose.onNodeWithTag("read-aloud-bookmark-toggle").performClick()
                compose.waitUntil(5_000) {
                    runBlocking { speechDeps.bookmarks().observeByBook(book).first().size == 1 }
                }
                compose.onNodeWithTag("read-aloud-bookmark-toggle").performClick()
                compose.waitUntil(5_000) {
                    runBlocking { speechDeps.bookmarks().observeByBook(book).first().isEmpty() }
                }
                compose.onNodeWithTag("read-aloud-bookmark-toggle").performClick()
                compose.waitUntil(5_000) {
                    runBlocking { speechDeps.bookmarks().observeByBook(book).first().size == 1 }
                }
                var savedMark = speechDeps.bookmarks().observeByBook(book).first().single()
                compose.onNodeWithTag("reader-bookmark-actions-${savedMark.id}").performClick()
                screenshot(if (epub) "epub-bookmark-more" else "text-bookmark-more")
                compose.onNodeWithText("编辑备注").performClick()
                compose.onNode(hasSetTextAction()).performTextInput("听书书签备注")
                compose.onNodeWithText("保存").performClick()
                compose.waitUntil(5_000) {
                    runBlocking {
                        speechDeps.bookmarks().observeByBook(book).first().single().note ==
                            "听书书签备注"
                    }
                }
                compose.onNodeWithTag("reader-bookmark-actions-${savedMark.id}").performClick()
                compose.onNodeWithText("删除书签").performClick()
                compose.waitUntil(5_000) {
                    runBlocking { speechDeps.bookmarks().observeByBook(book).first().isEmpty() }
                }
                compose.onNodeWithTag("read-aloud-bookmark-toggle").performClick()
                compose.waitUntil(5_000) {
                    runBlocking { speechDeps.bookmarks().observeByBook(book).first().size == 1 }
                }
                savedMark = speechDeps.bookmarks().observeByBook(book).first().single()
                screenshot(if (epub) "epub-bookmarks" else "text-bookmarks")
                compose.onNodeWithTag("read-aloud-bookmark-${savedMark.id}").performClick()
                compose.waitUntil(5_000) {
                    compose.onAllNodesWithTag("read-aloud-bookmarks-drawer").fetchSemanticsNodes().isEmpty()
                }
                assertTrue(ReadAloudStateHolder.state.value.isPaused)
                val beforeParagraph = requireNotNull(ReadAloudStateHolder.state.value.locator).offsetInChapter!!
                compose.onNodeWithTag("read-aloud-next-paragraph").performScrollTo().performClick()
                compose.waitUntil(10_000) {
                    (ReadAloudStateHolder.state.value.locator?.offsetInChapter ?: 0) >
                        beforeParagraph
                }
                assertTrue(ReadAloudStateHolder.state.value.isPaused)
                compose.onNodeWithTag("read-aloud-previous-paragraph").performScrollTo().performClick()
                compose.waitUntil(10_000) {
                    (ReadAloudStateHolder.state.value.locator?.offsetInChapter ?: Long.MAX_VALUE) <=
                        beforeParagraph
                }
                compose.onNodeWithTag("read-aloud-engine").performScrollTo().performClick()
                compose.onNodeWithText("跟随系统").assertIsDisplayed()
                compose.onNodeWithTag("read-aloud-drawer-done").performClick()
                compose.onNodeWithTag("read-aloud-refresh").performScrollTo().performClick()
                compose.waitUntil(20_000) {
                    compose.onAllNodesWithTag("read-aloud-voice").fetchSemanticsNodes().singleOrNull()
                        ?.config?.contains(androidx.compose.ui.semantics.SemanticsProperties.Disabled) == false
                }
                compose.onNodeWithTag("read-aloud-voice").performScrollTo().performClick()
                compose.onNodeWithText("选择音色").assertIsDisplayed()
                compose.onAllNodesWithText("fixture.zh", substring = true).onLast().performClick()
                assertTrue(ReadAloudStateHolder.state.value.isPaused)
                screenshot(if (epub) "epub-voice-settings" else "text-voice-settings")
                compose.onNodeWithTag("read-aloud-player-stop").performScrollTo().performClick()
                compose.waitUntil(10_000) { ReadAloudStateHolder.state.value.let { !it.isPlaying && !it.isPaused } }
                compose.onNodeWithTag("read-aloud-player").assertExists()
                compose.onNodeWithTag("read-aloud-play").performScrollTo().performClick()
                compose.waitUntil(10_000) {
                    ReadAloudStateHolder.state.value.isPlaying &&
                        !ReadAloudStateHolder.state.value.isLoading
                }
                compose.onNodeWithTag("read-aloud-play").performScrollTo().performClick()
                compose.waitUntil(5_000) { ReadAloudStateHolder.state.value.isPaused }
                compose.onNodeWithTag("read-aloud-original").performScrollTo().performClick()
                showSpeechPanel()
                compose.onNodeWithContentDescription("继续朗读").performClick()
                compose.waitUntil(10_000) { ReadAloudStateHolder.state.value.isPlaying }
                compose.onNodeWithContentDescription("收起控件").performClick()
                returnToShelf(beforeSpeechBody)
                waitTag("playback-bubble")
                assertTrue(
                    "Returning to the bookshelf must keep background speech",
                    ReadAloudStateHolder.state.value.isPlaying,
                )
                val tucked = hasTestTag("playback-bubble") and SemanticsMatcher.expectValue(
                    androidx.compose.ui.semantics.SemanticsProperties.StateDescription,
                    "已贴边收起",
                )
                compose.waitUntil(10_000) { compose.onNode(tucked).isDisplayed() }
                compose.onNode(tucked).performClick()
                waitTag("playback-mini")
                compose.onNode(
                    hasContentDescription("停止播放") and hasAnyAncestor(hasTestTag("playback-mini")),
                ).performClick()
                compose.waitUntil(10_000) { ReadAloudStateHolder.state.value.let { !it.isPlaying && !it.isPaused } }
                activity.onActivity { io.shenread.core.common.share.PendingReadAloud.post(book.value) }
                compose.waitUntil(30_000) {
                    compose.onAllNodesWithTag(viewport).fetchSemanticsNodes().isNotEmpty() ||
                        compose.onAllNodesWithTag("text-continuous-ready").fetchSemanticsNodes().isNotEmpty()
                }
                if (epub) waitSpokenParagraph(activity, null)
                if (epub) {
                    compose.onNodeWithTag(viewport).assertExists()
                } else {
                    assertTrue(
                        compose.onAllNodesWithTag(viewport).fetchSemanticsNodes().isNotEmpty() ||
                            compose.onAllNodesWithTag("text-continuous-ready").fetchSemanticsNodes().isNotEmpty(),
                    )
                }
                compose.onNodeWithTag("playback-bubble").assertDoesNotExist()
                screenshot(if (epub) "epub-stopped" else "text-stopped")
                val saved = requireNotNull(deps.positions().position(book))
                if (epub) assertNotNull(saved.epub)
                if (epub) {
                    ReadAloudService.startEpub(context, book.value, saved.chapterIndex, requireNotNull(saved.epub))
                } else {
                    ReadAloudService.start(
                        context,
                        book.value,
                        saved.chapterIndex,
                        saved.offsetInChapter ?: saved.offset,
                    )
                }
                compose.waitUntil(10_000) { ReadAloudStateHolder.state.value.isPlaying }
                val bodyTag = if (epub ||
                    compose.onAllNodesWithTag(viewport).fetchSemanticsNodes().isNotEmpty()
                ) {
                    viewport
                } else {
                    "text-continuous-ready"
                }
                returnToShelf(bodyTag)
                waitTag("playback-bubble")
                assertTrue("Toolbar back must keep background speech", ReadAloudStateHolder.state.value.isPlaying)
                compose.onNodeWithTag("playback-bubble").performClick()
                compose.onNode(
                    hasContentDescription("停止播放") and hasAnyAncestor(hasTestTag("playback-mini")),
                ).performClick()
                compose.waitUntil(10_000) { ReadAloudStateHolder.state.value.let { !it.isPlaying && !it.isPaused } }
                compose.onNodeWithTag(bodyTag).assertDoesNotExist()
            }
        } finally {
            ReadAloudService.stop(context)
            speech.update(original)
            appearance.update(originalAppearance)
            deps.groups().selectGroup(group)
            id?.let { deps.books().remove(it) }
            source.delete()
        }
    }

    /** DOM rectangles can precede the WebView compositor; require pixels on the actual screen. */
    private fun waitVisibleSpeechHighlight() = compose.waitUntil(10_000) {
        val bitmap = InstrumentationRegistry.getInstrumentation().uiAutomation.takeScreenshot()
            ?: return@waitUntil false
        try {
            var yellow = 0
            for (y in 0 until bitmap.height step 8) {
                for (x in 0 until bitmap.width step 8) {
                    val color = bitmap.getPixel(x, y)
                    val red = android.graphics.Color.red(color)
                    val green = android.graphics.Color.green(color)
                    val blue = android.graphics.Color.blue(color)
                    if (red - green > 5 && green - blue > 30) yellow++
                }
            }
            yellow > 30
        } finally {
            bitmap.recycle()
        }
    }

    private fun waitSpokenParagraph(activity: ActivityScenario<MainActivity>, expected: String?) {
        val matched = java.util.concurrent.atomic.AtomicBoolean(false)
        val diagnostic = java.util.concurrent.atomic.AtomicReference("无可见正文")
        try {
            compose.waitUntil(15_000) {
                activity.onActivity { host ->
                    fun views(view: android.view.View): Sequence<android.view.View> = sequence {
                        yield(view)
                        if (view is android.view.ViewGroup) {
                            for (i in 0 until view.childCount) {
                                yieldAll(
                                    views(view.getChildAt(i)),
                                )
                            }
                        }
                    }
                    views(host.window.decorView).filterIsInstance<android.webkit.WebView>()
                        .filter { it.isShown && it.getGlobalVisibleRect(android.graphics.Rect()) }.forEach { web ->
                            web.evaluateJavascript(
                                """
                                (()=>{if(!window.readium)return null;
                                const d=readium.getDecorations('shenread.speech.transient'),i=d.items[0];
                                const g=document.querySelector('[data-group="shenread.speech.transient"]');
                                return {count:d.items.length,selector:i?.decoration.locator.locations.cssSelector||'',
                                  boxes:g?g.querySelectorAll('[data-writing-mode]').length:0,selection:String(getSelection())};})()
                                """.trimIndent(),
                            ) { raw ->
                                diagnostic.set(raw)
                                runCatching {
                                    val state = org.json.JSONObject(raw)
                                    if (expected == null) {
                                        state.getInt("count") == 0
                                    } else {
                                        state.getInt("count") == 1 && state.getString("selector").contains(expected) &&
                                            state.getInt("boxes") > 1 && state.getString("selection").isEmpty()
                                    }
                                }.onSuccess { if (it) matched.set(true) }
                            }
                        }
                }
                matched.get()
            }
        } catch (error: ComposeTimeoutException) {
            throw AssertionError("朗读段落高亮 $expected 未就绪：${diagnostic.get()}", error)
        }
    }

    private fun showSpeechPanel() {
        waitTag("playback-bubble")
        compose.onNodeWithTag("playback-bubble").performClick()
        waitTag("playback-mini")
    }

    private fun returnToShelf(bodyTag: String) {
        val back = compose.onNodeWithContentDescription("返回书架", useUnmergedTree = true)
        if (!back.isDisplayed()) {
            compose.onNodeWithTag(bodyTag).performTouchInput {
                click(androidx.compose.ui.geometry.Offset(width * .42f, height * .4f))
            }
        }
        compose.waitUntil(10_000) { back.isDisplayed() }
        back.performClick()
    }

    private fun waitTag(tag: String) = compose.waitUntil(30_000) {
        compose.onAllNodesWithTag(tag).fetchSemanticsNodes(atLeastOneRootRequired = false).isNotEmpty()
    }
    private fun screenshot(name: String) {
        compose.waitForIdle()
        dismissSystemTutorial()
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        instrumentation.uiAutomation.takeScreenshot()?.let { bitmap ->
            val file = File(instrumentation.targetContext.filesDir, "speech-ui/$name.png").apply {
                parentFile?.mkdirs()
            }
            file.outputStream().use { bitmap.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it) }
            bitmap.recycle()
        }
    }

    private fun dismissSystemTutorial() {
        val automation = InstrumentationRegistry.getInstrumentation().uiAutomation
        val root = automation.rootInActiveWindow ?: return
        for (label in listOf("Got it", "知道了", "我知道了")) {
            root.findAccessibilityNodeInfosByText(
                label,
            ).firstOrNull()?.performAction(android.view.accessibility.AccessibilityNodeInfo.ACTION_CLICK)
        }
    }
}

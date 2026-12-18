package io.shenread.app

import android.net.Uri
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import dagger.hilt.android.EntryPointAccessors
import dagger.hilt.android.testing.HiltAndroidRule
import dagger.hilt.android.testing.HiltAndroidTest
import io.shenread.core.model.book.BookId
import io.shenread.core.model.settings.ReaderPageTurnEffect
import io.shenread.core.model.settings.ReaderScreenTimeout
import io.shenread.core.model.settings.ReaderSettings
import io.shenread.core.model.translation.TranslationProviderKind
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import java.io.File
import java.util.Collections
import java.util.UUID
import io.shenread.core.common.performance.ReaderPerformanceTrace as Perf

@HiltAndroidTest
class ReaderOpeningWorkflowTest {
    @get:Rule(order = 0)
    val hilt = HiltAndroidRule(this)

    @get:Rule(order = 1)
    val compose = createEmptyComposeRule()

    @Test fun txtSelectionTranslationFailureLeavesTheReaderOpen() = runBlocking<Unit> {
        hilt.inject()
        wakeReaderTestDevice()
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        initializeTestWorkManager(context)
        val deps = EntryPointAccessors.fromApplication(context, BookSearchWorkflowDependencies::class.java)
        val settings = EntryPointAccessors.fromApplication(context, ReaderAppearanceWorkflowDependencies::class.java)
            .settings()
        val translation = EntryPointAccessors.fromApplication(context, EpubTranslationTestSettings::class.java)
            .translationSettings()
        val prior = settings.settings.first()
        val priorTranslation = translation.settings.first()
        val group = deps.groups().selectedGroup.first()
        val title = "TXT 选文翻译 ${UUID.randomUUID().toString().take(6)}"
        val source = File(context.cacheDir, "$title.txt").apply {
            writeText("第一章\n\n" + "The reader needs a translation of this sentence. ".repeat(450))
        }
        var id: BookId? = null
        try {
            deps.groups().selectGroup(0)
            settings.update(prior.copy(pageTurnEffect = ReaderPageTurnEffect.COVER))
            translation.update(
                priorTranslation.copy(
                    provider = TranslationProviderKind.OPENAI_COMPATIBLE,
                    baseUrl = "http://127.0.0.1:1/v1",
                    apiKey = "local-txt-test",
                ),
            )
            ActivityScenario.launch(MainActivity::class.java).use {
                deps.imports().start(Uri.fromFile(source).toString())
                compose.waitUntil(30_000) {
                    runBlocking { deps.books().observeBookshelf().first().any { it.name == title } }
                }
                val book = deps.books().observeBookshelf().first().first { it.name == title }.id.also { id = it }
                val tag = "shelf-book:${book.value}"
                compose.waitUntil(15_000) { compose.onAllNodesWithTag(tag).fetchSemanticsNodes().isNotEmpty() }
                compose.onNodeWithTag(tag).performClick()
                val text = compose.onNodeWithTag("book-reader-text")
                compose.waitUntil(20_000) {
                    compose.onAllNodesWithTag("book-reader-text").fetchSemanticsNodes().isNotEmpty()
                }
                val bounds = text.fetchSemanticsNode().boundsInWindow
                val instrument = InstrumentationRegistry.getInstrumentation()
                val down = android.os.SystemClock.uptimeMillis()
                val x = bounds.left + bounds.width * .35f
                val y = bounds.top + bounds.height * .4f
                fun send(action: Int) {
                    val event = android.view.MotionEvent.obtain(
                        down,
                        android.os.SystemClock.uptimeMillis(),
                        action,
                        x,
                        y,
                        0,
                    )
                    try {
                        instrument.sendPointerSync(event)
                    } finally {
                        event.recycle()
                    }
                }
                send(android.view.MotionEvent.ACTION_DOWN)
                kotlinx.coroutines.delay(android.view.ViewConfiguration.getLongPressTimeout() + 250L)
                send(android.view.MotionEvent.ACTION_UP)
                compose.waitUntil(5_000) { compose.onAllNodesWithText("翻译").fetchSemanticsNodes().isNotEmpty() }
                compose.onNodeWithText("翻译").performClick()
                val failed = "翻译失败，请检查网络或翻译服务设置后重试。"
                compose.waitUntil(10_000) { compose.onAllNodesWithText(failed).fetchSemanticsNodes().isNotEmpty() }
                compose.onNodeWithText("重试").performClick()
                compose.waitUntil(10_000) { compose.onAllNodesWithText(failed).fetchSemanticsNodes().isNotEmpty() }
                compose.onNodeWithText("关闭").performClick()
                compose.onNodeWithTag("reader-selection-translation").assertDoesNotExist()
                text.assertIsDisplayed()
            }
        } finally {
            translation.update(priorTranslation)
            settings.update(prior)
            deps.groups().selectGroup(group)
            id?.let { deps.books().remove(it) }
            source.delete()
        }
    }

    @Test fun selectedGb18030TextImportsDirectlyWithReadableChinese() = runBlocking {
        hilt.inject()
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        initializeTestWorkManager(context)
        val deps = EntryPointAccessors.fromApplication(context, BookSearchWorkflowDependencies::class.java)
        val title = "自动编码导入-${UUID.randomUUID()}"
        val source = File(context.cacheDir, "$title.txt").apply {
            writeText("第一章 自动导入\n" + "这是一段自动识别编码的中文正文。".repeat(100), charset("GB18030"))
        }
        var id: BookId? = null
        try {
            deps.imports().start(Uri.fromFile(source).toString())
            kotlinx.coroutines.withTimeout(30_000) { deps.imports().state.first { !it.busy } }
            assertNull(deps.imports().state.value.error)
            assertNull(deps.imports().state.value.preview)
            id = deps.books().observeBookshelf().first().first { it.name == title }.id
            val chapters = deps.chapters().observeChapters(requireNotNull(id)).first()
            assertTrue(chapters.isNotEmpty())
            assertTrue(
                chapters.any {
                    deps.chapters().getContent(requireNotNull(id), it.index)?.text
                        ?.contains("这是一段自动识别编码的中文正文") == true
                },
            )
        } finally {
            deps.imports().cancel()
            id?.let { deps.books().remove(it) }
            source.delete()
        }
    }

    @Test fun automaticImportAndAllEpubModesBecomeInteractiveWithoutRehashing() = runBlocking {
        hilt.inject()
        wakeReaderTestDevice()
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        initializeTestWorkManager(context)
        val deps = EntryPointAccessors.fromApplication(context, BookSearchWorkflowDependencies::class.java)
        val settings = EntryPointAccessors.fromApplication(
            context,
            ReaderAppearanceWorkflowDependencies::class.java,
        ).settings()
        val original = settings.settings.first()
        val group = deps.groups().selectedGroup.first()
        val title = "打开与自动导入-${UUID.randomUUID()}"
        val source = epubFixture(File(context.cacheDir, "$title.epub"), title, paragraphCount = 100)
        val events = Collections.synchronizedList(mutableListOf<Perf.Event>())
        var id: BookId? = null
        try {
            deps.groups().selectGroup(0)
            settings.update(
                ReaderSettings(pageTurnEffect = ReaderPageTurnEffect.COVER, screenTimeout = ReaderScreenTimeout.ALWAYS),
            )
            ActivityScenario.launch(MainActivity::class.java).use { activity ->
                deps.imports().start(Uri.fromFile(source).toString())
                compose.waitUntil(30_000) { !deps.imports().state.value.busy }
                assertNull(deps.imports().state.value.error)
                assertNull("成功导入不能等待第二次确认", deps.imports().state.value.preview)
                id = deps.books().observeBookshelf().first().first { it.name == title }.id
                val tag = "shelf-book:" + requireNotNull(id).value
                Perf.sink = events::add
                for (effect in listOf(
                    ReaderPageTurnEffect.COVER,
                    ReaderPageTurnEffect.SLIDE,
                    ReaderPageTurnEffect.FADE,
                    ReaderPageTurnEffect.NONE,
                    ReaderPageTurnEffect.SCROLL,
                )) {
                    settings.update(ReaderSettings(pageTurnEffect = effect, screenTimeout = ReaderScreenTimeout.ALWAYS))
                    compose.waitUntil(15_000) {
                        runCatching {
                            compose.onNodeWithTag("shelf-books").performScrollToNode(hasTestTag(tag))
                        }.isSuccess
                    }
                    val start = android.os.SystemClock.elapsedRealtimeNanos()
                    compose.onNode(hasTestTag(tag) and hasAnyAncestor(hasTestTag("shelf-books"))).performClick()
                    compose.waitUntil(30_000) {
                        synchronized(events) {
                            events.any { it.name == "reader.interactive" && it.startNanos >= start }
                        }
                    }
                    compose.onNodeWithTag("reader-loading").assertDoesNotExist()
                    assertNotNull(deps.positions().position(requireNotNull(id))?.epub)
                    activity.onActivity { it.onBackPressedDispatcher.onBackPressed() }
                    compose.waitUntil(15_000) { compose.onAllNodesWithTag(tag).fetchSemanticsNodes().isNotEmpty() }
                }
                assertTrue(events.any { it.name == "publication.verify.hit" })
                assertFalse("正常打开不应重复计算全文件哈希", events.any { it.name == "publication.verify.sha256" })
                assertFalse("EPUB 不应初始化通用正文阅读器", events.any { it.name == "reader.text.init" })
                assertEquals(5, events.count { it.name == "reader.epub.init" })
            }
        } finally {
            Perf.sink = null
            deps.imports().cancel()
            id?.let { deps.books().remove(it) }
            settings.update(original)
            deps.groups().selectGroup(group)
            source.delete()
        }
    }

    @Test fun largeEpubRestoresDeepPositionAcrossBackgroundAndRepeatedOpens() = runBlocking {
        hilt.inject()
        wakeReaderTestDevice()
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        initializeTestWorkManager(context)
        val deps = EntryPointAccessors.fromApplication(context, BookSearchWorkflowDependencies::class.java)
        val settings = EntryPointAccessors.fromApplication(
            context,
            ReaderAppearanceWorkflowDependencies::class.java,
        ).settings()
        val previous = settings.settings.first()
        val group = deps.groups().selectedGroup.first()
        val source = epubFixture(
            File(context.cacheDir, "opening-deep-${UUID.randomUUID()}.epub"),
            "打开深层位置-${UUID.randomUUID()}",
            paragraphCount = 2000,
        )
        val events = Collections.synchronizedList(mutableListOf<Perf.Event>())
        val rounds = org.json.JSONArray()
        var id: BookId? = null
        try {
            deps.groups().selectGroup(0)
            val book = deps.publications().commit(
                deps.publications().prepare(Uri.fromFile(source).toString()),
                null,
            ).bookId
            id = book
            val original = requireNotNull(deps.publications().epub(book))
            val saved = io.shenread.core.model.book.ReadingLocator(
                original.revision,
                0,
                0,
                resource = "epub-v1",
                epub = io.shenread.core.model.book.EpubLocation(
                    "OEBPS/ch1.xhtml",
                    fragments = listOf("p1800"),
                    cssSelector = "#p1800",
                    progression = .9,
                ),
            )
            deps.positions().openPositionSession(book).also {
                it.record(saved)
                it.flush()
            }
            Perf.sink = events::add
            ActivityScenario.launch(MainActivity::class.java).use { activity ->
                val tag = "shelf-book:${book.value}"
                for (effect in listOf(ReaderPageTurnEffect.COVER, ReaderPageTurnEffect.SCROLL)) {
                    settings.update(ReaderSettings(pageTurnEffect = effect, screenTimeout = ReaderScreenTimeout.ALWAYS))
                    repeat(2) { round ->
                        compose.waitUntil(15_000) {
                            runCatching {
                                compose.onNodeWithTag("shelf-books").performScrollToNode(hasTestTag(tag))
                            }.isSuccess
                        }
                        val start = android.os.SystemClock.elapsedRealtimeNanos()
                        compose.onNodeWithTag(tag).performClick()
                        compose.waitUntil(30_000) {
                            synchronized(events) {
                                events.any {
                                    it.name == "reader.interactive" &&
                                        it.startNanos >= start
                                }
                            }
                        }
                        val interactive = synchronized(events) {
                            events.first {
                                it.name == "reader.interactive" &&
                                    it.startNanos >= start
                            }
                        }
                        rounds.put(
                            org.json.JSONObject().put("effect", effect.name).put("round", round)
                                .put("clickToInteractiveMs", (interactive.startNanos - start) / 1e6),
                        )
                        try {
                            compose.waitUntil(15_000) { largeEpubTargetVisible("p1800") }
                        } catch (error: Throwable) {
                            readerWorkflowFailureDiagnostics(activity, "opening-deep")
                            File(
                                context.cacheDir,
                                "opening-deep-position.txt",
                            ).writeText("requested=$saved\nactual=${deps.positions().position(book)}")
                            throw error
                        }
                        if (round == 0) {
                            val opens = synchronized(events) { events.count { it.name == "reader.open.request" } }
                            activity.moveToState(androidx.lifecycle.Lifecycle.State.CREATED)
                            android.os.SystemClock.sleep(6100)
                            activity.moveToState(androidx.lifecycle.Lifecycle.State.RESUMED)
                            compose.waitUntil(15_000) { largeEpubTargetVisible("p1800") }
                            assertEquals(
                                opens,
                                synchronized(events) {
                                    events.count { it.name == "reader.open.request" }
                                },
                            )
                        }
                        activity.onActivity { it.onBackPressedDispatcher.onBackPressed() }
                        compose.waitUntil(15_000) { compose.onAllNodesWithTag(tag).fetchSemanticsNodes().isNotEmpty() }
                        val position = requireNotNull(deps.positions().position(book)?.epub)
                        assertFalse(position.href.contains("_shenread_part="))
                    }
                }
                assertTrue(events.any { it.name == "epub.chunks.plan.hit" })
                assertTrue(events.any { it.name == "epub.metadata.cache.hit" })
                assertFalse(events.any { it.name == "reader.text.init" })
            }
        } finally {
            Perf.sink = null
            File(context.cacheDir, "reader-opening-optimized.json").writeText(
                org.json.JSONObject()
                    .put("rounds", rounds).put(
                        "events",
                        org.json.JSONArray(
                            synchronized(events) {
                                events.map {
                                    org.json.JSONObject().put(
                                        "stage",
                                        it.name,
                                    ).put("durationMs", it.durationNanos / 1e6)
                                }
                            },
                        ),
                    ).toString(2),
            )
            id?.let { deps.books().remove(it) }
            settings.update(previous)
            deps.groups().selectGroup(group)
            source.delete()
        }
    }
}

@file:Suppress("MagicNumber", "LongMethod")

package io.shenread.app

import android.net.Uri
import android.view.View
import android.view.ViewGroup
import android.webkit.WebView
import androidx.activity.BackEventCompat
import androidx.activity.compose.setContent
import androidx.compose.runtime.SideEffect
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.lifecycle.Lifecycle
import androidx.navigation.NavDestination.Companion.hasRoute
import androidx.navigation.NavHostController
import androidx.navigation.compose.rememberNavController
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import dagger.hilt.android.EntryPointAccessors
import dagger.hilt.android.testing.HiltAndroidRule
import dagger.hilt.android.testing.HiltAndroidTest
import io.shenread.app.navigation.ShenReadNavHost
import io.shenread.core.designsystem.theme.ShenReadTheme
import io.shenread.core.model.book.BookId
import io.shenread.core.model.settings.ReaderPageTurnEffect
import io.shenread.feature.bookshelf.navigation.BookshelfRoute
import io.shenread.feature.reader.navigation.navigateToReader
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

/** Uses a real publication and Android Fragment host, including the exit's intermediate frame. */
@HiltAndroidTest
class EpubExitWorkflowTest {
    @get:Rule(order = 0)
    val hilt = HiltAndroidRule(this)

    @get:Rule(order = 1)
    val compose = createEmptyComposeRule()
    private val instrumentation get() = InstrumentationRegistry.getInstrumentation()

    @Test fun pagedToolbarBackKeepsTheRealPageUntilItSlidesOffScreen() = verifyToolbarExit(ReaderPageTurnEffect.SLIDE)

    @Test fun continuousToolbarBackKeepsTheRealPageUntilItSlidesOffScreen() = verifyToolbarExit(
        ReaderPageTurnEffect.SCROLL,
    )

    private fun verifyToolbarExit(effect: ReaderPageTurnEffect) = withReaderSystemAnimations {
        withPublication(effect) { activity, nav, id ->
            openReader(activity, nav, id)
            val renderers = webViews(activity)
            showMenu(activity)
            compose.mainClock.autoAdvance = false
            compose.onNodeWithContentDescription("返回书架").performClick()
            compose.mainClock.advanceTimeBy(80)
            assertTrue(
                "Toolbar back did not pop the reader",
                nav.currentDestination?.hasRoute<BookshelfRoute>() == true,
            )
            val bounds = compose.onNodeWithTag("epub-reader-viewport").getUnclippedBoundsInRoot()
            assertTrue("Reader did not move right: $bounds", bounds.left.value > 0f)
            activity.onActivity {
                assertTrue(
                    "EPUB renderer disappeared during exit: " + renderers.map { view ->
                        "attached=${view.isAttachedToWindow},shown=${view.isShown},visibility=${view.visibility}"
                    },
                    renderers.any { view -> view.isAttachedToWindow && view.isShown },
                )
            }
            saveFrame(effect.name + "-toolbar-mid")
            compose.mainClock.advanceTimeBy(320)
            compose.mainClock.autoAdvance = true
            compose.onNodeWithTag("epub-reader-viewport").assertDoesNotExist()
            compose.onNodeWithTag("root-tab-0").assertExists()
            activity.onActivity { assertFalse("EPUB view leaked after exit", renderers.any { it.isAttachedToWindow }) }
        }
    }

    @Test fun pagedPredictiveBackCanCancelFromEitherEdgeAndThenComplete() = verifyPredictiveExit(
        ReaderPageTurnEffect.SLIDE,
    )

    @Test fun continuousPredictiveBackCanCancelFromEitherEdgeAndThenComplete() =
        verifyPredictiveExit(ReaderPageTurnEffect.SCROLL)

    @Test fun systemSideSwipesReturnWithoutOpeningReaderToolbar() {
        val originalMode = instrumentation.uiAutomation.executeShellCommand("settings get secure navigation_mode").use {
            android.os.ParcelFileDescriptor.AutoCloseInputStream(it).bufferedReader().readText().trim()
        }
        try {
            if (originalMode !=
                "2"
            ) {
                shell("cmd overlay enable-exclusive --category com.android.internal.systemui.navbar.gestural")
            }
            compose.waitUntil(5_000) {
                instrumentation.uiAutomation.executeShellCommand("settings get secure navigation_mode").use {
                    android.os.ParcelFileDescriptor.AutoCloseInputStream(it).bufferedReader().readText().trim() == "2"
                }
            }
            withPublication { activity, nav, id ->
                listOf(true, false).forEach { left ->
                    openReader(activity, nav, id)
                    compose.onNodeWithTag("reader-menu").assertDoesNotExist()
                    val metrics = instrumentation.targetContext.resources.displayMetrics
                    val from = if (left) 1 else metrics.widthPixels - 2
                    shell(
                        "input swipe $from ${metrics.heightPixels / 2} ${metrics.widthPixels / 2} ${metrics.heightPixels / 2} 350",
                    )
                    compose.waitUntil(10_000) { nav.currentDestination?.hasRoute<BookshelfRoute>() == true }
                    compose.onNodeWithTag("epub-reader-viewport").assertDoesNotExist()
                }
            }
        } finally {
            if (originalMode != "2") shell("cmd overlay disable com.android.internal.systemui.navbar.gestural")
        }
    }

    private fun verifyPredictiveExit(effect: ReaderPageTurnEffect) = withReaderSystemAnimations {
        withPublication(effect) { activity, nav, id ->
            openReader(activity, nav, id)
            val renderers = webViews(activity)
            compose.mainClock.autoAdvance = false
            listOf(BackEventCompat.EDGE_LEFT, BackEventCompat.EDGE_RIGHT).forEach { edge ->
                activity.onActivity { it.onBackPressedDispatcher.dispatchOnBackStarted(backEvent(0f, edge)) }
                compose.mainClock.advanceTimeBy(32)
                activity.onActivity { it.onBackPressedDispatcher.dispatchOnBackProgressed(backEvent(.5f, edge)) }
                compose.mainClock.advanceTimeBy(32)
                val bounds = compose.onNodeWithTag("epub-reader-viewport").getUnclippedBoundsInRoot()
                assertTrue("Predictive back did not slide the real EPUB right: $bounds", bounds.left.value > 0)
                activity.onActivity { assertTrue(renderers.any { view -> view.isAttachedToWindow && view.isShown }) }
                saveFrame(effect.name + "-gesture-$edge-mid")
                activity.onActivity { it.onBackPressedDispatcher.dispatchOnBackCancelled() }
                compose.mainClock.advanceTimeBy(400)
                assertEquals(
                    0f,
                    compose.onNodeWithTag("epub-reader-viewport").getUnclippedBoundsInRoot().left.value,
                    .01f,
                )
                activity.onActivity { assertTrue(renderers.any { view -> view.isAttachedToWindow && view.isShown }) }
            }
            activity.onActivity {
                it.onBackPressedDispatcher.dispatchOnBackStarted(backEvent(0f, BackEventCompat.EDGE_LEFT))
            }
            compose.mainClock.advanceTimeBy(32)
            activity.onActivity {
                it.onBackPressedDispatcher.dispatchOnBackProgressed(backEvent(.5f, BackEventCompat.EDGE_LEFT))
            }
            compose.mainClock.advanceTimeBy(32)
            activity.onActivity { it.onBackPressedDispatcher.onBackPressed() }
            compose.mainClock.advanceTimeBy(400)
            compose.mainClock.autoAdvance = true
            assertTrue(nav.currentDestination?.hasRoute<BookshelfRoute>() == true)
            compose.onNodeWithTag("epub-reader-viewport").assertDoesNotExist()
            activity.onActivity { assertFalse(renderers.any { view -> view.isAttachedToWindow }) }
        }
    }

    @Test fun toolbarBackStillWorksAfterClosingDirectoryAndSearch() = withReaderSystemAnimations {
        withPublication { activity, nav, id ->
            openReader(activity, nav, id)
            showMenu(activity)
            compose.onNodeWithText("目录").performClick()
            compose.onNodeWithTag("reader-navigation-tab-1").performClick()
            compose.onNodeWithTag("reader-toc-overlay").performTouchInput {
                click(androidx.compose.ui.geometry.Offset(width - 8f, centerY))
            }
            compose.waitUntil(10_000) { !hasTag("reader-toc-panel") }
            showMenu(activity)
            compose.onNodeWithTag("book-search-open").performClick()
            compose.onNodeWithTag("book-search-screen").assertExists()
            compose.onNodeWithText("关闭").performClick()
            compose.waitUntil(10_000) { !hasTag("book-search-screen") }
            showMenu(activity)
            compose.onNodeWithContentDescription("返回书架").performClick()
            compose.waitUntil(10_000) { nav.currentDestination?.hasRoute<BookshelfRoute>() == true }
            compose.onNodeWithTag("epub-reader-viewport").assertDoesNotExist()
        }
    }

    @Test fun renderingStillStopsWithTheActivityAndCanResumeBeforeReturning() = withReaderSystemAnimations {
        withPublication { activity, nav, id ->
            openReader(activity, nav, id)
            var taskId = -1
            activity.onActivity { taskId = it.taskId }
            shell("input keyevent KEYCODE_HOME")
            compose.waitUntil(10_000) {
                var stopped = false
                activity.onActivity { stopped = it.lifecycle.currentState == Lifecycle.State.CREATED }
                stopped
            }
            activity.onActivity { host ->
                val fragments = host.supportFragmentManager.fragments.filter {
                    it.javaClass.simpleName ==
                        "EpubHostFragment"
                }
                assertTrue(fragments.isNotEmpty())
                assertTrue(
                    "Renderer ignored Activity stop",
                    fragments.all {
                        it.lifecycle.currentState <=
                            Lifecycle.State.CREATED
                    },
                )
            }
            // Bring the same task forward; some tablet launchers do not resume it via ActivityInvoker.
            shell("am task focus $taskId")
            compose.waitUntil(10_000) {
                var resumed = false
                activity.onActivity { resumed = it.lifecycle.currentState == Lifecycle.State.RESUMED }
                resumed
            }
            compose.waitUntil(30_000) { hasWebText(activity) && inputReady(activity) }
            val renderers = webViews(activity)
            compose.runOnIdle { nav.popBackStack() }
            compose.waitForIdle()
            compose.onNodeWithTag("epub-reader-viewport").assertDoesNotExist()
            activity.onActivity { assertFalse(renderers.any { view -> view.isAttachedToWindow }) }
        }
    }

    private fun withPublication(
        effect: ReaderPageTurnEffect = ReaderPageTurnEffect.SLIDE,
        action: (ActivityScenario<MainActivity>, NavHostController, BookId) -> Unit,
    ) = runBlocking {
        wakeReaderTestDevice()
        hilt.inject()
        val context = instrumentation.targetContext
        initializeTestWorkManager(context)
        val deps = EntryPointAccessors.fromApplication(context, BookSearchWorkflowDependencies::class.java)
        val settings = EntryPointAccessors.fromApplication(context, EpubWorkflowDependencies::class.java).settings()
        val originalSettings = settings.settings.first()
        val group = deps.groups().selectedGroup.first()
        val title = "EPUB返回边界" + System.currentTimeMillis()
        val file = epubFixture(File(context.cacheDir, "$title.epub"), title)
        val id = deps.publications().commit(deps.publications().prepare(Uri.fromFile(file).toString()), null).bookId
        try {
            settings.update(originalSettings.copy(pageTurnEffect = effect))
            deps.groups().selectGroup(0)
            ActivityScenario.launch(MainActivity::class.java).use { activity ->
                lateinit var nav: NavHostController
                activity.onActivity { host ->
                    host.setContent {
                        ShenReadTheme {
                            val controller = rememberNavController()
                            SideEffect { nav = controller }
                            ShenReadNavHost(navController = controller)
                        }
                    }
                }
                compose.waitForIdle()
                action(activity, nav, id)
            }
        } finally {
            compose.mainClock.autoAdvance = true
            deps.books().remove(id)
            deps.groups().selectGroup(group)
            settings.update(originalSettings)
            file.delete()
        }
    }

    private fun saveFrame(name: String) {
        val file = File(instrumentation.targetContext.filesDir, "epub-exit-validation/$name.png")
        file.parentFile?.mkdirs()
        val bitmap = compose.onNodeWithTag("epub-reader-viewport").captureToImage().asAndroidBitmap()
        file.outputStream().use { bitmap.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it) }
        bitmap.recycle()
    }

    private fun backEvent(progress: Float, edge: Int) = BackEventCompat(0f, 100f, progress, edge)

    private fun shell(command: String) {
        instrumentation.uiAutomation.executeShellCommand(command).use { descriptor ->
            android.os.ParcelFileDescriptor.AutoCloseInputStream(descriptor).use { it.readBytes() }
        }
    }

    private fun openReader(activity: ActivityScenario<MainActivity>, nav: NavHostController, id: BookId) {
        compose.runOnIdle { nav.navigateToReader(id) }
        compose.waitUntil(30_000) { hasWebText(activity) }
        compose.waitUntil(15_000) { inputReady(activity) && !hasTag("reader-loading") }
        compose.waitForIdle()
    }

    private fun showMenu(activity: ActivityScenario<MainActivity>) {
        compose.waitUntil(15_000) { inputReady(activity) && !hasTag("reader-loading") }
        compose.onNodeWithTag("epub-reader-viewport").performTouchInput { click(center.copy(y = height * .75f)) }
        compose.waitUntil(10_000) { hasTag("reader-top-menu") }
    }

    private fun inputReady(activity: ActivityScenario<MainActivity>): Boolean {
        var ready = false
        activity.onActivity { host ->
            val paged = descendants(host.window.decorView).firstOrNull { it.javaClass.simpleName == "EpubPageTurnHost" }
            ready = host.window.decorView.hasWindowFocus() && (
                paged == null ||
                    paged.javaClass.getDeclaredField("layoutReady").apply { isAccessible = true }.getBoolean(paged)
                )
        }
        return ready
    }

    private fun hasTag(tag: String) = compose.onAllNodesWithTag(tag)
        .fetchSemanticsNodes(atLeastOneRootRequired = false).isNotEmpty()

    private fun hasWebText(activity: ActivityScenario<MainActivity>): Boolean {
        val loaded = AtomicBoolean(false)
        val callback = CountDownLatch(1)
        activity.onActivity { host ->
            val views = descendants(host.window.decorView).filterIsInstance<WebView>().filter { it.isShown }.toList()
            if (views.isEmpty()) callback.countDown()
            views.forEach {
                it.evaluateJavascript(
                    "document.readyState === 'complete' && document.body && " +
                        "document.body.innerText.length > 20 && " +
                        "!!document.getElementById('shenread-reader-appearance') && " +
                        "(!document.fonts || document.fonts.status === 'loaded')",
                ) { result ->
                    if (result == "true") {
                        loaded.set(true)
                        callback.countDown()
                    }
                }
            }
        }
        callback.await(2, TimeUnit.SECONDS)
        return loaded.get()
    }

    private fun webViews(activity: ActivityScenario<MainActivity>): List<WebView> {
        var result = emptyList<WebView>()
        activity.onActivity { host ->
            result = descendants(host.window.decorView).filterIsInstance<WebView>().filter { it.isShown }.toList()
        }
        return result
    }

    private fun descendants(view: View): Sequence<View> = sequence {
        yield(view)
        if (view is ViewGroup) repeat(view.childCount) { yieldAll(descendants(view.getChildAt(it))) }
    }
}

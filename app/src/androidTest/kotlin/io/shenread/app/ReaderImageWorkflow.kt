@file:Suppress("MagicNumber")

package io.shenread.app

import android.os.SystemClock
import android.view.MotionEvent
import android.view.ViewConfiguration
import android.view.inspector.WindowInspector
import android.webkit.WebView
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.test.*
import androidx.test.espresso.Espresso.pressBack
import androidx.test.platform.app.InstrumentationRegistry
import io.shenread.core.model.settings.ReaderPageTurnEffect
import io.shenread.core.model.settings.ReaderSettings
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.junit.Assert.*
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference

internal fun ContinuousReadingWorkflowTest.verifyEpubImages() = workflow("epub", createFixture = { file, title ->
    epubFixture(file, title, paragraphCount = 3000, wideImage = true)
}) { deps, id, settings, activity ->
    for (effect in listOf(ReaderPageTurnEffect.SCROLL, ReaderPageTurnEffect.COVER, ReaderPageTurnEffect.NONE)) {
        settings.update(ReaderSettings(pageTurnEffect = effect))
        waitEpubModeReady(activity, effect)
        compose.waitUntil(45_000) { imagePoint() != null }
        compose.waitUntil(15_000) { runBlocking { deps.positions().position(id) != null } }
        SystemClock.sleep(1000)
        val before = deps.positions().position(id)
        val count = imageWebViews().size
        verifyImageTapMenu()
        pressReaderImage()
        captureEpubFailureState(activity, "image-${effect.name}-pressed")
        compose.waitForReaderImage()
        compose.onNodeWithTag("reader-image-zoom").performTouchInput { doubleClick() }
        assertEquals("不得额外创建 WebView", count, imageWebViews().size)
        assertEquals(before, deps.positions().position(id))
        if (effect == ReaderPageTurnEffect.SCROLL) {
            activity.recreate()
            compose.waitUntil(30_000) {
                compose.onAllNodesWithTag("reader-image-viewer").fetchSemanticsNodes().isNotEmpty()
            }
        }
        pressBack()
        compose.waitUntil(15_000) { compose.onAllNodesWithTag("reader-image-viewer").fetchSemanticsNodes().isEmpty() }
        assertEquals(before?.epub, deps.positions().position(id)?.epub)
    }
}

internal fun ContinuousReadingWorkflowTest.verifyComicImages() = workflow("cbz") { deps, id, _, _ ->
    compose.waitUntil(30_000) { compose.onAllNodesWithContentDescription("第 1 页").fetchSemanticsNodes().isNotEmpty() }
    compose.waitUntil(15_000) { runBlocking { deps.positions().position(id) != null } }
    SystemClock.sleep(1000)
    val before = deps.positions().position(id)
    compose.onAllNodesWithContentDescription("第 1 页")[0].performTouchInput { longClick() }
    compose.waitForReaderImage()
    compose.onNodeWithTag("reader-image-zoom").performTouchInput {
        doubleClick()
        swipeLeft()
    }
    pressBack()
    assertEquals(before, deps.positions().position(id))
}

private fun ContinuousReadingWorkflowTest.verifyImageTapMenu() {
    val menu = "reader-menu"
    val viewport = compose.onNodeWithTag("epub-reader-viewport")
    val (x, y) = requireNotNull(imagePoint())
    tapImage(x, y)
    compose.waitUntil(5_000) { compose.onAllNodesWithTag(menu).fetchSemanticsNodes().isNotEmpty() }
    compose.onNodeWithTag("reader-image-viewer").assertDoesNotExist()
    compose.onNodeWithTag("reader-menu-dismiss").performClick()
    compose.waitUntil(5_000) { compose.onAllNodesWithTag(menu).fetchSemanticsNodes().isEmpty() }

    val (edgeX, edgeY) = requireNotNull(imagePoint(horizontalFraction = .85f))
    tapImage(edgeX, edgeY)
    SystemClock.sleep(65)
    tapImage(edgeX, edgeY)
    SystemClock.sleep(ViewConfiguration.getDoubleTapTimeout().toLong() + 100)
    compose.onNodeWithTag(menu).assertDoesNotExist()

    val bounds = viewport.fetchSemanticsNode().boundsInWindow
    val focus = Offset(x - bounds.left, y - bounds.top)
    viewport.performTouchInput {
        pinch(focus - Offset(18f, 0f), focus - Offset(55f, 0f), focus + Offset(18f, 0f), focus + Offset(55f, 0f))
    }
    SystemClock.sleep(ViewConfiguration.getDoubleTapTimeout().toLong() + 100)
    compose.onNodeWithTag(menu).assertDoesNotExist()
    compose.onNodeWithTag("reader-image-viewer").assertDoesNotExist()
}

internal fun androidx.compose.ui.test.junit4.ComposeTestRule.waitForReaderImage() {
    waitUntil(15_000) { onAllNodesWithTag("reader-image-ready").fetchSemanticsNodes().isNotEmpty() }
    onNodeWithTag("reader-image-viewer").assertExists()
}

private fun imageWebViews(): List<WebView> {
    val result = AtomicReference<List<WebView>>(emptyList())
    InstrumentationRegistry.getInstrumentation().runOnMainSync {
        result.set(WindowInspector.getGlobalWindowViews().flatMap { readerWorkflowWebViews(it).toList() })
    }
    return result.get()
}

private fun imagePoint(note: Boolean = false, horizontalFraction: Float = .5f): FloatArray? {
    val result = AtomicReference<FloatArray?>(null)
    val views = imageWebViews()
    val latch = CountDownLatch(views.size)
    InstrumentationRegistry.getInstrumentation().runOnMainSync {
        views.forEach { web ->
            val visible = android.graphics.Rect()
            if (!web.isShown || !web.getGlobalVisibleRect(visible) ||
                (web.tag == "shenread-epub-note") != note
            ) {
                latch.countDown()
                return@forEach
            }
            // Test-only geometry inspection. Production note Javascript remains disabled.
            val javascriptEnabled = web.settings.javaScriptEnabled
            if (note) web.settings.javaScriptEnabled = true
            val origin = IntArray(2).also(web::getLocationOnScreen)
            web.evaluateJavascript(
                "(function(){var e=document.querySelector('img');if(!e||!e.complete||!e.naturalWidth)return null;" +
                    "var r=e.getBoundingClientRect();if(r.bottom<=0||r.top>=innerHeight)return null;" +
                    "return [(Math.max(0,r.left)*(1-$horizontalFraction)+" +
                    "Math.min(innerWidth,r.right)*$horizontalFraction)/innerWidth," +
                    "(Math.max(0,r.top)+Math.min(innerHeight,r.bottom))/2/innerHeight];})()",
            ) { value ->
                if (note) web.settings.javaScriptEnabled = javascriptEnabled
                if (value.startsWith('[')) {
                    val point = JSONArray(value)
                    val x = origin[0] + point.getDouble(0).toFloat() * web.width
                    val y = origin[1] + point.getDouble(1).toFloat() * web.height
                    if (visible.contains(x.toInt(), y.toInt())) result.set(floatArrayOf(x, y))
                }
                latch.countDown()
            }
        }
    }
    latch.await(2, TimeUnit.SECONDS)
    return result.get()
}

internal fun pressReaderImage(note: Boolean = false) {
    val (x, y) = requireNotNull(imagePoint(note))
    tapImage(x, y, ViewConfiguration.getLongPressTimeout().toLong() + 200)
}

private fun tapImage(x: Float, y: Float, holdMillis: Long = 0) {
    val instrumentation = InstrumentationRegistry.getInstrumentation()
    val start = SystemClock.uptimeMillis()
    val down = MotionEvent.obtain(start, start, MotionEvent.ACTION_DOWN, x, y, 0)
    try {
        instrumentation.sendPointerSync(down)
    } finally {
        down.recycle()
    }
    if (holdMillis > 0) SystemClock.sleep(holdMillis)
    val up = MotionEvent.obtain(start, SystemClock.uptimeMillis(), MotionEvent.ACTION_UP, x, y, 0)
    try {
        instrumentation.sendPointerSync(up)
    } finally {
        up.recycle()
    }
}

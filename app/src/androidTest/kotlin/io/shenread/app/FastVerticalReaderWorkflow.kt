@file:Suppress("MagicNumber")

package io.shenread.app

import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Rect
import android.os.SystemClock
import android.view.InputDevice
import android.view.MotionEvent
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.test.platform.app.InstrumentationRegistry
import io.shenread.core.model.settings.ComicLayoutMode
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertTrue

/** Samples the composited screen without waiting for Compose or the WebView to become idle. */
internal fun ContinuousReadingWorkflowTest.verifyFastVerticalScrolling(format: String) = workflow(
    format,
    long = true,
    createFixture = if (format == "epub") {
        { file, title -> epubFixture(file, title, paragraphCount = 16) }
    } else {
        null
    },
) { deps, id, settings, _ ->
    if (format == "cbz") {
        settings.update(settings.settings.first().copy(comicLayout = ComicLayoutMode.CONTINUOUS_PAGES))
    }
    val tag = when (format) {
        "txt" -> "text-continuous-ready"
        "epub" -> "epub-continuous-ready"
        else -> "fixed-continuous-ready"
    }
    compose.waitUntil(25_000) { compose.onAllNodesWithTag(tag).fetchSemanticsNodes().isNotEmpty() }
    val bounds = compose.onNodeWithTag(tag).fetchSemanticsNode().boundsInWindow
    val origin = IntArray(2)
    onReaderMain { it.window.decorView.getLocationOnScreen(origin) }
    val area = Rect(
        origin[0] + bounds.left.toInt(),
        origin[1] + bounds.top.toInt(),
        origin[0] + bounds.right.toInt(),
        origin[1] + bounds.bottom.toInt(),
    )
    val images = format == "pdf" || format == "cbz"
    fun position(): Double = runBlocking {
        val locator = deps.positions().position(id)
        locator?.epub?.totalProgression ?: if (images) {
            (locator?.chapterIndex ?: 0) + (locator?.viewport?.y ?: 0f).toDouble()
        } else {
            (locator?.offset ?: 0L).toDouble()
        }
    }
    waitForPixels(area, images)
    val start = position()
    val forward = fastScrollAndSample(area, images, downToRead = true)
    compose.waitUntil(8_000) { position() > start }
    val end = position()
    val backward = fastScrollAndSample(area, images, downToRead = false)
    compose.waitUntil(8_000) { position() < end }
    android.util.Log.i(
        "FastReaderScroll",
        "$format: up=${forward}ms, down=${backward}ms, position=$start/$end/${position()}",
    )
}

private fun ContinuousReadingWorkflowTest.fastScrollAndSample(
    area: Rect,
    images: Boolean,
    downToRead: Boolean,
): List<Long> = List(3) {
    fastVerticalSwipe(area, downToRead) { compose.mainClock.advanceTimeByFrame() }
    waitForPixels(area, images)
}

private fun ContinuousReadingWorkflowTest.waitForPixels(area: Rect, images: Boolean): Long {
    val started = SystemClock.uptimeMillis()
    val automation = InstrumentationRegistry.getInstrumentation().uiAutomation
    do {
        // The test rule owns Compose frames; device screenshots alone do not advance that clock.
        compose.mainClock.advanceTimeByFrame()
        val screen = requireNotNull(automation.takeScreenshot())
        val pixels = if (screen.config == Bitmap.Config.HARDWARE) {
            screen.copy(Bitmap.Config.ARGB_8888, false)
        } else {
            screen
        }
        val content = try {
            requireNotNull(pixels).hasReaderPixels(area, images)
        } finally {
            if (pixels !== screen) pixels?.recycle()
            screen.recycle()
        }
        if (content) return SystemClock.uptimeMillis() - started
        SystemClock.sleep(30)
    } while (SystemClock.uptimeMillis() - started < 1_500)
    throw AssertionError("No reader content sampled after fast scroll")
}

private fun Bitmap.hasReaderPixels(area: Rect, images: Boolean): Boolean {
    var matching = 0
    for (row in 0 until 70) {
        val y = (area.top + area.height() * (.14f + row * .0105f)).toInt().coerceIn(0, height - 1)
        for (column in 0 until 75) {
            val x = (area.left + area.width() * (.2f + column * .008f)).toInt().coerceIn(0, width - 1)
            val value = getPixel(x, y)
            val red = Color.red(value)
            val green = Color.green(value)
            val blue = Color.blue(value)
            val detected = if (images) {
                maxOf(red, green, blue) - minOf(red, green, blue) > 130
            } else {
                maxOf(red, green, blue) < 100
            }
            if (detected && ++matching >= 24) return true
        }
    }
    return false
}

private fun fastVerticalSwipe(area: Rect, downToRead: Boolean, tick: () -> Unit) {
    val automation = InstrumentationRegistry.getInstrumentation().uiAutomation
    val top = area.top + area.height() * .23f
    val bottom = area.top + area.height() * .78f
    val start = if (downToRead) bottom else top
    val end = if (downToRead) top else bottom
    val down = SystemClock.uptimeMillis()
    for (step in 0..8) {
        SystemClock.sleep((down + step * 12L - SystemClock.uptimeMillis()).coerceAtLeast(0))
        val action = when (step) {
            0 -> MotionEvent.ACTION_DOWN
            8 -> MotionEvent.ACTION_UP
            else -> MotionEvent.ACTION_MOVE
        }
        val event = MotionEvent.obtain(
            down,
            SystemClock.uptimeMillis(),
            action,
            area.exactCenterX(),
            start + (end - start) * step / 8f,
            0,
        )
        event.source = InputDevice.SOURCE_TOUCHSCREEN
        try {
            assertTrue(automation.injectInputEvent(event, true))
            tick()
        } finally {
            event.recycle()
        }
    }
}

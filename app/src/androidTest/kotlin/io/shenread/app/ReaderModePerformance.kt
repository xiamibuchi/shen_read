@file:Suppress("MagicNumber")

package io.shenread.app

import android.os.SystemClock
import android.provider.Settings
import android.view.InputDevice
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.test.*
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import io.shenread.core.model.settings.ReaderPageTurnEffect
import io.shenread.core.model.settings.ReaderSettings
import org.json.JSONArray
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import java.io.File

/** Deliberately opt-in; normal workflow runs should never benchmark an emulator under build load. */
internal fun ContinuousReadingWorkflowTest.profileReaderMode(format: String) {
    assumeTrue(InstrumentationRegistry.getArguments().getString("readerPerformance") == "true")
    val instrumentation = InstrumentationRegistry.getInstrumentation()
    val scale = Settings.Global.getString(instrumentation.targetContext.contentResolver, "animator_duration_scale")
    fun shell(command: String) {
        instrumentation.uiAutomation.executeShellCommand(command).use { descriptor ->
            java.io.FileInputStream(descriptor.fileDescriptor).use { it.readBytes() }
        }
    }
    shell("settings put global animator_duration_scale 1")
    try {
        workflow(format, long = true) { _, id, settings, activity ->
            val samples = JSONArray()
            val report = File(instrumentation.targetContext.cacheDir, "reader-performance-" + format + ".json")
            for (mode in ReaderPageTurnEffect.entries) {
                settings.updateBook(id, ReaderSettings(pageTurnEffect = mode, pageTurnDurationMs = 250))
                waitProfileMode(format, mode, activity)
                performProfileTurn(format, mode, forward = true)
                SystemClock.sleep(600)
                performProfileTurn(format, mode, forward = false)
                SystemClock.sleep(600)
                val probe = ReaderFrameProbe(activity)
                try {
                    repeat(4) { turn ->
                        performProfileTurn(format, mode, forward = turn % 2 == 0)
                        SystemClock.sleep(600)
                        probe.sampleMemory()
                    }
                    samples.put(probe.finish(format, mode.name))
                } finally {
                    probe.close()
                }
                report.writeText(samples.toString(2))
            }
            assertTrue("没有采集到实际帧", (0 until samples.length()).all { samples.getJSONObject(it).getInt("frames") > 0 })
        }
    } finally {
        shell("settings put global animator_duration_scale " + scale)
    }
}

private fun ContinuousReadingWorkflowTest.performProfileTurn(
    format: String,
    mode: ReaderPageTurnEffect,
    forward: Boolean,
) {
    if (mode == ReaderPageTurnEffect.SCROLL) {
        realProfileSwipe(continuousProfileTag(format), forward)
    } else if (format == "txt") {
        compose.onNodeWithTag("book-reader-text").performTouchInput {
            click(Offset(width * if (forward) .9f else .1f, height * .5f))
        }
    } else {
        compose.onNodeWithText(if (forward) "下一页" else "上一页").performClick()
    }
}

/** Real elapsed input intervals; Compose's virtual gesture clock is unsuitable for frame timing. */
private fun ContinuousReadingWorkflowTest.realProfileSwipe(tag: String, forward: Boolean) {
    val rect = compose.onNodeWithTag(tag).fetchSemanticsNode().boundsInWindow
    val origin = IntArray(2)
    onReaderMain { it.window.decorView.getLocationOnScreen(origin) }
    val x = origin[0] + rect.center.x
    val start = origin[1] + rect.top + rect.height * if (forward) .8f else .2f
    val end = origin[1] + rect.top + rect.height * if (forward) .2f else .8f
    val instrumentation = InstrumentationRegistry.getInstrumentation()
    val down = SystemClock.uptimeMillis()
    fun send(action: Int, y: Float) {
        val event = MotionEvent.obtain(down, SystemClock.uptimeMillis(), action, x, y, 0)
        event.source = InputDevice.SOURCE_TOUCHSCREEN
        try {
            instrumentation.sendPointerSync(event)
        } finally {
            event.recycle()
        }
    }
    send(MotionEvent.ACTION_DOWN, start)
    try {
        for (step in 1..20) {
            SystemClock.sleep(17)
            send(MotionEvent.ACTION_MOVE, start + (end - start) * step / 20f)
        }
        send(MotionEvent.ACTION_UP, end)
    } catch (failure: Throwable) {
        send(MotionEvent.ACTION_CANCEL, end)
        throw failure
    }
}

private fun continuousProfileTag(format: String) = when (format) {
    "txt" -> "text-continuous-ready"
    "epub", "fixed" -> "epub-continuous-ready"
    else -> "fixed-continuous-ready"
}

private fun ContinuousReadingWorkflowTest.waitProfileMode(
    format: String,
    mode: ReaderPageTurnEffect,
    activity: ActivityScenario<MainActivity>,
) {
    compose.waitUntil(25_000) {
        if (mode == ReaderPageTurnEffect.SCROLL) {
            compose.onAllNodesWithTag(continuousProfileTag(format)).fetchSemanticsNodes().isNotEmpty()
        } else if (format in listOf("pdf", "cbz")) {
            compose.onAllNodesWithTag("fixed-continuous-ready").fetchSemanticsNodes().isEmpty() &&
                compose.onAllNodesWithText("下一页").fetchSemanticsNodes().isNotEmpty()
        } else {
            var done = false
            onReaderMain { host ->
                val name = if (format == "txt") "PaginatedTextView" else "EpubPageTurnHost"
                val view = profileDescendants(host.window.decorView).firstOrNull { it.javaClass.simpleName == name }
                done = if (view == null) {
                    false
                } else {
                    fun field(value: String) =
                        view.javaClass.getDeclaredField(value).apply { isAccessible = true }.get(view)
                    if (format == "txt") {
                        !(field("isPaginating") as Boolean) &&
                            (field("style") as io.shenread.feature.reader.page.ReaderStyle).pageTurnEffect == mode
                    } else {
                        field("layoutReady") == true && (field("settings") as ReaderSettings).pageTurnEffect == mode
                    }
                }
            }
            done
        }
    }
}

private fun profileDescendants(view: View): Sequence<View> = sequence {
    yield(view)
    if (view is ViewGroup) for (at in 0 until view.childCount) yieldAll(profileDescendants(view.getChildAt(at)))
}

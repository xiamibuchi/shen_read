package io.shenread.feature.reader.page

import android.text.StaticLayout
import android.view.View
import androidx.test.platform.app.InstrumentationRegistry
import io.shenread.core.model.settings.ReaderPageTurnEffect
import org.junit.Assert.*
import org.junit.Test

class ContinuousTextBlockViewTest {
    private val instrumentation get() = InstrumentationRegistry.getInstrumentation()

    @Test fun interactionPaintAndHighlightsKeepLayoutButWidthTextAndFontReflow() {
        val text = "连续滚动正文，验证布局缓存、选文和原始字符位置。".repeat(80)
        var style = ReaderStyle(pageTurnEffect = ReaderPageTurnEffect.SCROLL)
        lateinit var view: ContinuousTextBlockView
        onMain {
            view = ContinuousTextBlockView(instrumentation.targetContext)
            view.bind(text, style)
            measure(view, 400)
        }
        try {
            awaitReady(view)
            val initial = layout(view)
            val top = onMainValue { view.topAtOffset(200) }
            style = style.copy(pageTurnDurationMs = 500, tapSlopPx = 30f, columns = 2)
            onMain { view.bind(text, style) }
            assertSame(initial, layout(view))
            style = style.copy(textColorArgb = 0xff345678.toInt())
            onMain {
                view.bind(text, style)
                view.highlights = listOf(HighlightOverlay(0..10, 0x66ff0000))
            }
            assertSame(initial, layout(view))
            assertEquals(style.textColorArgb, layout(view).paint.color)
            assertEquals(top, onMainValue { view.topAtOffset(200) })
            onMain { measure(view, 300) }
            awaitReady(view)
            val narrow = layout(view)
            assertNotSame(initial, narrow)
            assertEquals(300, narrow.width)
            style = style.copy(textSizeSp = 28f)
            onMain { view.bind(text, style) }
            awaitReady(view)
            val large = layout(view)
            assertNotSame(narrow, large)
            assertTrue(large.height > narrow.height)
            onMain { view.bind("短正文", style) }
            awaitReady(view)
            assertEquals("短正文", layout(view).text.toString())
        } finally {
            onMain { view.release() }
        }
    }

    @Test fun returningToPreparedWidthReusesTheValidLayout() {
        val text = "切换宽度后返回，复用仍有效的排版结果。".repeat(50)
        lateinit var view: ContinuousTextBlockView
        onMain {
            view = ContinuousTextBlockView(instrumentation.targetContext)
            view.bind(text, ReaderStyle())
            measure(view, 400)
        }
        try {
            awaitReady(view)
            val original = layout(view)
            onMain { measure(view, 300) }
            awaitReady(view)
            assertNotSame(original, layout(view))
            onMain { measure(view, 400) }
            awaitReady(view)
            assertSame(original, layout(view))
        } finally {
            onMain { view.release() }
        }
    }

    private fun measure(view: View, width: Int) {
        view.measure(View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY), 0)
        view.layout(0, 0, width, view.measuredHeight)
    }

    private fun layout(view: ContinuousTextBlockView): StaticLayout = onMainValue {
        view.javaClass.getDeclaredField("layout").apply { isAccessible = true }.get(view) as StaticLayout
    }

    private fun awaitReady(view: ContinuousTextBlockView) {
        val deadline = android.os.SystemClock.uptimeMillis() + 10_000
        while (!onMainValue { view.ready }) {
            check(android.os.SystemClock.uptimeMillis() < deadline) { "连续正文未完成排版" }
            android.os.SystemClock.sleep(20)
        }
    }

    private fun onMain(action: () -> Unit) = instrumentation.runOnMainSync(action)
    private fun <T> onMainValue(action: () -> T): T {
        var value: T? = null
        onMain { value = action() }
        @Suppress("UNCHECKED_CAST")
        return value as T
    }
}

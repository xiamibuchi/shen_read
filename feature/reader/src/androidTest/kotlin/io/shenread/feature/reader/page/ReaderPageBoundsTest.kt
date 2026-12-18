package io.shenread.feature.reader.page

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.os.SystemClock
import android.text.StaticLayout
import android.text.TextPaint
import android.view.View
import androidx.test.core.app.ApplicationProvider
import androidx.test.platform.app.InstrumentationRegistry
import io.shenread.core.model.settings.ReaderPageTurnEffect
import org.junit.Assert.*
import org.junit.Test

class ReaderPageBoundsTest {
    @Test fun pagedColumnsLeaveRemainderBlankAndShowTheWholeLastLine() {
        for (columns in 1..2) {
            val view = reader(columns, ReaderPageTurnEffect.NONE)
            awaitLayout(view)
            onMain {
                val layout = view.javaClass.getDeclaredField("layout").apply { isAccessible = true }
                    .get(view) as StaticLayout

                @Suppress("UNCHECKED_CAST")
                val ranges = view.javaClass.getDeclaredField("columnPages").apply { isAccessible = true }
                    .get(view) as List<IntRange>
                val gutter = if (columns == 2) (32 * view.resources.displayMetrics.density).toInt() else 0
                for (page in listOf(0, 1, view.pageCount - 1).distinct()) {
                    view.seekToPage(page)
                    val bitmap = Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888)
                    view.draw(Canvas(bitmap))
                    repeat(columns) { column ->
                        val range = ranges.getOrNull(page * columns + column) ?: return@repeat
                        val left = view.paddingLeft + column * (layout.width + gutter)
                        assertColumn(view, layout, range, bitmap, left, "page $page column $column")
                    }
                    bitmap.recycle()
                }
            }
        }
    }

    private fun assertColumn(
        view: PaginatedTextView,
        layout: StaticLayout,
        range: IntRange,
        bitmap: Bitmap,
        left: Int,
        label: String,
    ) {
        val first = layout.getLineForOffset(range.first)
        val last = layout.getLineForOffset(range.last)
        val origin = layout.getLineTop(first)
        val bottom = view.paddingTop + layout.getLineBottom(last) - origin
        var ink = 0
        for (y in bottom until view.height - view.paddingBottom) {
            for (x in left until left + layout.width) {
                if (bitmap.getPixel(x, y) != Color.WHITE) ink++
            }
        }
        assertEquals("Next-page text leaked into $label", 0, ink)
        val expected = Bitmap.createBitmap(layout.width, layout.height, Bitmap.Config.ARGB_8888)
        expected.eraseColor(Color.WHITE)
        layout.draw(Canvas(expected))
        var lastLineInk = 0
        for (y in layout.getLineTop(last) until layout.getLineBottom(last)) {
            for (x in 0 until layout.width) {
                val pixel = expected.getPixel(x, y)
                if (pixel != Color.WHITE) lastLineInk++
                assertEquals(
                    "Last line clipped on $label",
                    pixel,
                    bitmap.getPixel(left + x, view.paddingTop + y - origin),
                )
            }
        }
        assertTrue(lastLineInk > 0)
        expected.recycle()
    }

    @Test fun continuousModeStillDrawsPartialLinesAtTheViewportEdge() {
        val view = reader(1, ReaderPageTurnEffect.SCROLL)
        awaitLayout(view)
        onMain {
            val bitmap = Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888)
            view.draw(Canvas(bitmap))
            var ink = 0
            val bottom = view.height - view.paddingBottom
            for (y in bottom - 4 until bottom) {
                for (x in view.paddingLeft until view.width - view.paddingRight) {
                    if (bitmap.getPixel(x, y) != Color.WHITE) ink++
                }
            }
            assertTrue("Continuous scrolling must retain partially visible lines", ink > 0)
            bitmap.recycle()
        }
    }

    private fun reader(columns: Int, effect: ReaderPageTurnEffect): PaginatedTextView {
        lateinit var view: PaginatedTextView
        onMain {
            val context = ApplicationProvider.getApplicationContext<Context>()
            val style = ReaderStyle(
                textSizeSp = 20f,
                columns = columns,
                pageTurnEffect = effect,
                textColorArgb = Color.BLACK,
                backgroundColorArgb = Color.WHITE,
            )
            val text = "分页正文最后一行必须完整显示，下一页文字不得露出半截。".repeat(100)
            val width = 360
            val paint = TextPaint().apply { textSize = style.textSizePx(context.resources.displayMetrics) }
            val layout = ReaderLayoutCache.prepare(text, width, 10_000, paint, style).layout
            // End the viewport halfway through the first excluded line's glyphs.
            val height = (layout.getLineBaseline(4) + layout.getLineTop(4)) / 2
            val gutter = if (columns == 2) (32 * context.resources.displayMetrics.density).toInt() else 0
            val fullWidth = width * columns + gutter + 40
            val fullHeight = height + 70
            view = PaginatedTextView(context).apply {
                this.style = style
                this.text = text
                setContentPadding(20, 30, 20, 40)
                measure(
                    View.MeasureSpec.makeMeasureSpec(fullWidth, View.MeasureSpec.EXACTLY),
                    View.MeasureSpec.makeMeasureSpec(fullHeight, View.MeasureSpec.EXACTLY),
                )
                layout(0, 0, fullWidth, fullHeight)
            }
        }
        return view
    }

    private fun awaitLayout(view: PaginatedTextView) {
        val deadline = SystemClock.uptimeMillis() + 10_000
        while (SystemClock.uptimeMillis() < deadline) {
            var ready = false
            onMain { ready = !view.isPaginating && view.pageCount > 0 }
            if (ready) return
            SystemClock.sleep(10)
        }
        fail("Pagination did not finish")
    }

    private fun onMain(block: () -> Unit) = InstrumentationRegistry.getInstrumentation().runOnMainSync(block)
}

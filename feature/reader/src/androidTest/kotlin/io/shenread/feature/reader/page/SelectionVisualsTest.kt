package io.shenread.feature.reader.page

import android.graphics.Bitmap
import android.graphics.Canvas
import android.text.StaticLayout
import android.text.TextPaint
import android.view.ContextThemeWrapper
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.*
import org.junit.Test

class SelectionVisualsTest {
    @Test fun txtUsesTheAndroidHandleDrawableRatherThanACustomCircle() {
        val context =
            ContextThemeWrapper(
                InstrumentationRegistry.getInstrumentation().targetContext,
                android.R.style.Theme_Material_Light,
            )
        val handles = ReaderSelectionHandles(context)
        listOf(true, false).forEach { start ->
            val handle = handles.handle(100f, 20f, start, 240)
            val actual = Bitmap.createBitmap(240, 160, Bitmap.Config.ARGB_8888)
            val expected = Bitmap.createBitmap(240, 160, Bitmap.Config.ARGB_8888)
            handles.draw(Canvas(actual), listOf(handle))
            val attrs = context.obtainStyledAttributes(
                intArrayOf(if (start) android.R.attr.textSelectHandleLeft else android.R.attr.textSelectHandleRight),
            )
            try {
                val drawable = requireNotNull(attrs.getDrawable(0)).mutate()
                drawable.setTint(0xff36594c.toInt())
                val b = handle.bounds
                drawable.setBounds(b.left.toInt(), b.top.toInt(), b.right.toInt(), b.bottom.toInt())
                drawable.draw(Canvas(expected))
                assertTrue("TXT and platform handle pixels differ", expected.sameAs(actual))
            } finally {
                attrs.recycle()
                actual.recycle()
                expected.recycle()
            }
        }
    }

    @Test fun savedAnnotationIsAThreePixelBottomStrokeAndSelectionKeepsItsFill() {
        val layout = StaticLayout.Builder.obtain("标注和选中不同", 0, 7, TextPaint().apply { textSize = 24f }, 220).build()
        val painter = HighlightPainter(1f)
        val marked = Bitmap.createBitmap(240, 100, Bitmap.Config.ARGB_8888)
        val selected = Bitmap.createBitmap(240, 100, Bitmap.Config.ARGB_8888)
        painter.drawHighlights(
            Canvas(marked),
            layout,
            0..6,
            listOf(HighlightOverlay(0..4, 0xffff0000.toInt(), underline = true)),
        )
        painter.drawSelection(Canvas(selected), layout, 0..4, 0xffff0000.toInt())
        val bottom = painter.geometry.bottom(layout, 0)
        var markPixels = 0
        var selectionPixels = 0
        for (y in 0 until 100) {
            for (x in 0 until 240) {
                if (marked.getPixel(x, y) != 0) {
                    markPixels++
                    assertTrue(y + 1 > bottom - 3 && y < bottom)
                }
                if (selected.getPixel(x, y) != 0) selectionPixels++
            }
        }
        assertTrue(markPixels > 0)
        assertTrue(selectionPixels > markPixels * 3)
        marked.recycle()
        selected.recycle()
    }
}

package io.shenread.feature.reader.page

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Path
import android.graphics.RectF
import android.text.TextPaint
import io.shenread.core.model.settings.ReaderTextAlignment
import org.junit.Assert.*
import org.junit.Test

class HighlightPainterGeometryTest {
    @Test fun justifiedLinesCoverTheDisplayedRightEdgeAndHitTestUsesTheSameWordSpacing() {
        val paint = TextPaint(TextPaint.ANTI_ALIAS_FLAG).apply { textSize = 42f }
        val text = "    " + "alpha\u00a0beta gamma delta epsilon 中文 text with spaced words ".repeat(6)
        val layout = ReaderLayoutCache.prepare(
            text,
            480,
            3000,
            paint,
            ReaderStyle(paragraphIndent = "　　", alignment = ReaderTextAlignment.JUSTIFY),
        ).layout
        val bitmap = Bitmap.createBitmap(layout.width, layout.height, Bitmap.Config.ARGB_8888)
        val painter = HighlightPainter()
        try {
            for (line in 0 until layout.lineCount - 1) {
                bitmap.eraseColor(Color.TRANSPARENT)
                painter.drawSelection(
                    Canvas(bitmap),
                    layout,
                    layout.getLineStart(line) until layout.getLineVisibleEnd(line),
                    Color.RED,
                )
                val y = layout.getLineBaseline(line) - 2
                assertTrue("两端对齐的第 $line 行高亮应到达实际右边界", Color.alpha(bitmap.getPixel(478, y)) > 0)
                val end = painter.geometry.horizontal(layout, line, layout.getLineVisibleEnd(line))
                assertEquals(480f, end, 1f)
                assertEquals(layout.getLineVisibleEnd(line), painter.geometry.offset(layout, line, 481f))
            }
        } finally {
            bitmap.recycle()
        }
    }

    @Test fun mixedDirectionPartialSelectionsKeepNativeHorizontalRuns() {
        val paint = TextPaint(TextPaint.ANTI_ALIAS_FLAG).apply { textSize = 42f }
        val text = "مرحبا بالعالم hello 世界 שלום 123 ".repeat(5)
        for (alignment in listOf(ReaderTextAlignment.START, ReaderTextAlignment.CENTER, ReaderTextAlignment.END)) {
            val layout = ReaderLayoutCache.prepare(
                text,
                480,
                3000,
                paint,
                ReaderStyle(paragraphIndent = "", alignment = alignment),
            ).layout
            val geometry = ReaderSelectionGeometry()
            for (line in 0 until layout.lineCount) {
                val start = layout.getLineStart(line) + 1
                val end = layout.getLineVisibleEnd(line) - 1
                if (start >= end) continue
                val native = Path().also { layout.getSelectionPath(start, end, it) }
                val projected = Path().also { geometry.path(layout, line, start, end, it) }
                val expected = RectF().also { native.computeBounds(it, true) }
                val actual = RectF().also { projected.computeBounds(it, true) }
                assertEquals("$alignment 第 $line 行左端", expected.left, actual.left, 1f)
                assertEquals("$alignment 第 $line 行右端", expected.right, actual.right, 1f)
            }
        }
    }

    @Test fun selectionAndSpeechHighlightExcludeLineAndParagraphSpacing() {
        val paint = TextPaint(TextPaint.ANTI_ALIAS_FLAG).apply { textSize = 48f }
        val text = "第一段中的选中文字需要和实际字形对齐。".repeat(5) + "\n" + "第二段文字同样需要对齐。".repeat(3)
        val style = ReaderStyle(
            paragraphBeforePx = 28f,
            paragraphAfterPx = 50f,
            lineSpacingMultiplier = 1.8f,
            alignment = ReaderTextAlignment.JUSTIFY,
        )
        val layout = ReaderLayoutCache.prepare(text, 480, 3000, paint, style).layout
        val bitmap = Bitmap.createBitmap(layout.width, layout.height, Bitmap.Config.ARGB_8888)
        val painter = HighlightPainter()
        try {
            for (line in 0 until layout.lineCount) {
                val start = layout.getLineStart(line)
                val end = layout.getLineVisibleEnd(line)
                if (start == end) continue
                bitmap.eraseColor(Color.TRANSPARENT)
                painter.drawSelection(Canvas(bitmap), layout, start until end, Color.RED)
                val metrics = paint.fontMetrics
                val top = kotlin.math.floor(layout.getLineBaseline(line) + metrics.ascent).toInt().coerceAtLeast(0)
                val bottom = kotlin.math.ceil(
                    layout.getLineBaseline(line) + metrics.descent,
                ).toInt().coerceAtMost(layout.height)
                var actualTop = layout.height
                var actualBottom = 0
                for (y in 0 until bitmap.height) {
                    for (x in 0 until bitmap.width) {
                        if (Color.alpha(bitmap.getPixel(x, y)) !=
                            0
                        ) {
                            actualTop = minOf(actualTop, y)
                            actualBottom = maxOf(actualBottom, y + 1)
                        }
                    }
                }
                assertTrue("第 $line 行选区不应延伸到字框上方：$actualTop/$top", actualTop >= top - 1)
                assertTrue("第 $line 行选区不应包含段后空白：$actualBottom/$bottom", actualBottom <= bottom + 1)
                assertTrue("第 $line 行选区应覆盖字体行框", actualBottom - actualTop >= bottom - top - 2)
            }
        } finally {
            bitmap.recycle()
        }
    }
}

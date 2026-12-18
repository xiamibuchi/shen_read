package io.shenread.feature.reader.page

import android.graphics.Matrix
import android.graphics.Path
import android.graphics.RectF
import android.text.Layout
import android.text.SpannableString
import android.text.StaticLayout
import android.text.TextDirectionHeuristics
import android.text.TextPaint
import android.text.style.LeadingMarginSpan
import android.text.style.LineHeightSpan
import android.text.style.ReplacementSpan
import android.util.LruCache
import kotlin.math.abs

/** Native line shaping, with its displayed word spacing and font band instead of paragraph gaps. */
internal class ReaderSelectionGeometry {
    private var source: Layout? = null
    private val lines = LruCache<Int, Line>(128)
    private val matrix = Matrix()
    private val bounds = RectF()

    fun path(layout: Layout, line: Int, start: Int, end: Int, path: Path) {
        path.reset()
        val projection = line(layout, line)
        val from = (start - projection.start).coerceIn(0, projection.textLength)
        val to = (end - projection.start).coerceIn(from, projection.textLength)
        if (from == to) return
        projection.layout.getSelectionPath(from, to, path)
        path.computeBounds(bounds, true)
        if (bounds.isEmpty) return
        val target = RectF(bounds.left + projection.x, projection.top, bounds.right + projection.x, projection.bottom)
        matrix.setRectToRect(bounds, target, Matrix.ScaleToFit.FILL)
        path.transform(matrix)
    }

    fun offset(layout: Layout, line: Int, x: Float): Int {
        val projection = line(layout, line)
        return projection.start + projection.layout.getOffsetForHorizontal(0, x - projection.x)
    }

    fun horizontal(layout: Layout, line: Int, offset: Int): Float {
        val projection = line(layout, line)
        return projection.x +
            projection.layout.getPrimaryHorizontal((offset - projection.start).coerceIn(0, projection.textLength))
    }

    fun top(layout: Layout, line: Int): Float = line(layout, line).top
    fun bottom(layout: Layout, line: Int): Float = line(layout, line).bottom

    private fun line(layout: Layout, line: Int): Line {
        if (source !== layout) {
            source = layout
            lines.evictAll()
        }
        return lines.get(line) ?: build(layout, line).also { lines.put(line, it) }
    }

    private fun build(source: Layout, line: Int): Line {
        val start = source.getLineStart(line)
        val end = source.getLineVisibleEnd(line)
        val text = SpannableString(source.text.subSequence(start, end))
        text.getSpans(0, text.length, LeadingMarginSpan::class.java).forEach(text::removeSpan)
        text.getSpans(0, text.length, LineHeightSpan::class.java).forEach(text::removeSpan)
        val paint = TextPaint(source.paint)
        val rtl = source.getParagraphDirection(line) == Layout.DIR_RIGHT_TO_LEFT
        fun measure(): StaticLayout = StaticLayout.Builder.obtain(text, 0, text.length, paint, source.width + 2)
            .setAlignment(Layout.Alignment.ALIGN_NORMAL)
            .setTextDirection(if (rtl) TextDirectionHeuristics.RTL else TextDirectionHeuristics.LTR)
            .setIncludePad(false).build()
        var measured = measure()
        // Layout draws justified TextLine runs, but its selection/hit APIs measure unexpanded runs.
        val margin = source.width - (source.getParagraphRight(line) - source.getParagraphLeft(line))
        val displayed = source.getLineMax(line) - margin
        val intrinsic = measured.getLineMax(0)
        val spaces = text.indices.count {
            text[it] == ' ' &&
                text.getSpans(it, it + 1, ReplacementSpan::class.java).isEmpty()
        }
        if (spaces > 0 && abs(displayed - intrinsic) > WIDTH_TOLERANCE_PX) {
            paint.wordSpacing += (displayed - intrinsic) / spaces
            measured = measure()
        }
        val baseline = source.getLineBaseline(line)
        return Line(
            start,
            text.length,
            measured,
            source.getPrimaryHorizontal(start) - measured.getPrimaryHorizontal(0),
            (baseline + measured.getLineAscent(0)).toFloat(),
            (baseline + measured.getLineDescent(0)).toFloat(),
        )
    }

    private data class Line(
        val start: Int,
        val textLength: Int,
        val layout: StaticLayout,
        val x: Float,
        val top: Float,
        val bottom: Float,
    )

    private companion object {
        const val WIDTH_TOLERANCE_PX = .01f
    }
}

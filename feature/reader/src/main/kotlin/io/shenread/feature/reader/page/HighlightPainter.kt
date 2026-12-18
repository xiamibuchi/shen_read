package io.shenread.feature.reader.page

import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.text.Layout

/**
 * 高亮绘制 + 文本选择的几何计算。
 *
 * 从 [PaginatedTextView] 里拆出来有两个原因：
 * 1. 控件本身已经有分页、绘制、触摸三块职责，再塞进选择逻辑会变成第二个「上帝对象」
 * 2. 这里的坐标换算最容易写错（page 偏移 vs layout 偏移），单独放便于对照阅读
 *
 * 坐标约定：`StaticLayout` 承载的是**整章**文本，每页通过
 * `translate(paddingLeft, paddingTop - lineTop(pageFirstLine))` 显示。
 * 因此所有 offset 都是「章内全局偏移」，不需要按页做加减。
 */
internal class HighlightPainter(private val density: Float = 1f) {

    private val fillPaint = Paint().apply {
        isAntiAlias = true
        style = Paint.Style.FILL
    }

    private val path = Path()
    internal val geometry = ReaderSelectionGeometry()

    /**
     * 在已平移的坐标系里绘制高亮区间。
     *
     * 只画与当前页有交集的部分：一章可能几十条高亮，
     * 全画一遍会让每帧的 path 计算量随高亮数量线性增长。
     */
    fun drawHighlights(canvas: Canvas, layout: Layout, pageRange: IntRange, highlights: List<HighlightOverlay>) {
        if (highlights.isEmpty()) return
        for (highlight in highlights) {
            val start = maxOf(highlight.range.first, pageRange.first)
            val end = minOf(highlight.range.last + 1, pageRange.last + 1)
            if (start >= end) continue

            fillPaint.color = highlight.colorArgb
            drawRange(canvas, layout, start, end, if (highlight.underline) 3f * density else 0f)
        }
    }

    /** 绘制用户正在拖动的选区（与高亮不同色，以免混淆）。 */
    fun drawSelection(canvas: Canvas, layout: Layout, selection: IntRange?, colorArgb: Int) {
        if (selection == null || selection.isEmpty()) return
        fillPaint.color = colorArgb
        drawRange(canvas, layout, selection.first, selection.last + 1)
    }

    private fun drawRange(canvas: Canvas, layout: Layout, start: Int, end: Int, stroke: Float = 0f) {
        val from = start.coerceIn(0, layout.text.length)
        val to = end.coerceIn(from, layout.text.length)
        if (from == to) return
        val first = layout.getLineForOffset(from)
        val last = layout.getLineForOffset(to - 1)
        for (line in first..last) {
            geometry.path(
                layout,
                line,
                maxOf(from, layout.getLineStart(line)),
                minOf(to, layout.getLineVisibleEnd(line)),
                path,
            )
            val saved = canvas.save()
            if (stroke >
                0
            ) {
                canvas.clipRect(
                    0f,
                    geometry.bottom(layout, line) - stroke,
                    layout.width.toFloat(),
                    geometry.bottom(layout, line),
                )
            }
            canvas.drawPath(path, fillPaint)
            canvas.restoreToCount(saved)
        }
    }
}

/** 一条待绘制的高亮：章内绝对区间 + 当前主题下的颜色。 */
data class HighlightOverlay(val range: IntRange, val colorArgb: Int, val underline: Boolean = false)

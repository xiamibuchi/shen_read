package io.shenread.feature.reader.page

import android.graphics.Canvas
import android.graphics.Paint
import android.text.SpannableString
import android.text.Spanned
import android.text.TextPaint
import android.text.style.LeadingMarginSpan
import android.text.style.LineHeightSpan
import android.text.style.ReplacementSpan
import kotlin.math.roundToInt

/** Visual paragraph formatting without inserting/removing a single reading or search character. */
internal fun readerParagraphText(text: String, paint: TextPaint, style: ReaderStyle): CharSequence {
    val result = SpannableString(text)
    val indent = paint.measureText(style.paragraphIndent.replace("\t", "    ")).roundToInt()
    val replacesBlankLines = style.paragraphBeforePx > 0 || style.paragraphAfterPx > 0
    var start = 0
    while (start < text.length) {
        val newline = text.indexOf('\n', start)
        val end = if (newline < 0) text.length else newline + 1
        var leadingEnd = start
        while (leadingEnd < end && text[leadingEnd] in LEADING_SPACES) leadingEnd++
        val blank = leadingEnd >= end || text[leadingEnd] == '\n'
        if (blank) {
            if (replacesBlankLines) result.setSpan(CollapsedBlankLine(), start, end, FLAGS)
        } else {
            if (leadingEnd > start) result.setSpan(HiddenIndent(), start, leadingEnd, FLAGS)
            result.setSpan(LeadingMarginSpan.Standard(indent, 0), start, end, FLAGS)
            if (replacesBlankLines) {
                result.setSpan(
                    ParagraphSpacing(
                        start,
                        end,
                        style.paragraphBeforePx.roundToInt(),
                        style.paragraphAfterPx.roundToInt(),
                        style.lineSpacingMultiplier,
                    ),
                    start,
                    end,
                    FLAGS,
                )
            }
        }
        start = end
    }
    return result
}

/** Paragraph spacing already separates blocks, so authored blank lines must not add another line. */
internal class CollapsedBlankLine : LineHeightSpan {
    override fun chooseHeight(
        text: CharSequence,
        start: Int,
        end: Int,
        spanstartv: Int,
        v: Int,
        fm: Paint.FontMetricsInt,
    ) {
        fm.ascent = 0
        fm.descent = 0
        fm.top = 0
        fm.bottom = 0
    }
}

private class HiddenIndent : ReplacementSpan() {
    override fun getSize(paint: Paint, text: CharSequence, start: Int, end: Int, fm: Paint.FontMetricsInt?) = 0
    override fun draw(
        canvas: Canvas,
        text: CharSequence,
        start: Int,
        end: Int,
        x: Float,
        top: Int,
        y: Int,
        bottom: Int,
        paint: Paint,
    ) = Unit
}

private class ParagraphSpacing(
    private val paragraphStart: Int,
    private val paragraphEnd: Int,
    private val before: Int,
    private val after: Int,
    private val lineSpacingMultiplier: Float,
) : LineHeightSpan {
    override fun chooseHeight(
        text: CharSequence,
        start: Int,
        end: Int,
        spanstartv: Int,
        v: Int,
        fm: Paint.FontMetricsInt,
    ) {
        if (start == paragraphStart) {
            fm.ascent -= before
            fm.top -= before
        }
        if (end >= paragraphEnd) {
            // StaticLayout multiplies the augmented font height, except on its final line.
            // Precompensate the paragraph margin while retaining Android's native font leading.
            val hasNextLine = end < text.length || (end > 0 && text[end - 1] == '\n')
            val margin = if (hasNextLine) (after / lineSpacingMultiplier.coerceAtLeast(1f)).roundToInt() else after
            fm.descent += margin
            fm.bottom += margin
        }
    }
}

private const val FLAGS = Spanned.SPAN_EXCLUSIVE_EXCLUSIVE
private val LEADING_SPACES = setOf(' ', '\t', '\u3000')

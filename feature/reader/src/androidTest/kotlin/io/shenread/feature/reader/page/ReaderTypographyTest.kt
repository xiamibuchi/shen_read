package io.shenread.feature.reader.page

import android.graphics.Typeface
import android.text.TextPaint
import io.shenread.core.model.settings.ReaderTextAlignment
import org.junit.Assert.*
import org.junit.Test

class ReaderTypographyTest {
    @Test fun paragraphGapIsNotMultipliedByLineSpacing() {
        val body = "甲乙丙丁。\n第二段。"
        for (multiplier in listOf(1f, 1.6f, 2f)) {
            val style = ReaderStyle(paragraphIndent = "", lineSpacingMultiplier = multiplier)
            val plain = ReaderLayoutCache.prepare(body, 600, 900, paint, style).layout
            val spaced = ReaderLayoutCache.prepare(body, 600, 900, paint, style.copy(paragraphAfterPx = 30f)).layout
            val plainGap = plain.getLineBaseline(1) - plain.getLineBaseline(0)
            val spacedGap = spaced.getLineBaseline(1) - spaced.getLineBaseline(0)
            assertEquals("段距 30px 不应被 $multiplier 倍行距再次放大", 30f, (spacedGap - plainGap).toFloat(), 1f)
        }
    }
    private val paint get() = TextPaint().apply {
        textSize = 28f
        isAntiAlias = true
    }
    private val text = "　　正文😀保留原始字符。\n第二段 e\u0301 中文内容。\n"

    @Test fun paragraphStylesChangeGeometryWithoutChangingSearchAndBookmarkOffsets() {
        val base = ReaderStyle(paragraphIndent = "", alignment = ReaderTextAlignment.START)
        val plain = ReaderLayoutCache.prepare(text, 600, 900, paint, base).layout
        val formatted = ReaderLayoutCache.prepare(
            text,
            600,
            900,
            paint,
            base.copy(paragraphIndent = "　　", paragraphBeforePx = 12f, paragraphAfterPx = 18f),
        ).layout
        assertEquals(text, plain.text.toString())
        assertEquals(text, formatted.text.toString())
        assertEquals(text.length, formatted.text.length)
        assertTrue(formatted.getPrimaryHorizontal(2) > plain.getPrimaryHorizontal(2))
        assertTrue(formatted.height >= plain.height + 50)
        val offset = text.indexOf("第二段")
        assertEquals(offset, formatted.getLineStart(formatted.getLineForOffset(offset)))
    }

    @Test fun colorsReuseLayoutWhileTypefaceSpacingAndAlignmentHaveDistinctGeometry() {
        ReaderLayoutCache.clear()
        val style = ReaderStyle()
        val first = ReaderLayoutCache.prepare(text, 600, 900, paint, style)
        val recolored = ReaderLayoutCache.prepare(
            text,
            600,
            900,
            paint,
            style.copy(textColorArgb = -65536, backgroundColorArgb = -16777216),
        )
        assertSame(first, recolored)
        val spaced = ReaderLayoutCache.prepare(text, 600, 900, paint, style.copy(paragraphAfterPx = 20f))
        assertNotSame(first, spaced)
        val centered = ReaderLayoutCache.prepare(
            text,
            600,
            900,
            paint,
            style.copy(alignment = ReaderTextAlignment.CENTER),
        )
        assertNotSame(first, centered)
        assertTrue(centered.layout.getLineLeft(0) > first.layout.getLineLeft(0))
        val otherPaint = paint.apply { typeface = Typeface.create(Typeface.MONOSPACE, Typeface.BOLD) }
        assertNotSame(first, ReaderLayoutCache.prepare(text, 600, 900, otherPaint, style))
    }
}

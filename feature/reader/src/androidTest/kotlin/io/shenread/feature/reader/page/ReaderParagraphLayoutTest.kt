package io.shenread.feature.reader.page

import android.graphics.Color
import android.text.Layout
import android.text.Spanned
import android.text.StaticLayout
import android.text.TextPaint
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ReaderParagraphLayoutTest {
    private val paint = TextPaint(TextPaint.ANTI_ALIAS_FLAG).apply {
        textSize = 24f
        color = Color.BLACK
    }

    @Test fun authoredBlankLinesCollapseOnlyWhileParagraphSpacingIsOn() {
        val text = "第一段正文。\n\n第二段正文。"
        val collapsed = readerParagraphText(text, paint, ReaderStyle(paragraphAfterPx = 24f)) as Spanned
        assertEquals(text, collapsed.toString())
        assertEquals(1, collapsed.getSpans(0, collapsed.length, CollapsedBlankLine::class.java).size)

        val preserved = readerParagraphText(text, paint, ReaderStyle(paragraphAfterPx = 0f)) as Spanned
        assertEquals(0, preserved.getSpans(0, preserved.length, CollapsedBlankLine::class.java).size)
    }

    @Test fun aCollapsedBlankLineRemovesOneLineHeight() {
        val text = "第一段正文。\n\n第二段正文。"
        val preserved = layoutHeight(readerParagraphText(text, paint, ReaderStyle(paragraphAfterPx = 0f)))
        val collapsed = layoutHeight(readerParagraphText(text, paint, ReaderStyle(paragraphAfterPx = 0.1f)))
        assertTrue(collapsed < preserved)
    }

    private fun layoutHeight(value: CharSequence): Int = StaticLayout.Builder.obtain(value, 0, value.length, paint, 320)
        .setAlignment(Layout.Alignment.ALIGN_NORMAL)
        .setIncludePad(false)
        .build()
        .height
}

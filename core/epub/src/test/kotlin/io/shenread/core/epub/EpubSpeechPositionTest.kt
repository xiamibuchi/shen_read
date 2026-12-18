package io.shenread.core.epub

import io.shenread.core.model.book.EpubLocation
import org.junit.Assert.*
import org.junit.Test

class EpubSpeechPositionTest {
    @Test fun repeatedTextStartsAtSelectedBlockAndExactOffsetRatherThanFirstQuote() {
        val paragraph = "重复文字。".repeat(30)
        val chapter = EpubSpeechChapter(
            "正文",
            "$paragraph\n$paragraph",
            listOf(
                EpubSpeechSpan(0, paragraph.length, EpubLocation("c.xhtml", cssSelector = "#p1")),
                EpubSpeechSpan(
                    paragraph.length + 1,
                    paragraph.length * 2 + 1,
                    EpubLocation("c.xhtml", cssSelector = "#p2"),
                ),
            ),
        )
        val target = EpubLocation("c.xhtml", cssSelector = "#p2>span", highlight = "重复文字。", textOffset = 75)
        assertEquals(paragraph.length + 1 + 75, chapter.offsetOf(target))
        assertEquals(75, chapter.locationAt(chapter.offsetOf(target)).textOffset)
    }

    @Test fun quoteAndContextDoNotDefaultToEarlierIdenticalOccurrence() {
        val text = "甲。重复。乙。重复。丙。"
        val chapter =
            EpubSpeechChapter(
                "正文",
                text,
                listOf(EpubSpeechSpan(0, text.length, EpubLocation("c.xhtml", cssSelector = "#p"))),
            )
        assertEquals(
            text.lastIndexOf("重复"),
            chapter.offsetOf(
                EpubLocation("c.xhtml", cssSelector = "#p", highlight = "重复。", before = "乙。", after = "丙。"),
            ),
        )
    }
}

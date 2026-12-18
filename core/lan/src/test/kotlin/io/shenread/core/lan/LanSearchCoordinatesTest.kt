package io.shenread.core.lan

import com.google.common.truth.Truth.assertThat
import io.shenread.core.epub.EpubSpeechChapter
import io.shenread.core.epub.EpubSpeechSpan
import io.shenread.core.model.book.EpubLocation
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import org.junit.Test

class LanSearchCoordinatesTest {
    private val href = "Text/chapter.xhtml"

    @Test fun chapterHrefMustMatchUniqueOriginalReadingOrderEntry() {
        val order = listOf(EpubLocation(href), EpubLocation("Text/second.xhtml"))
        assertThat(LanSearchCoordinates.chapterIndex("$href#section", order)).isEqualTo(0)
        assertThat(LanSearchCoordinates.chapterIndex("unknown.xhtml", order)).isNull()
        assertThat(LanSearchCoordinates.chapterIndex(href, order + EpubLocation("$href#duplicate"))).isNull()
    }

    @Test fun repeatedQuoteWithoutDistinguishingAnchorHasNoExactOffset() = runBlocking {
        assertThat(
            LanSearchCoordinates.exactOffset(
                chapter("重复 重复"),
                EpubLocation(
                    href,
                    highlight = "重复",
                    progression = 0.8,
                ),
            ),
        ).isNull()
    }

    @Test fun exactBeforeAndAfterCanDisambiguateRepeatedQuote() = runBlocking {
        assertThat(
            LanSearchCoordinates.exactOffset(
                chapter("甲重复乙 丙重复丁"),
                EpubLocation(
                    href,
                    highlight = "重复",
                    before = "丙",
                    after = "丁",
                ),
            ),
        ).isEqualTo(6)
    }

    @Test fun selectorNarrowsTheSearchToTheOriginalDomBlock() = runBlocking {
        val text = "重复\n重复"
        val content = EpubSpeechChapter(
            "章节",
            text,
            listOf(
                EpubSpeechSpan(0, 2, EpubLocation(href, cssSelector = "body>p:nth-child(1)")),
                EpubSpeechSpan(3, 5, EpubLocation(href, cssSelector = "body>p:nth-child(2)")),
            ),
        )
        assertThat(
            LanSearchCoordinates.exactOffset(
                content,
                EpubLocation(
                    href,
                    cssSelector = "body > p:nth-child(2)",
                    highlight = "重复",
                ),
            ),
        ).isEqualTo(3)
    }

    @Test fun textOffsetIsOnlyAcceptedWhenTheExactTextAndContextAgree() = runBlocking {
        val content = chapter("甲重复乙重复丙")
        val target = EpubLocation(href, cssSelector = "body>p", highlight = "重复", textOffset = 4)
        assertThat(LanSearchCoordinates.exactOffset(content, target)).isEqualTo(4)
        assertThat(LanSearchCoordinates.exactOffset(content, target.copy(textOffset = 3))).isNull()
        assertThat(LanSearchCoordinates.exactOffset(content, target.copy(textOffset = 100))).isNull()
        assertThat(LanSearchCoordinates.exactOffset(content, target.copy(before = "甲"))).isNull()
    }

    @Test fun crossElementQuoteUsesTheSameNewlineCoordinatesAsWebText() = runBlocking {
        val content = EpubSpeechChapter(
            "章节",
            "第一段\n第二段",
            listOf(
                EpubSpeechSpan(0, 3, EpubLocation(href, cssSelector = "body>p:nth-child(1)")),
                EpubSpeechSpan(4, 7, EpubLocation(href, cssSelector = "body>p:nth-child(2)")),
            ),
        )
        assertThat(
            LanSearchCoordinates.exactOffset(
                content,
                EpubLocation(
                    href,
                    cssSelector = "body",
                    highlight = "段\n第",
                ),
            ),
        ).isEqualTo(2)
    }

    @Test fun cancellationNeverBecomesAnApproximateCoordinate() = runBlocking {
        val job = Job().apply { cancel() }
        var cancelled = false
        try {
            withContext(job) {
                LanSearchCoordinates.exactOffset(chapter("重复 重复"), EpubLocation(href, highlight = "重复"))
            }
        } catch (_: CancellationException) {
            cancelled = true
        }
        assertThat(cancelled).isTrue()
    }

    private fun chapter(text: String) = EpubSpeechChapter(
        "章节",
        text,
        listOf(EpubSpeechSpan(0, text.length, EpubLocation(href, cssSelector = "body>p"))),
    )
}

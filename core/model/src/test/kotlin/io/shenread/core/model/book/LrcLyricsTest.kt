package io.shenread.core.model.book

import org.junit.Assert.*
import org.junit.Test

class LrcLyricsTest {
    // This fixture distinguishes carriage returns and line feeds explicitly.
    @Suppress("StringShouldBeRawString")
    @Test
    fun parsesBomMetadataMultipleTagsAndFractionalPrecision() {
        val lyrics = LrcParser.parse(
            "\uFEFF[ar:歌手]\r\n[ti:标题]\r\n[00:01.2][01:02.34]重复行\n[00:03.456]毫秒\n[00:04]整秒",
        )
        assertEquals(listOf(1200L, 3456L, 4000L, 62340L), lyrics.lines.map { it.timeMs })
        assertEquals(listOf("重复行", "毫秒", "整秒", "重复行"), lyrics.lines.map { it.text })
    }

    @Test fun sortsLinesGroupsTranslationsAndKeepsTimedSilence() {
        val lyrics = LrcParser.parse(
            """
            |[00:04]后行
            |[00:01]原文
            |[00:01]译文
            |[00:01]原文
            |[00:03]
            """.trimMargin(),
        )
        assertEquals(listOf(LrcLine(1000, "原文\n译文"), LrcLine(3000, ""), LrcLine(4000, "后行")), lyrics.lines)
        assertEquals(1, lyrics.currentLine(3500))
    }

    @Test fun ignoresMalformedAndUntimedRows() {
        val lyrics = LrcParser.parse(
            """
            |普通歌词
            |[ar:歌手]
            |[00:60]错误
            |文字[00:01]未对时
            |[00:02.0000]错误
            """.trimMargin(),
        )
        assertTrue(lyrics.lines.isEmpty())
        assertEquals(-1, lyrics.currentLine(100_000))
    }

    @Test fun seeksInBothDirectionsAndUsesExactBoundaries() {
        val lyrics = LrcParser.parse("[00:01]一\n[00:02]二\n[00:03]三")
        assertEquals(-1, lyrics.currentLine(999))
        assertEquals(0, lyrics.currentLine(1000))
        assertEquals(2, lyrics.currentLine(5000))
        assertEquals(0, lyrics.currentLine(1500))
        assertEquals(-1, lyrics.currentLine(-1))
    }

    @Test fun manualDelayAndEmbeddedAdvanceComposeWithoutChangingPlayerTime() {
        val lyrics = LrcParser.parse("[offset:+500]\n[00:01]一\n[00:02]二")
        assertEquals(500L, lyrics.offsetMs)
        assertEquals(0, lyrics.currentLine(500))
        assertEquals(-1, lyrics.currentLine(500, delayMs = 500))
        assertEquals(1, lyrics.currentLine(1000, delayMs = -500))
        val negative = LrcParser.parse("[OFFSET:-500]\n[00:01]一")
        assertEquals(-1, negative.currentLine(1000))
        assertEquals(0, negative.currentLine(1500))
    }

    @Test fun clampsOffsetsAndAcceptsLongAudioTimestamps() {
        val lyrics = LrcParser.parse("[offset:999999]\n[125:30.5]长音频")
        assertEquals(60_000L, lyrics.offsetMs)
        assertEquals(7_530_500L, lyrics.lines.single().timeMs)
        assertEquals(0, lyrics.currentLine(Long.MAX_VALUE, Long.MIN_VALUE))
    }

    @Test(expected = IllegalArgumentException::class)
    fun rejectsOversizedDocuments() {
        LrcParser.parse("x".repeat(LrcParser.MAX_CHARACTERS + 1))
    }

    @Test(expected = IllegalArgumentException::class)
    fun rejectsExcessiveTimestampExpansion() {
        LrcParser.parse("[00:01]".repeat(20_001) + "重复")
    }
}

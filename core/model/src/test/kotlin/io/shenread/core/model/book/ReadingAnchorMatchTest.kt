package io.shenread.core.model.book

import com.google.common.truth.Truth.assertThat
import org.junit.Test

class ReadingAnchorMatchTest {
    private val id = BookId("stable")
    private val chapter = BookChapter(id, 2, "第三章", url = "new/3")
    private val anchor = ReadingLocator(
        "old", 0, 0, resource = "chapter:0", quote = "目标", before = "旧", after = "端",
        chapterTitle = "第三章", sourceKey = "old-source",
    )

    @Test fun titleNormalizationKeepsOrdinalIdentityAndSupportsCommonChineseNumerals() {
        val pairs = listOf(
            "第十二章：归来" to "第12章 归来",
            "第两百章 归来" to "第200章归来",
            "第一〇一章归来" to "第101章归来",
            "第一千零一章归来" to "第1001章归来",
            "第２章归来" to "第二章归来",
        )
        pairs.forEach { (left, right) ->
            assertThat(ChapterTitleMatch.normalize(left)).isEqualTo(ChapterTitleMatch.normalize(right))
        }
        assertThat(ChapterTitleMatch.normalize("第一章归来"))
            .isNotEqualTo(ChapterTitleMatch.normalize("第二章归来"))
    }

    @Test fun repeatedTitlesStayAmbiguousAndVolumeHeadersAreNotContentCandidates() {
        val chapters = listOf(
            chapter,
            chapter.copy(index = 4),
            chapter.copy(index = 1, isVolume = true),
            chapter.copy(index = 3, title = "第四章"),
        )
        assertThat(ChapterTitleMatch.candidates(chapters, "第3章")).containsExactly(chapters[0], chapters[1]).inOrder()
        assertThat(ChapterTitleMatch.candidates(chapters, "")).isEmpty()
        assertThat(ChapterTitleMatch.candidates(chapters, null)).isEmpty()
    }

    @Test fun fullContextCanDisambiguateARepeatedQuotePrecisely() {
        val text = "甲目标乙旧目标端"
        val result = TextAnchorMatch.resolve(
            anchor,
            ChapterContent(chapter, text, revision = "new", sourceKey = "new-source"),
        )
        assertThat(result.kind).isEqualTo(AnchorMatchKind.EXACT)
        assertThat(result.locator!!.offsetInChapter).isEqualTo(text.lastIndexOf("目标").toLong())
        assertThat(result.locator!!.chapterIndex).isEqualTo(chapter.index)
        assertThat(result.locator!!.sourceKey).isEqualTo("new-source")
    }

    @Test fun changedContextOrMissingContextNeedsConfirmationForUniqueQuote() {
        val content = ChapterContent(chapter, "新目标尾", revision = "new")
        assertThat(TextAnchorMatch.resolve(anchor, content).kind).isEqualTo(AnchorMatchKind.APPROXIMATE)
        val noContext = anchor.copy(before = "", after = "")
        val match = TextAnchorMatch.resolve(noContext, content)
        assertThat(match.kind).isEqualTo(AnchorMatchKind.APPROXIMATE)
        assertThat(match.locator!!.offsetInChapter).isEqualTo(1L)
    }

    @Test fun repeatedQuotesWithNoUniqueContextNeverChooseAnOccurrence() {
        val content = ChapterContent(chapter, "旧目标端旧目标端", revision = "new")
        val result = TextAnchorMatch.resolve(anchor, content)
        assertThat(result.kind).isEqualTo(AnchorMatchKind.MISSING)
        assertThat(result.locator).isNull()
        assertThat(TextAnchorMatch.resolve(anchor.copy(before = "", after = ""), content).locator).isNull()
    }

    @Test fun equalRevisionUsesOriginalWindowCoordinatesAndOutOfRangeDoesNotClampToAnotherPlace() {
        val content = ChapterContent(chapter, "abcdefgh", revision = "same", windowOffset = 20, canonicalStart = 100)
        val saved = anchor.copy(revision = "same", offset = 124, offsetInChapter = 24)
        val match = TextAnchorMatch.resolve(saved, content)
        assertThat(match.kind).isEqualTo(AnchorMatchKind.EXACT)
        assertThat(match.locator!!.offset).isEqualTo(124L)
        assertThat(match.locator!!.offsetInChapter).isEqualTo(24L)
        val invalid = TextAnchorMatch.resolve(saved.copy(offsetInChapter = 80, quote = ""), content)
        assertThat(invalid.kind).isEqualTo(AnchorMatchKind.MISSING)
        assertThat(invalid.locator).isNull()
    }

    @Test fun sourceIdentityHasNoConcatenationCollisionAndContainsNoRawAddress() {
        val first = ReadingSource.key("ab", "c")
        val second = ReadingSource.key("a", "bc")
        assertThat(first).isNotEqualTo(second)
        assertThat(first).hasLength(64)
        assertThat(first).isEqualTo(ReadingSource.key("ab", "c"))
        assertThat(ReadingSource.key("https://source", "https://book")).doesNotContain("https")
    }
}

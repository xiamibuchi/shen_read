package io.shenread.feature.reader

import io.shenread.core.model.book.*
import org.junit.Assert.*
import org.junit.Test

class SelectedAnnotationTest {
    private fun mark(start: Int, end: Int, epub: EpubLocation? = null) = Highlight(
        id = 7,
        bookId = BookId("test"),
        chapterIndex = 0,
        range = TextRange(CharOffset(start), CharOffset(end)),
        locator = ReadingLocator("revision", start.toLong(), 0, epub = epub),
        note = "已有想法",
    )

    @Test fun selectingInsideSavedTextFindsExistingMarkButCrossingItsBoundaryDoesNot() {
        val mark = mark(10, 30)
        assertEquals(mark, selectedTextAnnotation(listOf(mark), 10..29))
        assertEquals(mark, selectedTextAnnotation(listOf(mark), 14..20))
        assertNull(selectedTextAnnotation(listOf(mark), 25..35))
        assertNull(selectedTextAnnotation(listOf(mark), 5..15))
        assertNull(selectedTextAnnotation(listOf(mark), 30..40))
    }

    @Test fun expandingSingleCharacterSelectionCreatesNewTextMark() {
        val mark = mark(10, 11)
        assertEquals(mark, selectedTextAnnotation(listOf(mark), 10..10))
        listOf(9..10, 10..11, 9..11).forEach { selection ->
            assertNull(selectedTextAnnotation(listOf(mark), selection))
        }
    }

    @Test fun selectionSpanningMultipleTextMarksDoesNotEditEitherOne() {
        assertNull(selectedTextAnnotation(listOf(mark(10, 15), mark(20, 25)), 12..22))
    }

    @Test fun smallestContainingTextMarkWinsRegardlessOfListOrder() {
        val outer = mark(10, 30).copy(id = 1)
        val inner = mark(15, 20).copy(id = 2)
        listOf(listOf(outer, inner), listOf(inner, outer)).forEach { marks ->
            assertEquals(inner, selectedTextAnnotation(marks, 16..18))
        }
    }

    @Test fun emptyTextSelectionDoesNotEditMark() {
        assertNull(selectedTextAnnotation(listOf(mark(10, 30)), IntRange.EMPTY))
    }

    @Test fun epubMatchesResourceBlockAndRangeInsteadOfRepeatedWordsElsewhere() {
        val location = EpubLocation("chapter.xhtml", cssSelector = "#p1", textOffset = 10, highlight = "相同文字")
        val mark = mark(0, 4, location)
        assertEquals(mark, selectedEpubAnnotation(listOf(mark), location))
        assertEquals(mark, selectedEpubAnnotation(listOf(mark), location.copy(textOffset = 11, highlight = "同文")))
        assertNull(selectedEpubAnnotation(listOf(mark), location.copy(textOffset = 9)))
        assertNull(selectedEpubAnnotation(listOf(mark), location.copy(textOffset = 11)))
        assertNull(selectedEpubAnnotation(listOf(mark), location.copy(textOffset = 30)))
        assertNull(selectedEpubAnnotation(listOf(mark), location.copy(cssSelector = "#p2")))
        assertNull(selectedEpubAnnotation(listOf(mark), location.copy(href = "other.xhtml")))
    }

    @Test fun expandingSingleCharacterSelectionCreatesNewEpubMark() {
        val location = EpubLocation("chapter.xhtml", cssSelector = "#p1", textOffset = 10, highlight = "字")
        val mark = mark(0, 1, location)
        assertEquals(mark, selectedEpubAnnotation(listOf(mark), location))
        listOf(
            location.copy(highlight = "字后"),
            location.copy(textOffset = 9, highlight = "前字"),
            location.copy(textOffset = 9, highlight = "前字后"),
        ).forEach { selection -> assertNull(selectedEpubAnnotation(listOf(mark), selection)) }
    }

    @Test fun smallestContainingEpubMarkWinsRegardlessOfListOrder() {
        val location = EpubLocation("chapter.xhtml", cssSelector = "#p1", textOffset = 10, highlight = "前字后")
        val outer = mark(0, 3, location).copy(id = 1)
        val inner = mark(0, 1, location.copy(textOffset = 11, highlight = "字")).copy(id = 2)
        listOf(listOf(outer, inner), listOf(inner, outer)).forEach { marks ->
            assertEquals(inner, selectedEpubAnnotation(marks, inner.locator!!.epub!!))
        }
    }

    @Test fun epubWithoutOffsetsRequiresSameTextAndContext() {
        val location = EpubLocation("chapter.xhtml", cssSelector = "#p1", highlight = "字", before = "前", after = "后")
        val mark = mark(0, 1, location)
        assertEquals(mark, selectedEpubAnnotation(listOf(mark), location))
        assertNull(selectedEpubAnnotation(listOf(mark), location.copy(highlight = "字后")))
        assertNull(selectedEpubAnnotation(listOf(mark), location.copy(before = "另一处")))
        assertNull(selectedEpubAnnotation(listOf(mark), location.copy(highlight = "")))
    }
}

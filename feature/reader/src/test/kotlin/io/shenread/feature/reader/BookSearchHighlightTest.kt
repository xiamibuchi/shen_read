package io.shenread.feature.reader

import com.google.common.truth.Truth.assertThat
import io.shenread.core.model.book.*
import org.junit.Test

class BookSearchHighlightTest {
    private val chapter = BookChapter(BookId("text"), 0, "第一章")
    private val content = ChapterContent(
        chapter,
        "xyzxyz",
        revision = "r1",
        originalText = "abc",
        offsetMap = TextOffsetMap(listOf(listOf(TextEdit(0, 3, 6)))),
    )
    private val hit = BookSearchHit(
        "second",
        chapter.title,
        "xyzxyz",
        3,
        6,
        ReadingLocator("r1", 0, 0, endOffset = 3),
        displayStartInChapter = 3,
        displayEndInChapter = 6,
    )

    @Test fun secondMatchInExpandedReplacementHighlightsOnlyItsDisplayedRange() {
        val overlays = bookSearchHighlight(content, hit, 1)
        assertThat(overlays.single().range).isEqualTo(3 until 6)
    }

    @Test fun insertedTextCanHighlightEvenWithAnEmptyOriginalRange() {
        val inserted = content.copy(
            text = "xyzabc",
            offsetMap = TextOffsetMap(listOf(listOf(TextEdit(0, 0, 3)))),
        )
        val result = bookSearchHighlight(
            inserted,
            hit.copy(locator = hit.locator.copy(endOffset = 0), displayStartInChapter = 0, displayEndInChapter = 3),
            1,
        )
        assertThat(result.single().range).isEqualTo(0 until 3)
    }

    @Test fun changedContentAndDifferentWindowsDoNotShowAnOldHighlight() {
        assertThat(bookSearchHighlight(content.copy(revision = "r2"), hit, 1)).isEmpty()
        assertThat(bookSearchHighlight(content.copy(windowOffset = Long.MAX_VALUE / 2), hit, 1)).isEmpty()
        assertThat(bookSearchHighlight(content, null, 1)).isEmpty()
    }
}

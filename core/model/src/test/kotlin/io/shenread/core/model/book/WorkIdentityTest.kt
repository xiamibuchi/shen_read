package io.shenread.core.model.book

import org.junit.Assert.*
import org.junit.Test

class WorkIdentityTest {
    @Test fun unicodeSpacesWidthAndCaseAreNormalizedWithoutRemovingVersionLabels() {
        assertEquals(key("  ＡＢＣ\u3000第一卷 ", "Ａ 作者"), key("abc 第一卷", "a  作者"))
        assertNull(key("书 第一卷", "作者").match(key("书 第二卷", "作者")))
        assertNull(key("书 2025版", "作者").match(key("书 2026版", "作者")))
    }

    @Test fun absentAuthorIsOnlyPossibleAndDifferentKnownAuthorsDoNotMatch() {
        assertEquals(WorkMatch.POSSIBLE_TITLE, key("书", "").match(key("书", "作者")))
        assertEquals(WorkMatch.POSSIBLE_TITLE, key("书", "").match(key("书", "")))
        assertEquals(WorkMatch.SAME_WORK, key("书", "作者").match(key("书", "作者")))
        assertNull(key("书", "甲").match(key("书", "乙")))
        assertNull(key(" ", "作者").match(key("", "作者")))
    }

    @Test fun matchingTitleNeverAllowsDifferentContentTypes() {
        BookType.entries.filter { it != BookType.TEXT }.forEach { type ->
            assertNull(key("书", "作者").match(WorkIdentity.of("书", "作者", type)))
        }
    }

    @Test fun stableIdWinsOverRenamedMetadataAndHistoryIsStillACandidate() {
        val book = Book(BookId("stable"), "新书名", "新作者", "source", null, null, 0, 0, null, null, 0)
        val history = BookSummary(book.id, "旧名", "旧作者", null, null, onShelf = false)
        val other = history.copy(id = BookId("other"), name = book.name, author = "", archived = true)
        val candidates = book.workCandidates(listOf(other, history))
        assertEquals(listOf(WorkMatch.SAME_INSTANCE, WorkMatch.POSSIBLE_TITLE), candidates.map { it.match })
        assertFalse(candidates.first().book.onShelf)
    }

    private fun key(title: String, author: String) = WorkIdentity.of(title, author, BookType.TEXT)
}

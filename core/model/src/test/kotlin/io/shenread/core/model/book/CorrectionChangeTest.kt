package io.shenread.core.model.book

import org.junit.Assert.*
import org.junit.Test

class CorrectionChangeTest {
    @Test fun replacementMovesOnlyFollowingOffsets() {
        val edit = CorrectionChange.between("错别字", "正确的字", 10)
        assertEquals(10L, edit.move(10))
        assertEquals(15L, edit.move(14))
        assertEquals("正确的字", "错别字".replaceRange((edit.start - 10).toInt(), (edit.end - 10).toInt(), edit.text))
    }

    @Test fun emojiReplacementKeepsCompleteSurrogatePairs() {
        val edit = CorrectionChange.between("甲😀乙", "甲😁乙")
        assertEquals(1L, edit.start)
        assertEquals(3L, edit.end)
        assertEquals("😁", edit.text)
    }

    @Test fun insertionAndDeletionKeepFarBookmarksStable() {
        val insert = CorrectionChange.between("甲乙", "甲新增乙", 100)
        assertEquals(202L, insert.move(200))
        val remove = CorrectionChange(101, 103, "")
        assertEquals(200L, remove.move(202))
        assertEquals(101L, remove.move(102))
    }

    @Test fun separateCorrectionsDoNotConsumeUnchangedMiddleText() {
        val changes = CorrectionDiff.changes("错字、重点文字、错字", "正字、重点文字、正字")
        assertEquals(2, changes.size)
        assertTrue(changes.none { it.start < 8 && it.end > 3 })
        assertEquals("正字、重点文字、正字", apply("错字、重点文字、错字", changes))
    }

    @Test fun boundedDiffReconstructsMixedUnicodeEdits() {
        val random = kotlin.random.Random(17)
        val alphabet = listOf("甲", "乙", "😀", "😁", "a", " ", "\n")
        repeat(500) {
            val old = (0 until random.nextInt(30)).joinToString("") { alphabet.random(random) }
            val new = (0 until random.nextInt(30)).joinToString("") { alphabet.random(random) }
            assertEquals(new, apply(old, CorrectionDiff.changes(old, new)))
        }
    }

    private fun apply(old: String, changes: List<CorrectionChange>): String = changes.sortedByDescending {
        it.start
    }.fold(old) { text, change ->
        text.replaceRange(change.start.toInt(), change.end.toInt(), change.text)
    }
}

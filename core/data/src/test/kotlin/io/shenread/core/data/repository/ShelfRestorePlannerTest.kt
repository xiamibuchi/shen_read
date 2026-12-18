package io.shenread.core.data.repository

import io.shenread.core.database.entity.BookEntity
import io.shenread.core.database.entity.BookGroupEntity
import io.shenread.core.model.book.*
import org.junit.Assert.*
import org.junit.Test

class ShelfRestorePlannerTest {
    @Test fun sameWorkDoesNotOverwriteOldVersionOrAssumeProgressCompatibility() {
        val plan = plan(listOf(book("new")), listOf(book("old")))
        val row = plan.rows.single()
        assertEquals(ShelfRestoreAction.KEEP, row.defaultAction)
        assertEquals(WorkMatch.SAME_WORK, row.candidates.single().match)
        assertTrue(ShelfRestoreAction.ADD in row.actions)
        assertFalse(ShelfRestoreAction.RESTORE_ORGANIZATION in row.actions)
    }

    @Test fun sameInstanceKeepsLocalOrganizationAndExplicitRestoreFlagsDefaultOff() {
        val plan = plan(listOf(book("same")), listOf(book("same", groupId = 7)))
        assertEquals(ShelfRestoreAction.KEEP, plan.rows.single().defaultAction)
        assertTrue(ShelfRestoreAction.RESTORE_ORGANIZATION in plan.rows.single().actions)
        assertFalse(plan.defaults().single().restoreGroup)
        assertFalse(plan.defaults().single().restoreShelfState)
    }

    @Test fun withinBatchDuplicatesRemainVisibleWithConservativeDefaults() {
        val plan = plan(listOf(book("first"), book("second", author = "")))
        assertEquals(2, plan.rows.size)
        assertEquals(listOf(ShelfRestoreAction.ADD, ShelfRestoreAction.SKIP), plan.rows.map { it.defaultAction })
        assertTrue(ShelfRestoreAction.ADD in plan.rows.last().actions)
    }

    @Test fun missingOriginalCannotBeAddedButArchiveOriginalCan() {
        val input = listOf(book("local", origin = "loc_book:epub"))
        assertEquals(setOf(ShelfRestoreAction.SKIP), plan(input).rows.single().actions)
        assertEquals(ShelfRestoreAction.ADD, plan(input, archive = true).rows.single().defaultAction)
    }

    @Test fun stableIdAfterSourceChangeIsNotAddedAgain() {
        val old = book("stable").copy(sourceBookUrl = "current-url")
        val plan = plan(listOf(book("current-url")), listOf(old))
        assertEquals(WorkMatch.SAME_INSTANCE, plan.rows.single().candidates.single().match)
        assertFalse(ShelfRestoreAction.ADD in plan.rows.single().actions)
    }

    @Test fun choicesCannotOmitDuplicateOrForgeActions() {
        val plan = plan(listOf(book("one")))
        listOf(
            emptyList(),
            plan.defaults() + plan.defaults(),
            listOf(ShelfRestoreChoice(BookId("one"), ShelfRestoreAction.RESTORE_ORGANIZATION)),
            listOf(ShelfRestoreChoice(BookId("one"), ShelfRestoreAction.ADD, restoreGroup = true)),
        ).forEach { invalid ->
            assertTrue(runCatching { ShelfRestorePlanner.validate(plan, invalid) }.isFailure)
        }
        ShelfRestorePlanner.validate(plan, plan.defaults())
    }

    private fun plan(input: List<BookEntity>, existing: List<BookEntity> = emptyList(), archive: Boolean = false) =
        ShelfRestorePlanner.plan(
            "token",
            ShelfManifest(
                books = input,
                groups = listOf(BookGroupEntity(7, "分组", 0)),
                entries = emptyList(),
                positions = emptyList(),
            ),
            existing,
            emptyList(),
            archive,
        )

    private fun book(id: String, author: String = "作者", groupId: Long = 0, origin: String = "source") =
        BookEntity(id, "书名", author, origin, null, null, groupId, 0, null, null, 0)
}

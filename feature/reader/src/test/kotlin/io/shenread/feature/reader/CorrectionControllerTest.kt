package io.shenread.feature.reader

import io.mockk.*
import io.shenread.core.data.repository.BookCorrectionRepository
import io.shenread.core.model.book.*
import kotlinx.coroutines.test.*
import org.junit.Assert.*
import org.junit.Test

@OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
class CorrectionControllerTest {
    @Test fun undoInsideEditorLoadsTheRestoredDraftAndRetainsTheEditor() = runTest {
        val repository = mockk<BookCorrectionRepository>()
        val id = BookId("book")
        val edited = ReadingLocator("edited", 20, 0)
        val restored = edited.copy(revision = "original")
        val draft = BookCorrection(id, "edited", "txt", "第一章", listOf(CorrectionPart("body", "校订后")), edited)
        val original = draft.copy(
            revision = "original",
            parts = listOf(CorrectionPart("body", "原文")),
            resume = restored,
        )
        coEvery { repository.draft(id, edited, null) } returns draft
        coEvery { repository.undo(id, edited) } returns restored
        coEvery { repository.draft(id, restored, null) } returns original
        var resumed: ReadingLocator? = null
        val controller = CorrectionController(this, { repository }, {}, { resumed = it }, {})
        controller.open(id, edited)
        advanceUntilIdle()
        controller.undoInEditor()
        advanceUntilIdle()
        assertEquals(original, controller.draft.value)
        assertEquals(restored, resumed)
        assertFalse(controller.busy.value)
        assertNull(controller.error.value)
    }

    @Test fun failedUndoKeepsTheExistingEditingSnapshotAndReportsTheReason() = runTest {
        val repository = mockk<BookCorrectionRepository>()
        val id = BookId("book")
        val anchor = ReadingLocator("r", 0, 0)
        val draft = BookCorrection(id, "r", "txt", "第一章", listOf(CorrectionPart("body", "原文")), anchor)
        coEvery { repository.draft(id, anchor, null) } returns draft
        coEvery { repository.undo(id, anchor) } throws IllegalStateException("没有可撤销的校订")
        val controller = CorrectionController(this, { repository }, {}, {}, {})
        controller.open(id, anchor)
        advanceUntilIdle()
        controller.undoInEditor()
        advanceUntilIdle()
        assertEquals(draft, controller.draft.value)
        assertEquals("没有可撤销的校订", controller.error.value)
        assertFalse(controller.busy.value)
    }
}

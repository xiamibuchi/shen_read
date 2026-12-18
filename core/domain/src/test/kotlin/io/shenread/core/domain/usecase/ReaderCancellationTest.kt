package io.shenread.core.domain.usecase

import io.mockk.coEvery
import io.mockk.mockk
import io.shenread.core.contracts.repository.BookRepository
import io.shenread.core.contracts.repository.ChapterRepository
import io.shenread.core.model.book.BookId
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.test.runTest
import org.junit.Test

class ReaderCancellationTest {
    @Test
    fun chapterLoadDoesNotConvertCancellationIntoFailure() = runTest {
        val chapters = mockk<ChapterRepository>()
        val books = mockk<BookRepository>()
        coEvery { chapters.getContent(any(), any()) } throws CancellationException("cancel")
        val loader = LoadChapterUseCase(chapters, books, mockk())
        try {
            loader(BookId("book"), 0)
            error("Cancellation was swallowed")
        } catch (_: CancellationException) {
            // Cancellation must propagate beyond Result.
        }
    }
}

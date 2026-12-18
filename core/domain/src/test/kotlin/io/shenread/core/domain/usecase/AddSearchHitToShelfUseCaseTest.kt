package io.shenread.core.domain.usecase

import com.google.common.truth.Truth.assertThat
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.mockk
import io.mockk.slot
import io.shenread.core.contracts.repository.BookRepository
import io.shenread.core.contracts.repository.BookSourceRepository
import io.shenread.core.model.book.Book
import io.shenread.core.model.book.BookId
import io.shenread.core.model.book.BookType
import io.shenread.core.model.source.BookSource
import io.shenread.core.model.source.SearchHit
import io.shenread.core.model.source.SearchResult
import kotlinx.coroutines.test.runTest
import org.junit.Test

class AddSearchHitToShelfUseCaseTest {
    private val books = mockk<BookRepository>()
    private val sources = mockk<BookSourceRepository>()
    private val useCase = AddSearchHitToShelfUseCase(books, sources)
    private val hit = SearchHit(
        SearchResult("漫画", "画家", "https://source.test/book/1", intro = "作品简介"),
        "https://source.test",
        "漫画源",
        sourceType = 2,
    )

    @Test fun `entry type is persisted even when the source has a different default`() = runTest {
        val video = hit.copy(result = hit.result.copy(type = BookType.VIDEO))
        val id = BookId(video.result.bookUrl)
        coEvery { books.getBook(id) } returns null
        coEvery { books.findBySource(video.sourceUrl, video.result.bookUrl) } returns null
        coEvery { books.saveForReading(any()) } returns id
        assertThat(PrepareSearchHitForReadingUseCase(useCase)(video)).isEqualTo(id)
        coVerify { books.saveForReading(match { it.type == BookType.VIDEO }) }
    }

    @Test fun `identified media updates an old record without replacing its reading identity`() = runTest {
        val audio = hit.copy(result = hit.result.copy(type = BookType.AUDIO))
        val id = BookId(audio.result.bookUrl)
        coEvery { books.getBook(id) } returns Book(id, "原书", "作者", hit.sourceUrl, null, null, 8, 10, "第三章", 123, 456)
        coEvery { books.updateSourceType(id, hit.sourceUrl, hit.result.bookUrl, BookType.AUDIO) } returns Unit
        assertThat(PrepareSearchHitForReadingUseCase(useCase)(audio)).isEqualTo(id)
        coVerify { books.updateSourceType(id, hit.sourceUrl, hit.result.bookUrl, BookType.AUDIO) }
        coVerify(exactly = 0) { books.upsert(any()) }
    }

    @Test fun `opening details creates unshelved identity and respects returned stable ID`() = runTest {
        coEvery { books.getBook(any()) } returns null
        coEvery { sources.getSource(any()) } returns null
        coEvery { books.saveForReading(any()) } returns BookId("stable-id")
        assertThat(PrepareSearchHitForReadingUseCase(useCase)(hit)).isEqualTo(BookId("stable-id"))
        coVerify(exactly = 0) { books.upsert(any()) }
        coVerify(exactly = 0) { books.restoreToShelf(any()) }
    }

    @Test fun `opening an existing detail never promotes it to shelf or overwrites progress`() = runTest {
        val id = BookId(hit.result.bookUrl)
        coEvery { books.getBook(id) } returns Book(id, "原书", "作者", hit.sourceUrl, null, null, 0, 10, "第三章", 123, 456)
        assertThat(PrepareSearchHitForReadingUseCase(useCase)(hit)).isEqualTo(id)
        coVerify(exactly = 0) { books.upsert(any()) }
        coVerify(exactly = 0) { books.restoreToShelf(any()) }
        coVerify(exactly = 0) { books.saveForReading(any()) }
    }

    @Test
    fun `adding URL detail preserves intro and source media type`() = runTest {
        coEvery { books.getBook(any()) } returns null
        coEvery { sources.getSource(hit.sourceUrl) } returns BookSource(hit.sourceUrl, hit.sourceName, type = 2)
        val stored = slot<Book>()
        coEvery { books.saveForReading(capture(stored)) } returns BookId(hit.result.bookUrl)
        coEvery { books.restoreToShelf(any()) } returns Unit

        assertThat(useCase(hit)).isEqualTo(BookId(hit.result.bookUrl))
        assertThat(stored.captured.intro).isEqualTo("作品简介")
        assertThat(stored.captured.origin).isEqualTo(hit.sourceUrl)
        assertThat(stored.captured.type).isEqualTo(BookType.IMAGE)
    }

    @Test fun `adding current URL after source change restores returned stable identity`() = runTest {
        coEvery { books.getBook(any()) } returns null
        coEvery { sources.getSource(any()) } returns null
        coEvery { books.saveForReading(any()) } returns BookId("original-stable-id")
        coEvery { books.restoreToShelf(any()) } returns Unit
        assertThat(useCase(hit)).isEqualTo(BookId("original-stable-id"))
        coVerify(exactly = 1) { books.restoreToShelf(BookId("original-stable-id")) }
        coVerify(exactly = 0) { books.upsert(any()) }
    }

    @Test
    fun `adding existing URL does not overwrite group or reading progress`() = runTest {
        val id = BookId(hit.result.bookUrl)
        val existing = Book(
            id, "漫画", "画家", hit.sourceUrl, null, "原简介", 8, 20, "第十话", 123, 456,
            type = BookType.IMAGE,
        )
        coEvery { books.getBook(id) } returns existing
        coEvery { books.restoreToShelf(id) } returns Unit

        assertThat(useCase(hit)).isEqualTo(id)
        coVerify(exactly = 0) { books.upsert(any()) }
        coVerify(exactly = 1) { books.restoreToShelf(id) }
    }
}

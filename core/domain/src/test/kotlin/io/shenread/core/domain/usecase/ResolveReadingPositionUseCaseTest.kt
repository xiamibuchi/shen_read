package io.shenread.core.domain.usecase

import com.google.common.truth.Truth.assertThat
import io.mockk.*
import io.shenread.core.contracts.repository.BookRepository
import io.shenread.core.contracts.repository.LocalBookRepository
import io.shenread.core.model.book.*
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.runTest
import org.junit.Test

class ResolveReadingPositionUseCaseTest {
    private val id = BookId("stable")
    private val positions = mockk<LocalBookRepository>()
    private val chapters = mockk<LoadChapterUseCase>()
    private val books = mockk<BookRepository>()
    private val book = Book(id, "书", "作者", "new-source", null, null, 0, 3, null, null, 0, sourceBookUrl = "new/book")
    private val first = BookChapter(id, 0, "第一章", url = "new/1")
    private val target = BookChapter(id, 2, "第三章", url = "new/3")
    private val anchor = ReadingLocator(
        "same",
        4,
        0,
        resource = "chapter:0",
        offsetInChapter = 4,
        chapterTitle = "第3章",
        chapterUrl = "old/3",
        sourceKey = ReadingSource.key("old-source", "old/book"),
    )
    private val resolver = ResolveReadingPositionUseCase(positions, chapters, books)

    private fun prepare(list: List<BookChapter> = listOf(first, target)) {
        every { chapters.observeChapters(id) } returns flowOf(list)
        coEvery { books.getBook(id) } returns book
        coEvery { chapters(id, any(), any()) } returns Result.failure(IllegalStateException("未准备的章节"))
    }

    @Test fun sourceChangedUsesMatchedChapterEvenWhenTheOldIndexContainsTheSameRevision() = runTest {
        prepare()
        coEvery { chapters(id, target.index, any()) } returns
            Result.success(ChapterContent(target, "abcdef", revision = "same"))
        coEvery { chapters(id, first.index, any()) } returns
            Result.success(ChapterContent(first, "abcdef", revision = "same"))
        val match = resolver(id, anchor)
        assertThat(match.kind).isEqualTo(AnchorMatchKind.EXACT)
        assertThat(match.locator!!.chapterIndex).isEqualTo(target.index)
        assertThat(match.locator!!.offsetInChapter).isEqualTo(4L)
        coVerify(exactly = 0) { chapters(id, first.index, any()) }
    }

    @Test fun duplicateTitlesRequireChoiceWithoutFetchingOrUsingOldIndex() = runTest {
        val duplicate = target.copy(index = 4, url = "new/other")
        prepare(listOf(first, target, duplicate))
        val match = resolver(id, anchor)
        assertThat(match.kind).isEqualTo(AnchorMatchKind.CHOOSE)
        assertThat(match.locator).isNull()
        assertThat(match.candidates).containsExactly(target, duplicate).inOrder()
        coVerify(exactly = 0) { chapters(id, any(), any()) }
    }

    @Test fun chapterUrlIsTrustedOnlyForTheCurrentSourceIdentity() = runTest {
        prepare()
        coEvery { chapters(id, target.index, any()) } returns
            Result.success(ChapterContent(target, "abcdef", revision = "same"))
        val oldSource = resolver(id, anchor.copy(chapterUrl = first.url))
        assertThat(oldSource.locator!!.chapterIndex).isEqualTo(target.index)
        val current = anchor.copy(
            chapterTitle = "旧标题",
            chapterUrl = target.url,
            sourceKey = ReadingSource.key(book.origin, book.sourceBookUrl),
        )
        assertThat(resolver(id, current).locator!!.chapterIndex).isEqualTo(target.index)
    }

    @Test fun migratedBookWithoutSourceBookUrlUsesTheStableBookUrlForSourceIdentity() = runTest {
        prepare()
        val migrated = book.copy(sourceBookUrl = "")
        coEvery { books.getBook(id) } returns migrated
        val source = ReadingSource.key(migrated.origin, migrated.id.value)
        coEvery { chapters(id, target.index, any()) } returns
            Result.success(ChapterContent(target, "abcdef", revision = "same", sourceKey = source))
        val saved = anchor.copy(chapterTitle = "旧标题", chapterUrl = target.url, sourceKey = source)
        assertThat(resolver(id, saved).kind).isEqualTo(AnchorMatchKind.EXACT)
        assertThat(resolver(id, saved).locator!!.chapterIndex).isEqualTo(target.index)
    }

    @Test fun missingTitleAndLegacyIdentityOfferManualCandidatesWithoutInventingAnOffset() = runTest {
        prepare()
        val missing = resolver(id, anchor.copy(chapterTitle = "第四章"))
        assertThat(missing.kind).isEqualTo(AnchorMatchKind.CHOOSE)
        assertThat(missing.candidates).containsExactly(first, target).inOrder()
        val legacy = resolver(id, anchor.copy(chapterTitle = null, chapterUrl = null, sourceKey = null))
        assertThat(legacy.kind).isEqualTo(AnchorMatchKind.CHOOSE)
        assertThat(legacy.locator).isNull()
        coVerify(exactly = 0) { chapters(id, any(), any()) }
    }

    @Test fun matchedChapterLoadingFailurePreservesCandidateForRetry() = runTest {
        prepare()
        val match = resolver(id, anchor)
        assertThat(match.kind).isEqualTo(AnchorMatchKind.MISSING)
        assertThat(match.candidates).containsExactly(target)
        assertThat(match.locator).isNull()
    }

    @Test fun originalTextContextDeterminesExactApproximateOrMissingWithinTheMatchedChapter() = runTest {
        prepare()
        val saved = anchor.copy(revision = "old", quote = "目标", before = "旧", after = "端")
        coEvery { chapters(id, target.index, any()) } returns
            Result.success(ChapterContent(target, "旧目标端", revision = "new"))
        assertThat(resolver(id, saved).kind).isEqualTo(AnchorMatchKind.EXACT)
        coEvery { chapters(id, target.index, any()) } returns
            Result.success(ChapterContent(target, "新目标尾", revision = "new"))
        assertThat(resolver(id, saved).kind).isEqualTo(AnchorMatchKind.APPROXIMATE)
        coEvery { chapters(id, target.index, any()) } returns
            Result.success(ChapterContent(target, "旧目标端旧目标端", revision = "new"))
        assertThat(resolver(id, saved).locator).isNull()
    }

    @Test fun sourceChangingDuringContentLoadCannotPublishAnOldResolution() = runTest {
        prepare()
        coEvery { books.getBook(id) } returnsMany listOf(book, book.copy(origin = "third-source"))
        coEvery { chapters(id, target.index, any()) } returns
            Result.success(ChapterContent(target, "abcdef", revision = "same"))
        val match = resolver(id, anchor)
        assertThat(match.kind).isEqualTo(AnchorMatchKind.MISSING)
        assertThat(match.locator).isNull()
    }

    @Test fun localTxtUsesExistingRevisionResolverWithoutChapterFetches() = runTest {
        coEvery { books.getBook(id) } returns book.copy(origin = "loc_book")
        val saved = anchor.copy(resource = "txt")
        val moved = saved.copy(offset = 40, offsetInChapter = 40)
        coEvery { positions.resolve(id, saved) } returns moved
        val match = resolver(id, saved)
        assertThat(match.kind).isEqualTo(AnchorMatchKind.EXACT)
        assertThat(match.locator).isEqualTo(moved)
        coEvery { positions.resolve(id, saved) } returns null
        assertThat(resolver(id, saved).kind).isEqualTo(AnchorMatchKind.MISSING)
        verify(exactly = 0) { chapters.observeChapters(any()) }
        coVerify(exactly = 0) { chapters(any(), any(), any()) }
    }

    @Test fun legacyNetworkTxtResourceCannotBypassSourceAndChapterMatching() = runTest {
        prepare()
        coEvery { chapters(id, target.index, any()) } returns
            Result.success(ChapterContent(target, "abcdef", revision = "same"))
        val saved = anchor.copy(resource = "txt")
        val match = resolver(id, saved)
        assertThat(match.kind).isEqualTo(AnchorMatchKind.EXACT)
        assertThat(match.locator!!.chapterIndex).isEqualTo(target.index)
        assertThat(match.locator!!.offsetInChapter).isEqualTo(4L)
        coVerify(exactly = 0) { positions.resolve(any(), any()) }
        coVerify(exactly = 0) { chapters(id, first.index, any()) }
    }
}

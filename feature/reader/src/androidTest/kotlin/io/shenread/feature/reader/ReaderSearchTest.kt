package io.shenread.feature.reader

import android.content.Context
import androidx.lifecycle.SavedStateHandle
import com.google.common.truth.Truth.assertThat
import io.mockk.*
import io.shenread.core.contracts.repository.BookRepository
import io.shenread.core.contracts.repository.LocalBookRepository
import io.shenread.core.contracts.repository.ProgressSyncRepository
import io.shenread.core.contracts.repository.ReadingPositionSession
import io.shenread.core.contracts.repository.ReplaceRuleRepository
import io.shenread.core.data.repository.BookmarkRepository
import io.shenread.core.data.repository.HighlightRepository
import io.shenread.core.data.repository.ReaderSettingsRepository
import io.shenread.core.domain.usecase.LoadChapterUseCase
import io.shenread.core.domain.usecase.SearchBookUseCase
import io.shenread.core.domain.usecase.SyncChaptersUseCase
import io.shenread.core.model.book.*
import io.shenread.core.model.settings.ReaderSettings
import io.shenread.feature.reader.aloud.ReadAloudStateHolder
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.*
import kotlinx.coroutines.withContext
import org.junit.After
import org.junit.Before
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class ReaderSearchTest {
    private val id = BookId("local:search-test")
    private val book = Book(id, "搜索测试书", "作者", "loc_book", null, null, 0, 3, null, null, 0)
    private val chapters = (0..2).map { BookChapter(id, it, "第${it + 1}章") }
    private val loader = mockk<LoadChapterUseCase>()
    private val sync = mockk<SyncChaptersUseCase>()
    private val local = mockk<LocalBookRepository>(relaxed = true)
    private val books = mockk<BookRepository>()
    private val settings = mockk<ReaderSettingsRepository>()
    private val bookmarks = mockk<BookmarkRepository>()
    private val highlights = mockk<HighlightRepository>(relaxed = true)
    private val rules = mockk<ReplaceRuleRepository>()
    private val search = mockk<SearchBookUseCase>()
    private val recorded = mutableListOf<ReadingLocator>()
    private lateinit var applicationScope: CoroutineScope

    @Before fun setup() {
        ReadAloudStateHolder.reset()
        Dispatchers.setMain(StandardTestDispatcher())
        applicationScope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
        every { local.openPositionSession(id) } returns object : ReadingPositionSession {
            override fun record(locator: ReadingLocator) {
                recorded += locator
            }
            override suspend fun flush() = Unit
        }
        coEvery { local.position(id) } returns null
        coEvery { local.resolve(id, any()) } answers { secondArg() }
        coEvery { local.length(id) } returns 3000L
        coEvery { books.getBook(id) } returns book
        every { books.observeBook(id) } returns flowOf(book)
        every { loader.observeChapters(id) } returns flowOf(chapters)
        coEvery { loader(id, any(), any()) } answers { Result.success(content(secondArg())) }
        coEvery { sync(id, any()) } returns chapters.size
        every { settings.settings } returns flowOf(ReaderSettings())
        every { bookmarks.observeByBook(id) } returns flowOf(emptyList())
        every { rules.observeAll() } returns MutableStateFlow(emptyList())
        every { search(id, any()) } returns flowOf(BookSearchResult(finished = true))
        coEvery { search.validate(id, any()) } returns true
    }

    @After fun cleanup() {
        applicationScope.cancel()
        ReadAloudStateHolder.reset()
        Dispatchers.resetMain()
    }

    private fun content(index: Int) = ChapterContent(
        chapters[index],
        "正文".repeat(250),
        revision = "r1",
        canonicalStart = index * 1000L,
        isLocal = true,
    )

    private fun hit(chapter: Int = 1, offset: Int = 20) = BookSearchHit(
        "hit-$chapter-$offset",
        chapters[chapter].title,
        "前文正文后文",
        2,
        4,
        content(chapter).locatorAt(offset, offset + 2),
        "rules",
    )

    private fun reader() = ReaderViewModel(
        savedStateHandle = SavedStateHandle(mapOf("bookId" to id.value, "chapterIndex" to -1)),
        context = mockk<Context>(),
        loadChapter = loader,
        syncChapters = sync,
        settingsRepository = settings,
        bookmarkRepository = bookmarks,
        highlightRepository = highlights,
        localBooks = local,
        syncedPositions = mockk<ProgressSyncRepository> { coEvery { resumeIfUnread(any()) } returns null },
        books = books,
        rules = rules,
        assetDownloads = mockk(relaxed = true),
        publications = mockk(relaxed = true),
        applicationScope = applicationScope,
        searchBook = search,
    )

    private fun TestScope.startReader(): ReaderViewModel {
        val vm = reader()
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { vm.uiState.collect {} }
        runCurrent()
        assertThat((vm.uiState.value as ReaderUiState.Reading).chapter.index).isEqualTo(0)
        vm.onPageChanged(80)
        return vm
    }

    @Test fun queryAndPreviewDoNotSaveProgressOrLoadAdditionalChapters() = runTest {
        val vm = startReader()
        val before = recorded.toList()
        clearMocks(loader, recordedCalls = true, answers = false)
        val found = hit()
        every { search(id, BookSearchQuery("正文")) } returns flowOf(
            BookSearchResult(listOf(found), 1, 3, 1, 2, finished = true),
        )
        vm.openBookSearch()
        vm.updateBookSearch(BookSearchQuery("正文"))
        advanceTimeBy(300)
        runCurrent()
        assertThat(vm.bookSearchVisible.value).isTrue()
        assertThat(vm.bookSearchState.value.result.hits).containsExactly(found)
        assertThat(vm.searchAnchor.value).isNull()
        assertThat(recorded).containsExactlyElementsIn(before).inOrder()
        coVerify(exactly = 0) { loader(id, any(), any()) }
        vm.cancelBookSearch()
        vm.closeBookSearch()
        assertThat(vm.bookSearchVisible.value).isFalse()
        assertThat(recorded).containsExactlyElementsIn(before).inOrder()
    }

    @Test fun reopeningCurrentChapterSearchUsesTheChapterNowBeingRead() = runTest {
        val vm = startReader()
        val scanned = mutableListOf<BookSearchQuery>()
        every { search(id, any()) } answers {
            scanned += secondArg<BookSearchQuery>()
            flowOf(BookSearchResult(finished = true))
        }
        vm.openBookSearch()
        vm.updateBookSearch(BookSearchQuery("正文", chapterIndex = 0))
        advanceTimeBy(301)
        runCurrent()
        vm.closeBookSearch()
        vm.onJumpToChapter(1)
        runCurrent()
        vm.onPageChanged(60)
        val before = recorded.toList()
        assertThat(before.last().chapterIndex).isEqualTo(1)
        vm.openBookSearch()
        advanceTimeBy(301)
        runCurrent()
        assertThat(vm.bookSearchState.value.query.chapterIndex).isEqualTo(1)
        assertThat(scanned.map { it.chapterIndex }).containsExactly(0, 1).inOrder()
        assertThat(recorded).containsExactlyElementsIn(before).inOrder()
        assertThat(vm.searchAnchor.value).isNull()
    }

    @Test fun confirmedHitsHighlightSaveAndReturnToTheOriginalReadingPlace() = runTest {
        val vm = startReader()
        val first = hit(1, 20)
        vm.openSearchHit(first)
        runCurrent()
        val firstReading = vm.uiState.value as ReaderUiState.Reading
        assertThat(firstReading.chapter.index).isEqualTo(1)
        assertThat(firstReading.startAtOffset).isEqualTo(20)
        assertThat(vm.searchAnchor.value).isEqualTo(first.locator)
        assertThat(vm.canReturnFromSearch.value).isTrue()
        vm.onPageChanged(20)
        assertThat(recorded.last().offset).isEqualTo(1020L)
        val second = hit(2, 45)
        vm.openSearchHit(second)
        runCurrent()
        vm.onPageChanged(45)
        assertThat(recorded.last().offset).isEqualTo(2045L)
        assertThat(vm.searchAnchor.value).isEqualTo(second.locator)
        vm.returnFromSearch()
        runCurrent()
        val returned = vm.uiState.value as ReaderUiState.Reading
        assertThat(returned.chapter.index).isEqualTo(0)
        assertThat(returned.startAtOffset).isEqualTo(80)
        assertThat(vm.canReturnFromSearch.value).isFalse()
        assertThat(vm.searchAnchor.value).isNull()
        vm.onPageChanged(80)
        assertThat(recorded.last().offset).isEqualTo(80L)
    }

    @Test fun staleHitCannotNavigateHighlightOrChangeProgress() = runTest {
        val vm = startReader()
        val before = recorded.toList()
        val reading = vm.uiState.value
        clearMocks(loader, recordedCalls = true, answers = false)
        coEvery { search.validate(id, any()) } returns false
        vm.openSearchHit(hit())
        runCurrent()
        assertThat(vm.uiState.value).isEqualTo(reading)
        assertThat(recorded).containsExactlyElementsIn(before).inOrder()
        assertThat(vm.searchAnchor.value).isNull()
        assertThat(vm.canReturnFromSearch.value).isFalse()
        assertThat(vm.message.value).contains("已过期")
        coVerify(exactly = 0) { loader(id, any(), any()) }
    }

    @Test fun typingCancelsPreviousSearchAndKeepsOnlyTheLatestResults() = runTest {
        val vm = startReader()
        val cancelled = CompletableDeferred<Unit>()
        val old = hit(1, 20)
        val latest = hit(2, 45)
        every { search(id, BookSearchQuery("旧")) } returns flow {
            try {
                emit(BookSearchResult(listOf(old)))
                awaitCancellation()
            } finally {
                cancelled.complete(Unit)
            }
        }
        every { search(id, BookSearchQuery("最新")) } returns flowOf(
            BookSearchResult(listOf(latest), finished = true),
        )
        vm.openBookSearch()
        vm.updateBookSearch(BookSearchQuery("旧"))
        advanceTimeBy(300)
        runCurrent()
        assertThat(vm.bookSearchState.value.result.hits).containsExactly(old)
        vm.updateBookSearch(BookSearchQuery("中间"))
        vm.updateBookSearch(BookSearchQuery("最新"))
        advanceTimeBy(300)
        runCurrent()
        assertThat(cancelled.isCompleted).isTrue()
        assertThat(vm.bookSearchState.value.query.text).isEqualTo("最新")
        assertThat(vm.bookSearchState.value.result.hits).containsExactly(latest)
        assertThat(vm.bookSearchState.value.searching).isFalse()
        verify(exactly = 0) { search(id, BookSearchQuery("中间")) }
        assertThat(recorded).hasSize(1)
    }

    @Test fun slowValidationCannotOverrideALaterDirectoryNavigation() = runTest {
        val vm = startReader()
        val gate = CompletableDeferred<Unit>()
        val started = CompletableDeferred<Unit>()
        coEvery { search.validate(id, any()) } coAnswers {
            started.complete(Unit)
            withContext(NonCancellable) { gate.await() }
            true
        }
        vm.openSearchHit(hit(1))
        runCurrent()
        assertThat(started.isCompleted).isTrue()
        vm.onJumpToChapter(2)
        runCurrent()
        gate.complete(Unit)
        runCurrent()
        assertThat((vm.uiState.value as ReaderUiState.Reading).chapter.index).isEqualTo(2)
        assertThat(vm.searchAnchor.value).isNull()
        assertThat(vm.canReturnFromSearch.value).isFalse()
        assertThat(recorded).hasSize(1)
    }
}

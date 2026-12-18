package io.shenread.feature.reader

import android.content.ContextWrapper
import android.content.Intent
import androidx.lifecycle.SavedStateHandle
import androidx.test.platform.app.InstrumentationRegistry
import com.google.common.truth.Truth.assertThat
import io.mockk.*
import io.shenread.core.contracts.repository.*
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
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.*
import org.junit.After
import org.junit.Before
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class ReaderChapterSourcePositionTest {
    private val id = BookId("remote-source-position")
    private val book = Book(id, "远程书", "作者", "main", null, null, 0, 1, null, null, 0, "main/book")
    private val chapter = BookChapter(id, 0, "第一章", url = "main/chapter")
    private val sourceKey = ReadingSource.key(book.origin, book.sourceBookUrl)
    private val loader = mockk<LoadChapterUseCase>()
    private val sync = mockk<SyncChaptersUseCase>()
    private val positions = mockk<LocalBookRepository>(relaxed = true)
    private val books = mockk<BookRepository>()
    private val settings = mockk<ReaderSettingsRepository>()
    private val bookmarks = mockk<BookmarkRepository>()
    private val highlights = mockk<HighlightRepository>(relaxed = true)
    private val rules = mockk<ReplaceRuleRepository>()
    private val search = mockk<SearchBookUseCase>()
    private val recorded = mutableListOf<ReadingLocator>()
    private var text = "前文上下文" + "旧段落中的唯一阅读锚点。" + "这里是尾部上下文。"
    private var revision = "old"
    private lateinit var applicationScope: CoroutineScope

    @Before fun setup() {
        ReadAloudStateHolder.reset()
        Dispatchers.setMain(StandardTestDispatcher())
        applicationScope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
        every { positions.openPositionSession(id) } answers {
            object : ReadingPositionSession {
                override fun record(locator: ReadingLocator) {
                    recorded += locator
                }
                override suspend fun flush() = Unit
            }
        }
        coEvery { positions.position(id) } returns null
        coEvery { positions.length(id) } returns 0L
        coEvery { books.getBook(id) } returns book
        every { books.observeBook(id) } returns flowOf(book)
        every { loader.observeChapters(id) } returns flowOf(listOf(chapter))
        coEvery { loader(id, any(), any()) } answers { Result.success(content()) }
        coEvery { sync(id, any()) } returns 1
        every { settings.settings } returns flowOf(ReaderSettings())
        every { bookmarks.observeByBook(id) } returns flowOf(emptyList())
        every { rules.observeAll() } returns MutableStateFlow(emptyList())
        every { search(id, any()) } returns flowOf(BookSearchResult(finished = true))
    }

    @After fun cleanup() {
        applicationScope.cancel()
        ReadAloudStateHolder.reset()
        Dispatchers.resetMain()
    }

    private fun content() = ChapterContent(chapter, text, revision = revision, sourceKey = sourceKey)

    private fun TestScope.reader(): ReaderViewModel {
        // Use Android's real package identity; MockK Context reflection fails on API 31.
        val context = object : ContextWrapper(InstrumentationRegistry.getInstrumentation().targetContext) {
            override fun stopService(name: Intent) = true
        }
        val vm = ReaderViewModel(
            savedStateHandle = SavedStateHandle(mapOf("bookId" to id.value, "chapterIndex" to -1)),
            context = context,
            loadChapter = loader,
            syncChapters = sync,
            settingsRepository = settings,
            bookmarkRepository = bookmarks,
            highlightRepository = highlights,
            localBooks = positions,
            syncedPositions = mockk<ProgressSyncRepository> { coEvery { resumeIfUnread(any()) } returns null },
            books = books,
            rules = rules,
            assetDownloads = mockk(relaxed = true),
            publications = mockk(relaxed = true),
            applicationScope = applicationScope,
            searchBook = search,
        )
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { vm.uiState.collect {} }
        runCurrent()
        vm.onPageChanged(6)
        return vm
    }

    @Test fun mutationBlocksOldPageWritesAndShowsExistingPromptWhenQuoteDoesNotMatch() = runTest {
        val vm = reader()
        val original = vm.correctionSnapshot()!!.first
        val before = recorded.toList()
        val gate = CompletableDeferred<Unit>()
        val mutation = launch {
            vm.changeChapterSource(original) {
                gate.await()
                text = "替代来源完全不同的章节正文。"
                revision = "replacement"
            }
        }
        runCurrent()
        vm.onPageChanged(0)
        vm.flushPosition()
        assertThat(recorded).containsExactlyElementsIn(before).inOrder()
        gate.complete(Unit)
        mutation.join()
        runCurrent()
        assertThat(vm.pendingRestore.value?.original).isEqualTo(original)
        assertThat(vm.pendingRestore.value?.initial).isTrue()
        assertThat((vm.uiState.value as ReaderUiState.Reading).content).isEqualTo(text)
        vm.onPageChanged(0)
        vm.flushPosition()
        assertThat(recorded).containsExactlyElementsIn(before).inOrder()
        val previewReading = vm.uiState.value as ReaderUiState.Reading
        vm.onJumpToChapter(0)
        runCurrent()
        val acceptedReading = vm.uiState.value as ReaderUiState.Reading
        assertThat(acceptedReading.navigationId).isNotEqualTo(previewReading.navigationId)
        assertThat(acceptedReading.content).isEqualTo(previewReading.content)
        assertThat(acceptedReading.startAtOffset).isEqualTo(0)
        vm.onPageChanged(0)
        assertThat(recorded.last().revision).isEqualTo("replacement")
        coVerify(exactly = 1) { sync(id, any()) }
    }

    @Test fun exactQuoteRestoresOffsetAndInvalidatesOldSearchWithoutRefreshingDirectory() = runTest {
        val vm = reader()
        val original = vm.correctionSnapshot()!!.first
        vm.openBookSearch()
        vm.changeChapterSource(original) { revision = "replacement" }
        runCurrent()
        assertThat(vm.pendingRestore.value).isNull()
        val reading = vm.uiState.value as ReaderUiState.Reading
        assertThat(reading.startAtOffset).isEqualTo(6)
        assertThat(reading.document?.revision).isEqualTo("replacement")
        assertThat(vm.bookSearchVisible.value).isFalse()
        assertThat(vm.bookSearchState.value.result.hits).isEmpty()
        assertThat(vm.bookSearchState.value.result.error).contains("重新搜索")
        vm.onPageChanged(6)
        assertThat(recorded.last().revision).isEqualTo("replacement")
        coVerify(exactly = 1) { sync(id, any()) }
    }

    @Test fun failedMutationKeepsThePreviousBodyAndProgressAndCanBeRetried() = runTest {
        val vm = reader()
        val original = vm.correctionSnapshot()!!.first
        val before = recorded.toList()
        val failure = runCatching {
            vm.changeChapterSource(original) { error("版本检查失败") }
        }.exceptionOrNull()
        runCurrent()
        assertThat(failure?.message).isEqualTo("版本检查失败")
        assertThat(vm.pendingRestore.value).isNull()
        assertThat((vm.uiState.value as ReaderUiState.Reading).document?.revision).isEqualTo("old")
        assertThat((vm.uiState.value as ReaderUiState.Reading).startAtOffset).isEqualTo(6)
        assertThat(recorded).containsExactlyElementsIn(before).inOrder()
        vm.changeChapterSource(original) { revision = "retry" }
        runCurrent()
        assertThat((vm.uiState.value as ReaderUiState.Reading).document?.revision).isEqualTo("retry")
    }
}

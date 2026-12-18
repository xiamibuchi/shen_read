package io.shenread.feature.reader

import android.content.Context
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStore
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
import io.shenread.core.domain.usecase.SyncChaptersUseCase
import io.shenread.core.model.book.*
import io.shenread.core.model.settings.ReaderPageTurnEffect
import io.shenread.core.model.settings.ReaderSettings
import io.shenread.feature.reader.aloud.ReadAloudState
import io.shenread.feature.reader.aloud.ReadAloudStateHolder
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.filterIsInstance
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.*
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Before
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class ReaderPositionTest {
    private val id = BookId("local:test")
    private val chapter = BookChapter(id, 0, "全文")
    private val loader = mockk<LoadChapterUseCase>()
    private val local = mockk<LocalBookRepository>(relaxed = true)
    private val books = mockk<BookRepository>(relaxed = true)
    private val settings = mockk<ReaderSettingsRepository>()
    private val bookmarks = mockk<BookmarkRepository>()
    private val highlights = mockk<HighlightRepository>()
    private val sync = mockk<SyncChaptersUseCase>()
    private val rules = mockk<ReplaceRuleRepository>()
    private val assetDownloads = mockk<io.shenread.core.data.repository.BookAssetDownloads>(relaxed = true)
    private val recorded = mutableListOf<ReadingLocator>()
    private var claims = 0
    private var flushes = 0
    private var completedFlushes = 0
    private var flushGate: CompletableDeferred<Unit>? = null
    private lateinit var applicationScope: CoroutineScope
    private val book = Book(id, "测试书", "作者", "loc_book", null, null, 0, 1, null, null, 0)

    @Before fun setup() {
        ReadAloudStateHolder.reset()
        Dispatchers.setMain(StandardTestDispatcher())
        applicationScope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
        coEvery { books.getBook(id) } returns book
        every { books.observeBook(id) } returns flowOf(book)
        every { local.openPositionSession(id) } answers {
            val generation = ++claims
            object : ReadingPositionSession {
                override fun record(locator: ReadingLocator) {
                    if (generation == claims) recorded += locator
                }
                override suspend fun flush() {
                    if (generation != claims) return
                    flushes++
                    flushGate?.await()
                    completedFlushes++
                }
            }
        }
        every { loader.observeChapters(id) } returns flowOf(listOf(chapter))
        every { settings.settings } returns flowOf(ReaderSettings())
        every { bookmarks.observeByBook(id) } returns flowOf(emptyList())
        coEvery { bookmarks.mappedLocator(id, any()) } returns null
        coEvery { bookmarks.saveMapping(id, any(), any()) } returns true
        coEvery { highlights.getByBook(id) } returns emptyList()
        every { highlights.observeByBook(id) } returns flowOf(emptyList())
        every { rules.observeAll() } returns MutableStateFlow(emptyList())
        coEvery { sync(id, any()) } returns 1
        coEvery { local.position(id) } returns null
        coEvery { local.resolve(id, any()) } answers { secondArg() }
        coEvery { loader(id, 0, any()) } answers {
            val offset = thirdArg<Long>()
            val window = if (offset >= 500) 500L else 0L
            Result.success(
                ChapterContent(
                    chapter,
                    "正文".repeat(250),
                    revision = "r1",
                    windowOffset = window,
                    chapterLength = 1000,
                    isLocal = true,
                ),
            )
        }
    }

    @After fun cleanup() {
        applicationScope.cancel()
        ReadAloudStateHolder.reset()
        Dispatchers.resetMain()
    }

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
        assetDownloads = assetDownloads,
        publications = mockk(relaxed = true),
        applicationScope = applicationScope,
        searchBook = mockk(),
    )

    private suspend fun awaitRestore(vm: ReaderViewModel) = withContext(Dispatchers.Default) {
        withTimeout(5_000) { vm.pendingRestore.filterNotNull().first() }
    }

    private fun remoteDirectory(): MutableStateFlow<List<BookChapter>> {
        val remote = book.copy(origin = "https://source", sourceBookUrl = "https://source/book", totalChapterCount = 2)
        val list = MutableStateFlow(
            listOf(
                chapter.copy(title = "第一章", url = "https://source/1"),
                chapter.copy(index = 1, title = "第二章", url = "https://source/2"),
            ),
        )
        coEvery { books.getBook(id) } returns remote
        every { books.observeBook(id) } returns flowOf(remote)
        every { loader.observeChapters(id) } returns list
        coEvery { highlights.getByChapter(id, any()) } returns emptyList()
        coEvery { loader(id, any(), any()) } answers {
            Result.success(
                ChapterContent(
                    list.value.first { it.index == secondArg<Int>() },
                    "正文".repeat(250),
                    revision = "remote-r1",
                    sourceKey = ReadingSource.key(remote.origin, remote.sourceBookUrl),
                ),
            )
        }
        return list
    }

    @Test fun chapterMetadataUpdatesKeepBothPagedAndContinuousPosition() = runTest {
        val list = remoteDirectory()
        val vm = reader()
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { vm.uiState.collect {} }
        runCurrent()
        val first = vm.uiState.value as ReaderUiState.Reading
        vm.recordTextPage(first.document, first.navigationId, 160)
        list.value = list.value.map { it.copy(title = it.title + "（更新）") }
        runCurrent()
        val updated = vm.uiState.value as ReaderUiState.Reading
        assertThat(updated.chapter.title).isEqualTo(list.value.first().title)
        assertThat(vm.resumeDisplayOffset(updated)).isEqualTo(160)
        coVerify(exactly = 1) { loader(id, 0, 0) }

        val second = vm.loadContinuousWindow(1, 0)
        vm.recordContinuousPosition(second, 280, first.navigationId)
        list.value = list.value + chapter.copy(index = 2, url = "https://source/3")
        runCurrent()
        // The paged renderer may report while it is being replaced by the scroll reader.
        vm.recordTextPage(first.document, first.navigationId, 10)
        vm.flushPosition()
        runCurrent()
        val scrolled = vm.uiState.value as ReaderUiState.Reading
        assertThat(scrolled.chapter.index).isEqualTo(1)
        assertThat(scrolled.chapterCount).isEqualTo(3)
        assertThat(vm.resumeDisplayOffset(scrolled)).isEqualTo(280)
        assertThat(recorded.last().offsetInChapter).isEqualTo(280)
        coVerify(exactly = 1) { loader(id, 0, 0) }
    }

    @Test fun continuousDirectoryTimeoutKeepsTheCurrentChapterAndRetriesTheSelectedChapter() = runTest {
        val list = remoteDirectory()
        every { settings.settings } returns flowOf(ReaderSettings(pageTurnEffect = ReaderPageTurnEffect.SCROLL))
        var attempts = 0
        coEvery { loader(id, 1, 0) } coAnswers {
            if (++attempts == 1) awaitCancellation()
            Result.success(ChapterContent(list.value[1], "下一章正文"))
        }
        val vm = reader()
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { vm.settings.collect {} }
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { vm.uiState.collect {} }
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { vm.chapterJump.collect {} }
        runCurrent()
        vm.onJumpToChapter(1)
        runCurrent()
        assertThat(vm.chapterJump.value).isEqualTo(ChapterJumpStatus.Loading("第二章"))
        advanceTimeBy(CHAPTER_LOAD_TIMEOUT_MS)
        runCurrent()
        assertThat(vm.chapterJump.value).isEqualTo(ChapterJumpStatus.Failed("第二章", "章节加载超时"))
        assertThat((vm.uiState.value as ReaderUiState.Reading).chapter.index).isEqualTo(0)
        repeat(3) { vm.retryChapterJump() }
        runCurrent()
        assertThat(attempts).isEqualTo(1)
        advanceTimeBy(1_000)
        runCurrent()
        assertThat(attempts).isEqualTo(2)
        assertThat(vm.chapterJump.value).isNull()
        assertThat((vm.uiState.value as ReaderUiState.Reading).chapter.index).isEqualTo(1)
    }

    @Test fun forcedDirectoryInsertionRestoresChapterIdentityBeforeAllowingProgressWrites() = runTest {
        val list = remoteDirectory()
        val vm = reader()
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { vm.uiState.collect {} }
        runCurrent()
        vm.onJumpToChapter(1)
        runCurrent()
        vm.onPageChanged(120)
        val original = recorded.last()
        assertThat(original.chapterUrl).isEqualTo("https://source/2")
        val gate = CompletableDeferred<Unit>()
        coEvery { sync(id, true) } coAnswers {
            list.value = listOf(chapter.copy(title = "序章", url = "https://source/intro")) +
                list.value.map { it.copy(index = it.index + 1) }
            gate.await()
            3
        }
        vm.refreshDirectory()
        // Exercise stale callbacks after the debounced refresh has entered the blocked backend.
        advanceTimeBy(500)
        runCurrent()
        coVerify(exactly = 1) { sync(id, true) }
        vm.onPageChanged(0)
        vm.recordBodyPosition(1, 0, 0)
        vm.flushPosition()
        assertThat(recorded.last()).isEqualTo(original)
        assertThat(flushes).isEqualTo(0)
        gate.complete(Unit)
        val restored = withContext(Dispatchers.Default) {
            withTimeout(5_000) { vm.uiState.filterIsInstance<ReaderUiState.Reading>().first { it.chapter.index == 2 } }
        }
        assertThat(restored.chapter.url).isEqualTo("https://source/2")
        assertThat(restored.startAtOffset).isEqualTo(120)
        vm.flushPosition()
        runCurrent()
        assertThat(recorded.last().chapterIndex).isEqualTo(2)
        assertThat(recorded.last().chapterUrl).isEqualTo(original.chapterUrl)
        assertThat(recorded.last().offsetInChapter).isEqualTo(120)
        assertThat(vm.pendingRestore.value).isNull()
    }

    @Test fun failedForcedRefreshPreservesOriginalAnchorUntilExplicitNavigation() = runTest {
        remoteDirectory()
        val vm = reader()
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { vm.uiState.collect {} }
        runCurrent()
        vm.onPageChanged(120)
        val original = recorded.last()
        coEvery { sync(id, true) } throws IllegalStateException("fixture refresh failure")
        vm.refreshDirectory()
        runCurrent()
        val pending = awaitRestore(vm)
        assertThat(pending.original).isEqualTo(original)
        assertThat(pending.initial).isTrue()
        vm.onPageChanged(0)
        vm.recordBodyPosition(0, 0, 0)
        vm.flushPosition()
        runCurrent()
        assertThat(recorded.last()).isEqualTo(original)
        assertThat(flushes).isEqualTo(0)
        assertThat(vm.message.value).contains("fixture refresh failure")
        vm.onJumpToChapter(0)
        runCurrent()
        assertThat(vm.pendingRestore.value).isNull()
        assertThat(vm.uiState.value).isInstanceOf(ReaderUiState.Reading::class.java)
    }

    @Test fun imagePositionRequiresExplicitChapterChoiceAndCannotBeOverwrittenByFlush() = runTest {
        val remote = book.copy(origin = "https://source", sourceBookUrl = "https://source/book")
        coEvery { books.getBook(id) } returns remote
        val saved = ReadingLocator(
            "images-v1",
            2,
            0,
            resource = "images",
            offsetInChapter = 120,
            chapterTitle = chapter.title,
            sourceKey = ReadingSource.key(remote.origin, remote.sourceBookUrl),
        )
        coEvery { local.position(id) } returns saved
        coEvery { loader(id, 0, any()) } returns Result.success(
            ChapterContent(chapter, "", body = ChapterBody.Images(listOf("https://x/1", "https://x/2", "https://x/3"))),
        )
        val vm = reader()
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { vm.uiState.collect {} }
        runCurrent()
        val pending = awaitRestore(vm)
        assertThat(pending.match.kind).isEqualTo(AnchorMatchKind.CHOOSE)
        assertThat(pending.match.candidates).containsExactly(chapter)
        assertThat(vm.bodyPosition(0)).isNull()
        vm.flushPosition()
        runCurrent()
        coVerify(exactly = 0) { local.resolve(id, any()) }
        coVerify(exactly = 0) { local.savePosition(id, any()) }
        assertThat(recorded).isEmpty()
        assertThat(flushes).isEqualTo(0)
        vm.onJumpToChapter(0)
        runCurrent()
        vm.recordBodyPosition(0, 1, 60)
        assertThat(recorded.last().resource).isEqualTo("images")
        assertThat(recorded.last().offset).isEqualTo(1)
        assertThat(recorded.last().offsetInChapter).isEqualTo(60)
        assertThat(recorded.last().chapterTitle).isEqualTo(chapter.title)
    }

    @Test fun resumeUsesCharacterOffsetAndLoadsContainingWindow() = runTest {
        val saved = ReadingLocator("r1", 750, 0, offsetInChapter = 750)
        coEvery { local.position(id) } returns saved
        val vm = reader()
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { vm.uiState.collect {} }
        runCurrent()
        val state = vm.uiState.value as ReaderUiState.Reading
        assertThat(state.document!!.windowOffset).isEqualTo(500)
        assertThat(state.startAtOffset).isEqualTo(250)
        vm.onPageChanged(100)
        assertThat(recorded.last().offset).isEqualTo(600)
        assertThat(recorded.last().offsetInChapter).isEqualTo(600)
    }

    @Test fun sameSourceAndUniqueChapterUrlRestoreOnlineImageViewportWithoutTextMatching() = runTest {
        val remote = book.copy(
            origin = "https://comic-source",
            sourceBookUrl = "https://comic-source/book",
            type = BookType.IMAGE,
        )
        val currentChapter = chapter.copy(url = "https://comic-source/chapter")
        val sourceKey = ReadingSource.key(remote.origin, remote.sourceBookUrl)
        val saved = ReadingLocator(
            "images-v1",
            2,
            7,
            resource = "images",
            offsetInChapter = 120,
            sourceKey = sourceKey,
            chapterTitle = currentChapter.title,
            chapterUrl = currentChapter.url,
        )
        coEvery { books.getBook(id) } returns remote
        every { loader.observeChapters(id) } returns flowOf(listOf(currentChapter))
        coEvery { local.position(id) } returns saved
        coEvery { loader(id, 0, any()) } returns Result.success(
            ChapterContent(
                currentChapter,
                "",
                body = ChapterBody.Images(listOf("https://x/1", "https://x/2", "https://x/3")),
                sourceKey = sourceKey,
            ),
        )
        val vm = reader()
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { vm.uiState.collect {} }
        runCurrent()
        assertThat(vm.pendingRestore.value).isNull()
        assertThat(vm.bodyPosition(0)).isEqualTo(saved.copy(chapterIndex = 0))
        assertThat((vm.uiState.value as ReaderUiState.Reading).chapter.index).isEqualTo(0)
        coVerify(exactly = 0) { local.resolve(id, any()) }
        vm.flushPosition()
        runCurrent()
        assertThat(recorded.last()).isEqualTo(saved.copy(chapterIndex = 0))
        assertThat(flushes).isEqualTo(1)
    }

    @Test fun previousWindowReturnsLastPageInsteadOfReturningToEndOfChapter() = runTest {
        coEvery { local.position(id) } returns ReadingLocator("r1", 600, 0, offsetInChapter = 600)
        val vm = reader()
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { vm.uiState.collect {} }
        runCurrent()
        vm.onRequestPreviousChapter()
        runCurrent()
        val state = vm.uiState.value as ReaderUiState.Reading
        assertThat(state.document!!.windowOffset).isEqualTo(0)
        assertThat(state.startAtLastPage).isTrue()
        coVerify { loader(id, 0, 499) }
    }

    @Test fun pausedSpeechFollowsOriginalWindowAndPageCallbackCannotOverwriteItsPosition() = runTest {
        val vm = reader()
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { vm.uiState.collect {} }
        runCurrent()
        val anchor = ReadingLocator("r1", 750, 0, offsetInChapter = 750)
        ReadAloudStateHolder.update {
            ReadAloudState(isPaused = true, bookId = id.value, locator = anchor, chapterTitle = "全文")
        }
        runCurrent()
        assertThat((vm.uiState.value as ReaderUiState.Reading).startAtOffset).isEqualTo(250)
        vm.onPageChanged(100)
        assertThat(recorded).isEmpty()
        coEvery { bookmarks.add(any(), any(), any(), any(), any(), any()) } returns 1L
        vm.addBookmark()
        runCurrent()
        coVerify { bookmarks.add(id, 0, "全文", 750, null, anchor) }
    }

    @Test fun previewAndOtherBookNeverReplaceNormalReadingBookmark() = runTest {
        val vm = reader()
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { vm.uiState.collect {} }
        runCurrent()
        ReadAloudStateHolder.update {
            ReadAloudState(
                isPlaying = true,
                isPreview = true,
                bookId = id.value,
                locator = ReadingLocator("r1", 750, 0),
            )
        }
        vm.onPageChanged(120)
        assertThat(recorded.last().offset).isEqualTo(120)
        coEvery { bookmarks.add(any(), any(), any(), any(), any(), any()) } returns 1L
        vm.addBookmark()
        runCurrent()
        coVerify { bookmarks.add(id, 0, "全文", 120, null, match { it?.offset == 120L }) }
        ReadAloudStateHolder.update { it.copy(isPreview = false, bookId = "another-book") }
        vm.onPageChanged(130)
        assertThat(recorded.last().offset).isEqualTo(130)
    }

    @Test fun bookmarkIsResolvedAgainstOriginalTextBeforeNavigation() = runTest {
        val vm = reader()
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { vm.uiState.collect {} }
        runCurrent()
        val anchor = ReadingLocator("old", 3, 0)
        coEvery { local.resolve(id, anchor) } returns ReadingLocator("r1", 820, 0, offsetInChapter = 820)
        vm.onJumpToBookmark(Bookmark(1, id, 0, "全文", 3, null, 0, locator = anchor))
        runCurrent()
        assertThat((vm.uiState.value as ReaderUiState.Reading).startAtOffset).isEqualTo(320)
    }

    @Test fun explicitBookmarkChapterChoiceIsSavedAndReusedAfterReaderRecreation() = runTest {
        remoteDirectory()
        var mapped: ReadingLocator? = null
        coEvery { bookmarks.mappedLocator(id, 71) } answers { mapped }
        coEvery { bookmarks.saveMapping(id, 71, any()) } answers {
            mapped = thirdArg()
            true
        }
        val original = ReadingLocator(
            "old",
            120,
            0,
            chapterTitle = "旧源章名",
            chapterUrl = "old/1",
            sourceKey = "old-source",
        )
        val mark = Bookmark(71, id, 0, "旧源章名", 120, "保留备注", 0, original)
        val vm = reader()
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { vm.uiState.collect {} }
        runCurrent()
        vm.onJumpToBookmark(mark)
        runCurrent()
        assertThat(awaitRestore(vm).bookmarkId).isEqualTo(71)
        coVerify(exactly = 0) { bookmarks.saveMapping(any(), any(), any()) }
        vm.chooseRestoreChapter(1)
        runCurrent()
        assertThat(mapped!!.chapterIndex).isEqualTo(1)
        assertThat(mapped!!.offsetInChapter).isEqualTo(0)
        assertThat(mapped!!.chapterUrl).isEqualTo("https://source/2")
        assertThat(vm.pendingRestore.value).isNull()
        val reopened = reader()
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { reopened.uiState.collect {} }
        runCurrent()
        reopened.onJumpToBookmark(mark)
        runCurrent()
        val state = withContext(Dispatchers.Default) {
            withTimeout(5_000) {
                reopened.uiState.filterIsInstance<ReaderUiState.Reading>().first { it.chapter.index == 1 }
            }
        }
        assertThat(reopened.pendingRestore.value).isNull()
        assertThat(state.chapter.index).isEqualTo(1)
        assertThat(mark.locator).isEqualTo(original)
    }

    private fun approximateBookmark(): Bookmark {
        val list = remoteDirectory()
        coEvery { loader(id, 0, any()) } returns Result.success(
            ChapterContent(
                list.value.first(),
                "前文目标句后文",
                revision = "new-revision",
                sourceKey = ReadingSource.key("https://source", "https://source/book"),
            ),
        )
        val anchor = ReadingLocator("old", 99, 0, quote = "目标句", chapterTitle = "第一章", sourceKey = "old")
        return Bookmark(72, id, 0, "第一章", 99, null, 0, anchor)
    }

    @Test fun approximateBookmarkOnlyPersistsAfterConfirmationAndFailureCanBeRetried() = runTest {
        val mark = approximateBookmark()
        val vm = reader()
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { vm.uiState.collect {} }
        runCurrent()
        vm.onJumpToBookmark(mark)
        runCurrent()
        assertThat(awaitRestore(vm).match.kind).isEqualTo(AnchorMatchKind.APPROXIMATE)
        coVerify(exactly = 0) { bookmarks.saveMapping(any(), any(), any()) }
        coEvery { bookmarks.saveMapping(id, 72, any()) } throws IllegalStateException("fixture write failure")
        vm.confirmRestorePosition()
        runCurrent()
        assertThat(vm.pendingRestore.value!!.bookmarkId).isEqualTo(72)
        assertThat(vm.message.value).contains("书签位置未保存")
        coEvery { bookmarks.saveMapping(id, 72, any()) } returns true
        vm.confirmRestorePosition()
        runCurrent()
        assertThat(vm.pendingRestore.value).isNull()
        assertThat((vm.uiState.value as ReaderUiState.Reading).startAtOffset).isEqualTo(2)
        coVerify { bookmarks.saveMapping(id, 72, match { it.offsetInChapter == 2L }) }
    }

    @Test fun cancelledOrInvalidatedBookmarkMappingNeverOverwritesSavedAnchor() = runTest {
        val mark = approximateBookmark()
        val stale = mark.locator!!.copy(quote = "已不存在的文字", revision = "stale")
        coEvery { bookmarks.mappedLocator(id, 72) } returns stale
        val vm = reader()
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { vm.uiState.collect {} }
        runCurrent()
        vm.onJumpToBookmark(mark)
        runCurrent()
        assertThat(awaitRestore(vm).match.kind).isEqualTo(AnchorMatchKind.MISSING)
        vm.dismissRestorePosition()
        runCurrent()
        assertThat(vm.pendingRestore.value).isNull()
        coVerify(exactly = 0) { bookmarks.saveMapping(any(), any(), any()) }
    }

    @Test fun slowBookmarkCannotOverrideNewerChapterJump() = runTest {
        val vm = reader()
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { vm.uiState.collect {} }
        runCurrent()
        val anchor = ReadingLocator("old", 3, 0)
        coEvery { local.resolve(id, anchor) } coAnswers {
            kotlinx.coroutines.withContext(kotlinx.coroutines.NonCancellable) { kotlinx.coroutines.delay(200) }
            ReadingLocator("r1", 820, 0, offsetInChapter = 820)
        }
        vm.onJumpToBookmark(Bookmark(1, id, 0, "全文", 3, null, 0, locator = anchor))
        runCurrent()
        vm.onJumpToChapter(0)
        advanceTimeBy(250)
        runCurrent()
        assertThat((vm.uiState.value as ReaderUiState.Reading).startAtOffset).isEqualTo(0)
    }

    @Test fun bookEndsDoNotReloadAndWindowTurnsReturnToTheCorrectSide() = runTest {
        val vm = reader()
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { vm.uiState.collect {} }
        runCurrent()
        val first = vm.uiState.value as ReaderUiState.Reading
        repeat(10) { vm.onRequestPreviousChapter() }
        runCurrent()
        assertThat(vm.uiState.value).isEqualTo(first)
        coVerify(exactly = 1) { loader(id, 0, 0) }
        clearMocks(loader, answers = false)
        vm.onRequestNextChapter()
        repeat(10) {
            vm.onRequestNextChapter()
            vm.onRequestPreviousChapter()
        }
        runCurrent()
        val last = vm.uiState.value as ReaderUiState.Reading
        assertThat(last.document!!.windowOffset).isEqualTo(500)
        assertThat(last.startAtLastPage).isFalse()
        repeat(10) { vm.onRequestNextChapter() }
        runCurrent()
        assertThat(vm.uiState.value).isEqualTo(last)
        coVerify(exactly = 1) { loader(id, 0, 500) }
        vm.onRequestPreviousChapter()
        runCurrent()
        val returned = vm.uiState.value as ReaderUiState.Reading
        assertThat(returned.document!!.windowOffset).isEqualTo(0)
        assertThat(returned.startAtLastPage).isTrue()
    }

    @Test fun loadingAndFailureKeepCurrentReadingPage() = runTest {
        val vm = reader()
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { vm.uiState.collect {} }
        runCurrent()
        val before = vm.uiState.value
        clearMocks(loader, answers = false)
        coEvery { loader(id, 0, 500) } coAnswers {
            kotlinx.coroutines.delay(200)
            Result.failure(IllegalStateException("fixture failure"))
        }
        vm.onRequestNextChapter()
        runCurrent()
        assertThat(vm.uiState.value).isEqualTo(before)
        assertThat(vm.isLoading.value).isTrue()
        repeat(10) {
            vm.onRequestNextChapter()
            vm.onRequestPreviousChapter()
        }
        runCurrent()
        coVerify(exactly = 1) { loader(id, 0, 500) }
        advanceTimeBy(250)
        runCurrent()
        assertThat(vm.uiState.value).isEqualTo(before)
        assertThat(vm.isLoading.value).isFalse()
        assertThat(vm.message.value).isEqualTo("fixture failure")
        vm.onRequestNextChapter()
        runCurrent()
        coVerify(exactly = 2) { loader(id, 0, 500) }
        advanceTimeBy(250)
        runCurrent()
    }

    @Test fun returnFromJumpUsesOriginalPosition() = runTest {
        val vm = reader()
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { vm.uiState.collect {} }
        runCurrent()
        vm.onPageChanged(120)
        val target = ReadingLocator("r1", 820, 0, offsetInChapter = 820)
        vm.onJumpToBookmark(Bookmark(1, id, 0, "全文", 820, null, 0, locator = target))
        runCurrent()
        vm.returnFromJump()
        runCurrent()
        assertThat((vm.uiState.value as ReaderUiState.Reading).startAtOffset).isEqualTo(120)
        assertThat(vm.canReturn.value).isFalse()
    }

    @Test fun openingReaderWhileSameBookSpeechOwnsProgressDoesNotClaimUntilSpeechStops() = runTest {
        ReadAloudStateHolder.update {
            ReadAloudState(isPlaying = true, bookId = id.value, locator = ReadingLocator("r1", 120, 0))
        }
        val vm = reader()
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { vm.uiState.collect {} }
        runCurrent()
        verify(exactly = 0) { local.openPositionSession(id) }
        vm.onPageChanged(100)
        vm.flushPosition()
        runCurrent()
        assertThat(recorded).isEmpty()
        assertThat(flushes).isEqualTo(0)
        ReadAloudStateHolder.update { it.copy(isPlaying = false, isPaused = true) }
        runCurrent()
        verify(exactly = 0) { local.openPositionSession(id) }
        ReadAloudStateHolder.reset()
        runCurrent()
        verify(exactly = 1) { local.openPositionSession(id) }
        vm.onPageChanged(130)
        assertThat(recorded.last().offset).isEqualTo(130)
    }

    @Test fun flushingPositionSurvivesClearingViewModelScope() = runTest {
        val vm = reader()
        val store = ViewModelStore()
        val factory = object : ViewModelProvider.Factory {
            @Suppress("UNCHECKED_CAST")
            override fun <T : ViewModel> create(modelClass: Class<T>): T = vm as T
        }
        ViewModelProvider(store, factory)[ReaderViewModel::class.java]
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { vm.uiState.collect {} }
        runCurrent()
        vm.onPageChanged(120)
        flushGate = CompletableDeferred()
        vm.flushPosition()
        runCurrent()
        assertThat(flushes).isEqualTo(1)
        assertThat(completedFlushes).isEqualTo(0)
        store.clear()
        runCurrent()
        // Explicit exit and onCleared both submit to the application scope, not the cleared VM scope.
        assertThat(flushes).isEqualTo(2)
        assertThat(completedFlushes).isEqualTo(0)
        flushGate!!.complete(Unit)
        runCurrent()
        assertThat(completedFlushes).isEqualTo(2)
        assertThat(recorded.last().offset).isEqualTo(120)
        verify(exactly = 1) { local.openPositionSession(id) }
        verify(exactly = 0) { local.recordPosition(any(), any()) }
        coVerify(exactly = 0) { local.savePosition(any(), any()) }
    }

    @Test fun fixedPageWithOldRevisionRequiresConfirmationWithoutJumpingOrSaving() = runTest {
        val original = ReadingLocator(
            "old-pdf",
            0,
            0,
            resource = "pdf-page-v1",
            pageId = "pdf-page:0",
            viewport = PageViewport(),
        )
        coEvery { local.position(id) } returns original
        val page = LocalPage("pdf-page:0", 0, 1, "new-pdf", LocalPageFormat.PDF)
        coEvery { loader(id, 0, any()) } returns Result.success(
            ChapterContent(chapter, "", body = ChapterBody.Pdf("/fixture.pdf", page)),
        )
        val vm = reader()
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { vm.uiState.collect {} }
        runCurrent()
        val pending = awaitRestore(vm)
        assertThat(pending.original).isEqualTo(original)
        assertThat(pending.initial).isTrue()
        assertThat(pending.match.kind).isEqualTo(AnchorMatchKind.MISSING)
        assertThat(vm.bodyPosition(0)).isNull()
        assertThat(vm.uiState.value).isEqualTo(ReaderUiState.Loading)
        vm.flushPosition()
        runCurrent()
        assertThat(recorded).isEmpty()
        assertThat(flushes).isEqualTo(0)
        coVerify(exactly = 0) { local.resolve(id, any()) }
    }

    @Test fun duplicateChapterTitlesKeepBookmarkPendingUntilExplicitChapterSelection() = runTest {
        val second = chapter.copy(index = 1)
        every { loader.observeChapters(id) } returns flowOf(listOf(chapter, second))
        coEvery { loader(id, 1, any()) } returns Result.success(ChapterContent(second, "目标正文", isLocal = true))
        val vm = reader()
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { vm.uiState.collect {} }
        runCurrent()
        val before = vm.uiState.value
        val anchor = ReadingLocator("old-source", 100, 0, resource = "source", chapterTitle = chapter.title)
        vm.onJumpToBookmark(Bookmark(1, id, 0, chapter.title, 100, "保留备注", 0, anchor))
        runCurrent()
        val pending = awaitRestore(vm)
        assertThat(pending.match.kind).isEqualTo(AnchorMatchKind.CHOOSE)
        assertThat(pending.match.candidates).containsExactly(chapter, second)
        assertThat(pending.initial).isFalse()
        assertThat(vm.uiState.value).isEqualTo(before)
        assertThat(recorded).isEmpty()
        vm.onJumpToChapter(1)
        runCurrent()
        assertThat(vm.pendingRestore.value).isNull()
        assertThat((vm.uiState.value as ReaderUiState.Reading).chapter.index).isEqualTo(1)
    }

    @Test fun returningToOlderReaderReclaimsProgressAndIgnoresInactivePageCallbacks() = runTest {
        val first = reader()
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { first.uiState.collect {} }
        runCurrent()
        first.setReaderActive(true)
        assertThat(claims).isEqualTo(1)
        first.onPageChanged(120)
        first.setReaderActive(false)
        val second = reader()
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { second.uiState.collect {} }
        runCurrent()
        second.onPageChanged(300)
        val saved = recorded.size
        first.onPageChanged(5)
        first.recordBodyPosition(0, 1, 60)
        first.recordPagePosition(LocalPage("page", 0, 1, "revision"), PageViewport())
        first.flushPosition()
        runCurrent()
        assertThat(recorded).hasSize(saved)
        assertThat(recorded.last().offset).isEqualTo(300)
        second.setReaderActive(false)
        first.setReaderActive(true)
        first.setReaderActive(true)
        assertThat(claims).isEqualTo(3)
        first.onPageChanged(130)
        second.onPageChanged(10)
        second.flushPosition()
        first.flushPosition()
        runCurrent()
        assertThat(recorded.last().offset).isEqualTo(130)
        assertThat(completedFlushes).isEqualTo(1)
    }

    @Test fun stoppingSpeechLetsOnlyForegroundReaderReclaimProgress() = runTest {
        val first = reader()
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { first.uiState.collect {} }
        runCurrent()
        first.setReaderActive(false)
        val foreground = reader()
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { foreground.uiState.collect {} }
        runCurrent()
        local.openPositionSession(id) // The speech service takes ownership.
        ReadAloudStateHolder.update {
            ReadAloudState(isPlaying = true, bookId = id.value, locator = ReadingLocator("r1", 120, 0))
        }
        runCurrent()
        val claimsBeforeStop = claims
        ReadAloudStateHolder.reset()
        runCurrent()
        assertThat(claims).isEqualTo(claimsBeforeStop + 1)
        foreground.onPageChanged(140)
        first.onPageChanged(5)
        first.flushPosition()
        runCurrent()
        assertThat(recorded.last().offset).isEqualTo(140)
    }

    @Test fun recreatedTextViewResumesLatestVisibleCharacterInsteadOfTheOriginalWindowRequest() = runTest {
        val vm = reader()
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { vm.uiState.collect {} }
        runCurrent()
        val state = vm.uiState.value as ReaderUiState.Reading
        vm.onPageChanged(240)
        assertThat(vm.resumeDisplayOffset(state)).isEqualTo(240)
        assertThat(vm.resumeDisplayOffset(state.copy(navigationId = state.navigationId + 1, startAtOffset = 32)))
            .isEqualTo(32)
        vm.setReaderActive(false)
        vm.onPageChanged(0)
        assertThat(vm.resumeDisplayOffset(state)).isEqualTo(240)
    }

    @Test fun firstResumeClaimsWhenSpeechStoppedBeforeItsCollectorObservedPlayback() = runTest {
        ReadAloudStateHolder.update { ReadAloudState(isPlaying = true, bookId = id.value) }
        val vm = reader()
        assertThat(claims).isEqualTo(0)
        ReadAloudStateHolder.reset()
        vm.setReaderActive(true)
        assertThat(claims).isEqualTo(1)
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { vm.uiState.collect {} }
        runCurrent()
        vm.onPageChanged(120)
        assertThat(recorded.last().offset).isEqualTo(120)
        assertThat(claims).isEqualTo(1)
    }
}

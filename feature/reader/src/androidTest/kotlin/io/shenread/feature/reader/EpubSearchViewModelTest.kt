package io.shenread.feature.reader

import android.content.Context
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStore
import com.google.common.truth.Truth.assertThat
import io.mockk.*
import io.shenread.core.contracts.repository.LocalBookRepository
import io.shenread.core.contracts.repository.LocalPublicationRepository
import io.shenread.core.contracts.repository.ProgressSyncRepository
import io.shenread.core.contracts.repository.ReadingPositionSession
import io.shenread.core.data.repository.BookmarkRepository
import io.shenread.core.data.repository.ReaderSettingsRepository
import io.shenread.core.epub.EpubEngine
import io.shenread.core.epub.EpubEngines
import io.shenread.core.epub.EpubSession
import io.shenread.core.model.book.*
import io.shenread.core.model.settings.ReaderSettings
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.test.*
import org.junit.After
import org.junit.Before
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class EpubSearchViewModelTest {
    private val id = BookId("epub:search")
    private val positions = mockk<LocalBookRepository>()
    private val publications = mockk<LocalPublicationRepository>()
    private val marks = mockk<BookmarkRepository>()
    private val preferences = mockk<ReaderSettingsRepository>()
    private val engine = mockk<EpubEngine>()
    private var session = SearchSession()
    private val stores = mutableListOf<ViewModelStore>()
    private val recorded = mutableListOf<ReadingLocator>()
    private var flushes = 0
    private lateinit var applicationScope: CoroutineScope
    private val original = LocalEpub("managed.epub", "current")
    private val origin = EpubLocation("one.xhtml", progression = .2, cssSelector = "#origin")
    private val saved = ReadingLocator("current", 0, 0, resource = "epub-v1", epub = origin)

    @Before fun setup() {
        Dispatchers.setMain(StandardTestDispatcher())
        applicationScope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
        mockkObject(EpubEngines)
        every { EpubEngines.create(any()) } returns engine
        coEvery { engine.open(any(), revision = any()) } answers { SearchSession().also { session = it } }
        coEvery { publications.epub(id) } returns original
        coEvery { positions.position(id) } returns saved
        every { positions.openPositionSession(id) } answers {
            object : ReadingPositionSession {
                override fun record(locator: ReadingLocator) {
                    recorded += locator
                }
                override suspend fun flush() {
                    flushes++
                }
            }
        }
        every { marks.observeByBook(id) } returns flowOf(emptyList())
        every { preferences.settings } returns flowOf(ReaderSettings())
    }

    @After fun cleanup() {
        stores.forEach { it.clear() }
        applicationScope.cancel()
        unmockkObject(EpubEngines)
        Dispatchers.resetMain()
    }

    @Test fun searchAndCancellationDoNotWriteProgressAndResultsReceiveCurrentRevision() = runTest {
        val vm = reader()
        ready(vm)
        var cancelled = false
        session.provider = { query ->
            flow {
                try {
                    emit(BookSearchResult(hits = listOf(hit(query.text)), finished = false))
                    awaitCancellation()
                } finally {
                    cancelled = true
                }
            }
        }
        vm.openBookSearch()
        vm.updateBookSearch(BookSearchQuery("山海"))
        advanceTimeBy(301)
        runCurrent()
        assertThat(vm.bookSearchVisible.value).isTrue()
        assertThat(vm.bookSearchState.value.result.hits.single().locator.revision).isEqualTo("current")
        assertThat(vm.bookSearchState.value.searching).isTrue()
        vm.cancelBookSearch()
        runCurrent()
        assertThat(cancelled).isTrue()
        assertThat(vm.bookSearchState.value.searching).isFalse()
        assertThat(vm.bookSearchState.value.cancelled).isTrue()
        assertThat(session.jumps).isEmpty()
        assertThat(recorded).isEmpty()
        assertThat(flushes).isEqualTo(0)
    }

    @Test fun reopeningCurrentSectionSearchUsesTheSectionNowBeingRead() = runTest {
        val vm = reader()
        ready(vm)
        vm.record(origin)
        val scanned = mutableListOf<BookSearchQuery>()
        session.provider = { query ->
            scanned += query
            flowOf(BookSearchResult(finished = true))
        }
        vm.openBookSearch()
        vm.updateBookSearch(BookSearchQuery("山海", chapterIndex = 0))
        advanceTimeBy(301)
        runCurrent()
        vm.closeBookSearch()
        val next = EpubLocation("two.xhtml", progression = .4)
        session.go(next)
        vm.record(next)
        val before = recorded.toList()
        assertThat(before.last().chapterIndex).isEqualTo(1)
        vm.openBookSearch()
        advanceTimeBy(301)
        runCurrent()
        assertThat(vm.bookSearchState.value.query.chapterIndex).isEqualTo(1)
        assertThat(scanned.map { it.chapterIndex }).containsExactly(0, 1).inOrder()
        assertThat(recorded).containsExactlyElementsIn(before).inOrder()
        assertThat(session.jumps).containsExactly(next)
        assertThat(flushes).isEqualTo(0)
    }

    @Test fun multipleHitsAndSynchronousNavigatorCallbacksReturnToTheFirstOriginAndClearHighlight() = runTest {
        val vm = reader()
        ready(vm)
        vm.record(origin)
        session.onGo = vm::record
        session.provider = { flowOf(BookSearchResult(hits = listOf(hit("first"), hit("second")), finished = true)) }
        vm.openBookSearch()
        vm.updateBookSearch(BookSearchQuery("山海"))
        advanceUntilIdle()
        val hits = vm.bookSearchState.value.result.hits
        vm.openSearchHit(hits.first())
        advanceUntilIdle()
        assertThat(vm.canReturnFromSearch.value).isTrue()
        assertThat(vm.bookSearchVisible.value).isFalse()
        vm.record(hits.first().locator.epub!!.copy(progression = .6))
        vm.openSearchHit(hits.last())
        advanceUntilIdle()
        vm.record(hits.last().locator.epub!!.copy(progression = .9))
        vm.returnFromSearch()
        assertThat(session.highlighted).containsExactly(hits.first().locator.epub, hits.last().locator.epub).inOrder()
        assertThat(session.jumps).containsExactly(hits.first().locator.epub, hits.last().locator.epub, origin).inOrder()
        assertThat(recorded.last().epub).isEqualTo(origin)
        assertThat(session.clears).isEqualTo(1)
        assertThat(vm.canReturnFromSearch.value).isFalse()
    }

    @Test fun obsoleteRevisionDoesNotNavigateHighlightOrWriteProgress() = runTest {
        val vm = reader()
        ready(vm)
        vm.openSearchHit(hit("stale").copy(locator = hit("stale").locator.copy(revision = "previous")))
        advanceUntilIdle()
        assertThat(vm.message.value).contains("过期")
        assertThat(session.jumps).isEmpty()
        assertThat(session.highlighted).isEmpty()
        assertThat(recorded).isEmpty()
        assertThat(vm.canReturnFromSearch.value).isFalse()
    }

    @Test fun reopeningDuringSuspendedHitValidationNeverNavigatesOldOrNewSession() = runTest {
        val vm = reader()
        ready(vm)
        val previousSession = session
        val validation = CompletableDeferred<LocalEpub?>()
        var calls = 0
        coEvery { publications.epub(id) } coAnswers {
            if (++calls == 1) validation.await() else original.copy(revision = "replacement")
        }
        vm.openSearchHit(hit("old").copy(locator = hit("old").locator.copy(revision = "current")))
        runCurrent()
        vm.open()
        advanceUntilIdle()
        val reopened = ready(vm)
        assertThat(reopened.original.revision).isEqualTo("replacement")
        validation.complete(original)
        advanceUntilIdle()
        assertThat(previousSession.closed).isTrue()
        assertThat(session).isNotSameInstanceAs(previousSession)
        assertThat(previousSession.jumps).isEmpty()
        assertThat(session.jumps).isEmpty()
        assertThat(recorded).isEmpty()
        assertThat(vm.canReturnFromSearch.value).isFalse()
    }

    @Test fun changingQueryCancelsPreviousStreamAndKeepsOnlyLatestResults() = runTest {
        val vm = reader()
        ready(vm)
        val started = mutableListOf<String>()
        var firstCancelled = false
        session.provider = { query ->
            flow {
                started += query.text
                if (query.text == "旧词") {
                    try {
                        emit(BookSearchResult(hits = listOf(hit("old"))))
                        awaitCancellation()
                    } finally {
                        firstCancelled = true
                    }
                } else {
                    emit(BookSearchResult(hits = listOf(hit("new")), finished = true))
                }
            }
        }
        vm.updateBookSearch(BookSearchQuery("旧词"))
        advanceTimeBy(301)
        runCurrent()
        vm.updateBookSearch(BookSearchQuery("新词"))
        assertThat(vm.bookSearchState.value.result.hits).isEmpty()
        advanceUntilIdle()
        assertThat(firstCancelled).isTrue()
        assertThat(started).containsExactly("旧词", "新词").inOrder()
        assertThat(vm.bookSearchState.value.query.text).isEqualTo("新词")
        assertThat(vm.bookSearchState.value.result.hits.single().id).isEqualTo("new")
        assertThat(vm.bookSearchState.value.searching).isFalse()
        assertThat(recorded).isEmpty()
    }

    private fun reader(): EpubReaderViewModel {
        val store = ViewModelStore().also { stores += it }
        return ViewModelProvider(
            store,
            object : ViewModelProvider.Factory {
                @Suppress("UNCHECKED_CAST")
                override fun <T : ViewModel> create(modelClass: Class<T>): T = EpubReaderViewModel(
                    SavedStateHandle(mapOf("bookId" to id.value, "chapterIndex" to -1)),
                    mockk<Context>(),
                    publications,
                    positions,
                    mockk<ProgressSyncRepository> { coEvery { resumeIfUnread(any()) } returns null },
                    marks,
                    mockk<io.shenread.core.data.repository.HighlightRepository> {
                        every { observeByBook(any()) } returns
                            flowOf(emptyList())
                    },
                    preferences,
                    Dispatchers.Main,
                    applicationScope,
                ) as T
            },
        )[EpubReaderViewModel::class.java]
    }

    private suspend fun ready(vm: EpubReaderViewModel): EpubReaderState.Ready = withTimeout(5_000) {
        vm.state.filterIsInstance<EpubReaderState.Ready>().first()
    }

    private fun hit(key: String): BookSearchHit {
        val target = EpubLocation("two.xhtml", cssSelector = "#$key", highlight = "山海")
        return BookSearchHit(
            key,
            "第二章",
            "前文山海后文",
            2,
            4,
            ReadingLocator("", 0, 1, resource = "epub-v1", quote = "山海", epub = target),
        )
    }

    private class SearchSession : EpubSession {
        override val searchable = true
        override val metadata = EpubMetadata(
            "搜索测试",
            "作者",
            listOf(EpubLocation("one.xhtml"), EpubLocation("two.xhtml")),
            emptyList(),
        )
        var provider: (BookSearchQuery) -> Flow<BookSearchResult> = { flowOf(BookSearchResult(finished = true)) }
        val jumps = mutableListOf<EpubLocation>()
        val highlighted = mutableListOf<EpubLocation>()
        var onGo: (EpubLocation) -> Unit = {}
        var clears = 0
        var closed = false
        override fun search(query: BookSearchQuery) = provider(query)
        override fun go(location: EpubLocation): Boolean {
            jumps += location
            onGo(location)
            return true
        }
        override fun showSearchHit(location: EpubLocation): Boolean {
            if (!go(location)) return false
            highlighted += location
            return true
        }
        override fun clearSearchHighlight() {
            clears++
        }
        override fun forward() = true
        override fun backward() = true
        override fun preferences(settings: ReaderSettings) = Unit
        override fun close() {
            closed = true
        }
    }
}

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
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.filterIsInstance
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.*
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Before
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class EpubPositionProtectionTest {
    private val id = BookId("epub:position")
    private val positions = mockk<LocalBookRepository>()
    private val publications = mockk<LocalPublicationRepository>()
    private var bookmarks = mockk<BookmarkRepository>()
    private val preferences = mockk<ReaderSettingsRepository>()
    private val engine = mockk<EpubEngine>()
    private var session = TestSession()
    private val recorded = mutableListOf<ReadingLocator>()
    private val stores = mutableListOf<ViewModelStore>()
    private var flushes = 0
    private var claims = 0
    private lateinit var applicationScope: CoroutineScope
    private val saved = ReadingLocator(
        "current",
        0,
        1,
        resource = "epub-v1",
        epub = EpubLocation("two.xhtml", progression = .4, totalProgression = .7),
    )

    @Before fun setup() {
        Dispatchers.setMain(StandardTestDispatcher())
        applicationScope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
        mockkObject(EpubEngines)
        every { EpubEngines.create(any()) } returns engine
        coEvery { engine.open("managed.epub", revision = "current") } answers { TestSession().also { session = it } }
        coEvery { publications.epub(id) } returns LocalEpub("managed.epub", "current")
        coEvery { positions.position(id) } returns saved
        every { positions.openPositionSession(id) } answers {
            val generation = ++claims
            object : ReadingPositionSession {
                override fun record(locator: ReadingLocator) {
                    if (generation == claims) recorded += locator
                }
                override suspend fun flush() {
                    if (generation == claims) flushes++
                }
            }
        }
        every { bookmarks.observeByBook(id) } returns flowOf(emptyList())
        every { preferences.settings } returns flowOf(ReaderSettings())
    }

    @After fun cleanup() {
        stores.forEach { it.clear() }
        applicationScope.cancel()
        unmockkObject(EpubEngines)
        Dispatchers.resetMain()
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
                    bookmarks,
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

    @Test fun mismatchedSavedPositionBlocksInitialCallbacksFlushAndReturnWithoutReplacingHistory() = runTest {
        val original = saved.copy(revision = "previous")
        coEvery { positions.position(id) } returns original
        val vm = reader()
        ready(vm)
        assertThat(vm.pendingRestore.value).isTrue()
        vm.jump(session.metadata.readingOrder.last())
        assertThat(session.jumps).isEmpty()
        vm.record(session.metadata.readingOrder.first().copy(progression = .1))
        vm.flush()
        advanceUntilIdle()
        assertThat(recorded).isEmpty()
        assertThat(flushes).isEqualTo(0)
        assertThat(vm.location.value).isNull()
        vm.keepSavedPosition()
        vm.flush()
        stores.single().clear()
        advanceUntilIdle()
        assertThat(recorded).isEmpty()
        assertThat(flushes).isEqualTo(0)
        assertThat(original.revision).isEqualTo("previous")
        assertThat(session.closed).isTrue()
    }

    @Test fun explicitRestartNavigatesToTheBeginningAndOnlyThenWritesCurrentRevision() = runTest {
        coEvery { positions.position(id) } returns saved.copy(revision = "previous")
        val vm = reader()
        ready(vm)
        val visible = session.metadata.readingOrder.first().copy(progression = .05, totalProgression = .02)
        vm.record(visible)
        assertThat(recorded).isEmpty()
        vm.continueFromBeginning()
        val beginning = session.metadata.readingOrder.first().copy(progression = 0.0, totalProgression = 0.0)
        assertThat(vm.pendingRestore.value).isFalse()
        assertThat(session.jumps).containsExactly(beginning)
        assertThat(recorded.single().revision).isEqualTo("current")
        assertThat(recorded.single().epub).isEqualTo(beginning)
        vm.flush()
        advanceUntilIdle()
        assertThat(flushes).isEqualTo(1)
        assertThat(recorded.last().epub).isEqualTo(beginning)
    }

    @Test fun restartNavigationFailureKeepsOriginalPositionBlockedUntilRetrySucceeds() = runTest {
        coEvery { positions.position(id) } returns saved.copy(revision = "previous")
        val vm = reader()
        ready(vm)
        session.acceptNavigation = false
        vm.continueFromBeginning()
        vm.flush()
        advanceUntilIdle()
        assertThat(vm.pendingRestore.value).isTrue()
        assertThat(recorded).isEmpty()
        assertThat(flushes).isEqualTo(0)
        assertThat(vm.message.value).contains("原进度已保留")
        session.acceptNavigation = true
        vm.continueFromBeginning()
        assertThat(vm.pendingRestore.value).isFalse()
        assertThat(recorded.single().epub!!.progression).isEqualTo(0.0)
    }

    @Test fun matchingVersionAndHrefResumeNormallyAndClearingViewModelFlushesAcceptedProgress() = runTest {
        val vm = reader()
        assertThat(ready(vm).initial).isEqualTo(saved.epub)
        assertThat(vm.pendingRestore.value).isFalse()
        val visible = saved.epub!!.copy(progression = .8)
        vm.record(visible)
        assertThat(recorded.single().epub).isEqualTo(visible)
        stores.single().clear()
        advanceUntilIdle()
        assertThat(flushes).isEqualTo(1)
        assertThat(session.closed).isTrue()
    }

    @Test fun pauseSavesTheViewportEvenWhenTheLastRendererCallbackWasAtAnOlderPosition() = runTest {
        val vm = reader()
        ready(vm)
        val previous = requireNotNull(saved.epub).copy(progression = .8)
        val visible = previous.copy(progression = .3)
        vm.record(previous)
        session.visiblePosition = visible
        vm.onPause()
        vm.record(previous)
        advanceUntilIdle()
        assertThat(recorded.last().epub).isEqualTo(visible)
        assertThat(flushes).isEqualTo(1)
    }

    @Test fun wrongResourceMissingHrefAndMalformedProgressAllBlockActualViewModelWrites() = runTest {
        val variants = listOf(
            saved.copy(resource = "txt"),
            saved.copy(epub = null),
            saved.copy(epub = EpubLocation("removed.xhtml")),
            saved.copy(epub = EpubLocation("two.xhtml", progression = Double.NaN)),
        )
        variants.forEach { malformed ->
            coEvery { positions.position(id) } returns malformed
            val vm = reader()
            ready(vm)
            assertThat(vm.pendingRestore.value).isTrue()
            vm.record(session.metadata.readingOrder.first())
            vm.flush()
            stores.last().clear()
            advanceUntilIdle()
        }
        assertThat(recorded).isEmpty()
        assertThat(flushes).isEqualTo(0)
    }

    @Test fun obsoleteBookmarkReportsVersionMismatchAndDoesNotNavigateOrChangeProgress() = runTest {
        val vm = reader()
        ready(vm)
        val mark = Bookmark(1, id, 1, "第二节", 0, "保留备注", 0, saved.copy(revision = "previous"))
        vm.jumpToBookmark(mark)
        advanceUntilIdle()
        assertThat(vm.message.value).contains("其他图书版本")
        assertThat(session.jumps).isEmpty()
        assertThat(recorded).isEmpty()
        assertThat(mark.note).isEqualTo("保留备注")
    }

    @Test fun noteSaveCompletionReportsFailureAndSuccessfulRetrySeparately() = runTest {
        val delegate = bookmarks
        val attempts = mutableListOf<Triple<BookId, Long, String?>>()
        var shouldFail = true
        bookmarks = object : BookmarkRepository by delegate {
            override suspend fun updateNote(bookId: BookId, id: Long, note: String?) {
                attempts += Triple(bookId, id, note)
                if (shouldFail) throw java.io.IOException("存储空间不足")
            }
        }
        val vm = reader()
        ready(vm)
        var completed: Boolean? = null
        vm.updateBookmarkNote(1, "备注") { completed = it }
        advanceUntilIdle()
        assertThat(completed).isFalse()
        assertThat(vm.message.value).contains("存储空间不足")
        assertThat(attempts).containsExactly(Triple(id, 1L, "备注"))
        completed = null
        shouldFail = false
        vm.updateBookmarkNote(1, "备注") { completed = it }
        advanceUntilIdle()
        assertThat(completed).isTrue()
        assertThat(attempts).containsExactly(Triple(id, 1L, "备注"), Triple(id, 1L, "备注")).inOrder()
        assertThat(vm.message.value).isEqualTo("书签备注已保存")
    }

    @Test fun returningToRetainedReaderClaimsANewSessionAndCanSaveAgain() = runTest {
        val first = reader()
        ready(first)
        first.record(saved.epub!!.copy(progression = .5))
        first.onPause()
        val second = reader()
        ready(second)
        second.record(saved.epub!!.copy(progression = .7))
        second.onPause()
        first.onResume()
        first.record(saved.epub!!.copy(progression = .9))
        first.flush()
        advanceUntilIdle()
        assertThat(claims).isEqualTo(3)
        assertThat(recorded.last().epub!!.progression).isEqualTo(.9)
        assertThat(flushes).isEqualTo(1)
    }

    @Test fun inactiveReadersLateNavigatorCallbacksAndFlushCannotReplaceTheActiveReader() = runTest {
        val first = reader()
        ready(first)
        first.record(saved.epub!!.copy(progression = .5))
        first.onPause()
        val second = reader()
        ready(second)
        val current = saved.epub!!.copy(progression = .7)
        second.record(current)
        second.flush()
        first.record(saved.epub!!.copy(progression = .9))
        first.flush()
        advanceUntilIdle()
        assertThat(first.location.value!!.epub!!.progression).isEqualTo(.5)
        assertThat(recorded.last().epub).isEqualTo(current)
        assertThat(flushes).isEqualTo(1)
    }

    @Test fun firstResumeAndRepeatedResumeDoNotInvalidateAnAlreadyActiveSession() = runTest {
        val vm = reader()
        ready(vm)
        vm.onResume()
        vm.onResume()
        assertThat(claims).isEqualTo(1)
        vm.onPause()
        vm.onResume()
        vm.onResume()
        assertThat(claims).isEqualTo(2)
    }

    private class TestSession : EpubSession {
        override val metadata = EpubMetadata(
            "书",
            "作者",
            listOf(EpubLocation("one.xhtml"), EpubLocation("two.xhtml")),
            emptyList(),
        )
        val jumps = mutableListOf<EpubLocation>()
        var closed = false
        var acceptNavigation = true
        var visiblePosition: EpubLocation? = null
        override fun captureReadingLocation() = visiblePosition
        override fun go(location: EpubLocation): Boolean {
            jumps += location
            return acceptNavigation
        }
        override fun forward() = true
        override fun backward() = true
        override fun preferences(settings: ReaderSettings) = Unit
        override fun close() {
            closed = true
        }
    }
}

package io.shenread.feature.reader

import com.google.common.truth.Truth.assertThat
import io.mockk.*
import io.shenread.core.contracts.repository.BookSourceRepository
import io.shenread.core.contracts.repository.BookSourceState
import io.shenread.core.data.repository.ChapterSourceRepository
import io.shenread.core.domain.usecase.FindAlternativeSourcesUseCase
import io.shenread.core.model.book.*
import io.shenread.core.model.source.*
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.*
import kotlinx.coroutines.withContext
import org.junit.After
import org.junit.Before
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class ReaderChapterSourceViewModelTest {
    private val id = BookId("logical-book")
    private val book = Book(id, "同一本书", "作者", "main", null, null, 0, 2, null, null, 0)
    private val anchor = ReadingLocator("old-revision", 40, 0, quote = "旧正文", chapterTitle = "原第一章")
    private val original = ChapterSourceOverride(
        id.value, 0, "logical/0", "原第一章", "main", id.value,
        "target", "target/book", "", "", "old-token",
    )
    private val target = BookSource("target", "目标书源")
    private val other = BookSource("other", "另一书源")
    private val hit = SearchHit(SearchResult(book.name, book.author, "target/book"), target.url, target.name)
    private val directory = ChapterSourceDirectory(
        original,
        listOf(TocChapter("同名但内容不同", "target/0"), TocChapter("用户选的后章", "target/1")),
        "rules",
    )
    private val preview = ChapterSourcePreview(directory, 1, "新来源正文")
    private val all = MutableStateFlow(
        listOf(
            BookSourceState(BookSource("main", "主源"), true),
            BookSourceState(target, true),
            BookSourceState(other, true),
            BookSourceState(BookSource("disabled", "停用源"), false),
            BookSourceState(BookSource("image", "漫画源", type = 2), true),
        ),
    )
    private val overrides = MutableStateFlow<List<ChapterSourceOverride>>(emptyList())
    private val sources = mockk<BookSourceRepository>()
    private val alternatives = mockk<FindAlternativeSourcesUseCase>()
    private val chapters = mockk<ChapterSourceRepository>()
    private val instances = mutableListOf<ReaderChapterSourceViewModel>()

    @Before fun setup() {
        Dispatchers.setMain(StandardTestDispatcher())
        every { sources.observeAllIncludingDisabled() } returns all
        every { chapters.observe(id) } returns overrides
        coEvery { alternatives(book, any()) } returns listOf(hit)
        coEvery { chapters.directory(id, 0, hit) } returns directory
        coEvery { chapters.preview(directory, 1) } returns preview
        coEvery { chapters.commit(any()) } just Runs
        coEvery { chapters.clear(id, any(), any()) } just Runs
        coEvery { chapters.restoreDefault(id, any(), any()) } just Runs
    }

    @After fun cleanup() {
        instances.forEach { it.dismiss() }
        Dispatchers.resetMain()
    }

    private fun TestScope.open(): ReaderChapterSourceViewModel {
        val vm = ReaderChapterSourceViewModel(sources, alternatives, chapters).also { instances += it }
        vm.open(book, anchor)
        runCurrent()
        return vm
    }

    private fun TestScope.preview(vm: ReaderChapterSourceViewModel) {
        vm.chooseSource(target.url)
        runCurrent()
        vm.chooseBook(hit)
        runCurrent()
        assertThat(vm.state.value.preview).isNull()
        vm.chooseChapter(1)
        runCurrent()
    }

    @Test fun openOnlyListsEnabledOtherTextSourcesAndMakesNoNetworkRequests() = runTest {
        val vm = open()
        assertThat(vm.state.value.sources.map { it.url }).containsExactly("target", "other")
        coVerify(exactly = 0) { alternatives(any(), any()) }
        coVerify(exactly = 0) { chapters.directory(any(), any(), any()) }
        coVerify(exactly = 0) { chapters.commit(any()) }
    }

    @Test fun selectingNonMatchingOrdinalRequiresPreviewAndCancelDoesNotCommit() = runTest {
        val vm = open()
        preview(vm)
        assertThat(vm.state.value.preview).isEqualTo(preview)
        assertThat(vm.state.value.anchor).isEqualTo(anchor)
        coVerify(exactly = 1) { alternatives(book, setOf("target")) }
        coVerify(exactly = 1) { chapters.preview(directory, 1) }
        coVerify(exactly = 0) { chapters.commit(any()) }
        vm.dismiss()
        assertThat(vm.state.value.visible).isFalse()
        coVerify(exactly = 0) { chapters.restoreDefault(any(), any(), any()) }
    }

    @Test fun confirmationAppliesPreviewThroughReaderPositionProtectionExactlyOnce() = runTest {
        val vm = open()
        preview(vm)
        var protectedAnchor: ReadingLocator? = null
        vm.confirm { saved, mutation ->
            protectedAnchor = saved
            mutation()
        }
        vm.confirm { _, mutation -> mutation() }
        runCurrent()
        assertThat(protectedAnchor).isEqualTo(anchor)
        coVerify(exactly = 1) { chapters.commit(preview) }
        assertThat(vm.state.value.visible).isFalse()
    }

    @Test fun cancelledOldSearchCannotReplaceANewerSourceSelection() = runTest {
        val vm = open()
        val first = CompletableDeferred<Unit>()
        val otherHit = hit.copy(sourceUrl = other.url, sourceName = other.name)
        coEvery { alternatives(book, setOf(target.url)) } coAnswers {
            withContext(NonCancellable) { first.await() }
            listOf(hit)
        }
        coEvery { alternatives(book, setOf(other.url)) } returns listOf(otherHit)
        vm.chooseSource(target.url)
        runCurrent()
        vm.chooseSource(other.url)
        runCurrent()
        first.complete(Unit)
        runCurrent()
        assertThat(vm.state.value.hits).containsExactly(otherHit)
        assertThat(vm.state.value.sourceName).isEqualTo(other.name)
    }

    @Test fun dismissedPreviewDoesNotReopenWhenAnUncooperativeParserReturnsLate() = runTest {
        val vm = open()
        val response = CompletableDeferred<Unit>()
        coEvery { chapters.preview(directory, 1) } coAnswers {
            withContext(NonCancellable) { response.await() }
            preview
        }
        preview(vm)
        assertThat(vm.state.value.loading).isTrue()
        vm.dismiss()
        response.complete(Unit)
        runCurrent()
        assertThat(vm.state.value.visible).isFalse()
        assertThat(vm.state.value.preview).isNull()
        coVerify(exactly = 0) { chapters.commit(any()) }
    }

    @Test fun failedConfirmationKeepsPreviewAndShowsRetryableError() = runTest {
        val vm = open()
        preview(vm)
        coEvery { chapters.commit(preview) } throws IllegalStateException("正文或来源已变化，请重新预览")
        vm.confirm { _, mutation -> mutation() }
        runCurrent()
        assertThat(vm.state.value.visible).isTrue()
        assertThat(vm.state.value.preview).isEqualTo(preview)
        assertThat(vm.state.value.error).contains("重新预览")
        assertThat(vm.state.value.saving).isFalse()
    }

    @Test fun restoringDefaultIsExplicitAndChecksTheDisplayedGeneration() = runTest {
        overrides.value = listOf(original.copy(targetTitle = "原记录", targetChapterUrl = "target/1"))
        val vm = open()
        vm.requestClear()
        runCurrent()
        coVerify(exactly = 0) { chapters.restoreDefault(any(), any(), any()) }
        vm.cancelClear()
        assertThat(vm.state.value.clearTarget).isNull()
        vm.requestClear()
        overrides.value = listOf(original.copy(token = "new-token"))
        runCurrent()
        vm.confirmClear { saved, mutation ->
            assertThat(saved).isEqualTo(anchor)
            mutation()
        }
        runCurrent()
        coVerify(exactly = 1) { chapters.restoreDefault(id, 0, "old-token") }
    }

    @Test fun pendingOrUnavailableSourceShowsThePreservedRecordWithoutDeletingIt() = runTest {
        overrides.value = listOf(original.copy(pending = true, targetTitle = "替代章"))
        val vm = open()
        assertThat(vm.state.value.currentIssue).contains("待确认")
        assertThat(vm.state.value.current?.targetTitle).isEqualTo("替代章")
        overrides.value = listOf(original)
        all.value = all.value.filterNot { it.source.url == target.url }
        runCurrent()
        assertThat(vm.state.value.currentIssue).contains("已删除")
        coVerify(exactly = 0) { chapters.restoreDefault(any(), any(), any()) }
    }
}

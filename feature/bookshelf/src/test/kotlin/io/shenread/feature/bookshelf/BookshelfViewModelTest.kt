package io.shenread.feature.bookshelf

import androidx.lifecycle.viewModelScope
import app.cash.turbine.test
import com.google.common.truth.Truth.assertThat
import io.shenread.core.contracts.repository.BookRepository
import io.shenread.core.contracts.repository.RefreshOutcome
import io.shenread.core.domain.localbook.ImportLocalBookUseCase
import io.shenread.core.domain.usecase.ObserveBookshelfUseCase
import io.shenread.core.model.book.Book
import io.shenread.core.model.book.BookId
import io.shenread.core.model.book.BookSummary
import io.shenread.core.model.book.BookshelfSort
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Rule
import org.junit.Test

/**
 * ViewModel 单元测试。
 *
 * 验证三件事：
 * 1. 状态按 Loading → Success / Empty 的顺序流转（用 Turbine 断言时序，而不是 sleep）
 * 2. 搜索和排序复用列表，页面离开后取消上游订阅
 * 3. 点击事件通过 event 通道单次发出
 */
@OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
class BookshelfViewModelTest {

    @get:Rule
    val mainDispatcherRule = MainDispatcherRule()

    private val repository = FakeBookRepository()

    // 书架测试不涉及导入，注入一个不会被调用的用例即可
    private val importLocalBook = ImportLocalBookUseCase(io.mockk.mockk(relaxed = true), io.mockk.mockk(relaxed = true))
    private val sortState = MutableStateFlow(BookshelfSort.RECENT_READ)
    private val groupSelection = MutableStateFlow(0L)
    private val groupList = MutableStateFlow(emptyList<io.shenread.core.model.book.BookGroup>())
    private val manualTime = MutableStateFlow(0L)
    private val manualState = MutableStateFlow(emptyList<String>())
    private val settings = io.mockk.mockk<io.shenread.core.datastore.BookshelfSettingsStore> {
        io.mockk.every { sort } returns sortState
        io.mockk.every { listMode } returns MutableStateFlow(false)
        io.mockk.every { manualOrder(any()) } returns manualState
        io.mockk.every { manualOrderTime(any()) } returns manualTime
        io.mockk.every { pinnedGroups } returns MutableStateFlow(emptyList())
        io.mockk.coEvery { setSort(any()) } coAnswers { sortState.value = firstArg() }
    }

    private val models = mutableListOf<BookshelfViewModel>()
    private val management = io.mockk.mockk<io.shenread.core.data.repository.BookshelfManagementRepository>(
        relaxed = true,
    )

    @org.junit.After fun cancelModels() = runTest {
        models.forEach { it.viewModelScope.cancel() }
        advanceUntilIdle()
    }

    private val savedState = androidx.lifecycle.SavedStateHandle()
    private val viewModel by lazy { createViewModel(savedState) }
    private fun createViewModel(state: androidx.lifecycle.SavedStateHandle) = BookshelfViewModel(
        ObserveBookshelfUseCase(repository),
        importLocalBook,
        io.mockk.mockk<io.shenread.core.contracts.repository.BookGroupRepository> {
            io.mockk.every { observeGroups() } returns groupList
            io.mockk.every { selectedGroup } returns groupSelection
            io.mockk.coEvery { selectGroup(any()) } coAnswers { groupSelection.value = firstArg() }
        },
        settings,
        management,
        io.mockk.mockk<androidx.work.WorkManager> {
            io.mockk.every { getWorkInfosByTagFlow(any()) } returns MutableStateFlow(emptyList())
        },
        state,
        io.mockk.mockk(relaxed = true),
        kotlinx.coroutines.Dispatchers.Main,
        io.mockk.mockk<io.shenread.sync.work.BookDownloadQueue> {
            io.mockk.every { tasks } returns MutableStateFlow(emptyList())
        },
    ).also { models += it }

    @Test
    fun `emits empty state when shelf has no books`() = runTest {
        viewModel.uiState.test {
            assertThat(awaitItem()).isEqualTo(BookshelfUiState.Loading)
            assertThat(awaitItem()).isEqualTo(BookshelfUiState.Empty)
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun `emits success with books once repository publishes`() = runTest {
        repository.publish(listOf(summary("a", "剑来"), summary("b", "诡秘之主")))

        viewModel.uiState.test {
            assertThat(awaitItem()).isEqualTo(BookshelfUiState.Loading)
            val state = awaitItem()
            assertThat(state).isInstanceOf(BookshelfUiState.Success::class.java)
            assertThat((state as BookshelfUiState.Success).books).hasSize(2)
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun `shelf and history stay available during a page swipe`() = runTest {
        repository.publish(listOf(summary("a", "已读").copy(lastReadAt = 100L), summary("b", "未读")))
        viewModel.shelfPageState.test {
            skipItems(1)
            assertThat((awaitItem() as BookshelfUiState.Success).books.map { it.name })
                .containsExactly("已读", "未读")
            viewModel.historyPageState.test {
                skipItems(1)
                assertThat((awaitItem() as BookshelfUiState.Success).books.map { it.name })
                    .containsExactly("已读")
                cancelAndIgnoreRemainingEvents()
            }
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun `legacy sort preference does not change unified order`() = runTest {
        repository.publish(listOf(summary("b", "Zeta"), summary("a", "Alpha")))

        viewModel.uiState.test {
            skipItems(1) // Loading
            assertThat((awaitItem() as BookshelfUiState.Success).books.first().name)
                .isEqualTo("Zeta")

            viewModel.onSortChanged(BookshelfSort.NAME)

            advanceUntilIdle()
            expectNoEvents()
            assertThat(repository.subscriptions).isEqualTo(1)
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun `reading after manual sorting moves a book forward while pins stay first`() = runTest {
        manualState.value = listOf("b", "a", "pin")
        manualTime.value = 60
        sortState.value = BookshelfSort.MANUAL
        repository.publish(
            listOf(
                summary("a", "甲").copy(lastReadAt = 50),
                summary("b", "乙").copy(lastReadAt = 10),
                summary("new", "新书").copy(addedAt = 100),
                summary("pin", "置顶").copy(pinned = true),
            ),
        )
        viewModel.shelfPageState.test {
            skipItems(1)
            assertThat((awaitItem() as BookshelfUiState.Success).books.map { it.id.value })
                .containsExactly("pin", "new", "b", "a").inOrder()
            repository.publish(
                listOf(
                    summary("a", "甲").copy(lastReadAt = 200),
                    summary("b", "乙").copy(lastReadAt = 10),
                    summary("new", "新书").copy(addedAt = 100),
                    summary("pin", "置顶").copy(pinned = true),
                ),
            )
            assertThat((awaitItem() as BookshelfUiState.Success).books.map { it.id.value })
                .containsExactly("pin", "a", "new", "b").inOrder()
            assertThat(manualState.value).containsExactly("b", "a", "pin").inOrder()
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun `opening folder reuses loaded shelf without another database subscription`() = runTest {
        repository.publish(listOf(summary("a", "甲").copy(groupId = 91)))
        viewModel.shelfPageState.test {
            skipItems(1)
            awaitItem()
            groupSelection.value = 91
            advanceUntilIdle()
            expectNoEvents()
            assertThat(repository.subscriptions).isEqualTo(1)
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun `book click emits single event`() = runTest {
        viewModel.events.test {
            assertThat(awaitItem()).isNull()
            viewModel.onBookClicked(BookId("book-1"))
            assertThat(awaitItem()).isEqualTo(BookshelfEvent.OpenBook(BookId("book-1")))
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun `selectAllOnlyIncludesCurrentSearchAndCanClearAll`() = runTest {
        repository.publish(listOf(summary("a", "目标甲"), summary("b", "目标乙"), summary("c", "其他")))
        viewModel.setQuery("目标")
        viewModel.uiState.test {
            skipItems(1)
            assertThat((awaitItem() as BookshelfUiState.Success).books).hasSize(2)
            viewModel.toggleSelection(BookId("a"))
            viewModel.selectVisible()
            assertThat(viewModel.selection.value).containsExactly(BookId("a"), BookId("b"))
            viewModel.selectVisible()
            assertThat(viewModel.selection.value).isEmpty()
            viewModel.setSelectionMode(false)
            assertThat(viewModel.selectionMode.value).isFalse()
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test fun `invert and range selection operate on visible books and preserve existing choices`() = runTest {
        repository.publish(listOf(summary("a", "甲"), summary("b", "乙"), summary("c", "丙"), summary("d", "丁")))
        viewModel.uiState.test {
            skipItems(1)
            awaitItem()
            viewModel.toggleSelection(BookId("a"))
            viewModel.invertVisible()
            assertThat(viewModel.selection.value).containsExactly(BookId("b"), BookId("c"), BookId("d"))
            viewModel.selectVisible()
            viewModel.selectVisible()
            viewModel.toggleSelection(BookId("a"))
            viewModel.toggleSelection(BookId("d"))
            viewModel.selectRange()
            advanceUntilIdle()
            assertThat(viewModel.selection.value).containsExactly(BookId("a"), BookId("b"), BookId("c"), BookId("d"))
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test fun `changing filters still exits selection without an endpoint mode`() = runTest {
        viewModel.toggleSelection(BookId("a"))
        viewModel.setFilter(BookshelfFilter.LOCAL)
        assertThat(viewModel.selection.value).isEmpty()
    }

    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    @Test
    fun `folder scope preserves outside choices and partial folder toggle selects all first`() = runTest {
        groupList.value = listOf(io.shenread.core.model.book.BookGroup(1, "分组", 0))
        repository.publish(
            listOf(summary("r", "外层"), summary("a", "甲").copy(groupId = 1), summary("b", "乙").copy(groupId = 1)),
        )
        val model = viewModel
        listOf(model.groups, model.selectedGroup, model.unfilteredShelf, model.shelfPageState).forEach { state ->
            backgroundScope.launch(kotlinx.coroutines.test.UnconfinedTestDispatcher(testScheduler)) { state.collect {} }
        }
        advanceUntilIdle()
        model.toggleSelection(BookId("r"))
        model.toggleSelection(BookId("a"))
        model.selectGroup(1)
        advanceUntilIdle()
        assertThat(model.selectionMode.value).isTrue()
        assertThat(model.selection.value).containsExactly(BookId("r"), BookId("a"))
        model.selectVisible()
        assertThat(model.selection.value).containsExactly(BookId("r"), BookId("a"), BookId("b"))
        assertThat(model.selectedFolders.value).containsExactly(1L)
        model.selectVisible()
        assertThat(model.selection.value).containsExactly(BookId("r"))
        model.invertVisible()
        assertThat(model.selection.value).containsExactly(BookId("r"), BookId("a"), BookId("b"))
        model.cancelFolderSelection()
        assertThat(model.selection.value).containsExactly(BookId("r"))
        model.toggleSelection(BookId("a"))
        model.selectGroup(0)
        advanceUntilIdle()
        assertThat(model.selectedFolders.value).isEmpty()
        model.toggleFolder(1)
        assertThat(model.selection.value).containsExactly(BookId("r"), BookId("a"), BookId("b"))
        model.toggleFolder(1)
        assertThat(model.selection.value).containsExactly(BookId("r"))
        model.selectGroup(1)
        advanceUntilIdle()
        model.toggleSelection(BookId("b"))
        model.toggleSelection(BookId("a"))
        model.selectRange()
        advanceUntilIdle()
        assertThat(model.selection.value).containsExactly(BookId("r"), BookId("a"), BookId("b"))
        assertThat(model.selectedFolders.value).containsExactly(1L)
    }

    @Test fun `cancelling refresh stops the active request and does not start the next book`() = runTest {
        val model = createViewModel(androidx.lifecycle.SavedStateHandle())
        repository.publish(listOf(summary("a", "甲"), summary("b", "乙")))
        io.mockk.coEvery { management.refresh(any()) } coAnswers { kotlinx.coroutines.awaitCancellation() }
        model.uiState.test {
            skipItems(1)
            awaitItem()
            model.refreshBooks(listOf(BookId("a"), BookId("b")))
            runCurrent()
            org.junit.Assert.assertNotNull("message=${model.message.value}", model.refreshing.value)
            model.cancelRefresh()
            runCurrent()
            assertThat(model.refreshing.value).isNull()
            io.mockk.coVerify(exactly = 1) { management.refresh(BookId("a")) }
            io.mockk.coVerify(exactly = 0) { management.refresh(BookId("b")) }
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test fun `automatic range follows root and folder orders and repeated clicks do not save again`() = runTest {
        groupList.value = listOf(
            io.shenread.core.model.book.BookGroup(1, "首组", 0),
            io.shenread.core.model.book.BookGroup(2, "尾组", 1),
            io.shenread.core.model.book.BookGroup(3, "空组", 2),
        )
        manualTime.value = Long.MAX_VALUE
        manualState.value = listOf("r0", "shelf-folder:1", "r1", "shelf-folder:3", "shelf-folder:2", "r2")
        io.mockk.every { settings.manualOrder(1) } returns MutableStateFlow(listOf("a2", "a0", "a1"))
        io.mockk.every { settings.manualOrder(2) } returns MutableStateFlow(listOf("b2", "b1", "b0"))
        repository.publish(
            listOf("r0", "r1", "r2").map { summary(it, it) } +
                listOf("a0", "a1", "a2").map { summary(it, it).copy(groupId = 1) } +
                listOf("b0", "b1", "b2").map { summary(it, it).copy(groupId = 2) },
        )
        val model = viewModel
        listOf(
            model.groups,
            model.selectedGroup,
            model.unfilteredShelf,
            model.shelfPageState,
            model.folderOrder,
            model.folderOrderTime,
        ).forEach { state ->
            backgroundScope.launch(kotlinx.coroutines.test.UnconfinedTestDispatcher(testScheduler)) { state.collect {} }
        }
        advanceUntilIdle()
        model.toggleSelection(BookId("a0"))
        model.toggleSelection(BookId("b1"))
        model.selectRange()
        advanceUntilIdle()
        assertThat(
            model.selection.value,
        ).containsExactly(BookId("a0"), BookId("a1"), BookId("r1"), BookId("b2"), BookId("b1"))
        assertThat(model.selectedFolders.value).containsExactly(3L)
        val selected = model.selection.value
        val serialized = savedState.get<List<String>>("shelf_selection")
        model.selectRange()
        advanceUntilIdle()
        org.junit.Assert.assertSame(selected, model.selection.value)
        org.junit.Assert.assertSame(serialized, savedState.get<List<String>>("shelf_selection"))
        io.mockk.coVerify(exactly = 0) { settings.setManualOrder(any(), any(), any()) }
        model.setSelectionMode(false)
        model.toggleSelection(BookId("r0"))
        model.toggleSelection(BookId("a2"))
        model.toggleSelection(BookId("a1"))
        model.selectGroup(1)
        advanceUntilIdle()
        model.selectRange()
        advanceUntilIdle()
        assertThat(model.selection.value).containsExactly(BookId("r0"), BookId("a2"), BookId("a0"), BookId("a1"))
        assertThat(model.selectedFolders.value).containsExactly(1L)
    }

    @Test
    fun `selectionOrderRemainsStableWhileRepositoryReordersAndDeletedSelectionsArePruned`() = runTest {
        repository.publish(listOf(summary("a", "甲"), summary("b", "乙")))
        viewModel.uiState.test {
            skipItems(1)
            awaitItem()
            viewModel.toggleSelection(BookId("a"))
            runCurrent()
            repository.publish(listOf(summary("b", "乙").copy(pinned = true), summary("a", "甲")))
            assertThat((awaitItem() as BookshelfUiState.Success).books.map { it.id }).containsExactly(
                BookId("a"),
                BookId("b"),
            ).inOrder()
            repository.publish(listOf(summary("b", "乙")))
            awaitItem()
            assertThat(viewModel.selection.value).isEmpty()
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun `savedSelectionRestoresAndScopeChangeExitsSelection`() = runTest {
        viewModel.toggleSelection(BookId("a"))
        val restored = createViewModel(savedState)
        assertThat(restored.selectionMode.value).isTrue()
        assertThat(restored.selection.value).containsExactly(BookId("a"))
        restored.setFilter(BookshelfFilter.LOCAL)
        assertThat(restored.selectionMode.value).isFalse()
        assertThat(restored.selection.value).isEmpty()
    }

    @Test
    fun `hidden shelf stops observing immediately retains snapshot and catches up on return`() = runTest {
        repository.publish(listOf(summary("a", "旧书")))
        viewModel.uiState.test {
            skipItems(1)
            assertThat((awaitItem() as BookshelfUiState.Success).books.single().name).isEqualTo("旧书")
            assertThat(repository.activeSubscriptions).isEqualTo(1)
            cancelAndIgnoreRemainingEvents()
        }
        runCurrent()
        assertThat(repository.activeSubscriptions).isEqualTo(0)
        repository.publish(listOf(summary("b", "新书")))
        runCurrent()
        assertThat((viewModel.uiState.value as BookshelfUiState.Success).books.single().name).isEqualTo("旧书")
        viewModel.uiState.test {
            assertThat((awaitItem() as BookshelfUiState.Success).books.single().name).isEqualTo("旧书")
            assertThat((awaitItem() as BookshelfUiState.Success).books.single().name).isEqualTo("新书")
            assertThat(repository.activeSubscriptions).isEqualTo(1)
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun `search waits for typing pause without resubscribing and clear is immediate`() = runTest {
        repository.publish(listOf(summary("a", "Alpha"), summary("b", "Beta")))
        viewModel.uiState.test {
            skipItems(1)
            awaitItem()
            viewModel.setQuery("B")
            advanceTimeBy(200)
            viewModel.setQuery("Beta")
            runCurrent()
            advanceTimeBy(249)
            runCurrent()
            expectNoEvents()
            advanceTimeBy(1)
            runCurrent()
            assertThat((awaitItem() as BookshelfUiState.Success).books.single().name).isEqualTo("Beta")
            viewModel.setQuery("")
            assertThat((awaitItem() as BookshelfUiState.Success).books).hasSize(2)
            assertThat(repository.subscriptions).isEqualTo(1)
            cancelAndIgnoreRemainingEvents()
        }
    }

    private fun summary(id: String, name: String) = BookSummary(
        id = BookId(id),
        name = name,
        author = "作者",
        coverUrl = null,
        lastReadChapterTitle = null,
    )

    /** 手写 Fake 而不是 MockK：Fake 让 Flow 的时序可预测，mock 容易掩盖订阅问题。 */
    private class FakeBookRepository : BookRepository {
        private val books = MutableStateFlow<List<BookSummary>>(emptyList())
        var subscriptions = 0
        var activeSubscriptions = 0

        fun publish(items: List<BookSummary>) {
            books.value = items
        }

        override fun observeBookshelf(groupId: Long): Flow<List<BookSummary>> = flow {
            subscriptions++
            activeSubscriptions++
            try {
                emitAll(books)
            } finally {
                activeSubscriptions--
            }
        }

        override fun observeBook(id: BookId): Flow<Book?> = books.map { list ->
            list.firstOrNull { it.id == id }?.let { toBook(it) }
        }

        override suspend fun getBook(id: BookId): Book? = books.value.firstOrNull { it.id == id }?.let(::toBook)

        override suspend fun upsert(book: Book) = Unit

        override suspend fun changeSource(book: Book) = upsert(book)

        override suspend fun remove(id: BookId) = Unit
        override suspend fun restoreToShelf(id: BookId) = Unit

        override suspend fun updateProgress(id: BookId, chapterTitle: String?, readAt: Long) = Unit

        override suspend fun refreshBookInfo(id: BookId): RefreshOutcome = RefreshOutcome.Updated

        private fun toBook(summary: BookSummary) = Book(
            id = summary.id,
            name = summary.name,
            author = summary.author,
            origin = "test",
            coverUrl = summary.coverUrl,
            intro = null,
            groupId = 0,
            totalChapterCount = 0,
            lastReadChapterTitle = summary.lastReadChapterTitle,
            lastReadAt = null,
            updatedAt = 0,
        )
    }
}

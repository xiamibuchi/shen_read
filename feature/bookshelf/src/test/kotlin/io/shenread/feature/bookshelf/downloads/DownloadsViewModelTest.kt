package io.shenread.feature.bookshelf.downloads

import androidx.lifecycle.SavedStateHandle
import com.google.common.truth.Truth.assertThat
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import io.shenread.core.contracts.repository.BookRepository
import io.shenread.core.data.repository.AssetDownloadTask
import io.shenread.core.data.repository.BookAssetDownloads
import io.shenread.core.data.repository.BookDownloadStats
import io.shenread.core.data.repository.BookDownloadStatsRepository
import io.shenread.feature.bookshelf.MainDispatcherRule
import io.shenread.sync.work.BookDownloadQueue
import io.shenread.sync.work.BookDownloadTask
import io.shenread.sync.work.DownloadState
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Rule
import org.junit.Test
import java.util.UUID

@OptIn(ExperimentalCoroutinesApi::class)
class DownloadsViewModelTest {
    @get:Rule val main = MainDispatcherRule()
    private val paused = BookDownloadTask(UUID.randomUUID(), "paused", DownloadState.PAUSED, 0, 1, 0, 8, 2)
    private val waiting = BookDownloadTask(UUID.randomUUID(), "waiting", DownloadState.WAITING, 0, 1, 0, 8, 1)
    private val tasks = MutableStateFlow(listOf(paused, waiting))
    private val queue = mockk<BookDownloadQueue>(relaxed = true) {
        every { tasks } returns
            this@DownloadsViewModelTest.tasks
    }
    private val assets = mockk<BookAssetDownloads>(relaxed = true) {
        every { tasks } returns
            MutableStateFlow(emptyList())
    }
    private val books = mockk<BookRepository> { coEvery { getBook(any()) } returns null }
    private val stats = mockk<BookDownloadStatsRepository> {
        every { observe(any()) } returns MutableStateFlow(
            mapOf(
                "paused" to BookDownloadStats(1, 0, 10),
                "waiting" to BookDownloadStats(1, 0, 20),
            ),
        )
    }

    @Test fun `tasks are visible before storage is available`() = runTest {
        val snapshots = MutableStateFlow(emptyMap<String, BookDownloadStats>())
        every { stats.observe(any()) } returns snapshots
        val viewModel = DownloadsViewModel(queue, assets, books, stats, SavedStateHandle())
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { viewModel.visibleTasks.collect {} }
        runCurrent()
        val taskIds = viewModel.visibleTasks.value.map { it.id }
        assertThat(taskIds).containsExactly(paused.id.toString(), waiting.id.toString())
        assertThat(viewModel.state.value.books.all { it.loadingDetails }).isTrue()

        snapshots.value = mapOf(paused.bookUrl to BookDownloadStats(1, 1, 10))
        runCurrent()
        val cards = viewModel.state.value.books.associateBy { it.task.id }
        assertThat(cards.getValue(paused.id).loadingDetails).isFalse()
        assertThat(cards.getValue(paused.id).cachedBytes).isEqualTo(10)
        assertThat(cards.getValue(waiting.id).loadingDetails).isTrue()
    }

    @Test fun `filtered select all and cancellation do not include hidden tasks`() = runTest {
        val viewModel = DownloadsViewModel(queue, assets, books, stats, SavedStateHandle())
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { viewModel.visibleTasks.collect {} }
        runCurrent()
        viewModel.setFilter(DownloadFilter.PAUSED)
        runCurrent()
        viewModel.selectAll()
        assertThat(viewModel.selected.value).containsExactly(paused.id.toString())
        viewModel.setFilter(DownloadFilter.WAITING)
        runCurrent()
        assertThat(viewModel.selected.value).isEmpty()
        viewModel.selectAll()
        viewModel.cancel(viewModel.selected.value)
        runCurrent()
        coVerify(exactly = 1) { queue.cancel(setOf(waiting.id)) }
        coVerify(exactly = 0) { queue.cancel(match { paused.id in it }) }
    }

    @Test fun `filter and sort survive restoration and state changes refresh the filtered list`() = runTest {
        val handle = SavedStateHandle()
        val viewModel = DownloadsViewModel(queue, assets, books, stats, handle)
        viewModel.setFilter(DownloadFilter.WAITING)
        viewModel.setSort(DownloadSort.DOWNLOADED_DESC)
        val restored = DownloadsViewModel(queue, assets, books, stats, handle)
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { restored.visibleTasks.collect {} }
        runCurrent()
        assertThat(restored.filter.value).isEqualTo(DownloadFilter.WAITING)
        assertThat(restored.sort.value).isEqualTo(DownloadSort.DOWNLOADED_DESC)
        assertThat(restored.visibleTasks.value.map { it.id }).containsExactly(waiting.id.toString())
        tasks.value = listOf(paused, waiting.copy(state = DownloadState.COMPLETED))
        runCurrent()
        assertThat(restored.visibleTasks.value).isEmpty()
    }

    @Test fun `batch deletion selects completed and failed tasks but only opts in completed files`() = runTest {
        tasks.value = listOf(paused.copy(state = DownloadState.COMPLETED))
        every { assets.tasks } returns MutableStateFlow(
            listOf(
                AssetDownloadTask(11, "file", AssetDownloadTask.COMPLETED, 10, 10),
                AssetDownloadTask(12, "failed", AssetDownloadTask.FAILED, 5, 10),
            ),
        )
        val viewModel = DownloadsViewModel(queue, assets, books, stats, SavedStateHandle())
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { viewModel.visibleTasks.collect {} }
        runCurrent()
        viewModel.selectAll()
        assertThat(viewModel.selected.value).containsExactly(paused.id.toString(), "asset:11", "asset:12")

        viewModel.delete(viewModel.selected.value, setOf(paused.id.toString(), "asset:11"))
        runCurrent()
        coVerify { queue.delete(setOf(paused.id), setOf(paused.id)) }
        coVerify { assets.delete(setOf(11L, 12L), setOf(11L)) }
        assertThat(viewModel.selected.value).isEmpty()
    }
}

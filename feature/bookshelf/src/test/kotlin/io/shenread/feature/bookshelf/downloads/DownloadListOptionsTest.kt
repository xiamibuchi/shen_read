package io.shenread.feature.bookshelf.downloads

import com.google.common.truth.Truth.assertThat
import io.shenread.core.data.repository.AssetDownloadTask
import io.shenread.sync.work.BookDownloadTask
import io.shenread.sync.work.DownloadState
import org.junit.Test
import java.util.UUID

class DownloadListOptionsTest {
    @Test fun `library confirmation participates in the same filters sorting and selection`() {
        val library = AssetDownloadTask(12, "远程书", AssetDownloadTask.WAITING_INPUT, 60, 60, libraryId = "uuid")
        val state = DownloadsUiState(assets = listOf(asset(11, AssetDownloadTask.RUNNING, 1, 10), library))
        val visible = downloadList(state, DownloadFilter.WAITING, DownloadSort.TOTAL_DESC, DownloadResourceFilter.FILE)
        assertThat(visible.map { it.id }).containsExactly("asset:12")
        assertThat(visible.single().canCancel).isTrue()
        assertThat(downloadList(state, DownloadFilter.COMPLETED, DownloadSort.DEFAULT)).isEmpty()
        assertThat(downloadList(state, DownloadFilter.ALL, DownloadSort.TOTAL_DESC).map { it.id })
            .containsExactly("asset:12", "asset:11").inOrder()
    }

    @Test fun `default order mixes resource types by original addition time`() {
        val resumed = book(DownloadState.RUNNING).let {
            it.copy(task = it.task.copy(startedAt = 40, addedAt = 10))
        }
        val recent = book(DownloadState.COMPLETED).let {
            it.copy(task = it.task.copy(startedAt = 30, addedAt = 30))
        }
        val file = asset(1, AssetDownloadTask.FAILED, 5, 10).copy(createdAt = 20)
        val state = DownloadsUiState(books = listOf(resumed, recent), assets = listOf(file))

        assertThat(downloadList(state, DownloadFilter.ALL, DownloadSort.DEFAULT).map { it.id })
            .containsExactly(recent.task.id.toString(), "asset:1", resumed.task.id.toString()).inOrder()
    }

    private fun book(state: DownloadState, size: Long = 0, complete: Boolean = false) = NamedBookDownload(
        BookDownloadTask(UUID.randomUUID(), state.name, state, 0, 1, 0, 8, 0),
        state.name,
        cachedBytes = size,
        hasCompleteCache = complete,
    )
    private fun asset(id: Long, status: Int, downloaded: Long, total: Long) =
        AssetDownloadTask(id, "文件$id", status, downloaded, total)

    @Test fun `each status matches only its tasks including failed chapters`() {
        val state = DownloadsUiState(books = DownloadState.entries.map { book(it) })
        DownloadFilter.entries.filter { it.state != null }.forEach { filter ->
            assertThat(downloadList(state, filter, DownloadSort.DEFAULT).map { it.state })
                .containsExactly(filter.state)
        }
        assertThat(downloadList(state, DownloadFilter.UNFINISHED, DownloadSort.DEFAULT).map { it.state })
            .containsExactly(
                DownloadState.WAITING,
                DownloadState.RUNNING,
                DownloadState.PAUSED,
                DownloadState.FAILED,
                DownloadState.CANCELLED,
            )
    }

    @Test fun `system retry waits are distinct from manual pauses`() {
        val state = DownloadsUiState(
            assets = listOf(
                asset(1, AssetDownloadTask.PAUSED, 5, -1),
                asset(2, AssetDownloadTask.RUNNING, 5, 10),
                asset(3, AssetDownloadTask.COMPLETED, 10, 10),
                asset(4, AssetDownloadTask.FAILED, 5, 10),
            ),
        )
        assertThat(
            downloadList(state, DownloadFilter.PAUSED, DownloadSort.DEFAULT).map {
                it.id
            },
        ).containsExactly("asset:1")
        assertThat(
            downloadList(state, DownloadFilter.WAITING, DownloadSort.DEFAULT).map {
                it.id
            },
        ).isEmpty()
        assertThat(
            downloadList(state, DownloadFilter.COMPLETED, DownloadSort.DEFAULT).map {
                it.id
            },
        ).containsExactly("asset:3")
    }

    @Test fun `total sorting mixes books and files and always places unknown totals last`() {
        val largeBook = book(DownloadState.COMPLETED, size = 200, complete = true)
        val partial = book(DownloadState.PAUSED, size = 900)
        val state = DownloadsUiState(
            books = listOf(partial, largeBook),
            assets = listOf(
                asset(1, AssetDownloadTask.RUNNING, 10, 100),
                asset(2, AssetDownloadTask.WAITING, 0, 0),
                asset(3, AssetDownloadTask.RUNNING, 1000, -1),
            ),
        )
        assertThat(downloadList(state, DownloadFilter.ALL, DownloadSort.TOTAL_DESC).map { it.id })
            .containsExactly(
                largeBook.task.id.toString(),
                "asset:1",
                "asset:2",
                partial.task.id.toString(),
                "asset:3",
            ).inOrder()
        assertThat(downloadList(state, DownloadFilter.ALL, DownloadSort.TOTAL_ASC).map { it.id })
            .containsExactly(
                "asset:2",
                "asset:1",
                largeBook.task.id.toString(),
                partial.task.id.toString(),
                "asset:3",
            ).inOrder()
    }

    @Test fun `downloaded sorting uses actual cached bytes instead of total length`() {
        val partial = book(DownloadState.PAUSED, size = 200)
        val state = DownloadsUiState(
            books = listOf(partial),
            assets = listOf(
                asset(1, AssetDownloadTask.RUNNING, 10, Long.MAX_VALUE),
                asset(2, AssetDownloadTask.RUNNING, 1000, -1),
            ),
        )
        assertThat(downloadList(state, DownloadFilter.ALL, DownloadSort.DOWNLOADED_DESC).map { it.id })
            .containsExactly("asset:2", partial.task.id.toString(), "asset:1").inOrder()
        assertThat(downloadList(state, DownloadFilter.ALL, DownloadSort.DOWNLOADED_ASC).map { it.id })
            .containsExactly("asset:1", partial.task.id.toString(), "asset:2").inOrder()
    }

    @Test fun `equal sizes remain stable and filtering combines with sorting`() {
        val state = DownloadsUiState(
            assets = listOf(
                asset(1, AssetDownloadTask.RUNNING, 1, 100),
                asset(2, AssetDownloadTask.COMPLETED, 100, 100),
                asset(3, AssetDownloadTask.RUNNING, 2, 100),
            ),
        )
        assertThat(downloadList(state, DownloadFilter.RUNNING, DownloadSort.TOTAL_DESC).map { it.id })
            .containsExactly("asset:1", "asset:3").inOrder()
    }
}

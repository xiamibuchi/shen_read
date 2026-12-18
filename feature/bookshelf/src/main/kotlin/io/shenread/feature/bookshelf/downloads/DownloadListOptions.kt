package io.shenread.feature.bookshelf.downloads

import io.shenread.core.data.repository.AssetDownloadTask
import io.shenread.sync.work.DownloadState

enum class DownloadFilter(val label: String, val state: DownloadState? = null) {
    ALL("全部"),
    UNFINISHED("未完成"),
    WAITING("等待中", DownloadState.WAITING),
    RUNNING("下载中", DownloadState.RUNNING),
    PAUSED("已暂停", DownloadState.PAUSED),
    COMPLETED("已完成", DownloadState.COMPLETED),
    FAILED("失败", DownloadState.FAILED),
    CANCELLED("已取消", DownloadState.CANCELLED),
}

enum class DownloadResourceFilter(val label: String) {
    ALL("全部资源"),
    BOOK("书籍"),
    FILE("文件"),
    MEDIA("音视频"),
}

enum class DownloadSort(val label: String) {
    DEFAULT("最新添加"),
    TOTAL_DESC("总大小降序"),
    TOTAL_ASC("总大小升序"),
    DOWNLOADED_DESC("已下载降序"),
    DOWNLOADED_ASC("已下载升序"),
}

internal sealed interface DownloadListTask {
    val id: String
    val state: DownloadState
    val downloadedBytes: Long
    val totalBytes: Long?
    val canCancel: Boolean
    val addedAt: Long
    val resource: DownloadResourceFilter
    val canDeleteCompletedFiles: Boolean
        get() = state == DownloadState.COMPLETED && (this !is Asset || task.libraryId == null)

    data class Book(val book: NamedBookDownload) : DownloadListTask {
        override val id get() = book.task.id.toString()
        override val state get() = book.task.state
        override val downloadedBytes get() = book.cachedBytes
        override val totalBytes get() = book.cachedBytes.takeIf { book.hasCompleteCache }
        override val canCancel get() = book.task.canCancel
        override val addedAt get() = book.task.addedAt
        override val resource get() = DownloadResourceFilter.BOOK
    }

    data class Asset(val task: AssetDownloadTask) : DownloadListTask {
        override val id get() = "asset:${task.id}"
        override val state get() = when (task.status) {
            AssetDownloadTask.RUNNING -> DownloadState.RUNNING
            AssetDownloadTask.COMPLETED -> DownloadState.COMPLETED
            AssetDownloadTask.FAILED -> DownloadState.FAILED
            AssetDownloadTask.PAUSED -> DownloadState.PAUSED
            AssetDownloadTask.CANCELLED -> DownloadState.CANCELLED
            else -> DownloadState.WAITING
        }
        override val downloadedBytes get() = task.downloaded
        override val totalBytes get() = task.total.takeIf { it >= 0 }
        override val canCancel get() = task.canCancel
        override val addedAt get() = task.createdAt
        override val resource get() = when {
            task.media -> DownloadResourceFilter.MEDIA
            else -> DownloadResourceFilter.FILE
        }
    }
}

internal fun downloadList(
    state: DownloadsUiState,
    filter: DownloadFilter,
    sort: DownloadSort,
    resource: DownloadResourceFilter = DownloadResourceFilter.ALL,
): List<DownloadListTask> {
    val tasks = (state.books.map(DownloadListTask::Book) + state.assets.map(DownloadListTask::Asset)).filter {
        (resource == DownloadResourceFilter.ALL || it.resource == resource) && when (filter) {
            DownloadFilter.ALL -> true
            DownloadFilter.UNFINISHED -> it.state != DownloadState.COMPLETED
            else -> it.state == filter.state
        }
    }.sortedByDescending { it.addedAt }
    if (sort == DownloadSort.DEFAULT) return tasks
    val byTotal = sort in listOf(DownloadSort.TOTAL_ASC, DownloadSort.TOTAL_DESC)
    val descending = sort in listOf(DownloadSort.TOTAL_DESC, DownloadSort.DOWNLOADED_DESC)
    fun size(task: DownloadListTask): Long? = if (byTotal) task.totalBytes else task.downloadedBytes.takeIf { it >= 0 }
    // Stable sorting keeps equal-sized tasks still as progress updates arrive. Unknown totals always come last.
    return tasks.sortedWith { left, right ->
        val a = size(left)
        val b = size(right)
        when {
            a == null && b == null -> 0
            a == null -> 1
            b == null -> -1
            descending -> b.compareTo(a)
            else -> a.compareTo(b)
        }
    }
}

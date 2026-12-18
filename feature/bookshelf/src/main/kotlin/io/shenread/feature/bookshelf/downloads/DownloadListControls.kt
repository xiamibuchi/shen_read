package io.shenread.feature.bookshelf.downloads

import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.shenread.core.designsystem.component.FilterGroup
import io.shenread.core.designsystem.component.ListSortOptions
import io.shenread.core.designsystem.component.ListToolbarAction
import io.shenread.core.designsystem.component.ListToolbarActions

@Composable
internal fun DownloadToolbarActions(
    viewModel: DownloadsViewModel,
    selecting: Boolean,
    canSelect: Boolean,
    onToggleSelection: () -> Unit,
) {
    val filter by viewModel.filter.collectAsStateWithLifecycle()
    val resource by viewModel.resource.collectAsStateWithLifecycle()
    val sort by viewModel.sort.collectAsStateWithLifecycle()
    ListToolbarActions(
        filters = listOf(
            FilterGroup("下载状态", DownloadFilter.entries.map { it.label }, filter.ordinal) {
                viewModel.setFilter(DownloadFilter.entries[it])
            },
            FilterGroup("资源类型", DownloadResourceFilter.entries.map { it.label }, resource.ordinal) {
                viewModel.setResource(DownloadResourceFilter.entries[it])
            },
        ),
        sort = ListSortOptions(DownloadSort.entries.map { it.label }, sort.ordinal) {
            viewModel.setSort(DownloadSort.entries[it])
        },
        actions = listOf(
            ListToolbarAction(if (selecting) "退出多选" else "多选", canSelect || selecting, onToggleSelection),
        ),
        onClearFilters = {
            viewModel.setFilter(DownloadFilter.ALL)
            viewModel.setResource(DownloadResourceFilter.ALL)
        },
    )
}

@Composable
internal fun DownloadTaskCount(taskCount: Int, sort: DownloadSort) {
    val unknownTotal = sort == DownloadSort.TOTAL_ASC || sort == DownloadSort.TOTAL_DESC
    Text(
        "$taskCount 项任务" + if (unknownTotal) " · 未知大小置底" else "",
        Modifier.padding(start = 16.dp, top = 2.dp, bottom = 6.dp),
        style = MaterialTheme.typography.labelMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
}

package io.shenread.feature.source

import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import io.shenread.core.contracts.repository.BookSourceState

@Composable
internal fun SourceAdvancedControls(
    sources: List<BookSourceState>,
    options: SourceListOptions,
    onOptions: (SourceListOptions) -> Unit,
    onManageGroup: (String) -> Unit,
) {
    val groups = sources.flatMap(::sourceGroups).distinct().sorted()
    val groupLabel = when (options.group) {
        "" -> "全部分组"
        UNGROUPED_SOURCES -> "未分组"
        else -> options.group
    }
    FlowRow(Modifier.padding(horizontal = 4.dp)) {
        SourceActionMenu(
            "分组：$groupLabel",
            listOf(
                "全部分组" to { onOptions(options.copy(group = "")) },
                "未分组" to { onOptions(options.copy(group = UNGROUPED_SOURCES)) },
            ) + groups.map { name -> name to { onOptions(options.copy(group = name)) } },
        )
        SourceActionMenu(
            "排序：${options.sort.label}",
            SourceSort.entries.map { sort ->
                sort.label to { onOptions(options.copy(sort = sort)) }
            },
        )
        SourceActionMenu("管理分组", groups.map { name -> name to { onManageGroup(name) } }, groups.isNotEmpty())
    }
}

internal fun sourceTypeLabel(type: Int): String = io.shenread.core.model.book.BookType.fromSource(type).label

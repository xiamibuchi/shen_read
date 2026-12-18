package io.shenread.feature.bookshelf

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.selectable
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.shenread.core.designsystem.component.FilterGroup
import io.shenread.core.designsystem.component.FilterMenu
import io.shenread.core.designsystem.component.RadioButton
import io.shenread.core.designsystem.component.Switch

@Composable
internal fun ShelfFilterMenu(model: BookshelfViewModel) {
    val filter by model.filter.collectAsStateWithLifecycle(minActiveState = Lifecycle.State.RESUMED)
    val type by model.bookType.collectAsStateWithLifecycle(minActiveState = Lifecycle.State.RESUMED)
    FilterMenu(
        groups = listOf(
            FilterGroup("阅读状态与来源", BookshelfFilter.entries.map { it.label }, filter.ordinal) {
                model.setFilter(BookshelfFilter.entries[it])
            },
            FilterGroup("图书类型", ShelfTypeFilter.entries.map { it.label }, type.ordinal) {
                model.setBookType(ShelfTypeFilter.entries[it])
            },
        ),
        onClear = {
            model.setFilter(BookshelfFilter.ALL)
            model.setBookType(ShelfTypeFilter.ALL)
        },
    )
}

@Composable
internal fun ShelfSwitchOption(label: String, checked: Boolean, onCheckedChange: (Boolean) -> Unit) {
    Row(
        Modifier.fillMaxWidth().heightIn(min = 48.dp).padding(horizontal = 16.dp)
            .selectable(checked, role = Role.Switch, onClick = { onCheckedChange(!checked) }),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(label, Modifier.weight(1f), style = MaterialTheme.typography.bodySmall)
        Switch(checked, null, Modifier.padding(start = 8.dp))
    }
}

@Composable
internal fun <T> ShelfFilterOptions(
    label: String,
    values: List<T>,
    selected: T,
    text: (T) -> String,
    change: (T) -> Unit,
) {
    HorizontalDivider(Modifier.padding(horizontal = 16.dp))
    Text(
        label,
        Modifier.padding(start = 16.dp, top = 10.dp),
        style = MaterialTheme.typography.labelSmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
    values.chunked(2).forEach { options ->
        Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp)) {
            options.forEach { value ->
                Row(
                    Modifier.weight(1f).heightIn(min = 44.dp)
                        .selectable(selected == value, role = Role.RadioButton, onClick = { change(value) }),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    RadioButton(selected == value, null, Modifier.size(32.dp))
                    Text(text(value), style = MaterialTheme.typography.bodySmall, maxLines = 1)
                }
            }
            if (options.size == 1) Spacer(Modifier.weight(1f))
        }
    }
}

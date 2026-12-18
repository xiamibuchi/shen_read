package io.shenread.core.designsystem.component

import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.dp
import io.shenread.core.designsystem.theme.ShenStyle

data class ListSortOptions(val labels: List<String>, val selected: Int, val onSelect: (Int) -> Unit)

data class ListToolbarAction(val label: String, val enabled: Boolean = true, val onClick: () -> Unit)

@Composable
fun ListToolbarActions(
    filters: List<FilterGroup> = emptyList(),
    sort: ListSortOptions? = null,
    actions: List<ListToolbarAction> = emptyList(),
    onClearFilters: (() -> Unit)? = null,
) {
    Row {
        if (filters.isNotEmpty()) FilterMenu(filters, onClear = onClearFilters)
        if (sort != null) ListSortMenu(sort)
        if (actions.isNotEmpty()) {
            ListToolbarMenu(ShenIcon.MORE, "更多操作", enabled = actions.any { it.enabled }) { dismiss ->
                actions.forEach { action ->
                    ShenDropdownMenuItem(
                        text = { Text(action.label) },
                        onClick = {
                            dismiss()
                            action.onClick()
                        },
                        enabled = action.enabled,
                    )
                }
            }
        }
    }
}

@Composable
private fun ListSortMenu(sort: ListSortOptions) {
    ListToolbarMenu(ShenIcon.SORT, "排序", state = sort.labels.getOrNull(sort.selected)) { dismiss ->
        sort.labels.forEachIndexed { index, label ->
            val isSelected = index == sort.selected
            ShenDropdownMenuItem(
                text = { Text(label) },
                onClick = {
                    dismiss()
                    sort.onSelect(index)
                },
                modifier = Modifier.semantics { selected = isSelected },
                trailingIcon = if (isSelected) ({ Text("✓", Modifier.clearAndSetSemantics {}) }) else null,
            )
        }
    }
}

@Composable
private fun ListToolbarMenu(
    icon: ShenIcon,
    label: String,
    enabled: Boolean = true,
    state: String? = null,
    content: @Composable ColumnScope.(() -> Unit) -> Unit,
) {
    var expanded by rememberSaveable { mutableStateOf(false) }
    val dismiss = { expanded = false }
    MoreMenu(expanded && enabled, dismiss, trigger = {
        ShenIconButton(
            onClick = { expanded = true },
            modifier = Modifier.size(ShenStyle.TouchTarget.dp).semantics {
                contentDescription = label
                if (state != null) stateDescription = state
            },
            enabled = enabled,
        ) {
            ShenIcon(icon, null, Modifier.size(20.dp))
        }
    }) {
        content(dismiss)
    }
}

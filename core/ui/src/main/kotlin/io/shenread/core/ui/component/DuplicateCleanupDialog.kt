package io.shenread.core.ui.component

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import io.shenread.core.designsystem.component.Button
import io.shenread.core.designsystem.component.Checkbox
import io.shenread.core.designsystem.component.RadioButton
import io.shenread.core.designsystem.component.ShenDialog
import io.shenread.core.designsystem.component.TextButton
import io.shenread.core.model.book.*

@Composable
@Suppress("CognitiveComplexMethod")
fun DuplicateCleanupDialog(
    plan: BookCleanupPlan?,
    busy: Boolean,
    onDelete: (Set<BookId>) -> Unit,
    onMerge: (Map<BookId, Set<BookId>>) -> Unit,
    onDismiss: () -> Unit,
) {
    if (plan == null) return
    val selected = remember(plan) {
        mutableStateOf(
            plan.groups.flatMap { it.suggestedDelete - it.suggestedPrimary }.toSet() +
                plan.temporary.filter { !it.onShelf || it.archived }.map { it.id },
        )
    }
    val primary = remember(plan) {
        mutableStateOf(plan.groups.associate { group -> groupKey(group) to group.suggestedPrimary })
    }
    val mergeableIds = plan.groups.flatMap { it.candidates }.map { it.id }.toSet()
    ShenDialog(
        onDismissRequest = { if (!busy) onDismiss() },
        title = { Text("清理重复作品") },
        text = {
            Column {
                Text("仅预选已移出或归档的副本；在架作品默认保留。删除前请确认阅读记录和原件归属。")
                ShenLazyColumn(Modifier.heightIn(max = 420.dp)) {
                    items(plan.groups, key = { it.identity.title + it.identity.author + it.identity.type }) { group ->
                        Text("${group.identity.title} · ${group.identity.author.ifBlank { "作者未知" }}")
                        group.candidates.forEach { book ->
                            Row(verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                                RadioButton(
                                    selected = primary.value[groupKey(group)] == book.id,
                                    onClick = {
                                        primary.value = primary.value + (groupKey(group) to book.id)
                                        selected.value = selected.value - book.id
                                    },
                                    enabled = !busy,
                                )
                                Checkbox(book.id in selected.value, {
                                    selected.value = if (it) selected.value + book.id else selected.value - book.id
                                }, enabled = !busy && primary.value[groupKey(group)] != book.id)
                                Text(
                                    "${book.name} · ${book.origin.ifBlank { "未知来源" }} · " +
                                        if (book.onShelf && !book.archived) "在架" else "已移出／归档",
                                )
                            }
                        }
                        HorizontalDivider()
                    }
                    if (plan.temporary.isNotEmpty()) {
                        item { Text("临时 URL 记录") }
                        for (book in plan.temporary) {
                            item {
                                Row(verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                                    Checkbox(
                                        book.id in selected.value,
                                        { checked ->
                                            selected.value = if (checked) {
                                                selected.value + book.id
                                            } else {
                                                selected.value - book.id
                                            }
                                        },
                                        enabled = !busy && (!book.onShelf || book.archived),
                                    )
                                    Text(
                                        "${book.name} · ${book.author.ifBlank { "作者未知" }} · " +
                                            if (book.onShelf && !book.archived) "在架" else "已移出／归档",
                                    )
                                }
                            }
                        }
                    }
                }
            }
        },
        confirmButton = {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                TextButton(
                    onClick = { onDelete(selected.value) },
                    enabled = !busy && selected.value.isNotEmpty(),
                ) { Text("仅删除") }
                Button(
                    onClick = {
                        onMerge(
                            plan.groups.associate { group ->
                                primary.value.getValue(groupKey(group)) to
                                    (selected.value intersect group.candidates.map { it.id }.toSet())
                            }.filterValues { it.isNotEmpty() },
                        )
                    },
                    enabled = !busy && selected.value.any { it in mergeableIds },
                ) { Text("归并选中副本") }
            }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("取消") } },
    )
}

private fun groupKey(group: DuplicateBookGroup): String =
    "${group.identity.type}:${group.identity.title}:${group.identity.author}"

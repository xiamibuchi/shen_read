package io.shenread.core.ui.component

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.snapshots.SnapshotStateMap
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import io.shenread.core.designsystem.component.Button
import io.shenread.core.designsystem.component.Checkbox
import io.shenread.core.designsystem.component.RadioButton
import io.shenread.core.designsystem.component.ShenLinearProgress
import io.shenread.core.designsystem.component.TextButton
import io.shenread.core.model.book.*

@Composable
fun ShelfRestoreDialog(
    plan: ShelfRestorePlan,
    busy: Boolean,
    restore: (List<ShelfRestoreChoice>) -> Unit,
    dismiss: () -> Unit,
    openBook: ((BookId) -> Unit)? = null,
    pause: (() -> Unit)? = null,
) {
    // Decisions are scoped to the immutable plan token, never to row indexes.
    val choices = rememberSaveable(plan.token, saver = ShelfChoiceSaver) {
        mutableStateMapOf<BookId, ShelfRestoreChoice>()
    }
    fun choice(row: ShelfRestoreRow) = choices[row.book.id] ?: row.defaultChoice
        ?: ShelfRestoreChoice(row.book.id, row.defaultAction)
    Dialog(onDismissRequest = { if (!busy) dismiss() }) {
        Surface(shape = MaterialTheme.shapes.large) {
            Column(Modifier.fillMaxWidth().padding(16.dp).testTag("shelf-restore-preview")) {
                Text("恢复书架 · ${plan.rows.size} 本", style = MaterialTheme.typography.titleLarge)
                Text("默认保留本机已有书、分组和进度。展开条目可改为共存或恢复整理。")
                Text("已提交 ${plan.rows.count { it.completed }} 项；已提交项只读，剩余项可在暂停后修改。")
                ShenLazyColumn(Modifier.weight(1f, fill = false)) {
                    items(plan.rows, key = { it.book.id.value }) { row ->
                        ShelfRestoreItem(row, choice(row), busy, { choices[row.book.id] = it }, openBook)
                        HorizontalDivider()
                    }
                }
                if (busy) {
                    ShenLinearProgress(Modifier.fillMaxWidth())
                    Text("计划已锁定。停止后保留已提交的图书与迁移；尚未提交的整理信息不会写入。")
                }
                FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                    if (busy && pause != null) {
                        TextButton(onClick = pause) { Text("暂停并编辑剩余项") }
                    }
                    TextButton(onClick = dismiss) { Text(if (busy) "停止剩余项" else "取消") }
                    Button(
                        onClick = { restore(plan.rows.map(::choice)) },
                        enabled = !busy,
                        modifier = Modifier.testTag("shelf-restore-confirm"),
                    ) { Text("执行恢复") }
                }
            }
        }
    }
}

private val ShelfChoiceSaver = listSaver<SnapshotStateMap<BookId, ShelfRestoreChoice>, String>(
    save = { values ->
        values.values.flatMap {
            listOf(
                it.bookId.value,
                it.action.name,
                it.restoreGroup.toString(),
                it.restoreShelfState.toString(),
                it.targetBookId?.value.orEmpty(),
            )
        }
    },
    restore = { saved ->
        mutableStateMapOf<BookId, ShelfRestoreChoice>().apply {
            saved.chunked(5).forEach { value ->
                val id = BookId(value[0])
                put(
                    id,
                    ShelfRestoreChoice(
                        id,
                        ShelfRestoreAction.valueOf(value[1]),
                        value[2].toBoolean(),
                        value[3].toBoolean(),
                        value[4].takeIf { it.isNotEmpty() }?.let(::BookId),
                    ),
                )
            }
        }
    },
)

@Composable
private fun ShelfRestoreItem(
    row: ShelfRestoreRow,
    choice: ShelfRestoreChoice,
    busy: Boolean,
    change: (ShelfRestoreChoice) -> Unit,
    openBook: ((BookId) -> Unit)?,
) {
    var expanded by remember(row.book.id) { mutableStateOf(row.candidates.isNotEmpty()) }
    Column(Modifier.fillMaxWidth().padding(vertical = 8.dp)) {
        TextButton(onClick = { expanded = !expanded }) {
            Text("${row.book.name} · ${row.book.author.ifBlank { "作者未知" }} · ${choice.action.label()}")
        }
        Text(row.reason, style = MaterialTheme.typography.bodySmall)
        if (!expanded) return@Column
        Text("计划：${row.operation.label()}；备份分组：${row.groupName ?: "未分组"}；类型：${row.book.type.label}")
        row.candidates.forEach { candidate ->
            Text(
                "本机：${candidate.book.name} · ${candidate.book.author.ifBlank { "作者未知" }} · " +
                    if (candidate.book.onShelf && !candidate.book.archived) "已在架" else "已移出／历史",
            )
            Text("来源：${candidate.book.origin.ifBlank { "未知来源" }} · 目录 ${candidate.book.totalChapterCount} 章")
            if (openBook != null) {
                TextButton(onClick = { openBook(candidate.book.id) }, enabled = !busy) { Text("打开已有书") }
            }
        }
        row.actions.forEach { action ->
            Row(verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                RadioButton(
                    selected = choice.action == action,
                    onClick = {
                        val target = if (action == ShelfRestoreAction.MIGRATE) {
                            row.candidates.first { !it.book.isLocal }.book.id
                        } else {
                            null
                        }
                        change(ShelfRestoreChoice(row.book.id, action, targetBookId = target))
                    },
                    enabled = !busy && !row.completed,
                )
                Text(action.label())
            }
        }
        if (choice.action == ShelfRestoreAction.MIGRATE) {
            Text("迁移到所选旧书：保留旧书身份、分组、自定义封面和标注，先验证有效目录。")
            row.candidates.filter { !it.book.isLocal }.forEach { candidate ->
                Row(verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                    RadioButton(
                        choice.targetBookId == candidate.book.id,
                        { change(choice.copy(targetBookId = candidate.book.id)) },
                        enabled = !busy,
                    )
                    Text("${candidate.book.name} · ${candidate.book.author}")
                }
            }
        }
        if (choice.action == ShelfRestoreAction.RESTORE_ORGANIZATION) {
            Row(verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                Checkbox(choice.restoreGroup, { change(choice.copy(restoreGroup = it)) }, enabled = !busy)
                Text("使用备份分组：${row.groupName ?: "未分组"}")
            }
            Row(verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                Checkbox(choice.restoreShelfState, { change(choice.copy(restoreShelfState = it)) }, enabled = !busy)
                Text("恢复置顶、已读、标签及入架；当前在架书不会被移出")
            }
            Text("本机正文、封面和阅读进度保持原样。")
        }
    }
}

private fun ShelfRestoreAction.label(): String = when (this) {
    ShelfRestoreAction.ADD -> "新增／共存"
    ShelfRestoreAction.KEEP -> "保留本机"
    ShelfRestoreAction.RESTORE_ORGANIZATION -> "恢复整理信息"
    ShelfRestoreAction.MIGRATE -> "验证并迁移旧书"
    ShelfRestoreAction.DELETE -> "删除重复／临时记录"
    ShelfRestoreAction.SKIP -> "跳过"
}

private fun ShelfRestoreOperation.label(): String = when (this) {
    ShelfRestoreOperation.INSERT -> "新增"
    ShelfRestoreOperation.UPDATE -> "更新整理"
    ShelfRestoreOperation.DELETE -> "删除重复项"
    ShelfRestoreOperation.KEEP -> "保留本机"
}
